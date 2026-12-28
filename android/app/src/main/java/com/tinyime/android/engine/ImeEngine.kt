package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

enum class InputLangMode { ZH_HANS, ZH_HANT, EN }

data class CandidateItem(
    val display: String,
    val canonical: String,
    val statScore: Float,
    val consumedLen: Int,
    val isUserExact: Boolean = false,
    val isCloud: Boolean = false
)

data class EngineMetrics(
    val assetsLoaded: Boolean,
    val neuralReady: Boolean,
    val openCcReady: Boolean,
    val assetFiles: List<String>,
    val zhWordCount: Int,
    val bigramCount: Int,
    val enWordCount: Int,
    val openCcCount: Int,
    val userWordCount: Int,
    val initElapsedMs: Long,
    val fastAvgMs: Double,
    val fastP95Ms: Double,
    val nnAvgMs: Double,
    val nnP95Ms: Double,
    val nnTimeoutCount: Int,
    val nnSkipCount: Int,
    val cloudHits: Int,
    val cloudFails: Int,
    val lastCloudProvider: String,
    val lastCloudError: String,
    val maxTouchMs: Double,
    val rssMb: Double,
    val lastError: String
)

/**
 * Coordinates single-flight initialization, fast statistical recall, single-threaded 12.6M ONNX
 * neural rescoring, cloud Pinyin fallback search, OpenCC s2tw conversion, and L1 user adaptation.
 */
class ImeEngine(context: Context) {
    private val appContext = context.applicationContext
    private val initMutex = Mutex()
    private val openCcMutex = Mutex()
    private val nnDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-nn").apply { isDaemon = true }
    }.asCoroutineDispatcher()

    val userDb = UserLexiconDb(appContext)
    val decoder = PinyinDecoder(userDb)
    val scorer = OnnxNeuralScorer()
    val openCc = OpenCcConverter()
    val cloudClient = CloudPinyinClient()

    private val fastLatencyWindow = ArrayList<Double>(64)
    private val nnLatencyWindow = ArrayList<Double>(64)
    private val nnTimeoutCount = AtomicInteger(0)
    private val nnSkipCount = AtomicInteger(0)

    @Volatile
    var isInitialized: Boolean = false
        private set

    @Volatile
    var initElapsedMs: Long = 0L
        private set

    @Volatile
    var assetDirEntries: List<String> = emptyList()
        private set

    @Volatile
    var lastError: String = ""
        private set

    @Volatile
    var maxTouchMs: Double = 0.0
        private set

    suspend fun initAsync() = initMutex.withLock {
        if (isInitialized) return@withLock
        withContext(Dispatchers.IO) {
            TinyLog.i("Engine", "Starting single-flight engine initialization...")
            val elapsed = measureTimeMillis {
                assetDirEntries = AssetStreamHelper.listTinyImeAssets(appContext)
                TinyLog.i("Engine", "assets/tinyime entries=${assetDirEntries.joinToString(", ").ifEmpty { "(none)" }}")
                runCatching {
                    userDb.warmUpCache()
                    decoder.loadFromAssets(appContext)
                    scorer.loadFromAssets(appContext)
                }.onFailure { err ->
                    lastError = "Init: ${err.javaClass.simpleName}: ${err.message}"
                    TinyLog.e("Engine", "Unexpected init failure", err)
                }
            }
            initElapsedMs = elapsed
            isInitialized = true
            TinyLog.i(
                "Engine",
                "Init done in ${elapsed}ms | lex=${decoder.assetsLoaded}(${decoder.zhWordCount}), " +
                    "bg=${decoder.bigramCount}, en=${decoder.enWordCount}, onnx=${scorer.isReady} (opencc lazy)"
            )
        }
    }

    suspend fun ensureOpenCcLoaded() {
        if (openCc.isLoaded) return
        openCcMutex.withLock {
            if (!openCc.isLoaded) withContext(Dispatchers.IO) { openCc.loadFromAssets(appContext) }
        }
    }

    fun decodeFast(raw: String, mode: InputLangMode, isSecure: Boolean): List<CandidateItem> {
        val t0 = System.nanoTime()
        val rawCands = runCatching {
            when (mode) {
                InputLangMode.EN -> decoder.decodeEnglish(raw, topK = 14)
                InputLangMode.ZH_HANS, InputLangMode.ZH_HANT ->
                    decoder.decodePinyin(raw, includeUserDict = !isSecure, beam = 16)
            }
        }.onFailure { err ->
            lastError = "Decode: ${err.javaClass.simpleName}: ${err.message}"
            TinyLog.e("Engine", "decodeFast error", err)
        }.getOrElse { listOf(ScoredCandidate(raw, -20f, raw.length)) }

        val out = rawCands.map { cand ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(cand.text) else cand.text
            CandidateItem(disp, cand.text, cand.statScore, cand.consumedLen, cand.isUserExact, isCloud = false)
        }
        recordWindow(fastLatencyWindow, (System.nanoTime() - t0) / 1_000_000.0)
        return out
    }

    suspend fun rescoreAsync(
        fastCands: List<CandidateItem>,
        rawPinyin: String,
        mode: InputLangMode,
        prefixContext: String,
        isSecure: Boolean,
        enableNeural: Boolean,
        timeoutMs: Long = 160L
    ): List<CandidateItem>? {
        if (!enableNeural || isSecure || mode == InputLangMode.EN || !scorer.isReady) return null
        if (rawPinyin.length < 4) return null

        val pinned = fastCands.filter { it.isUserExact || it.isCloud }
        val fullNonPinned = fastCands.filter { !it.isUserExact && !it.isCloud && it.consumedLen == rawPinyin.length }
        val tailPartial = fastCands.filter { !it.isUserExact && !it.isCloud && it.consumedLen != rawPinyin.length }
        if (fullNonPinned.size <= 1) return null

        val topSlice = fullNonPinned.take(4)
        var skippedBusy = false
        val rerankedTop = withTimeoutOrNull(timeoutMs) {
            withContext(nnDispatcher) {
                val t0 = System.nanoTime()
                val nnScores = scorer.tryScoreCandidates(topSlice.map { it.canonical }, prefixContext)
                if (nnScores == null) {
                    skippedBusy = true
                    return@withContext emptyList()
                }
                val dt = (System.nanoTime() - t0) / 1_000_000.0
                recordWindow(nnLatencyWindow, dt)
                topSlice.indices.map { i ->
                    val fused = 0.18 * topSlice[i].statScore + 0.82 * nnScores[i]
                    fused to topSlice[i]
                }.sortedByDescending { it.first }.map { it.second }
            }
        }

        if (rerankedTop == null) {
            nnTimeoutCount.incrementAndGet()
            TinyLog.w("Engine", "NN rescore timeout >${timeoutMs}ms (len=${rawPinyin.length})")
            return null
        }
        if (skippedBusy || rerankedTop.isEmpty()) {
            nnSkipCount.incrementAndGet()
            return null
        }

        val seen = HashSet<String>(fastCands.size * 2)
        val merged = ArrayList<CandidateItem>(fastCands.size)
        for (item in pinned) if (seen.add(item.display)) merged.add(item)
        for (item in rerankedTop) if (seen.add(item.display)) merged.add(item)
        for (item in fullNonPinned) if (seen.add(item.display)) merged.add(item)
        for (item in tailPartial) if (seen.add(item.display)) merged.add(item)
        return merged
    }

    suspend fun fetchCloudAsync(
        rawPinyin: String,
        mode: InputLangMode,
        isSecure: Boolean,
        enableCloud: Boolean
    ): List<CandidateItem> {
        if (!enableCloud || isSecure || mode == InputLangMode.EN || rawPinyin.length < 2) return emptyList()
        val words = withContext(Dispatchers.IO) { cloudClient.query(rawPinyin) }
        return words.mapIndexed { idx, w ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(w) else w
            CandidateItem(disp, w, 20f - idx * 0.1f, rawPinyin.length, isUserExact = false, isCloud = true)
        }
    }

    fun recordCommit(pinyin: String, canonicalWord: String, isSecure: Boolean, boostWeight: Int = 1) {
        if (!isSecure) {
            userDb.recordCommit(pinyin, canonicalWord, boostWeight)
            decoder.invalidateCache()
        }
    }

    fun penalizeBackspace(pinyin: String, canonicalWord: String, isSecure: Boolean) {
        if (!isSecure) {
            userDb.penalizeBackspace(pinyin, canonicalWord)
            decoder.invalidateCache()
        }
    }

    fun recordTouchLatency(ms: Double) {
        if (ms > maxTouchMs) maxTouchMs = ms
    }

    private fun recordWindow(win: ArrayList<Double>, ms: Double) = synchronized(win) {
        if (win.size >= 60) win.removeAt(0)
        win.add(ms)
    }

    private fun statsOf(win: ArrayList<Double>): Pair<Double, Double> {
        val snap = synchronized(win) { win.sorted() }
        if (snap.isEmpty()) return 0.0 to 0.0
        return snap.average() to snap[minOf(snap.size - 1, (snap.size * 0.95).toInt())]
    }

    fun getMetrics(): EngineMetrics {
        val (fastAvg, fastP95) = statsOf(fastLatencyWindow)
        val (nnAvg, nnP95) = statsOf(nnLatencyWindow)
        val errors = listOf(lastError, decoder.loadError, openCc.loadError, scorer.lastError)
            .filter { it.isNotBlank() }
        return EngineMetrics(
            assetsLoaded = decoder.assetsLoaded,
            neuralReady = scorer.isReady,
            openCcReady = openCc.isLoaded,
            assetFiles = assetDirEntries,
            zhWordCount = decoder.zhWordCount,
            bigramCount = decoder.bigramCount,
            enWordCount = decoder.enWordCount,
            openCcCount = openCc.entryCount,
            userWordCount = userDb.totalEntries,
            initElapsedMs = initElapsedMs,
            fastAvgMs = fastAvg,
            fastP95Ms = fastP95,
            nnAvgMs = nnAvg,
            nnP95Ms = nnP95,
            nnTimeoutCount = nnTimeoutCount.get(),
            nnSkipCount = nnSkipCount.get(),
            cloudHits = cloudClient.hitCount,
            cloudFails = cloudClient.failCount,
            lastCloudProvider = cloudClient.lastProvider,
            lastCloudError = cloudClient.lastError,
            maxTouchMs = maxTouchMs,
            rssMb = readRssMb(),
            lastError = errors.joinToString("\n").ifEmpty { "无" }
        )
    }

    private fun readRssMb(): Double = runCatching {
        File("/proc/self/status").useLines { lines ->
            lines.firstOrNull { it.startsWith("VmRSS:") }
                ?.split(Regex("\\s+"))
                ?.getOrNull(1)
                ?.toDoubleOrNull()
                ?.div(1024.0) ?: 0.0
        }
    }.getOrDefault(0.0)

    companion object {
        @Volatile
        private var instance: ImeEngine? = null
        fun getInstance(context: Context): ImeEngine =
            instance ?: synchronized(this) { instance ?: ImeEngine(context).also { instance = it } }
    }
}
