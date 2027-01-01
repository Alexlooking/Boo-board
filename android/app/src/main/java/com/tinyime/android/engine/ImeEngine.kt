package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.InputHostHelper
import com.tinyime.android.TinyLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import kotlin.system.measureTimeMillis

enum class InputLangMode { ZH_HANS, ZH_HANT, EN }

data class CandidateItem(
    val display: String,
    val canonical: String,
    val statScore: Float,
    val consumedLen: Int,
    val isUserExact: Boolean = false,
    val isCloud: Boolean = false,
    val isEmoji: Boolean = false,
    val isFuzzy: Boolean = false,
    val segCount: Int = 1,
    val isProgressive: Boolean = false,
    val canonicalPinyin: String = ""
)

data class EngineMetrics(
    val assetsLoaded: Boolean, val neuralReady: Boolean, val isPersonalModel: Boolean, val openCcReady: Boolean,
    val assetFiles: List<String>, val zhWordCount: Int, val bigramCount: Int, val enWordCount: Int, val openCcCount: Int,
    val extDbReady: Boolean, val extDbUnpacking: Boolean, val extWordCount: Int, val extFuzzyCount: Int,
    val extPrivateCount: Int, val extMmapMb: Int, val extAvgMs: Double, val extP95Ms: Double,
    val userWordCount: Int, val initElapsedMs: Long, val fastAvgMs: Double, val fastP95Ms: Double,
    val nnAvgMs: Double, val nnP95Ms: Double, val nnTimeoutCount: Int, val nnSkipCount: Int,
    val cloudHits: Int, val cloudFails: Int, val lastCloudProvider: String, val lastCloudError: String,
    val maxTouchMs: Double, val rssMb: Double, val lastError: String,
    val selectionSummary: String
)

/**
 * Coordinates single-flight init, unified recall, calibrated 12.6M ONNX rescoring,
 * next-word prediction, cloud Pinyin search, OpenCC s2tw, and personal bigram learning.
 */
class ImeEngine(context: Context) {
    private val appContext = context.applicationContext
    private val initMutex = Mutex()
    private val openCcMutex = Mutex()
    private val nnDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-nn").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    val userDb = UserLexiconDb(appContext)
    val extDb = ExtLexiconDb(appContext)
    val decoder = PinyinDecoder(userDb, extDb)
    val scorer = OnnxNeuralScorer()
    val openCc = OpenCcConverter()
    val cloudClient = CloudPinyinClient()
    val emojiSuggester = EmojiSuggester()
    val telemetry = SelectionTelemetry(appContext)

    private val fastLatencyWindow = ArrayList<Double>(64)
    private val nnLatencyWindow = ArrayList<Double>(64)
    private val nnTimeoutCount = java.util.concurrent.atomic.AtomicInteger(0)
    private val nnSkipCount = java.util.concurrent.atomic.AtomicInteger(0)

    @Volatile var isInitialized: Boolean = false; private set
    @Volatile var initElapsedMs: Long = 0L; private set
    @Volatile var assetDirEntries: List<String> = emptyList(); private set
    @Volatile var lastError: String = ""; private set
    @Volatile var maxTouchMs: Double = 0.0; private set

    suspend fun initAsync() = initMutex.withLock {
        if (isInitialized) return@withLock
        withContext(Dispatchers.IO) {
            TinyLog.i("Engine", "Starting single-flight engine initialization...")
            val elapsed = measureTimeMillis {
                assetDirEntries = AssetStreamHelper.listTinyImeAssets(appContext)
                TinyLog.i("Engine", "assets/tinyime entries=${assetDirEntries.joinToString(", ").ifEmpty { "(none)" }}")
                runCatching {
                    userDb.warmUpCache(); decoder.loadFromAssets(appContext); scorer.loadFromAssets(appContext)
                    emojiSuggester.loadFromAssets(appContext)
                    extDb.initFastOrBackground { decoder.invalidateCache() }
                }.onFailure { err ->
                    lastError = "Init: ${err.javaClass.simpleName}: ${err.message}"
                    TinyLog.e("Engine", "Unexpected init failure", err)
                }
            }
            initElapsedMs = elapsed; isInitialized = true
            TinyLog.i("Engine", "Init done in ${elapsed}ms | lex=${decoder.assetsLoaded}(${decoder.zhWordCount}), personal=${scorer.isPersonalModel}")
        }
    }

    suspend fun ensureOpenCcLoaded() {
        if (openCc.isLoaded) return
        openCcMutex.withLock { if (!openCc.isLoaded) withContext(Dispatchers.IO) { openCc.loadFromAssets(appContext) } }
    }

    fun resolvePrevWord(cleanCtx: String): String =
        InputHostHelper.extractPrevChineseWord(cleanCtx) { decoder.hasBigramHead(it) || userDb.hasBigramHead(it) }

    fun decodeFast(
        raw: String, mode: InputLangMode, isSecure: Boolean,
        fuzzyEnabled: Boolean = true, fuzzyLnFh: Boolean = false, typoCorrect: Boolean = true, prevWord: String = ""
    ): List<CandidateItem> {
        val t0 = System.nanoTime()
        val rawCands = runCatching {
            when (mode) {
                InputLangMode.EN -> decoder.decodeEnglish(raw, topK = 14)
                InputLangMode.ZH_HANS, InputLangMode.ZH_HANT ->
                    decoder.decodePinyin(raw, !isSecure, 16, fuzzyEnabled, fuzzyLnFh, typoCorrect, prevWord)
            }
        }.onFailure { err ->
            lastError = "Decode: ${err.javaClass.simpleName}: ${err.message}"; TinyLog.e("Engine", "decodeFast error", err)
        }.getOrElse { listOf(ScoredCandidate(raw, -20f, raw.length)) }

        val out = rawCands.map { c ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(c.text) else c.text
            CandidateItem(disp, c.text, c.statScore, c.consumedLen, c.isUserExact, false, false, c.isFuzzy, c.segCount, c.isProgressive, c.canonicalPinyin)
        }
        recordWindow(fastLatencyWindow, (System.nanoTime() - t0) / 1_000_000.0)
        return out
    }

    suspend fun rescoreAsync(
        fastCands: List<CandidateItem>, rawPinyin: String, mode: InputLangMode, prefixContext: String,
        isSecure: Boolean, enableNeural: Boolean, timeoutMs: Long = 160L
    ): List<CandidateItem>? {
        val cleanPy = rawPinyin.lowercase().filter { it in 'a'..'z' }
        if (!enableNeural || isSecure || mode == InputLangMode.EN || !scorer.isReady || cleanPy.length < 4) return null
        if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(cleanPy)) return null
        val sylCount = FuzzyPinyinMatcher.splitBest(cleanPy).size
        if (sylCount <= 1 || (sylCount == 2 && cleanPy.length <= 7 && prefixContext.isEmpty())) return null

        val pinned = fastCands.filter { it.isUserExact }
        val cloudItems = fastCands.filter { it.isCloud }
        val row1Prog = fastCands.take(3).filter { it.isProgressive && !it.isUserExact && !it.isCloud }
        val fullPool = fastCands.filter { !it.isUserExact && !it.isCloud && !it.isProgressive && it.consumedLen == rawPinyin.length }
        val restPool = fastCands.filter { !it.isUserExact && !it.isCloud && !row1Prog.contains(it) && !(it.consumedLen == rawPinyin.length && !it.isProgressive) }
        if (fullPool.size <= 1) return null

        val sliceCap = if (sylCount >= 4) 8 else 6
        val topSlice = fullPool.take(sliceCap); var skippedBusy = false
        val hasCleanExact = topSlice.take(3).any { !it.isFuzzy && it.segCount < it.canonical.length }
        val bestMultiStat = topSlice.filter { it.segCount >= 2 }.maxOfOrNull { it.statScore } ?: -99f
        val wNn = if (sylCount >= 4 || prefixContext.length >= 2) 0.48 else 0.32
        val wSt = 1.0 - wNn
        val rerankedTop = withTimeoutOrNull(timeoutMs) {
            withContext(nnDispatcher) {
                val t0 = System.nanoTime()
                val nnScores = scorer.tryScoreCandidates(topSlice.map { it.canonical }, prefixContext)
                if (nnScores == null) { skippedBusy = true; return@withContext emptyList() }
                recordWindow(nnLatencyWindow, (System.nanoTime() - t0) / 1_000_000.0)
                val scored = topSlice.indices.map { i ->
                    val item = topSlice[i]
                    val wholeBon = when {
                        item.segCount == 1 && !item.isFuzzy && item.canonical.length >= 3 && item.statScore >= -6.8f -> 5.5
                        item.segCount == 1 && !item.isFuzzy && item.canonical.length == 4 &&
                            item.statScore >= -13.35f && item.statScore >= bestMultiStat - 0.90f -> 3.8
                        else -> 0.0
                    }
                    val fzGuard = if (item.isFuzzy && hasCleanExact) -3.50 else if (item.isFuzzy) -1.50 else 0.0
                    (wSt * item.statScore + wNn * (0.52 * nnScores[i]) + wholeBon + fzGuard) to item
                }
                val origFirstScore = scored[0].first
                val sortedPairs = scored.sortedByDescending { it.first }
                if (sortedPairs[0].second.canonical != topSlice[0].canonical && sortedPairs[0].first - origFirstScore < 0.35) {
                    listOf(topSlice[0]) + sortedPairs.map { it.second }.filter { it.canonical != topSlice[0].canonical }
                } else {
                    sortedPairs.map { it.second }
                }
            }
        }
        if (rerankedTop == null) { nnTimeoutCount.incrementAndGet(); return null }
        if (skippedBusy || rerankedTop.isEmpty()) { nnSkipCount.incrementAndGet(); return null }
        if (rerankedTop.first().canonical != topSlice.first().canonical) telemetry.recordNnFlip()

        val progWasFirst = fastCands.firstOrNull { !it.isUserExact && !it.isCloud }?.isProgressive == true
        val seen = HashSet<String>(fastCands.size * 2); val merged = ArrayList<CandidateItem>(fastCands.size)
        for (item in pinned) if (seen.add(item.display)) merged.add(item)
        if (progWasFirst) for (item in row1Prog) if (seen.add(item.display)) merged.add(item)
        if (seen.add(rerankedTop.first().display)) merged.add(rerankedTop.first())
        if (!progWasFirst) for (item in row1Prog) if (seen.add(item.display)) merged.add(item)
        for (item in rerankedTop.drop(1)) if (seen.add(item.display)) merged.add(item)
        for (item in cloudItems) if (seen.add(item.display)) merged.add(item)
        for (item in fullPool.drop(sliceCap)) if (seen.add(item.display)) merged.add(item)
        for (item in restPool) if (seen.add(item.display)) merged.add(item)
        return merged
    }

    suspend fun fetchCloudAsync(rawPinyin: String, mode: InputLangMode, isSecure: Boolean, enableCloud: Boolean): List<CandidateItem> {
        if (!enableCloud || isSecure || mode == InputLangMode.EN || rawPinyin.length < 2) return emptyList()
        val hits = withContext(Dispatchers.IO) { cloudClient.query(rawPinyin) }
        return hits.mapIndexed { idx, cand ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(cand.word) else cand.word
            CandidateItem(disp, cand.word, 20f - idx * 0.1f, cand.matchedLen.coerceIn(1, rawPinyin.length), isCloud = true)
        }
    }

    fun predictNextWords(prevWord: String, mode: InputLangMode, isSecure: Boolean): List<CandidateItem> {
        if (isSecure || mode == InputLangMode.EN || prevWord.isBlank()) return emptyList()
        return decoder.predictNextWords(prevWord, includeUserDict = true, topK = 8).map { cand ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(cand.text) else cand.text
            CandidateItem(disp, cand.text, cand.statScore, consumedLen = 0)
        }
    }

    fun recordCommit(
        pinyin: String, canonicalWord: String, isSecure: Boolean,
        freqDelta: Int = 1, manualDelta: Int = 1, prevWord: String = ""
    ) {
        if (!isSecure) {
            val normPy = pinyin.lowercase().filter { it in 'a'..'z' }
            if (normPy.isNotEmpty()) userDb.recordCommit(normPy, canonicalWord, freqDelta, manualDelta)
            if (prevWord.isNotEmpty()) userDb.recordBigram(prevWord, canonicalWord)
            decoder.invalidateCache()
        }
    }

    fun recordAssocCommit(prevWord: String, canonicalWord: String, isSecure: Boolean) {
        if (!isSecure && prevWord.isNotEmpty()) { userDb.recordBigram(prevWord, canonicalWord); decoder.invalidateCache() }
    }

    fun penalizeBackspace(
        pinyin: String, canonicalWord: String, isSecure: Boolean,
        prevWord: String = "", freqPenalty: Int = 2, manualPenalty: Int = 2
    ) {
        if (!isSecure) {
            telemetry.recordUndoBackspace()
            val normPy = pinyin.lowercase().filter { it in 'a'..'z' }
            if (normPy.isNotEmpty()) userDb.penalizeBackspace(normPy, canonicalWord, freqPenalty, manualPenalty)
            if (prevWord.isNotEmpty()) userDb.penalizeBigram(prevWord, canonicalWord)
            decoder.invalidateCache()
        }
    }

    fun recordTouchLatency(ms: Double) { if (ms > maxTouchMs) maxTouchMs = ms }

    private fun recordWindow(win: ArrayList<Double>, ms: Double) = synchronized(win) { if (win.size >= 60) win.removeAt(0); win.add(ms) }

    private fun statsOf(win: ArrayList<Double>): Pair<Double, Double> {
        val snap = synchronized(win) { win.sorted() }
        return if (snap.isEmpty()) 0.0 to 0.0 else snap.average() to snap[minOf(snap.size - 1, (snap.size * 0.95).toInt())]
    }

    fun getMetrics(): EngineMetrics {
        val (fastAvg, fastP95) = statsOf(fastLatencyWindow); val (nnAvg, nnP95) = statsOf(nnLatencyWindow)
        val (extAvg, extP95) = extDb.latencyStats()
        val errors = listOf(lastError, decoder.loadError, extDb.lastError, openCc.loadError, scorer.lastError).filter { it.isNotBlank() }
        return EngineMetrics(
            decoder.assetsLoaded, scorer.isReady, scorer.isPersonalModel, openCc.isLoaded, assetDirEntries,
            decoder.zhWordCount, decoder.bigramCount, decoder.enWordCount, openCc.entryCount,
            extDb.isReady, extDb.isUnpacking, extDb.entryCount, extDb.fuzzyCount, extDb.privateEntryCount,
            extDb.actualMmapMb, extAvg, extP95, userDb.totalEntries,
            initElapsedMs, fastAvg, fastP95, nnAvg, nnP95, nnTimeoutCount.get(), nnSkipCount.get(),
            cloudClient.hitCount, cloudClient.failCount, cloudClient.lastProvider, cloudClient.lastError,
            maxTouchMs, readRssMb(), errors.joinToString("\n").ifEmpty { "无" },
            telemetry.formatSummary()
        )
    }

    private fun readRssMb(): Double = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }?.split(Regex("\\s+"))?.getOrNull(1)?.toDoubleOrNull()?.div(1024.0) ?: 0.0
        }
    }.getOrDefault(0.0)

    companion object {
        @Volatile private var instance: ImeEngine? = null
        fun getInstance(context: Context): ImeEngine =
            instance ?: synchronized(this) { instance ?: ImeEngine(context).also { instance = it } }
    }
}
