package com.tinyime.android.engine

import com.tinyime.android.TinyLog
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicInteger

data class CloudCandidate(val word: String, val matchedLen: Int)

/**
 * Privacy-safe dual-provider cloud Pinyin client (Baidu Cloud primary, Google Input Tools fallback).
 * Sends ONLY pure ASCII lowercase pinyin letters; disabled in password/secure fields.
 */
class CloudPinyinClient {
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<String, List<CloudCandidate>>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<CloudCandidate>>?): Boolean =
            size > 256
    }

    private val hits = AtomicInteger(0)
    private val fails = AtomicInteger(0)
    private val consecutiveFails = AtomicInteger(0)

    @Volatile
    private var cooldownUntilMs: Long = 0L

    @Volatile
    var lastProvider: String = "未触发"
        private set

    @Volatile
    var lastError: String = ""
        private set

    val hitCount: Int get() = hits.get()
    val failCount: Int get() = fails.get()

    fun query(rawPinyin: String): List<CloudCandidate> {
        val py = rawPinyin.lowercase().filter { it in 'a'..'z' }
        if (py.length < 2 || py.length > 32) return emptyList()

        synchronized(cacheLock) { cache[py] }?.let { cached ->
            hits.incrementAndGet()
            return cached
        }

        if (System.currentTimeMillis() < cooldownUntilMs) return emptyList()

        val errs = ArrayList<String>(2)
        val baiduHits = runCatching { fetchBaidu(py) }
            .onFailure { errs.add("Baidu:${it.javaClass.simpleName}") }
            .getOrDefault(emptyList())
        if (baiduHits.isNotEmpty()) return recordHit(py, baiduHits, "Baidu")

        val googleHits = runCatching { fetchGoogle(py) }
            .onFailure { errs.add("Google:${it.javaClass.simpleName}") }
            .getOrDefault(emptyList())
        if (googleHits.isNotEmpty()) return recordHit(py, googleHits, "Google")

        if (errs.isNotEmpty()) {
            fails.incrementAndGet()
            if (consecutiveFails.incrementAndGet() >= 3) {
                cooldownUntilMs = System.currentTimeMillis() + 30_000L
            }
            lastError = errs.joinToString("; ")
            TinyLog.w("Cloud", "Query '$py' failed: $lastError")
        }
        return emptyList()
    }

    private fun recordHit(py: String, words: List<CloudCandidate>, provider: String): List<CloudCandidate> {
        val seen = HashSet<String>(words.size * 2)
        val sorted = words
            .sortedByDescending { if (it.matchedLen == py.length) 1 else 0 }
            .filter { seen.add(it.word) }
            .take(2)
        synchronized(cacheLock) { cache[py] = sorted }
        hits.incrementAndGet()
        consecutiveFails.set(0)
        cooldownUntilMs = 0L
        lastProvider = provider
        lastError = ""
        return sorted
    }

    private fun fetchBaidu(py: String): List<CloudCandidate> {
        val enc = URLEncoder.encode(py, "UTF-8")
        val url = "https://olime.baidu.com/py?input=$enc&inputtype=py&bg=0&ed=4&result=hanzi&resultcoding=utf-8&ch_en=0&clientinfo=web&version=1"
        val body = httpGet(url)
        val root = JSONObject(body)
        if (root.optString("status") != "T") return emptyList()
        val pairs = root.optJSONArray("result")?.optJSONArray(0) ?: return emptyList()
        val out = ArrayList<CloudCandidate>(6)
        for (i in 0 until pairs.length()) {
            val entry = pairs.optJSONArray(i) ?: continue
            val word = entry.optString(0).trim()
            val rawMatched = entry.optInt(1, -1)
            if (isValidCloudWord(word, py)) {
                out.add(CloudCandidate(word, resolveMatchedLen(word, py, rawMatched)))
            }
        }
        return out
    }

    private fun fetchGoogle(py: String): List<CloudCandidate> {
        val enc = URLEncoder.encode(py, "UTF-8")
        val url = "https://inputtools.google.com/request?text=$enc&itc=zh-t-i0-pinyin&num=4&cp=0&cs=1&ie=utf-8&oe=utf-8"
        val body = httpGet(url)
        val arr = JSONArray(body)
        if (arr.optString(0) != "SUCCESS") return emptyList()
        val block = arr.optJSONArray(1)?.optJSONArray(0) ?: return emptyList()
        val cands = block.optJSONArray(1) ?: return emptyList()
        val matchedArr = block.optJSONObject(3)?.optJSONArray("matched_length")
        val out = ArrayList<CloudCandidate>(6)
        for (i in 0 until cands.length()) {
            val word = cands.optString(i).trim()
            val rawMatched = matchedArr?.optInt(i, -1) ?: -1
            if (isValidCloudWord(word, py)) {
                out.add(CloudCandidate(word, resolveMatchedLen(word, py, rawMatched)))
            }
        }
        return out
    }

    private fun resolveMatchedLen(word: String, py: String, apiMatched: Int): Int {
        if (apiMatched in 1 until py.length) return apiMatched
        if (word.isNotEmpty() && word.all { it in '\u4e00'..'\u9fff' }) {
            val syls = FuzzyPinyinMatcher.splitBest(py)
            if (syls.size > word.length) {
                return syls.take(word.length).sumOf { it.length }.coerceIn(1, py.length)
            }
        }
        return py.length
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 1200
            readTimeout = 1500
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Boo-board/0.4")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = conn.responseCode
            if (code !in 200..299) error("HTTP $code")
            conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun isValidCloudWord(w: String, py: String): Boolean =
        w.isNotBlank() && w.length <= 24 && !(w.length == 1 && py.length >= 5) && w.any { it in '\u4e00'..'\u9fff' }
}
