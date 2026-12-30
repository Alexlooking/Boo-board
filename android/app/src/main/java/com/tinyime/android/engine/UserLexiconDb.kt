package com.tinyime.android.engine

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.tinyime.android.TinyLog
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.ln

data class UserWordEntry(val pinyin: String, val word: String, val freq: Int, val lastTs: Long)
data class UserBigramEntry(val prevWord: String, val nextWord: String, val freq: Int, val lastTs: Long)

/**
 * L1 local personal dictionary & personal bigram store backed by ConcurrentHashMap and async SQLite WAL.
 */
class UserLexiconDb(context: Context) : SQLiteOpenHelper(context, "tinyime_user.db", null, 2) {
    private val cache = ConcurrentHashMap<String, MutableMap<String, UserWordEntry>>()
    private val abbrCache = ConcurrentHashMap<String, MutableMap<String, UserWordEntry>>()
    private val bigramCache = ConcurrentHashMap<String, MutableMap<String, UserBigramEntry>>()
    private val writeExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-userdb").apply { isDaemon = true }
    }

    @Volatile
    var totalEntries: Int = 0
        private set

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_words (
                pinyin TEXT NOT NULL,
                word TEXT NOT NULL,
                freq INTEGER NOT NULL,
                last_ts INTEGER NOT NULL,
                PRIMARY KEY (pinyin, word)
            )
            """.trimIndent()
        )
        createBigramTable(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) createBigramTable(db)
    }

    private fun createBigramTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS user_bigrams (
                prev_word TEXT NOT NULL,
                next_word TEXT NOT NULL,
                freq INTEGER NOT NULL,
                last_ts INTEGER NOT NULL,
                PRIMARY KEY (prev_word, next_word)
            )
            """.trimIndent()
        )
    }

    fun warmUpCache() {
        cache.clear(); abbrCache.clear(); bigramCache.clear()
        var count = 0
        readableDatabase.rawQuery("SELECT pinyin, word, freq, last_ts FROM user_words", null).use { cur ->
            while (cur.moveToNext()) {
                val py = cur.getString(0); val w = cur.getString(1)
                val entry = UserWordEntry(py, w, cur.getInt(2), cur.getLong(3))
                cache.getOrPut(py) { ConcurrentHashMap() }[w] = entry
                indexAbbr(entry)
                count++
            }
        }
        var bgCount = 0
        runCatching {
            readableDatabase.rawQuery("SELECT prev_word, next_word, freq, last_ts FROM user_bigrams", null).use { cur ->
                while (cur.moveToNext()) {
                    val prev = cur.getString(0); val next = cur.getString(1)
                    bigramCache.getOrPut(prev) { ConcurrentHashMap() }[next] =
                        UserBigramEntry(prev, next, cur.getInt(2), cur.getLong(3))
                    bgCount++
                }
            }
        }
        totalEntries = count
        TinyLog.i("UserDb", "Warmed up $count personal entries (${abbrCache.size} abbr, $bgCount bigrams)")
    }

    private fun indexAbbr(entry: UserWordEntry) {
        if (entry.word.length < 2) return
        val abbr = FuzzyPinyinMatcher.extractInitials(entry.pinyin, entry.word.length) ?: return
        abbrCache.getOrPut(abbr) { ConcurrentHashMap() }[entry.word] = entry
    }

    private fun decayedScore(freq: Int, lastTs: Long, nowMs: Long, scale: Double = 1.2, maxVal: Float = 3.5f): Float {
        val ageDays = ((nowMs - lastTs).coerceAtLeast(0L)) / 86_400_000.0
        return (scale * ln(1.0 + freq) * exp(-0.02 * ageDays)).toFloat().coerceAtMost(maxVal)
    }

    private fun scoreBucket(bucket: Map<String, UserWordEntry>?, nowMs: Long): List<Pair<String, Float>> {
        if (bucket.isNullOrEmpty()) return emptyList()
        return bucket.values.map { e -> e.word to decayedScore(e.freq, e.lastTs, nowMs) }
            .sortedByDescending { it.second }
    }

    fun getStrongPinnedCandidate(pinyin: String, nowMs: Long = System.currentTimeMillis()): Pair<String, Float>? {
        val bucket = cache[pinyin] ?: return null
        var best: Pair<String, Float>? = null
        for (e in bucket.values) {
            if (e.word.length < 2) continue
            val ageDays = ((nowMs - e.lastTs).coerceAtLeast(0L)) / 86_400_000.0
            if ((e.freq >= 4 && ageDays <= 21.0) || e.freq >= 8) {
                val sc = decayedScore(e.freq, e.lastTs, nowMs)
                if (best == null || sc > best.second) best = e.word to sc
            }
        }
        return best
    }

    fun getBoostCandidates(pinyin: String, nowMs: Long = System.currentTimeMillis()): List<Pair<String, Float>> =
        scoreBucket(cache[pinyin], nowMs)

    fun getAbbrBoostCandidates(abbr: String, nowMs: Long = System.currentTimeMillis()): List<Pair<String, Float>> =
        scoreBucket(abbrCache[abbr], nowMs)

    fun hasBigramHead(prevWord: String): Boolean = bigramCache[prevWord]?.isNotEmpty() == true

    fun getBigramBonus(prevWord: String, nextWord: String, nowMs: Long = System.currentTimeMillis()): Float {
        val e = bigramCache[prevWord]?.get(nextWord) ?: return 0f
        return decayedScore(e.freq, e.lastTs, nowMs, scale = 0.75, maxVal = 2.4f)
    }

    fun getNextWords(prevWord: String, limit: Int = 5, nowMs: Long = System.currentTimeMillis()): List<String> {
        val bucket = bigramCache[prevWord] ?: return emptyList()
        return bucket.values
            .sortedByDescending { decayedScore(it.freq, it.lastTs, nowMs, scale = 0.75, maxVal = 2.4f) }
            .take(limit).map { it.nextWord }
    }

    fun recordCommit(pinyin: String, word: String, boostWeight: Int = 1) {
        if (pinyin.isBlank() || word.isBlank()) return
        val now = System.currentTimeMillis()
        val bucket = cache.getOrPut(pinyin) { ConcurrentHashMap() }
        val prev = bucket[word]
        val nextFreq = (prev?.freq ?: 0) + boostWeight.coerceAtLeast(1)
        val updated = UserWordEntry(pinyin, word, nextFreq, now)
        bucket[word] = updated
        indexAbbr(updated)
        if (prev == null) totalEntries++

        writeExec.execute {
            runCatching {
                val cv = ContentValues().apply {
                    put("pinyin", pinyin); put("word", word); put("freq", nextFreq); put("last_ts", now)
                }
                writableDatabase.insertWithOnConflict("user_words", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }.onFailure { err -> TinyLog.e("UserDb", "recordCommit failed", err) }
        }
    }

    fun recordBigram(prevWord: String, nextWord: String) {
        val pw = prevWord.trim(); val nw = nextWord.trim()
        if (pw.isEmpty() || nw.isEmpty() || pw.length > 8 || nw.length > 8) return
        val now = System.currentTimeMillis()
        val bucket = bigramCache.getOrPut(pw) { ConcurrentHashMap() }
        val nextFreq = (bucket[nw]?.freq ?: 0) + 1
        bucket[nw] = UserBigramEntry(pw, nw, nextFreq, now)
        writeExec.execute {
            runCatching {
                val cv = ContentValues().apply {
                    put("prev_word", pw); put("next_word", nw); put("freq", nextFreq); put("last_ts", now)
                }
                writableDatabase.insertWithOnConflict("user_bigrams", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }.onFailure { err -> TinyLog.e("UserDb", "recordBigram failed", err) }
        }
    }

    fun penalizeBigram(prevWord: String, nextWord: String) {
        val bucket = bigramCache[prevWord] ?: return
        val prev = bucket[nextWord] ?: return
        val nextFreq = prev.freq - 2
        if (nextFreq <= 0) {
            bucket.remove(nextWord)
            writeExec.execute {
                runCatching { writableDatabase.delete("user_bigrams", "prev_word=? AND next_word=?", arrayOf(prevWord, nextWord)) }
            }
        } else {
            bucket[nextWord] = prev.copy(freq = nextFreq)
            writeExec.execute {
                runCatching {
                    val cv = ContentValues().apply { put("freq", nextFreq) }
                    writableDatabase.update("user_bigrams", cv, "prev_word=? AND next_word=?", arrayOf(prevWord, nextWord))
                }
            }
        }
    }

    fun batchImport(entries: List<Triple<String, String, Int>>): Int {
        val now = System.currentTimeMillis()
        val accepted = ArrayList<UserWordEntry>(minOf(entries.size, 12000))
        for ((rawPy, rawW, rawFreq) in entries) {
            if (accepted.size >= 12000) break
            val py = rawPy.lowercase().filter { it in 'a'..'z' }
            val w = rawW.trim()
            if (py.length !in 2..32 || w.length !in 2..12) continue
            val bucket = cache.getOrPut(py) { ConcurrentHashMap() }
            val prev = bucket[w]
            val freq = maxOf(prev?.freq ?: 0, rawFreq.coerceIn(1, 8))
            val entry = UserWordEntry(py, w, freq, now)
            bucket[w] = entry; indexAbbr(entry)
            if (prev == null) totalEntries++
            accepted.add(entry)
        }
        if (accepted.isEmpty()) return 0
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (e in accepted) {
                val cv = ContentValues().apply {
                    put("pinyin", e.pinyin); put("word", e.word); put("freq", e.freq); put("last_ts", e.lastTs)
                }
                db.insertWithOnConflict("user_words", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        TinyLog.i("UserDb", "Batch imported ${accepted.size} personal words (total=$totalEntries)")
        return accepted.size
    }

    fun penalizeBackspace(pinyin: String, word: String) {
        val bucket = cache[pinyin] ?: return
        val prev = bucket[word] ?: return
        val nextFreq = prev.freq - 2
        if (nextFreq <= 0) {
            bucket.remove(word)
            if (word.length >= 2) {
                FuzzyPinyinMatcher.extractInitials(pinyin, word.length)?.let { abbrCache[it]?.remove(word) }
            }
            totalEntries = (totalEntries - 1).coerceAtLeast(0)
            writeExec.execute {
                runCatching { writableDatabase.delete("user_words", "pinyin=? AND word=?", arrayOf(pinyin, word)) }
            }
        } else {
            val updated = prev.copy(freq = nextFreq)
            bucket[word] = updated; indexAbbr(updated)
            writeExec.execute {
                runCatching {
                    val cv = ContentValues().apply { put("freq", nextFreq) }
                    writableDatabase.update("user_words", cv, "pinyin=? AND word=?", arrayOf(pinyin, word))
                }
            }
        }
    }

    fun exportAllEntries(): List<UserWordEntry> {
        val out = ArrayList<UserWordEntry>(totalEntries.coerceAtLeast(16))
        readableDatabase.rawQuery(
            "SELECT pinyin, word, freq, last_ts FROM user_words ORDER BY freq DESC, last_ts DESC", null
        ).use { cur ->
            while (cur.moveToNext()) out.add(UserWordEntry(cur.getString(0), cur.getString(1), cur.getInt(2), cur.getLong(3)))
        }
        return out
    }

    fun clearAll() {
        cache.clear(); abbrCache.clear(); bigramCache.clear(); totalEntries = 0
        writeExec.execute {
            runCatching {
                writableDatabase.delete("user_words", null, null)
                writableDatabase.delete("user_bigrams", null, null)
            }
        }
    }
}
