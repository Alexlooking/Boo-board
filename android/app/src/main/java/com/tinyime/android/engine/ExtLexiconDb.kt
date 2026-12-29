package com.tinyime.android.engine

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.LruCache
import androidx.core.content.pm.PackageInfoCompat
import com.tinyime.android.TinyLog
import java.io.BufferedInputStream
import java.io.File
import java.io.PushbackInputStream
import java.util.concurrent.Executors
import java.util.zip.GZIPInputStream
import kotlin.system.measureTimeMillis

/**
 * L2 read-only SQLite million-word lexicon with bundled asset background unpack,
 * optional local private DB, LRU caching, and native fuzzy-pinyin partition lookups.
 */
class ExtLexiconDb(context: Context) {
    private val appContext = context.applicationContext
    private val openLock = Any()
    private val unpackExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "booboard-extdb").apply { isDaemon = true }
    }

    @Volatile private var extDb: SQLiteDatabase? = null
    @Volatile private var privDb: SQLiteDatabase? = null
    @Volatile private var privHasFuzzy: Boolean = false
    @Volatile var isReady: Boolean = false; private set
    @Volatile var isUnpacking: Boolean = false; private set
    @Volatile var entryCount: Int = 0; private set
    @Volatile var fuzzyCount: Int = 0; private set
    @Volatile var privateEntryCount: Int = 0; private set
    @Volatile var dbVersion: String = ""; private set
    @Volatile var unpackMs: Long = 0L; private set
    @Volatile var lastError: String = ""; private set
    @Volatile var queryCount: Int = 0; private set

    private val fullCache = LruCache<String, Pair<List<Pair<String, Float>>, List<Pair<String, Float>>>>(256)
    private val spanCache = LruCache<String, Map<String, List<Pair<String, Float>>>>(128)
    private val latencyWindow = ArrayList<Double>(64)

    fun latencyStats(): Pair<Double, Double> {
        val snap = synchronized(latencyWindow) { latencyWindow.sorted() }
        if (snap.isEmpty()) return 0.0 to 0.0
        return snap.average() to snap[minOf(snap.size - 1, (snap.size * 0.95).toInt())]
    }

    private fun recordLatency(ms: Double) {
        queryCount++
        synchronized(latencyWindow) { if (latencyWindow.size >= 60) latencyWindow.removeAt(0); latencyWindow.add(ms) }
    }

    fun initFastOrBackground(onReady: () -> Unit) {
        reloadPrivateDb()
        val entries = AssetStreamHelper.listTinyImeAssets(appContext)
        val assetPath = listOf("ext_lexicon.db.gzbin", "ext_lexicon.db.gz", "ext_lexicon.db")
            .firstOrNull { entries.contains(it) }?.let { "tinyime/$it" } ?: run {
            TinyLog.i("ExtDb", "No bundled ext_lexicon asset; L2 bundled disabled (priv=$privateEntryCount)")
            return
        }
        val ver = runCatching { PackageInfoCompat.getLongVersionCode(appContext.packageManager.getPackageInfo(appContext.packageName, 0)) }.getOrDefault(0L)
        val size = runCatching { appContext.assets.openFd(assetPath).use { it.length } }.getOrDefault(-1L)
        val stamp = "$ver:$size"
        val dbFile = File(appContext.filesDir, DB_FILE)
        val stampFile = File(appContext.filesDir, STAMP_FILE)
        if (dbFile.exists() && dbFile.length() > 4096L && stampFile.exists() &&
            runCatching { stampFile.readText(Charsets.UTF_8).trim() == stamp }.getOrDefault(false) && openBundledDb(dbFile)
        ) {
            isReady = true
            TinyLog.i("ExtDb", "Mounted cached L2 DB ($entryCount words, $fuzzyCount fuzzy, ver=$dbVersion)")
            return
        }
        isUnpacking = true
        unpackExec.execute {
            val tmpFile = File(appContext.filesDir, "$DB_FILE.tmp")
            runCatching {
                unpackMs = measureTimeMillis {
                    unpackAssetToFile(assetPath, tmpFile)
                    dbFile.delete()
                    check(tmpFile.renameTo(dbFile)) { "Failed renaming unpacked ext DB" }
                    stampFile.writeText(stamp, Charsets.UTF_8)
                    check(openBundledDb(dbFile)) { "Failed opening unpacked ext DB" }
                }
                isReady = true; lastError = ""; clearCaches()
                TinyLog.i("ExtDb", "Unpacked & mounted L2 DB in ${unpackMs}ms ($entryCount words, $fuzzyCount fuzzy)")
                onReady()
            }.onFailure { err ->
                tmpFile.delete(); lastError = "ExtDb: ${err.javaClass.simpleName}: ${err.message}"
                TinyLog.e("ExtDb", "Unpack failed", err)
            }
            isUnpacking = false
        }
    }

    fun reloadPrivateDb() = synchronized(openLock) {
        runCatching { privDb?.close() }
        privDb = null; privHasFuzzy = false; privateEntryCount = 0
        val pFile = File(appContext.filesDir, PRIVATE_DB_FILE)
        if (pFile.exists() && pFile.length() > 4096L) {
            runCatching {
                val db = openReadOnlySql(pFile)
                if (!tableExists(db, "ext_words")) { db.close(); return@runCatching }
                privHasFuzzy = tableExists(db, "ext_fuzzy")
                privateEntryCount = countRows(db, "ext_words"); privDb = db
                TinyLog.i("ExtDb", "Mounted private L2 DB ($privateEntryCount words)")
            }.onFailure { TinyLog.w("ExtDb", "Private DB skipped: ${it.message}") }
        }
        isReady = extDb != null || privDb != null; clearCaches()
    }

    fun clearCaches() { fullCache.evictAll(); spanCache.evictAll() }

    private fun openBundledDb(file: File): Boolean = synchronized(openLock) {
        runCatching {
            val db = openReadOnlySql(file)
            if (!tableExists(db, "ext_words")) { db.close(); return false }
            val meta = readMeta(db)
            val wc = meta["word_count"]?.toIntOrNull() ?: countRows(db, "ext_words")
            val fc = meta["fuzzy_count"]?.toIntOrNull() ?: if (tableExists(db, "ext_fuzzy")) countRows(db, "ext_fuzzy") else 0
            if (wc <= 0) { db.close(); return false }
            runCatching { extDb?.close() }
            extDb = db; dbVersion = meta["version"].orEmpty(); entryCount = wc; fuzzyCount = fc
            true
        }.onFailure { err ->
            lastError = "ExtDb open: ${err.javaClass.simpleName}: ${err.message}"; TinyLog.w("ExtDb", lastError)
        }.getOrDefault(false)
    }

    fun lookupFull(py: String, fuzzyEnabled: Boolean, fuzzyLnFh: Boolean): Pair<List<Pair<String, Float>>, List<Pair<String, Float>>> {
        if (!isReady || py.length !in 3..24) return emptyList<Pair<String, Float>>() to emptyList()
        val key = "${if (fuzzyEnabled) 1 else 0}:${if (fuzzyLnFh) 1 else 0}:$py"
        fullCache.get(key)?.let { return it }

        val t0 = System.nanoTime()
        val exactMap = LinkedHashMap<String, Float>(16)
        querySingleBoth("ext_words", "py", py, 12, 0f, exactMap, allowPrivate = true)

        val fuzzyMap = LinkedHashMap<String, Float>(16)
        if (fuzzyEnabled) {
            val fpy = FuzzyPinyinMatcher.normalizeFuzzyKey(py)
            querySingleBoth("ext_fuzzy", "fpy", fpy, 10, -1.15f, fuzzyMap, allowPrivate = privHasFuzzy)
            if (fpy != py) querySingleBoth("ext_words", "py", fpy, 8, -1.15f, fuzzyMap, allowPrivate = true)
            if (fuzzyLnFh) {
                val alts = FuzzyPinyinMatcher.expandWordLnFhVariants(py, 6)
                if (alts.isNotEmpty()) {
                    queryBatchKeys(extDb, "ext_words", "py", alts, 24, -1.25f) { _, w, sc -> mergeMax(fuzzyMap, w, sc) }
                    val fAlts = alts.map { FuzzyPinyinMatcher.normalizeFuzzyKey(it) }.filter { it != fpy }.distinct()
                    if (fAlts.isNotEmpty()) queryBatchKeys(extDb, "ext_fuzzy", "fpy", fAlts, 24, -1.25f) { _, w, sc -> mergeMax(fuzzyMap, w, sc) }
                }
            }
        }
        val exactList = exactMap.entries.map { it.key to it.value }.sortedByDescending { it.second }
        val fuzzyList = fuzzyMap.entries.filter { !exactMap.containsKey(it.key) }.map { it.key to it.value }.sortedByDescending { it.second }
        val res = exactList to fuzzyList
        recordLatency((System.nanoTime() - t0) / 1_000_000.0); fullCache.put(key, res)
        return res
    }

    fun lookupSpansBatch(s: String, fuzzyEnabled: Boolean, fuzzyLnFh: Boolean): Map<String, List<Pair<String, Float>>> {
        if (!isReady || s.length < 4) return emptyMap()
        val key = "${if (fuzzyEnabled) 1 else 0}:${if (fuzzyLnFh) 1 else 0}:$s"
        spanCache.get(key)?.let { return it }
        val spans = collectCandidateSpans(s); if (spans.isEmpty()) return emptyMap()

        val t0 = System.nanoTime()
        val grouped = HashMap<String, LinkedHashMap<String, Float>>(spans.size * 2)
        val addSpan: (String, String, Float) -> Unit = { pyK, w, sc -> mergeMax(grouped.getOrPut(pyK) { LinkedHashMap(8) }, w, sc) }
        queryBatchKeys(extDb, "ext_words", "py", spans, 96, 0f, addSpan)
        queryBatchKeys(privDb, "ext_words", "py", spans, 48, 0f, addSpan)

        if (fuzzyEnabled) {
            val fpyToOrig = HashMap<String, MutableList<String>>(spans.size)
            for (sp in spans) fpyToOrig.getOrPut(FuzzyPinyinMatcher.normalizeFuzzyKey(sp)) { ArrayList(2) }.add(sp)
            val fKeys = fpyToOrig.keys.toList()
            val onFuzzy: (String, String, Float) -> Unit = { fk, w, sc -> fpyToOrig[fk]?.forEach { addSpan(it, w, sc) } }
            queryBatchKeys(extDb, "ext_fuzzy", "fpy", fKeys, 96, -1.15f, onFuzzy)
            val normOnly = fKeys.filter { !spans.contains(it) }
            if (normOnly.isNotEmpty()) queryBatchKeys(extDb, "ext_words", "py", normOnly, 48, -1.15f, onFuzzy)
            if (privHasFuzzy) queryBatchKeys(privDb, "ext_fuzzy", "fpy", fKeys, 48, -1.15f, onFuzzy)
            if (fuzzyLnFh) {
                val alts = FuzzyPinyinMatcher.expandWordLnFhVariants(s, 6)
                if (alts.isNotEmpty()) queryBatchKeys(extDb, "ext_words", "py", alts, 24, -1.25f) { _, w, sc -> addSpan(s, w, sc) }
            }
        }
        val out = HashMap<String, List<Pair<String, Float>>>(grouped.size)
        for ((k, m) in grouped) out[k] = m.entries.map { it.key to it.value }.sortedByDescending { it.second }.take(12)
        recordLatency((System.nanoTime() - t0) / 1_000_000.0); spanCache.put(key, out)
        return out
    }

    private fun collectCandidateSpans(s: String): List<String> {
        val syls = FuzzyPinyinMatcher.splitBest(s)
        val out = LinkedHashSet<String>(16)
        if (syls.size >= 2) {
            for (i in syls.indices) {
                val sb = StringBuilder(24).append(syls[i])
                for (len in 2..minOf(4, syls.size - i)) {
                    sb.append(syls[i + len - 1])
                    if (sb.length <= 24) out.add(sb.toString())
                    if (out.size >= 14) break
                }
                if (out.size >= 14) break
            }
        }
        if (s.length in 3..24) out.add(s)
        return out.toList()
    }

    private fun querySingleBoth(table: String, col: String, k: String, limit: Int, penalty: Float, dst: LinkedHashMap<String, Float>, allowPrivate: Boolean) {
        querySingleKey(extDb, table, col, k, limit, penalty, dst)
        if (allowPrivate) querySingleKey(privDb, table, col, k, limit, penalty, dst)
    }

    private fun querySingleKey(db: SQLiteDatabase?, table: String, col: String, k: String, limit: Int, penalty: Float, dst: LinkedHashMap<String, Float>) {
        if (db == null || !db.isOpen) return
        runCatching {
            db.rawQuery("SELECT word,sc FROM $table WHERE $col=? ORDER BY sc DESC LIMIT $limit", arrayOf(k)).use { cur ->
                while (cur.moveToNext()) mergeMax(dst, cur.getString(0), cur.getInt(1) / 100.0f + penalty)
            }
        }
    }

    private fun queryBatchKeys(db: SQLiteDatabase?, table: String, col: String, keys: List<String>, limit: Int, penalty: Float, onRow: (String, String, Float) -> Unit) {
        if (db == null || !db.isOpen || keys.isEmpty()) return
        val sql = "SELECT $col,word,sc FROM $table WHERE $col IN (${keys.joinToString(",") { "?" }}) ORDER BY sc DESC LIMIT $limit"
        runCatching { db.rawQuery(sql, keys.toTypedArray()).use { cur -> while (cur.moveToNext()) onRow(cur.getString(0), cur.getString(1), cur.getInt(2) / 100.0f + penalty) } }
    }

    private fun mergeMax(dst: LinkedHashMap<String, Float>, word: String, sc: Float) {
        val prev = dst[word]; if (prev == null || sc > prev) dst[word] = sc
    }

    private fun unpackAssetToFile(assetPath: String, outFile: File) = appContext.assets.open(assetPath).use { raw ->
        val pb = PushbackInputStream(BufferedInputStream(raw, 65536), 2); val hdr = ByteArray(2); val n = pb.read(hdr, 0, 2)
        if (n > 0) pb.unread(hdr, 0, n)
        val isGzip = n == 2 && (hdr[0].toInt() and 0xFF) == 0x1F && (hdr[1].toInt() and 0xFF) == 0x8B
        (if (isGzip) GZIPInputStream(pb, 65536) else pb).use { src -> outFile.outputStream().buffered(65536).use { dst -> src.copyTo(dst) } }
    }

    private fun openReadOnlySql(file: File): SQLiteDatabase =
        SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).apply {
            runCatching { rawQuery("PRAGMA mmap_size=33554432", null).use { it.moveToFirst() } }
            runCatching { rawQuery("PRAGMA cache_size=-4000", null).use { it.moveToFirst() } }
        }

    private fun tableExists(db: SQLiteDatabase, name: String): Boolean =
        db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name=?", arrayOf(name)).use { it.moveToFirst() }

    private fun countRows(db: SQLiteDatabase, table: String): Int =
        runCatching { db.rawQuery("SELECT COUNT(*) FROM $table", null).use { if (it.moveToFirst()) it.getInt(0) else 0 } }.getOrDefault(0)

    private fun readMeta(db: SQLiteDatabase): Map<String, String> = runCatching {
        if (!tableExists(db, "meta")) return emptyMap()
        val m = HashMap<String, String>(8)
        db.rawQuery("SELECT k,v FROM meta", null).use { cur -> while (cur.moveToNext()) m[cur.getString(0)] = cur.getString(1) }
        m
    }.getOrDefault(emptyMap())

    companion object {
        private const val DB_FILE = "ext_lexicon_v3.db"
        private const val STAMP_FILE = "ext_lexicon_v3.stamp"
        const val PRIVATE_DB_FILE = "private_ext_lexicon.db"
    }
}
