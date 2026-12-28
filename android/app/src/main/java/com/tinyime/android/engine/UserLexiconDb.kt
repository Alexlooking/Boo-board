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

/**
 * L1 local personal dictionary backed by ConcurrentHashMap (0.02ms UI reads) and async SQLite WAL writes.
 */
class UserLexiconDb(context: Context) : SQLiteOpenHelper(context, "tinyime_user.db", null, 1) {
    private val cache = ConcurrentHashMap<String, MutableMap<String, UserWordEntry>>()
    private val writeExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tinyime-userdb").apply { isDaemon = true }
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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun warmUpCache() {
        cache.clear()
        var count = 0
        readableDatabase.rawQuery("SELECT pinyin, word, freq, last_ts FROM user_words", null).use { cur ->
            while (cur.moveToNext()) {
                val py = cur.getString(0)
                val w = cur.getString(1)
                val freq = cur.getInt(2)
                val ts = cur.getLong(3)
                cache.getOrPut(py) { ConcurrentHashMap() }[w] = UserWordEntry(py, w, freq, ts)
                count++
            }
        }
        totalEntries = count
        TinyLog.i("UserDb", "Warmed up $count personal dictionary entries")
    }

    fun getBoostCandidates(pinyin: String, nowMs: Long = System.currentTimeMillis()): List<Pair<String, Float>> {
        val entries = cache[pinyin] ?: return emptyList()
        return entries.values.map { e ->
            val ageDays = ((nowMs - e.lastTs).coerceAtLeast(0L)) / 86_400_000.0
            val score = (1.2 * ln(1.0 + e.freq) * exp(-0.02 * ageDays)).toFloat().coerceAtMost(3.5f)
            e.word to score
        }.sortedByDescending { it.second }
    }

    fun recordCommit(pinyin: String, word: String, boostWeight: Int = 1) {
        if (pinyin.isBlank() || word.isBlank()) return
        val now = System.currentTimeMillis()
        val bucket = cache.getOrPut(pinyin) { ConcurrentHashMap() }
        val prev = bucket[word]
        val nextFreq = (prev?.freq ?: 0) + boostWeight.coerceAtLeast(1)
        bucket[word] = UserWordEntry(pinyin, word, nextFreq, now)
        if (prev == null) totalEntries++

        writeExec.execute {
            runCatching {
                val cv = ContentValues().apply {
                    put("pinyin", pinyin)
                    put("word", word)
                    put("freq", nextFreq)
                    put("last_ts", now)
                }
                writableDatabase.insertWithOnConflict("user_words", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }.onFailure { err ->
                TinyLog.e("UserDb", "recordCommit failed", err)
            }
        }
    }

    fun penalizeBackspace(pinyin: String, word: String) {
        val bucket = cache[pinyin] ?: return
        val prev = bucket[word] ?: return
        val nextFreq = prev.freq - 2
        if (nextFreq <= 0) {
            bucket.remove(word)
            totalEntries = (totalEntries - 1).coerceAtLeast(0)
            writeExec.execute {
                runCatching {
                    writableDatabase.delete("user_words", "pinyin=? AND word=?", arrayOf(pinyin, word))
                }.onFailure { err -> TinyLog.e("UserDb", "penalize delete failed", err) }
            }
        } else {
            bucket[word] = prev.copy(freq = nextFreq)
            writeExec.execute {
                runCatching {
                    val cv = ContentValues().apply { put("freq", nextFreq) }
                    writableDatabase.update("user_words", cv, "pinyin=? AND word=?", arrayOf(pinyin, word))
                }.onFailure { err -> TinyLog.e("UserDb", "penalize update failed", err) }
            }
        }
    }

    fun clearAll() {
        cache.clear()
        totalEntries = 0
        writeExec.execute {
            runCatching { writableDatabase.delete("user_words", null, null) }
                .onFailure { err -> TinyLog.e("UserDb", "clearAll failed", err) }
        }
    }
}
