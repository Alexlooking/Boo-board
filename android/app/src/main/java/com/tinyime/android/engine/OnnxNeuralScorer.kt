package com.tinyime.android.engine

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import org.json.JSONObject
import java.io.File
import java.nio.LongBuffer
import kotlin.math.exp
import kotlin.math.ln

/**
 * On-device ONNX Runtime scorer for the 12.6M INT8 quantized TinyIME language model.
 */
class OnnxNeuralScorer {
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private val tok2id = HashMap<String, Int>(8192)
    private var bosId = 1
    private var eosId = 2
    private var vocabSize = 8192

    @Volatile
    var isReady: Boolean = false
        private set

    @Volatile
    var lastError: String = ""
        private set

    fun loadFromAssets(
        context: Context,
        modelAsset: String = "tinyime/tinyime_fast12m_int8.onnx",
        vocabAsset: String = "tinyime/vocab_8192.json"
    ): Boolean {
        val loaded = runCatching {
            val vocabText = context.assets.open(vocabAsset).bufferedReader(Charsets.UTF_8).use { it.readText() }
            val json = JSONObject(vocabText)
            val arr = json.getJSONArray("tokens")
            tok2id.clear()
            for (i in 0 until arr.length()) {
                tok2id[arr.getString(i)] = i
            }
            vocabSize = json.optInt("vocab_size", arr.length())
            bosId = tok2id["<bos>"] ?: 1
            eosId = tok2id["<eos>"] ?: 2

            val cachedModel = File(context.filesDir, "tinyime_fast12m_int8.onnx")
            val assetSize = context.assets.openFd(modelAsset).use { it.length }
            if (!cachedModel.exists() || cachedModel.length() != assetSize) {
                context.assets.open(modelAsset).use { input ->
                    cachedModel.outputStream().use { output -> input.copyTo(output) }
                }
            }

            val ortEnv = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            env = ortEnv
            session = ortEnv.createSession(cachedModel.absolutePath, opts)
            true
        }.onFailure { err ->
            lastError = "ONNX load: ${err.javaClass.simpleName}: ${err.message}"
        }.getOrDefault(false)
        isReady = loaded
        return loaded
    }

    private fun encodeText(text: String, prefixContext: String): Pair<IntArray, Int> {
        val ids = ArrayList<Int>(text.length + prefixContext.length + 2)
        ids.add(bosId)
        val ctx = if (prefixContext.length > 24) prefixContext.takeLast(24) else prefixContext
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

    fun scoreCandidates(candidates: List<String>, prefixContext: String = ""): DoubleArray {
        val ortEnv = env
        val ortSession = session
        if (!isReady || ortEnv == null || ortSession == null || candidates.isEmpty()) {
            return DoubleArray(candidates.size) { 0.0 }
        }
        return runCatching {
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
                        return@runCatching DoubleArray(batch) { 0.0 }
                    }
                    val buf = outTensor.floatBuffer
                    for (b in 0 until batch) {
                        val seq = seqs[b]
                        val startT = encoded[b].second
                        var sumLogProb = 0.0
                        for (t in startT until (seq.size - 1)) {
                            val base = (b * maxLen + t) * vocabSize
                            var maxVal = Float.NEGATIVE_INFINITY
                            for (v in 0 until vocabSize) {
                                val x = buf.get(base + v)
                                if (x > maxVal) maxVal = x
                            }
                            var sumExp = 0.0
                            for (v in 0 until vocabSize) {
                                sumExp += exp((buf.get(base + v) - maxVal).toDouble())
                            }
                            val target = seq[t + 1]
                            sumLogProb += (buf.get(base + target) - maxVal).toDouble() - ln(sumExp)
                        }
                        scores[b] = sumLogProb
                    }
                }
            }
            scores
        }.onFailure { err ->
            lastError = "ONNX run: ${err.javaClass.simpleName}: ${err.message}"
        }.getOrElse { DoubleArray(candidates.size) { 0.0 } }
    }

    fun close() {
        runCatching { session?.close() }
        session = null
        isReady = false
    }
}
