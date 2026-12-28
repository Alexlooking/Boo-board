package com.tinyime.android.engine

import android.content.Context

data class ScoredCandidate(
    val text: String,
    val statScore: Float,
    val consumedLen: Int,
    val isUserExact: Boolean = false
)

/**
 * Thread-safe offline Pinyin & English decoder supporting segmented multi-step single-char picking,
 * boosted personal words, prefix sub-words, uncapped single characters, and typo fallback.
 */
class PinyinDecoder(private val userDb: UserLexiconDb) {

    private data class DpNode(val score: Float, val lastWord: String, val text: String)

    @Volatile
    private var data: LexiconData = LexiconLoader.buildFallbackData()

    @Volatile
    var assetsLoaded: Boolean = false
        private set

    @Volatile
    var loadError: String = ""
        private set

    @Volatile
    var zhWordCount: Int = 0
        private set

    @Volatile
    var bigramCount: Int = 0
        private set

    @Volatile
    var enWordCount: Int = 0
        private set

    private val cacheLock = Any()
    private val decodeCache = object : LinkedHashMap<String, List<ScoredCandidate>>(48, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ScoredCandidate>>?): Boolean =
            size > 32
    }

    fun invalidateCache() = synchronized(cacheLock) { decodeCache.clear() }

    fun loadFromAssets(context: Context) {
        val result = LexiconLoader.loadFromAssets(context)
        data = result.data
        zhWordCount = result.data.zhEntryCount
        bigramCount = result.data.bigramCount
        enWordCount = result.data.enEntryCount
        assetsLoaded = result.loaded
        loadError = result.error
        invalidateCache()
    }

    fun decodeEnglish(raw: String, topK: Int = 12): List<ScoredCandidate> {
        val snap = data
        val q = raw.lowercase().trim()
        val len = raw.length
        if (q.isEmpty()) return emptyList()
        if (q.length == 1) return listOf(ScoredCandidate(raw, 5.0f, len))
        val hits = snap.enBuckets[q.substring(0, 2)]?.filter { it.first.startsWith(q) }
            ?.sortedByDescending { (w, sc) -> sc + if (w == q) 3.0f else 0f }
            ?.take(topK)
            ?.map { ScoredCandidate(it.first, it.second, len) }
            .orEmpty()
        return if (hits.any { it.text == raw }) hits else listOf(ScoredCandidate(raw, 1.0f, len)) + hits
    }

    private fun prune(nodes: List<DpNode>, beam: Int): List<DpNode> {
        if (nodes.isEmpty()) return emptyList()
        val sorted = nodes.sortedByDescending { it.score }
        val seen = HashSet<String>(beam * 2)
        val out = ArrayList<DpNode>(beam)
        for (item in sorted) {
            if (seen.add(item.text)) {
                out.add(item)
                if (out.size >= beam) break
            }
        }
        return out
    }

    private fun expandEntries(
        entries: List<Pair<String, Float>>,
        active: List<DpNode>,
        dst: MutableList<DpNode>,
        bigrams: Map<String, Float>
    ) {
        for ((w, uni) in entries) {
            val segPen = if (w.length == 1) 0.42f else 0.25f
            for (prev in active) {
                val bg = if (prev.lastWord.isEmpty()) 0f else bigrams[prev.lastWord + "\u0000" + w] ?: -2.6f
                dst.add(DpNode(prev.score + uni + 0.5f * bg - segPen, w, prev.text + w))
            }
        }
    }

    fun decodePinyin(raw: String, includeUserDict: Boolean, beam: Int = 16): List<ScoredCandidate> {
        val s = raw.lowercase().filter { it in 'a'..'z' }
        val n = s.length
        if (n == 0) return emptyList()
        val cacheKey = "${if (includeUserDict) 1 else 0}:$s"
        synchronized(cacheLock) { decodeCache[cacheKey] }?.let { return it }

        val snap = data
        val dp = Array<MutableList<DpNode>>(n + 1) { ArrayList() }
        dp[0].add(DpNode(0f, "", ""))

        for (i in 0 until n) {
            if (dp[i].isEmpty()) continue
            val active = prune(dp[i], beam)
            val maxEnd = minOf(n, i + 24)
            for (j in (i + 1)..maxEnd) {
                val sub = s.substring(i, j)
                val dictHits = snap.zhLexicon[sub]
                val userRaw = if (includeUserDict) userDb.getBoostCandidates(sub) else emptyList()
                val userHits = calibrateUserDpEntries(sub, n, userRaw, dictHits, snap)
                if (userHits.isEmpty() && dictHits == null) continue
                if (userHits.isNotEmpty()) expandEntries(userHits, active, dp[j], snap.bigrams)
                if (dictHits != null) expandEntries(dictHits, active, dp[j], snap.bigrams)
            }
        }

        val out = ArrayList<ScoredCandidate>(64)
        val seen = HashSet<String>(96)
        if (includeUserDict) {
            for ((w, sc) in userDb.getBoostCandidates(s)) {
                if (w.length >= 2 && seen.add(w)) out.add(ScoredCandidate(w, sc + 50f, n, isUserExact = true))
            }
        }

        val fullDp = prune(dp[n], beam)
        if (fullDp.isNotEmpty()) {
            for (node in fullDp.take(10)) {
                if (seen.add(node.text)) out.add(ScoredCandidate(node.text, node.score, n))
            }
            val enSc = snap.enExact[s]
            if (enSc != null && enSc >= 3.8f && seen.add(s)) {
                out.add(minOf(3, out.size), ScoredCandidate(s, enSc, n))
            }
        } else {
            val fallbackHits = completePartialTail(s, dp, 8, snap).ifEmpty { tryNeighborFix(s, includeUserDict, snap) }
            for (cand in fallbackHits) if (seen.add(cand.text)) out.add(cand)
        }

        appendPrefixAndSingleChars(s, n, includeUserDict, snap, out, seen)
        if (out.isEmpty()) out.add(ScoredCandidate(s, -20f, n))

        synchronized(cacheLock) { decodeCache[cacheKey] = out }
        return out
    }

    private fun calibrateUserDpEntries(
        sub: String,
        totalLen: Int,
        userRaw: List<Pair<String, Float>>,
        dictHits: List<Pair<String, Float>>?,
        snap: LexiconData
    ): List<Pair<String, Float>> {
        if (userRaw.isEmpty()) return emptyList()
        val out = ArrayList<Pair<String, Float>>(userRaw.size)
        for ((w, bonus) in userRaw) {
            if (w.length >= 2) {
                val base = dictHits?.firstOrNull { it.first == w }?.second ?: (-7.2f - 0.3f * w.length)
                out.add(w to (base + bonus).coerceAtMost(-3.2f))
            } else if (sub.length == totalLen) {
                val base = dictHits?.firstOrNull { it.first == w }?.second
                    ?: snap.singleCharLexicon[sub]?.firstOrNull { it.first == w }?.second
                    ?: -9.5f
                out.add(w to (base + bonus.coerceAtMost(2.2f)).coerceAtMost(-4.2f))
            }
        }
        return out
    }

    private fun appendPrefixAndSingleChars(
        s: String,
        n: Int,
        includeUserDict: Boolean,
        snap: LexiconData,
        out: MutableList<ScoredCandidate>,
        seen: MutableSet<String>
    ) {
        if (n >= 4) {
            for (len in minOf(n - 1, 12) downTo 2) {
                val sub = s.substring(0, len)
                var added = 0
                if (includeUserDict) {
                    for ((w, sc) in userDb.getBoostCandidates(sub)) {
                        if (w.length >= 2 && seen.add(w)) {
                            out.add(ScoredCandidate(w, sc, len))
                            if (++added >= 4) break
                        }
                    }
                }
                if (added < 4) {
                    for ((w, sc) in snap.zhLexicon[sub].orEmpty()) {
                        if (w.length >= 2 && seen.add(w)) {
                            out.add(ScoredCandidate(w, sc, len))
                            if (++added >= 4) break
                        }
                    }
                }
            }
        }
        val firstLen = (minOf(n, 6) downTo 1).firstOrNull { snap.singleCharLexicon.containsKey(s.substring(0, it)) }
        if (firstLen != null) {
            val firstHits = snap.singleCharLexicon[s.substring(0, firstLen)].orEmpty()
            for ((ch, sc) in firstHits) if (seen.add(ch)) out.add(ScoredCandidate(ch, sc, firstLen))
            if (firstLen >= 3) {
                val altLen = firstLen - 1
                val altHits = snap.singleCharLexicon[s.substring(0, altLen)].orEmpty().take(24)
                for ((ch, sc) in altHits) if (seen.add(ch)) out.add(ScoredCandidate(ch, sc - 1.5f, altLen))
            }
        }
    }

    private fun completePartialTail(
        s: String,
        dp: Array<MutableList<DpNode>>,
        beam: Int,
        snap: LexiconData
    ): List<ScoredCandidate> {
        val n = s.length
        for (split in (n - 1) downTo maxOf(0, n - 6)) {
            if (dp[split].isEmpty()) continue
            val tail = s.substring(split)
            val m3 = if (tail.length >= 3) snap.prefixBuckets[tail.substring(0, 3)]?.filter { it.first.startsWith(tail) }.orEmpty() else emptyList()
            val tailMatches = if (m3.isNotEmpty()) m3.take(8) else {
                snap.prefixBuckets[tail.substring(0, minOf(2, tail.length))]?.filter { it.first.startsWith(tail) }?.take(8).orEmpty()
            }
            if (tailMatches.isEmpty()) continue
            val prefixNodes = prune(dp[split], 4)
            val combined = ArrayList<ScoredCandidate>(16)
            for (pn in prefixNodes) {
                for ((_, w, sc) in tailMatches) combined.add(ScoredCandidate(pn.text + w, pn.score + sc - 1.0f, n))
            }
            return combined.distinctBy { it.text }.sortedByDescending { it.statScore }.take(beam)
        }
        return emptyList()
    }

    private fun tryNeighborFix(s: String, includeUserDict: Boolean, snap: LexiconData): List<ScoredCandidate> {
        if (s.length < 3 || s.length > 14) return emptyList()
        val neighbors = mapOf(
            'a' to "sq", 's' to "awd", 'd' to "sfc", 'f' to "dgv", 'g' to "fhb", 'h' to "gjn",
            'j' to "hkm", 'k' to "jl", 'l' to "k", 'q' to "wa", 'w' to "qes", 'e' to "wr",
            'r' to "et", 't' to "ry", 'y' to "tu", 'u' to "yi", 'i' to "uo", 'o' to "ip",
            'p' to "o", 'z' to "x", 'x' to "zc", 'c' to "xv", 'v' to "cb", 'b' to "vn",
            'n' to "bm", 'm' to "n"
        )
        val chars = s.toCharArray()
        for (idx in (s.length - 1) downTo maxOf(0, s.length - 3)) {
            val orig = chars[idx]
            for (alt in neighbors[orig].orEmpty()) {
                chars[idx] = alt
                val hits = snap.zhLexicon[String(chars)]
                if (!hits.isNullOrEmpty()) return hits.take(5).map { ScoredCandidate(it.first, it.second - 2.0f, s.length) }
            }
            chars[idx] = orig
        }
        return if (includeUserDict) userDb.getBoostCandidates(s).take(3).map { ScoredCandidate(it.first, it.second, s.length) } else emptyList()
    }
}
