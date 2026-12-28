package com.tinyime.android.engine

import android.content.Context
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.GZIPInputStream

data class ScoredCandidate(val text: String, val statScore: Float)

/**
 * Fast offline Pinyin & English decoder with Viterbi beam search, prefix completion,
 * Bigram scoring, and 26-key neighbor typo fallback.
 */
class PinyinDecoder(private val userDb: UserLexiconDb) {
    private val zhLexicon = HashMap<String, MutableList<Pair<String, Float>>>(32768)
    private val prefixBuckets = HashMap<String, MutableList<Triple<String, String, Float>>>(1024)
    private val bigrams = HashMap<String, Float>(262144)
    private val enBuckets = HashMap<String, MutableList<Pair<String, Float>>>(1024)
    private val enExact = HashMap<String, Float>(65536)

    @Volatile
    var assetsLoaded: Boolean = false
        private set

    fun loadFromAssets(context: Context) {
        val okZh = loadZhLexicon(context)
        loadBigrams(context)
        loadEnLexicon(context)
        if (!okZh) seedFallbackLexicon()
        assetsLoaded = okZh
    }

    private fun indexPrefix(py: String, word: String, sc: Float) {
        if (py.isEmpty()) return
        val k1 = py.substring(0, 1)
        val b1 = prefixBuckets.getOrPut(k1) { ArrayList(18) }
        if (b1.size < 24 && b1.none { it.second == word }) b1.add(Triple(py, word, sc))
        if (py.length >= 2) {
            val k2 = py.substring(0, 2)
            val b2 = prefixBuckets.getOrPut(k2) { ArrayList(18) }
            if (b2.size < 36 && b2.none { it.second == word }) b2.add(Triple(py, word, sc))
        }
    }

    private fun loadZhLexicon(context: Context): Boolean = runCatching {
        context.assets.open("tinyime/lexicon_zh_clean.tsv.gz").use { raw ->
            GZIPInputStream(raw).use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        val p1 = line.indexOf('\t')
                        val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                        if (p1 > 0 && p2 > p1) {
                            val py = line.substring(0, p1)
                            val w = line.substring(p1 + 1, p2)
                            val sc = line.substring(p2 + 1).toFloatOrNull() ?: -10f
                            val list = zhLexicon.getOrPut(py) { ArrayList(6) }
                            if (list.size < 14) list.add(w to sc)
                            indexPrefix(py, w, sc)
                        }
                        line = reader.readLine()
                    }
                }
            }
        }
        zhLexicon.isNotEmpty()
    }.getOrDefault(false)

    private fun loadBigrams(context: Context) = runCatching {
        context.assets.open("tinyime/bigram_zh.tsv.gz").use { raw ->
            GZIPInputStream(raw).use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
                    var count = 0
                    var line: String? = reader.readLine()
                    while (line != null && count < 300_000) {
                        val p1 = line.indexOf('\t')
                        val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                        if (p1 > 0 && p2 > p1) {
                            val key = line.substring(0, p1) + "\u0000" + line.substring(p1 + 1, p2)
                            bigrams[key] = line.substring(p2 + 1).toFloatOrNull() ?: -3.0f
                            count++
                        }
                        line = reader.readLine()
                    }
                }
            }
        }
    }

    private fun loadEnLexicon(context: Context) = runCatching {
        context.assets.open("tinyime/lexicon_en.tsv.gz").use { raw ->
            GZIPInputStream(raw).use { gz ->
                BufferedReader(InputStreamReader(gz, Charsets.UTF_8)).use { reader ->
                    var line: String? = reader.readLine()
                    while (line != null) {
                        val tab = line.indexOf('\t')
                        if (tab > 1) {
                            val w = line.substring(0, tab)
                            val sc = line.substring(tab + 1).toFloatOrNull() ?: 1.0f
                            enExact[w] = sc
                            val list = enBuckets.getOrPut(w.substring(0, 2)) { ArrayList() }
                            if (list.size < 250) list.add(w to sc)
                        }
                        line = reader.readLine()
                    }
                }
            }
        }
    }

    private fun seedFallbackLexicon() {
        listOf(
            "ni" to ("你" to -2.0f), "hao" to ("好" to -2.0f), "nihao" to ("你好" to -1.5f),
            "wo" to ("我" to -2.0f), "men" to ("们" to -2.5f), "women" to ("我们" to -1.8f),
            "zai" to ("在" to -2.2f), "ganma" to ("干嘛" to -2.2f), "nizaiganma" to ("你在干嘛" to -1.2f)
        ).forEach { (py, item) ->
            zhLexicon.getOrPut(py) { ArrayList() }.add(item)
            indexPrefix(py, item.first, item.second)
        }
        listOf("hello" to 5.5f, "wechat" to 5.0f, "ok" to 5.8f, "thanks" to 5.1f, "tomorrow" to 4.9f)
            .forEach { (w, sc) ->
                enExact[w] = sc
                enBuckets.getOrPut(w.substring(0, 2)) { ArrayList() }.add(w to sc)
            }
    }

    fun decodeEnglish(raw: String, topK: Int = 12): List<ScoredCandidate> {
        val q = raw.lowercase().trim()
        if (q.isEmpty()) return emptyList()
        if (q.length == 1) return listOf(ScoredCandidate(raw, 5.0f))
        val hits = enBuckets[q.substring(0, 2)]?.filter { it.first.startsWith(q) }
            ?.sortedByDescending { (w, sc) -> sc + if (w == q) 3.0f else 0f }
            ?.take(topK)
            ?.map { ScoredCandidate(it.first, it.second) }
            .orEmpty()
        return if (hits.any { it.text == raw }) hits else listOf(ScoredCandidate(raw, 1.0f)) + hits
    }

    private data class DpNode(val score: Float, val lastWord: String, val text: String)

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

    fun decodePinyin(raw: String, includeUserDict: Boolean, beam: Int = 16): List<ScoredCandidate> {
        val s = raw.lowercase().filter { it in 'a'..'z' }
        val n = s.length
        if (n == 0) return emptyList()

        val dp = Array<MutableList<DpNode>>(n + 1) { ArrayList() }
        dp[0].add(DpNode(0f, "", ""))

        for (i in 0 until n) {
            if (dp[i].isEmpty()) continue
            val active = prune(dp[i], beam)
            val maxEnd = minOf(n, i + 24)
            for (j in (i + 1)..maxEnd) {
                val sub = s.substring(i, j)
                val entries = ArrayList<Pair<String, Float>>(16)
                if (includeUserDict) entries.addAll(userDb.getBoostCandidates(sub))
                zhLexicon[sub]?.let { entries.addAll(it) }
                if (entries.isEmpty()) continue

                for ((w, uni) in entries) {
                    val segPen = if (w.length == 1) 0.42f else 0.25f
                    for (prev in active) {
                        val bg = if (prev.lastWord.isEmpty()) 0f
                        else bigrams[prev.lastWord + "\u0000" + w] ?: -2.6f
                        dp[j].add(DpNode(prev.score + uni + 0.5f * bg - segPen, w, prev.text + w))
                    }
                }
            }
        }

        val finalList = prune(dp[n], beam).map { ScoredCandidate(it.text, it.score) }.toMutableList()
        if (finalList.isEmpty()) {
            val prefixHits = completePartialTail(s, dp, beam)
            if (prefixHits.isNotEmpty()) return prefixHits
            val typoHits = tryNeighborFix(s, includeUserDict)
            if (typoHits.isNotEmpty()) return typoHits
            finalList.add(ScoredCandidate(s, -20f))
        } else {
            val enSc = enExact[s]
            if (enSc != null && enSc >= 3.8f) {
                finalList.add(minOf(3, finalList.size), ScoredCandidate(s, enSc))
            }
        }
        return finalList
    }

    private fun completePartialTail(s: String, dp: Array<MutableList<DpNode>>, beam: Int): List<ScoredCandidate> {
        val n = s.length
        for (split in (n - 1) downTo maxOf(0, n - 5)) {
            if (dp[split].isEmpty()) continue
            val tail = s.substring(split)
            val key = tail.substring(0, minOf(2, tail.length))
            val bucket = prefixBuckets[key] ?: continue
            val tailMatches = bucket.filter { it.first.startsWith(tail) }.take(8)
            if (tailMatches.isEmpty()) continue

            val prefixNodes = prune(dp[split], 4)
            val combined = ArrayList<ScoredCandidate>(16)
            for (pn in prefixNodes) {
                for ((_, w, sc) in tailMatches) {
                    combined.add(ScoredCandidate(pn.text + w, pn.score + sc - 1.0f))
                }
            }
            return combined.distinctBy { it.text }.sortedByDescending { it.statScore }.take(beam)
        }
        return emptyList()
    }

    private fun tryNeighborFix(s: String, includeUserDict: Boolean): List<ScoredCandidate> {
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
                val hits = zhLexicon[String(chars)]
                if (!hits.isNullOrEmpty()) return hits.take(5).map { ScoredCandidate(it.first, it.second - 2.0f) }
            }
            chars[idx] = orig
        }
        return if (includeUserDict) userDb.getBoostCandidates(s).take(3).map { ScoredCandidate(it.first, it.second) } else emptyList()
    }
}
