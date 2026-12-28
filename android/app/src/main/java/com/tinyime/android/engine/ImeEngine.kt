package com.tinyime.android.engine

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

enum class InputLangMode { ZH_HANS, ZH_HANT, EN }

data class CandidateItem(val display: String, val canonical: String, val statScore: Float)

data class EngineMetrics(
    val assetsLoaded: Boolean,
    val neuralReady: Boolean,
    val openCcReady: Boolean,
    val userWordCount: Int,
    val avgLatencyMs: Double,
    val p95LatencyMs: Double,
    val rssMb: Double,
    val lastError: String
)

/**
 * Coordinates fast statistical recall, 12.6M ONNX neural rescoring (with timeout fallback),
 * OpenCC s2tw conversion, and L1 SQLite user adaptation.
 */
class ImeEngine(context: Context) {
    private val appContext = context.applicationContext
    val userDb = UserLexiconDb(appContext)
    val decoder = PinyinDecoder(userDb)
    val scorer = OnnxNeuralScorer()
    val openCc = OpenCcConverter()
    private val latencyWindow = ArrayList<Double>(64)

    @Volatile
    var isInitialized: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    suspend fun initAsync() = withContext(Dispatchers.IO) {
        if (isInitialized) return@withContext
        runCatching {
            userDb.warmUpCache()
            decoder.loadFromAssets(appContext)
            openCc.loadFromAssets(appContext)
            scorer.loadFromAssets(appContext)
        }.onFailure { err ->
            lastError = "Init: ${err.javaClass.simpleName}: ${err.message}"
        }
        isInitialized = true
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
        }.getOrElse { listOf(ScoredCandidate(raw, -20f)) }

        val out = rawCands.map { cand ->
            val disp = if (mode == InputLangMode.ZH_HANT) openCc.convert(cand.text) else cand.text
            CandidateItem(display = disp, canonical = cand.text, statScore = cand.statScore)
        }
        recordLatency((System.nanoTime() - t0) / 1_000_000.0)
        return out
    }

    suspend fun rescoreAsync(
        fastCands: List<CandidateItem>,
        rawPinyin: String,
        mode: InputLangMode,
        prefixContext: String,
        isSecure: Boolean,
        enableNeural: Boolean,
        timeoutMs: Long = 60L
    ): List<CandidateItem>? {
        if (!enableNeural || isSecure || mode == InputLangMode.EN || !scorer.isReady) return null
        if (fastCands.size <= 1 || rawPinyin.length < 4) return null

        val topSlice = fastCands.take(5)
        val t0 = System.nanoTime()
        val rerankedTop = withTimeoutOrNull(timeoutMs) {
            withContext(Dispatchers.Default) {
                val canonicals = topSlice.map { it.canonical }
                val nnScores = scorer.scoreCandidates(canonicals, prefixContext)
                topSlice.indices.map { i ->
                    val fused = 0.18 * topSlice[i].statScore + 0.82 * nnScores[i]
                    fused to topSlice[i]
                }.sortedByDescending { it.first }.map { it.second }
            }
        } ?: return null

        recordLatency((System.nanoTime() - t0) / 1_000_000.0)
        val seen = HashSet<String>(fastCands.size * 2)
        val merged = ArrayList<CandidateItem>(fastCands.size)
        for (item in rerankedTop) if (seen.add(item.display)) merged.add(item)
        for (item in fastCands) if (seen.add(item.display)) merged.add(item)
        return merged
    }

    fun recordCommit(pinyin: String, canonicalWord: String, isSecure: Boolean) {
        if (!isSecure) runCatching { userDb.recordCommit(pinyin, canonicalWord) }
    }

    fun penalizeBackspace(pinyin: String, canonicalWord: String, isSecure: Boolean) {
        if (!isSecure) runCatching { userDb.penalizeBackspace(pinyin, canonicalWord) }
    }

    private fun recordLatency(ms: Double) = synchronized(latencyWindow) {
        if (latencyWindow.size >= 60) latencyWindow.removeAt(0)
        latencyWindow.add(ms)
    }

    fun getMetrics(): EngineMetrics {
        val snap = synchronized(latencyWindow) { latencyWindow.sorted() }
        val avg = if (snap.isEmpty()) 0.0 else snap.average()
        val p95 = if (snap.isEmpty()) 0.0 else snap[minOf(snap.size - 1, (snap.size * 0.95).toInt())]
        val errMsg = lastError.ifEmpty { scorer.lastError }.ifEmpty { "无" }
        return EngineMetrics(
            assetsLoaded = decoder.assetsLoaded,
            neuralReady = scorer.isReady,
            openCcReady = openCc.isLoaded,
            userWordCount = userDb.totalEntries,
            avgLatencyMs = avg,
            p95LatencyMs = p95,
            rssMb = readRssMb(),
            lastError = errMsg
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
