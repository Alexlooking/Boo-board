package com.tinyime.android.engine

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import com.tinyime.android.TinyLog
import java.io.BufferedReader
import java.io.File
import java.util.zip.ZipInputStream

data class ImportResult(val wordsImported: Int, val modelUpdated: Boolean, val summary: String)

/**
 * Offline importer for private Colab-finetuned Boo-board packages (.zip containing .onnx + .tsv)
 * or standalone personal word lists (.tsv). Never transmits personal data over any network.
 */
object PersonalPackImporter {

    fun importFromUri(context: Context, engine: ImeEngine, uri: Uri): ImportResult {
        val tempFile = File(context.cacheDir, "personal_import_tmp.bin")
        val tmpOnnx = File(context.filesDir, "personal_12m_int8.onnx.tmp")
        val tmpDb = File(context.filesDir, "${ExtLexiconDb.PRIVATE_DB_FILE}.tmp")
        var copiedOnnx = false; var copiedDb = false
        val wordEntries = ArrayList<Triple<String, String, Int>>(1024)

        try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return ImportResult(0, false, "无法读取所选文件")
            stream.use { input -> tempFile.outputStream().use { out -> input.copyTo(out) } }
            if (tempFile.length() < 4L) return ImportResult(0, false, "所选文件为空")

            val hdr = ByteArray(16)
            val readHdr = tempFile.inputStream().use { it.read(hdr, 0, 16) }
            val isZip = readHdr >= 2 && hdr[0].toInt() == 0x50 && hdr[1].toInt() == 0x4B
            val isSqlite = readHdr == 16 && hdr.decodeToString() == "SQLite format 3\u0000"

            when {
                isZip -> ZipInputStream(tempFile.inputStream().buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        val name = entry.name.substringAfterLast('/').lowercase()
                        if (!entry.isDirectory && !entry.name.contains("..") && !entry.name.startsWith("__MACOSX")) {
                            when {
                                name.endsWith(".tsv") -> parseTsvLines(zis.bufferedReader(Charsets.UTF_8), wordEntries)
                                name.endsWith(".onnx") -> {
                                    tmpOnnx.outputStream().use { zis.copyTo(it) }
                                    if (tmpOnnx.length() > 100_000L) copiedOnnx = true else tmpOnnx.delete()
                                }
                                name.endsWith(".db") -> {
                                    tmpDb.outputStream().use { zis.copyTo(it) }
                                    if (isValidExtDbFile(tmpDb)) copiedDb = true else tmpDb.delete()
                                }
                            }
                        }
                        zis.closeEntry(); entry = zis.nextEntry
                    }
                }
                isSqlite -> {
                    tempFile.copyTo(tmpDb, overwrite = true)
                    if (isValidExtDbFile(tmpDb)) copiedDb = true else tmpDb.delete()
                }
                else -> tempFile.bufferedReader(Charsets.UTF_8).use { parseTsvLines(it, wordEntries) }
            }

            val importedWords = if (wordEntries.isNotEmpty()) {
                val n = engine.userDb.batchImport(wordEntries); engine.decoder.invalidateCache(); n
            } else 0

            var modelUpdated = false
            if (copiedOnnx) {
                val targetOnnx = File(context.filesDir, "personal_12m_int8.onnx")
                if (targetOnnx.exists()) targetOnnx.delete()
                if (tmpOnnx.renameTo(targetOnnx)) {
                    modelUpdated = engine.scorer.loadFromAssets(context) && engine.scorer.isPersonalModel
                }
            }
            var dbUpdated = false
            if (copiedDb) {
                val targetDb = File(context.filesDir, ExtLexiconDb.PRIVATE_DB_FILE)
                if (targetDb.exists()) targetDb.delete()
                if (tmpDb.renameTo(targetDb)) {
                    engine.extDb.reloadPrivateDb(); engine.decoder.invalidateCache()
                    dbUpdated = engine.extDb.privateEntryCount > 0
                }
            }

            val parts = ArrayList<String>(3)
            if (importedWords > 0) parts.add("导入个人词库 $importedWords 条")
            if (modelUpdated) parts.add("已启用私有微调 12.6M 模型")
            if (dbUpdated) parts.add("已挂载私有扩展库 (${engine.extDb.privateEntryCount}词)")
            val summary = parts.joinToString("；").ifEmpty { "未发现有效 .onnx 模型、.db 扩展库或 .tsv 词库" }
            TinyLog.i("Importer", summary)
            return ImportResult(importedWords, modelUpdated, summary)
        } catch (t: Throwable) {
            TinyLog.e("Importer", "Personal pack import failed", t)
            return ImportResult(0, false, "导入失败: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            tempFile.delete(); tmpOnnx.delete(); tmpDb.delete()
        }
    }

    private fun isValidExtDbFile(file: File): Boolean {
        if (!file.exists() || file.length() <= 4096L) return false
        val magic = ByteArray(16)
        val n = runCatching { file.inputStream().use { it.read(magic, 0, 16) } }.getOrDefault(0)
        if (n != 16 || magic.decodeToString() != "SQLite format 3\u0000") return false
        return runCatching {
            SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { db ->
                db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='ext_words'", null).use { it.moveToFirst() }
            }
        }.getOrDefault(false)
    }

    fun exportUserDictToUri(context: Context, engine: ImeEngine, uri: Uri): String {
        return try {
            val entries = engine.userDb.exportAllEntries()
                .filter { it.word.length in 2..12 && it.pinyin.length in 2..32 }
            if (entries.isEmpty()) return "当前本地个人词库为空，无需导出"
            val out = context.contentResolver.openOutputStream(uri)
                ?: return "无法写入所选导出位置"
            out.bufferedWriter(Charsets.UTF_8).use { writer ->
                writer.write("# Boo-board personal lexicon backup\n")
                for (e in entries) {
                    writer.write("${e.pinyin}\t${e.word}\t${e.freq.coerceIn(1, 8)}\n")
                }
            }
            val msg = "已导出 ${entries.size} 条个人词库备份"
            TinyLog.i("Importer", msg)
            msg
        } catch (t: Throwable) {
            TinyLog.e("Importer", "Personal lexicon export failed", t)
            "导出失败: ${t.javaClass.simpleName}: ${t.message}"
        }
    }

    private fun parseTsvLines(reader: BufferedReader, dst: MutableList<Triple<String, String, Int>>) {
        var line: String? = reader.readLine()
        while (line != null && dst.size < 12000) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty() && !trimmed.startsWith("#")) {
                val parts = trimmed.split('\t')
                if (parts.size >= 2) {
                    val py = parts[0].trim()
                    val w = parts[1].trim()
                    val freq = parts.getOrNull(2)?.toIntOrNull() ?: 3
                    if (py.isNotEmpty() && w.length in 2..12) {
                        dst.add(Triple(py, w, freq))
                    }
                }
            }
            line = reader.readLine()
        }
    }
}
