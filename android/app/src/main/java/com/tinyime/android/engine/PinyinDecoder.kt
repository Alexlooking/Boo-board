package com.tinyime.android.engine

import android.content.Context

data class ScoredCandidate(
    val text: String,
    val statScore: Float,
    val consumedLen: Int,
    val isUserExact: Boolean = false,
    val isFuzzy: Boolean = false,
    val segCount: Int = 1,
    val isProgressive: Boolean = false,
    val canonicalPinyin: String = ""
)

/**
 * Unified probability decoder combining length-normalized L1/L2 lexicons, monotonic Bigram bonus,
 * zero-initial & fuzzy protection, explicit apostrophe dividers, graduated personal DB, and fast DP.
 */
class PinyinDecoder(private val userDb: UserLexiconDb, private val extDb: ExtLexiconDb? = null) {

    @Volatile private var data: LexiconData = LexiconLoader.buildFallbackData()
    @Volatile var assetsLoaded: Boolean = false; private set
    @Volatile var loadError: String = ""; private set
    @Volatile var zhWordCount: Int = 0; private set
    @Volatile var bigramCount: Int = 0; private set
    @Volatile var enWordCount: Int = 0; private set

    private val cacheLock = Any()
    private val decodeCache = object : LinkedHashMap<String, List<ScoredCandidate>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<ScoredCandidate>>?): Boolean = size > 48
    }

    fun invalidateCache() = synchronized(cacheLock) { decodeCache.clear() }
    fun hasBigramHead(word: String): Boolean = data.bigramHeads.contains(word)

    fun loadFromAssets(context: Context) {
        val result = LexiconLoader.loadFromAssets(context)
        data = result.data
        zhWordCount = result.data.zhEntryCount; bigramCount = result.data.bigramCount; enWordCount = result.data.enEntryCount
        assetsLoaded = result.loaded; loadError = result.error; invalidateCache()
    }

    fun decodeEnglish(raw: String, topK: Int = 12): List<ScoredCandidate> {
        val snap = data; val q = raw.lowercase().trim(); val len = raw.length
        if (q.isEmpty()) return emptyList()
        if (q.length == 1) return listOf(ScoredCandidate(raw, 5.0f, len))
        val hits = snap.enBuckets[q.substring(0, 2)]?.filter { it.first.startsWith(q) }
            ?.sortedByDescending { (w, sc) -> sc + if (w == q) 3.0f else 0f }
            ?.take(topK)?.map { ScoredCandidate(it.first, it.second, len) }.orEmpty()
        return if (hits.any { it.text == raw }) hits else listOf(ScoredCandidate(raw, 1.0f, len)) + hits
    }

    fun predictNextWords(prevWord: String, includeUserDict: Boolean, topK: Int = 8): List<ScoredCandidate> =
        DecoderScorer.predictNextWords(prevWord, data, userDb, includeUserDict, topK)

    private fun expandEntries(
        entries: List<Pair<String, Float>>, active: List<DpNode>, dst: MutableList<DpNode>,
        snap: LexiconData, includeUser: Boolean, sub: String, isFullSpan: Boolean, crossApos: Int,
        extraPen: Float = 0f, isFuzzy: Boolean = false, isL2: Boolean = false, maxPerBucket: Int = 24
    ) {
        val limit = minOf(entries.size, maxPerBucket)
        var singleUsed = 0
        for (idx in 0 until limit) {
            val (w, rawUni) = entries[idx]
            if (!isFullSpan && w.length == 1 && ++singleUsed > 6) continue
            if (crossApos > 0 && FuzzyPinyinMatcher.effectiveSyllableLen(w, sub) < crossApos + 1) continue
            val zeroPen = if (crossApos > 0) 0f else FuzzyPinyinMatcher.zeroInitialSplitPenalty(w, sub, isL2)
            val fpen = if (!isFuzzy) extraPen else if (w.length == 1) -2.60f else extraPen
            val u = DecoderScorer.latticeUni(w, rawUni + if (!isFuzzy) extraPen else 0f) + zeroPen + (if (isFuzzy) fpen else 0f)
            val segPen = if (w.length == 1) 0.55f else 0.26f
            for (prev in active) {
                val bg = DecoderScorer.bigramBonus(prev.lastWord, w, snap, userDb, includeUser)
                val fz = if (isFuzzy) prev.fuzzyCount + 1 else prev.fuzzyCount
                dst.add(DpNode(prev.score + u + bg - segPen, w, prev.text + w, fz, prev.segCount + 1))
            }
        }
    }

    fun decodePinyin(
        raw: String, includeUserDict: Boolean, beam: Int = 16, fuzzyEnabled: Boolean = true,
        fuzzyLnFh: Boolean = false, typoCorrect: Boolean = true, prevWord: String = ""
    ): List<ScoredCandidate> {
        val parsed = DecoderScorer.parseCleanInput(raw) ?: return emptyList()
        val (s, aposCum, rawEndMap, hasApos) = parsed
        val n = s.length; val rawLen = raw.length
        val cacheKey = "${if (includeUserDict) 1 else 0}:${if (fuzzyEnabled) 1 else 0}:${if (fuzzyLnFh) 1 else 0}:${if (typoCorrect) 1 else 0}:$prevWord:${aposCum?.joinToString("").orEmpty()}:$s"
        synchronized(cacheLock) { decodeCache[cacheKey] }?.let { return it }

        val snap = data
        val isSingleSyl = !hasApos && FuzzyPinyinMatcher.VALID_SYLLABLES.contains(s)
        val effBeam = if (n > 20) 14 else beam
        val extBundle = if (!isSingleSyl && extDb?.isReady == true && n >= 3 && (n <= 10 || FuzzyPinyinMatcher.splitBest(s).isNotEmpty())) {
            extDb.lookupDecodeBundle(s, fuzzyEnabled, fuzzyLnFh)
        } else null
        val dp = runCoreDp(s, n, includeUserDict, snap, fuzzyEnabled, fuzzyLnFh, effBeam, extBundle?.spans.orEmpty(), prevWord, aposCum)

        val out = ArrayList<ScoredCandidate>(64); val seen = HashSet<String>(96)
        if (includeUserDict) {
            userDb.getStrongPinnedCandidate(s, snap.zhLexicon[s], snap.knownMultiWords)?.let { (w, sc) ->
                if (seen.add(w)) out.add(ScoredCandidate(w, sc + 50f, rawLen, isUserExact = true))
            }
        }

        if (!hasApos && extBundle != null) {
            for ((w, sc) in extBundle.fullExact.take(6)) {
                val zp = FuzzyPinyinMatcher.zeroInitialSplitPenalty(w, s, isL2 = true)
                dp[n].add(DpNode(DecoderScorer.latticeUni(w, sc - 0.80f) + zp - 0.26f, w, w, 0, 1))
            }
        }
        val fullDp = DecoderScorer.prune(dp[n], effBeam)
        val cleanSeen = HashSet<String>(4)
        for (i in 0 until minOf(2, fullDp.size)) if (fullDp[i].fuzzyCount == 0) cleanSeen.add(fullDp[i].text)
        val isCompleteSyls = FuzzyPinyinMatcher.splitSyllables(s).isNotEmpty()
        val progCands = if (fuzzyEnabled && !hasApos) DecoderScorer.buildProgressiveCandidates(s, dp, prevWord, snap, userDb, includeUserDict, cleanSeen) else emptyList()

        mergeDpAndProgressive(s, rawLen, fullDp, progCands, isCompleteSyls, snap, includeUserDict, fuzzyEnabled, fuzzyLnFh, typoCorrect, effBeam, prevWord, out, seen)
        if (extBundle != null) {
            var eAdd = 0; for ((w, sc) in extBundle.fullExact) if (seen.add(w)) {
                val zp = if (hasApos) 0f else FuzzyPinyinMatcher.zeroInitialSplitPenalty(w, s, isL2 = true)
                out.add(ScoredCandidate(w, DecoderScorer.latticeUni(w, sc - 0.80f) + zp, rawLen)); if (++eAdd >= 6) break
            }
            var fAdd = 0; for ((w, sc) in extBundle.fullFuzzy) if (seen.add(w)) {
                val zp = if (hasApos) 0f else FuzzyPinyinMatcher.zeroInitialSplitPenalty(w, s, isL2 = true)
                out.add(ScoredCandidate(w, DecoderScorer.latticeUni(w, sc) - 2.35f + zp, rawLen, isFuzzy = true)); if (++fAdd >= 4) break
            }
        }
        appendPrefixAndSingleChars(s, n, rawEndMap, aposCum, includeUserDict, snap, out, seen, fuzzyEnabled)
        if (isSingleSyl) prioritizeExactSingleChars(out)
        if (out.isEmpty()) out.add(ScoredCandidate(s, -20f, rawLen))
        synchronized(cacheLock) { decodeCache[cacheKey] = out }
        return out
    }

    private fun mergeDpAndProgressive(
        s: String, rawLen: Int, fullDp: List<DpNode>, progCands: List<ScoredCandidate>,
        isCompleteSyls: Boolean, snap: LexiconData, includeUserDict: Boolean,
        fuzzyEnabled: Boolean, fuzzyLnFh: Boolean, typoCorrect: Boolean,
        beam: Int, prevWord: String, out: MutableList<ScoredCandidate>, seen: MutableSet<String>
    ) {
        if (fullDp.isNotEmpty()) {
            val head = fullDp[0]
            val replaceHead = head.segCount >= head.text.length && head.text.length >= 2 &&
                progCands.isNotEmpty() && progCands[0].statScore > head.score + 0.5f
            val spliced = ArrayList<ScoredCandidate>(14)
            val chosenProg = if (replaceHead) {
                progCands.take(2)
            } else if (!isCompleteSyls) {
                progCands.filter { it.statScore >= head.score - 1.5f }.take(2)
            } else if (head.fuzzyCount > 0) {
                progCands.filter { it.statScore >= head.score + 0.5f }.take(2)
            } else {
                progCands.firstOrNull()?.takeIf { it.statScore >= head.score - 1.4f }?.let { listOf(it) }.orEmpty()
            }
            val chosenSet = chosenProg.map { it.text }.toHashSet()
            if (replaceHead) for (pc in chosenProg) if (seen.add(pc.text)) spliced.add(pc)
            for (node in fullDp.take(10)) {
                if (!chosenSet.contains(node.text) && seen.add(node.text)) {
                    spliced.add(ScoredCandidate(node.text, node.score, rawLen, isFuzzy = node.fuzzyCount > 0, segCount = node.segCount))
                }
            }
            if (!replaceHead) {
                var insBase = minOf(1, spliced.size)
                for (pc in chosenProg) {
                    if (!seen.add(pc.text)) continue
                    val insAt = if (!isCompleteSyls) minOf(insBase++, spliced.size) else {
                        val idx = spliced.indexOfFirst { it.statScore < pc.statScore + 0.35f }
                        (if (idx >= 0) idx else spliced.size).coerceIn(minOf(1, spliced.size), minOf(3, spliced.size))
                    }
                    spliced.add(insAt, pc.copy(consumedLen = rawLen))
                }
            }
            out.addAll(spliced)
            for (pc in progCands) if (seen.add(pc.text)) out.add(pc.copy(consumedLen = rawLen))
            val enSc = snap.enExact[s]
            if (enSc != null && enSc >= 3.8f && seen.add(s)) out.add(minOf(3, out.size), ScoredCandidate(s, enSc, rawLen))
        } else {
            for (pc in progCands) if (seen.add(pc.text)) out.add(pc.copy(consumedLen = rawLen))
            val fallback = ArrayList<ScoredCandidate>(16)
            if (typoCorrect && s.length in 2..20) fallback.addAll(decodeTypoCorrections(s, rawLen, includeUserDict, snap, fuzzyEnabled, fuzzyLnFh, beam, prevWord))
            if (includeUserDict) fallback.addAll(userDb.getDpCandidates(s, snap.zhLexicon[s], snap.knownMultiWords).take(3).map { ScoredCandidate(it.first, it.second, rawLen) })
            for (cand in fallback.sortedByDescending { it.statScore }) if (seen.add(cand.text)) out.add(cand)
        }
    }

    private fun runCoreDp(
        s: String, n: Int, includeUserDict: Boolean, snap: LexiconData,
        fuzzyEnabled: Boolean, fuzzyLnFh: Boolean, beam: Int,
        extSpans: Map<String, List<Pair<String, Float>>>, prevWord: String, aposCum: IntArray? = null
    ): Array<MutableList<DpNode>> {
        val maxBucket = when { n > 18 -> 12; n > 12 -> 20; else -> 24 }
        val dp = Array<MutableList<DpNode>>(n + 1) { ArrayList() }
        dp[0].add(DpNode(0f, prevWord, "", 0, 0))
        for (i in 0 until n) {
            if (dp[i].isEmpty()) continue
            val active = DecoderScorer.prune(dp[i], beam)
            val maxEnd = minOf(n, i + 24)
            for (j in (i + 1)..maxEnd) {
                val crossApos = if (aposCum != null) aposCum[j - 1] - aposCum[i] else 0
                val isFull = i == 0 && j == n
                val sub = s.substring(i, j)
                val dictHits = snap.zhLexicon[sub]
                val userHits = if (includeUserDict) userDb.getDpCandidates(sub, dictHits, snap.knownMultiWords, isFullSpan = isFull) else emptyList()
                if (userHits.isNotEmpty()) expandEntries(userHits, active, dp[j], snap, includeUserDict, sub, isFull, crossApos, maxPerBucket = maxBucket)
                if (dictHits != null) expandEntries(dictHits, active, dp[j], snap, includeUserDict, sub, isFull, crossApos, maxPerBucket = maxBucket)
                extSpans[sub]?.let { expandEntries(it, active, dp[j], snap, includeUserDict, sub, isFull, crossApos, -0.80f, isL2 = true, maxPerBucket = maxBucket) }
                if (fuzzyEnabled) expandFuzzySub(sub, isFull, crossApos, dictHits, active, dp[j], snap, includeUserDict, fuzzyLnFh, minOf(16, maxBucket))
            }
        }
        return dp
    }

    private fun decodeTypoCorrections(
        rawS: String, rawN: Int, includeUserDict: Boolean, snap: LexiconData,
        fuzzyEnabled: Boolean, fuzzyLnFh: Boolean, beam: Int, prevWord: String
    ): List<ScoredCandidate> {
        val alts = TypoCorrector.generateCorrections(rawS, maxAlts = 2)
        if (alts.isEmpty()) return emptyList()
        val combined = ArrayList<ScoredCandidate>(10)
        for ((corrPy, typoPen) in alts) {
            val altDp = runCoreDp(corrPy, corrPy.length, includeUserDict, snap, fuzzyEnabled, fuzzyLnFh, minOf(beam, 8), emptyMap(), prevWord)
            for (node in DecoderScorer.prune(altDp[corrPy.length], 4)) {
                combined.add(ScoredCandidate(node.text, node.score + typoPen, rawN, isFuzzy = node.fuzzyCount > 0, segCount = node.segCount))
            }
        }
        return combined.sortedByDescending { it.statScore }.take(10)
    }

    private fun expandFuzzySub(
        sub: String, isFullSpan: Boolean, crossApos: Int, dictHits: List<Pair<String, Float>>?,
        active: List<DpNode>, dst: MutableList<DpNode>, snap: LexiconData,
        includeUser: Boolean, fuzzyLnFh: Boolean, maxBucket: Int
    ) {
        val hasExactSingle = dictHits != null && dictHits.any { it.first.length == 1 }
        if (sub.length <= 12) {
            val norm = FuzzyPinyinMatcher.normalizeFuzzyKey(sub)
            snap.fuzzyZhLexicon[norm]?.let { list ->
                val filt = if (hasExactSingle) list.filter { it.first.length > 1 } else list
                if (filt.isNotEmpty()) expandEntries(filt, active, dst, snap, includeUser, sub, isFullSpan, crossApos, -2.35f, isFuzzy = true, maxPerBucket = maxBucket)
            }
            if (norm != sub) snap.zhLexicon[norm]?.let { list ->
                val filt = if (hasExactSingle) list.filter { it.first.length > 1 } else list
                if (filt.isNotEmpty()) expandEntries(filt, active, dst, snap, includeUser, sub, isFullSpan, crossApos, -2.35f, isFuzzy = true, maxPerBucket = maxBucket)
            }
        }
        if (fuzzyLnFh && sub.length in 2..6) {
            for (alt in FuzzyPinyinMatcher.expandLnFhVariants(sub)) {
                snap.zhLexicon[alt]?.let { list ->
                    val filt = if (hasExactSingle) list.filter { it.first.length > 1 } else list
                    if (filt.isNotEmpty()) expandEntries(filt, active, dst, snap, includeUser, sub, isFullSpan, crossApos, -2.50f, isFuzzy = true, maxPerBucket = maxBucket)
                }
            }
        }
    }

    private fun prioritizeExactSingleChars(out: MutableList<ScoredCandidate>) {
        val head = out.firstOrNull { !it.isUserExact } ?: return
        if (head.text.length == 1 && !head.isFuzzy) return
        val singles = out.filter { !it.isUserExact && !it.isFuzzy && it.text.length == 1 }.take(2)
        if (singles.isEmpty()) return
        val pinCount = out.indexOfFirst { !it.isUserExact }.let { if (it < 0) out.size else it }
        for (sc in singles) out.remove(sc)
        out.addAll(pinCount, singles)
    }

    private fun appendPrefixAndSingleChars(
        s: String, n: Int, rawEndMap: IntArray, aposCum: IntArray?, includeUserDict: Boolean, snap: LexiconData,
        out: MutableList<ScoredCandidate>, seen: MutableSet<String>, fuzzyEnabled: Boolean
    ) {
        if (n >= 4) {
            for (len in minOf(n - 1, 12) downTo 2) {
                val sub = s.substring(0, len); val cLen = rawEndMap[len]; var added = 0
                if (includeUserDict) for ((w, sc) in userDb.getDpCandidates(sub, snap.zhLexicon[sub], snap.knownMultiWords)) if (w.length >= 2 && seen.add(w)) { out.add(ScoredCandidate(w, sc, cLen)); if (++added >= 4) break }
                if (added < 4) for ((w, sc) in snap.zhLexicon[sub].orEmpty()) if (w.length >= 2 && seen.add(w)) { out.add(ScoredCandidate(w, sc, cLen)); if (++added >= 4) break }
            }
        }
        val firstLen = (minOf(n, 6) downTo 1).firstOrNull { (aposCum == null || aposCum[it - 1] == 0) && snap.singleCharLexicon.containsKey(s.substring(0, it)) } ?: return
        val cFirst = rawEndMap[firstLen]
        for ((ch, sc) in snap.singleCharLexicon[s.substring(0, firstLen)].orEmpty()) if (seen.add(ch)) out.add(ScoredCandidate(ch, sc, cFirst))
        if (fuzzyEnabled) {
            val normPrefix = FuzzyPinyinMatcher.normalizeFuzzyKey(s.substring(0, firstLen))
            for ((ch, sc) in snap.fuzzyZhLexicon[normPrefix].orEmpty()) if (ch.length == 1 && seen.add(ch)) out.add(ScoredCandidate(ch, sc - 2.60f, cFirst, isFuzzy = true))
        }
        if (firstLen >= 3) {
            val cPrev = rawEndMap[firstLen - 1]
            for ((ch, sc) in snap.singleCharLexicon[s.substring(0, firstLen - 1)].orEmpty().take(24)) if (seen.add(ch)) out.add(ScoredCandidate(ch, sc - 1.5f, cPrev))
        }
    }
}
