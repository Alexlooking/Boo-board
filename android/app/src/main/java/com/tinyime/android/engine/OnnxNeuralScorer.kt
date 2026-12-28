package com.tinyime.android.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.tinyime.android.TinyLog
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.ln
import kotlin.system.measureTimeMillis

/**
 * Single-flight ONNX Runtime scorer for the 12.6M INT8 quantized TinyIME language model.
 */
class OnnxNeuralScorer {
    private val loadLock = Any()
    private val runLock = Any()
    private val busy = AtomicBoolean(false)

    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private val tok2id = HashMap<String, Int>(8192)
    private var bosId = 1
    private var eosId = 2
    private var vocabSize = 8192
    private var rowBuf = FloatArray(8192)

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    var isPersonalModel: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun loadFromAssets(
        context: Context,
        modelAsset: String = "tinyime/tinyime_fast12m_int8.onnx",
        vocabAsset: String = "tinyime/vocab_8192.json"
    ): Boolean = synchronized(loadLock) {
        runCatching { session?.close() }
        session = null
        isReady = false
        isPersonalModel = false
        lastError = ""

        var modelSizeBytes = 0L
        var elapsedMs = 0L
        var usedPersonal = false
        val loaded = runCatching {
            elapsedMs = measureTimeMillis {
                val vocabText = context.assets.open(vocabAsset).bufferedReader(Charsets.UTF_8).use { it.readText() }
                val json = JSONObject(vocabText)
                val arr = json.getJSONArray("tokens")
                tok2id.clear()
                for (i in 0 until arr.length()) tok2id[arr.getString(i)] = i
                vocabSize = json.optInt("vocab_size", arr.length())
                if (rowBuf.size != vocabSize) rowBuf = FloatArray(vocabSize)
                bosId = tok2id["<bos>"] ?: 1
                eosId = tok2id["<eos>"] ?: 2

                val ortEnv = OrtEnvironment.getEnvironment()
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                env = ortEnv

                val personalFile = File(context.filesDir, "personal_12m_int8.onnx")
                if (personalFile.exists() && personalFile.length() > 100_000L) {
                    val pSess = runCatching { ortEnv.createSession(personalFile.absolutePath, opts) }
                        .onFailure { err ->
                            TinyLog.w("ONNX", "Invalid personal ONNX removed: ${err.message}")
                            personalFile.delete()
                        }.getOrNull()
                    if (pSess != null) {
                        session = pSess
                        modelSizeBytes = personalFile.length()
                        usedPersonal = true
                    }
                }
                if (session == null) {
                    val cachedModel = File(context.filesDir, "tinyime_fast12m_int8.onnx")
                    val assetSize = runCatching { context.assets.openFd(modelAsset).use { it.length } }.getOrDefault(-1L)
                    if (!cachedModel.exists() || (assetSize > 0L && cachedModel.length() != assetSize)) {
                        context.assets.open(modelAsset).use { input ->
                            cachedModel.outputStream().use { output -> input.copyTo(output) }
                        }
                    }
                    modelSizeBytes = cachedModel.length()
                    session = ortEnv.createSession(cachedModel.absolutePath, opts)
                }
            }
            true
        }.onFailure { err ->
            lastError = "ONNX load: ${err.javaClass.simpleName}: ${err.message}"
            TinyLog.e("ONNX", "Model init failed", err)
        }.getOrDefault(false)

        isPersonalModel = loaded && usedPersonal
        isReady = loaded
        if (loaded) {
            val tag = if (isPersonalModel) "personal 12.6M" else "base 12.6M"
            TinyLog.i("ONNX", "Loaded $tag (${"%.2f".format(modelSizeBytes / 1048576.0)}MB, vocab=$vocabSize) in ${elapsedMs}ms")
        }
        loaded
    }

    fun clearPersonalModel(context: Context): Boolean {
        File(context.filesDir, "personal_12m_int8.onnx").delete()
        return loadFromAssets(context)
    }

    private fun encodeText(text: String, prefixContext: String): Pair<IntArray, Int> {
        val ids = ArrayList<Int>(text.length + 10)
        ids.add(bosId)
        val ctx = if (prefixContext.length > 8) prefixContext.takeLast(8) else prefixContext
        for (ch in ctx) appendCharTokens(ch, ids)
        val ctxTokenCount = ids.size - 1
        for (ch in text) appendCharTokens(ch, ids)
        ids.add(eosId)
        return ids.toIntArray() to ctxTokenCount
    }

    private fun appendCharTokens(ch: Char, out: MutableList<Int>) {
        val id = tok2id[ch.toString()]
        if (id != null) {
            out.add(id)
        } else {
            val bytes = ch.toString().toByteArray(Charsets.UTF_8)
            for (b in bytes) out.add(5 + (b.toInt() and 0xFF))
        }
    }

    /**
     * Runs ONNX scoring only if no inference is currently active; returns null when busy/not ready.
     */
    fun tryScoreCandidates(candidates: List<String>, prefixContext: String = ""): DoubleArray? {
        if (!isReady || candidates.isEmpty()) return null
        if (!busy.compareAndSet(false, true)) return null
        return try {
            synchronized(runLock) {
                val ortEnv = env
                val ortSession = session
                if (!isReady || ortEnv == null || ortSession == null) return@synchronized null
                runCatching {
                    val encoded = candidates.map { encodeText(it, prefixContext) }
                    val seqs = encoded.map { it.first }
                    val batch = seqs.size
                    val maxLen = seqs.maxOf { it.size }
                    if (maxLen < 2) return@runCatching DoubleArray(batch) { 0.0 }

                    val flat = LongArray(batch * maxLen)
                    for (b in 0 until batch) {
                        val s = seqs[b]
                        for (t in s.indices) flat[b * maxLen + t] = s[t].toLong()
                    }

                    val scores = DoubleArray(batch)
                    OnnxTensor.createTensor(ortEnv, LongBuffer.wrap(flat), longArrayOf(batch.toLong(), maxLen.toLong())).use { tensor ->
                        ortSession.run(mapOf("input_ids" to tensor)).use { result ->
                            val outTensor = result.get(0) as OnnxTensor
                            val shape = outTensor.info.shape
                            if (shape.size != 3 || shape[2].toInt() != vocabSize) {
                                lastError = "Unexpected output shape: ${shape.contentToString()}"
                                TinyLog.e("ONNX", lastError)
                                return@runCatching DoubleArray(batch) { 0.0 }
                            }
                            val buf = outTensor.floatBuffer
                            val vLen = vocabSize
                            val row = rowBuf
                            for (b in 0 until batch) {
                                val seq = seqs[b]
                                val startT = encoded[b].second
                                var sumLogProb = 0.0
                                for (t in startT until (seq.size - 1)) {
                                    val base = (b * maxLen + t) * vLen
                                    (buf as java.nio.Buffer).position(base)
                                    buf.get(row, 0, vLen)
                                    var maxVal = Float.NEGATIVE_INFINITY
                                    for (v in 0 until vLen) if (row[v] > maxVal) maxVal = row[v]
                                    var sumExp = 0.0
                                    for (v in 0 until vLen) sumExp += exp((row[v] - maxVal).toDouble())
                                    val target = seq[t + 1]
                                    sumLogProb += (row[target] - maxVal).toDouble() - ln(sumExp)
                                }
                                scores[b] = sumLogProb
                            }
                        }
                    }
                    scores
                }.onFailure { err ->
                    lastError = "ONNX run: ${err.javaClass.simpleName}: ${err.message}"
                    TinyLog.e("ONNX", "Inference error", err)
                }.getOrNull()
            }
        } finally {
            busy.set(false)
        }
    }

    fun close() = synchronized(loadLock) {
        runCatching { session?.close() }
        session = null
        isReady = false
    }
}
