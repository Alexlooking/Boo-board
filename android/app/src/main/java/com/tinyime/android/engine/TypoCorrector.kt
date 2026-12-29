package com.tinyime.android.engine

import android.util.LruCache
import kotlin.math.hypot

/**
 * Offline QWERTY spatial neighbor & adjacent transposition corrector operating
 * on a Mandarin syllable lattice (zero extra model weights required).
 */
object TypoCorrector {

    private data class LatticeState(val py: String, val score: Float, val edits: Int)

    private val coords: Map<Char, Pair<Float, Float>> = buildMap {
        "qwertyuiop".forEachIndexed { i, c -> put(c, i.toFloat() to 0f) }
        "asdfghjkl".forEachIndexed { i, c -> put(c, (i + 0.5f) to 1f) }
        "zxcvbnm".forEachIndexed { i, c -> put(c, (i + 1.5f) to 2f) }
    }

    private val neighbors: Array<List<Pair<Char, Float>>> = Array(26) { idx ->
        val ch = ('a' + idx)
        val p1 = coords[ch] ?: return@Array emptyList()
        coords.entries.mapNotNull { (other, p2) ->
            if (other == ch) null else {
                val dist = hypot(p1.first - p2.first, p1.second - p2.second)
                when {
                    dist <= 1.15f -> other to -1.35f
                    dist <= 1.55f -> other to -1.75f
                    else -> null
                }
            }
        }.sortedByDescending { it.second }
    }

    private val digraphs = setOf("zh", "ch", "sh")
    private val segFixCache = LruCache<String, List<Pair<String, Float>>>(256)
    private val wholeFixCache = LruCache<String, List<Pair<String, Float>>>(256)

    fun generateCorrections(s: String, maxAlts: Int = 5): List<Pair<String, Float>> {
        val n = s.length
        if (n !in 2..20 || FuzzyPinyinMatcher.splitBest(s).isNotEmpty()) return emptyList()
        if (n >= 3 && s.substring(n - 2) in digraphs && FuzzyPinyinMatcher.splitBest(s.substring(0, n - 2)).isNotEmpty()) {
            return emptyList()
        }
        wholeFixCache.get(s)?.let { return it }

        val lastCh = s[n - 1]
        val prevSyls = FuzzyPinyinMatcher.splitBest(s.substring(0, n - 1))
        if (prevSyls.isNotEmpty() && !isVowel(lastCh)) {
            val out = fixTrailingVowelMistype(prevSyls, lastCh, maxAlts)
            wholeFixCache.put(s, out)
            return out
        }

        val bestMap = LinkedHashMap<String, Float>(maxAlts * 2)
        val swapArr = s.toCharArray()
        for (i in 0 until n - 1) {
            if (swapArr[i] == swapArr[i + 1]) continue
            val a = swapArr[i]; val b = swapArr[i + 1]
            swapArr[i] = b; swapArr[i + 1] = a
            val cand = String(swapArr)
            if (FuzzyPinyinMatcher.splitBest(cand).isNotEmpty()) mergeBest(bestMap, cand, -1.25f)
            swapArr[i] = a; swapArr[i + 1] = b
        }

        val maxEdits = if (n >= 7) 2 else 1
        val dp = Array<MutableList<LatticeState>>(n + 1) { ArrayList() }
        dp[0].add(LatticeState("", 0f, 0))

        for (pos in 0 until n) {
            if (dp[pos].isEmpty()) continue
            val active = pruneStates(dp[pos], 6)
            val maxLen = minOf(6, n - pos)
            for (len in 1..maxLen) {
                val seg = s.substring(pos, pos + len)
                if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(seg)) {
                    for (st in active) dp[pos + len].add(LatticeState(st.py + seg, st.score, st.edits))
                    continue
                }
                if (len < 2) continue
                val segAlts = fixSegment(seg)
                if (segAlts.isEmpty()) continue
                for (st in active) {
                    if (st.edits >= maxEdits) continue
                    for ((altSeg, altPen) in segAlts) {
                        dp[pos + len].add(LatticeState(st.py + altSeg, st.score + altPen, st.edits + 1))
                    }
                }
            }
        }
        for (st in pruneStates(dp[n], maxAlts + 2)) {
            if (st.edits > 0) mergeBest(bestMap, st.py, st.score)
        }
        val res = bestMap.entries.map { it.key to it.value }.sortedByDescending { it.second }.take(maxAlts)
        wholeFixCache.put(s, res)
        return res
    }

    private fun fixTrailingVowelMistype(prevSyls: List<String>, lastCh: Char, maxAlts: Int): List<Pair<String, Float>> {
        val lastSyl = prevSyls.last()
        val prefix = prevSyls.dropLast(1).joinToString("")
        val nb = neighbors.getOrNull(lastCh - 'a').orEmpty()
        val out = ArrayList<Pair<String, Float>>(4)
        for ((altCh, pen) in nb) {
            if (!isVowel(altCh)) continue
            val cand = lastSyl + altCh
            if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(cand)) out.add((prefix + cand) to pen)
        }
        return out.sortedByDescending { it.second }.take(maxAlts)
    }

    private fun isVowel(c: Char): Boolean = c == 'a' || c == 'e' || c == 'i' || c == 'o' || c == 'u'

    private fun fixSegment(seg: String): List<Pair<String, Float>> {
        segFixCache.get(seg)?.let { return it }
        val alts = LinkedHashMap<String, Float>(8)
        val arr = seg.toCharArray()
        for (i in arr.indices) {
            val orig = arr[i]
            val nb = neighbors.getOrNull(orig - 'a').orEmpty()
            for ((altCh, pen) in nb) {
                arr[i] = altCh
                val cand = String(arr)
                if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(cand)) mergeBest(alts, cand, pen)
            }
            arr[i] = orig
        }
        for (i in 0 until arr.lastIndex) {
            if (arr[i] == arr[i + 1]) continue
            val a = arr[i]; val b = arr[i + 1]
            arr[i] = b; arr[i + 1] = a
            val cand = String(arr)
            if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(cand)) mergeBest(alts, cand, -1.25f)
            arr[i] = a; arr[i + 1] = b
        }
        val out = alts.entries.map { it.key to it.value }.sortedByDescending { it.second }.take(4)
        segFixCache.put(seg, out)
        return out
    }

    private fun pruneStates(list: List<LatticeState>, limit: Int): List<LatticeState> {
        if (list.isEmpty()) return emptyList()
        val seen = HashSet<String>(limit * 2)
        val out = ArrayList<LatticeState>(limit)
        for (st in list.sortedByDescending { it.score }) {
            if (seen.add(st.py)) { out.add(st); if (out.size >= limit) break }
        }
        return out
    }

    private fun mergeBest(dst: LinkedHashMap<String, Float>, key: String, sc: Float) {
        val prev = dst[key]
        if (prev == null || sc > prev) dst[key] = sc
    }
}
