package com.tinyime.android.engine

internal data class DpNode(
    val score: Float,
    val lastWord: String,
    val text: String,
    val fuzzyCount: Int = 0,
    val segCount: Int = 0
)

/**
 * Calibrated length-normalized scoring, monotonic non-negative bigram bonus,
 * progressive partial-pinyin / mixed-abbr completion, and post-commit next-word prediction.
 */
internal object DecoderScorer {

    private val PARTICLE_TAIL: Map<String, List<Pair<String, Float>>> = mapOf(
        "b" to listOf("吧" to -5.78f, "不" to -5.71f),
        "l" to listOf("了" to -4.32f),
        "m" to listOf("吗" to -5.65f, "嘛" to -6.40f),
        "n" to listOf("呢" to -5.75f),
        "a" to listOf("啊" to -5.50f),
        "d" to listOf("的" to -2.87f)
    )

    fun latticeUni(word: String, rawScore: Float): Float {
        val len = word.length
        if (len <= 2) return rawScore
        val excess = (-5.4f - rawScore).coerceAtLeast(0f)
        return rawScore - excess * (0.28f * minOf(3, len - 2))
    }

    fun bigramBonus(
        prevWord: String,
        word: String,
        bigrams: Map<String, Float>,
        userDb: UserLexiconDb?,
        includeUser: Boolean
    ): Float {
        if (prevWord.isEmpty()) return 0f
        val sysRaw = bigrams["$prevWord\u0000$word"]
        val sysBonus = if (sysRaw != null && sysRaw > -8.5f) (0.38f * (sysRaw + 8.5f)).coerceIn(0f, 3.2f) else 0f
        val usrBonus = if (includeUser && userDb != null) userDb.getBigramBonus(prevWord, word) else 0f
        return (sysBonus + usrBonus).coerceAtMost(3.8f)
    }

    fun prune(nodes: List<DpNode>, beam: Int): List<DpNode> {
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

    fun buildProgressiveCandidates(
        s: String,
        dp: Array<MutableList<DpNode>>,
        prevWord: String,
        snap: LexiconData,
        userDb: UserLexiconDb,
        includeUser: Boolean,
        cleanSeen: Set<String>
    ): List<ScoredCandidate> {
        val n = s.length
        if (n !in 2..16 || FuzzyPinyinMatcher.VALID_SYLLABLES.contains(s)) return emptyList()
        val raw = ArrayList<ScoredCandidate>(24)
        val syls = FuzzyPinyinMatcher.splitBest(s)
        val approxSyls = if (syls.isNotEmpty()) {
            syls.size
        } else {
            val bestSplit = ((n - 1) downTo 1).firstOrNull { dp[it].isNotEmpty() } ?: 0
            bestSplit / 3 + 1
        }

        val wholeHits = snap.prefixIndex[s.take(minOf(7, n))].orEmpty()
        for (entry in wholeHits) {
            if (entry.fullPy.startsWith(s) && entry.fullPy != s && entry.fullPy.length - n <= 4 && !cleanSeen.contains(entry.word)) {
                val sameBon = if (entry.sylCount == approxSyls) 0.75f else 0f
                val sc = latticeUni(entry.word, entry.score) + bigramBonus(prevWord, entry.word, snap.bigrams, userDb, includeUser) -
                    0.45f * (entry.fullPy.length - n) - 0.35f + sameBon
                raw.add(ScoredCandidate(entry.word, sc, n, isProgressive = true, canonicalPinyin = entry.fullPy))
            }
        }

        val zeroRoot = listOf(DpNode(0f, prevWord, "", 0, 0))
        val minSplit = maxOf(0, n - 6)
        for (split in (n - 1) downTo minSplit) {
            if (split > 0 && dp[split].isEmpty()) continue
            val tail = s.substring(split)
            val pnodes = if (split > 0) prune(dp[split], 3) else zeroRoot
            if (tail.length in 2..5) {
                if (includeUser) {
                    for ((w, ub) in userDb.getAbbrBoostCandidates(tail)) {
                        for (pn in pnodes) {
                            val sc = pn.score - 6.2f + ub + bigramBonus(pn.lastWord, w, snap.bigrams, userDb, true) - (if (split == 0) 0.55f else 0.95f)
                            raw.add(ScoredCandidate(pn.text + w, sc, n, isProgressive = true))
                        }
                    }
                }
                for ((w, ru) in snap.abbrLexicon[tail].orEmpty().take(24)) {
                    for (pn in pnodes) {
                        val sc = pn.score + latticeUni(w, ru) + bigramBonus(pn.lastWord, w, snap.bigrams, userDb, includeUser) - (if (split == 0) 0.55f else 0.95f)
                        raw.add(ScoredCandidate(pn.text + w, sc, n, isProgressive = true))
                    }
                }
            }
            if (split > 0 && tail.length in 3..6) {
                for (entry in snap.prefixIndex[tail.take(minOf(7, tail.length))].orEmpty().take(10)) {
                    if (entry.fullPy.startsWith(tail) && entry.fullPy != tail && entry.fullPy.length - tail.length <= 4) {
                        for (pn in pnodes.take(2)) {
                            val sc = pn.score + latticeUni(entry.word, entry.score) +
                                bigramBonus(pn.lastWord, entry.word, snap.bigrams, userDb, includeUser) -
                                0.45f * (entry.fullPy.length - tail.length) - 0.55f
                            raw.add(ScoredCandidate(pn.text + entry.word, sc, n, isProgressive = true))
                        }
                    }
                }
            }
            if (split >= 4 && tail.length == 1) {
                for ((w, ru) in PARTICLE_TAIL[tail].orEmpty()) {
                    for (pn in pnodes.take(2)) {
                        val bon = bigramBonus(pn.lastWord, w, snap.bigrams, userDb, includeUser)
                        if (bon > 0.5f) {
                            raw.add(ScoredCandidate(pn.text + w, pn.score + ru + bon - 0.85f, n, isProgressive = true))
                        }
                    }
                }
            }
        }

        val out = ArrayList<ScoredCandidate>(6)
        val seen = HashSet<String>(cleanSeen)
        for (cand in raw.sortedByDescending { it.statScore }) {
            if (seen.add(cand.text)) {
                out.add(cand)
                if (out.size >= 6) break
            }
        }
        return out
    }

    fun predictNextWords(
        prevWord: String,
        snap: LexiconData,
        userDb: UserLexiconDb,
        includeUser: Boolean,
        topK: Int = 8
    ): List<ScoredCandidate> {
        if (prevWord.isBlank()) return emptyList()
        val seen = HashSet<String>(topK * 2)
        seen.add(prevWord)
        val out = ArrayList<ScoredCandidate>(topK)
        var score = 10.0f
        if (includeUser) {
            for (w in userDb.getNextWords(prevWord, 4)) {
                if (seen.add(w)) {
                    out.add(ScoredCandidate(w, score, consumedLen = 0))
                    score -= 0.25f
                    if (out.size >= topK) return out
                }
            }
        }
        for (w in snap.nextWordsMap[prevWord].orEmpty()) {
            if (seen.add(w)) {
                out.add(ScoredCandidate(w, score, consumedLen = 0))
                score -= 0.25f
                if (out.size >= topK) break
            }
        }
        return out
    }
}
