package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog
import kotlin.system.measureTimeMillis

internal class LexiconData(
    val zhLexicon: Map<String, List<Pair<String, Float>>>,
    val prefixBuckets: Map<String, List<Triple<String, String, Float>>>,
    val bigrams: Map<String, Float>,
    val enBuckets: Map<String, List<Pair<String, Float>>>,
    val enExact: Map<String, Float>,
    val zhEntryCount: Int,
    val bigramCount: Int,
    val enEntryCount: Int
)

internal data class LexiconLoadResult(val data: LexiconData, val loaded: Boolean, val error: String)

/**
 * Loads compressed V2 ZH lexicon, Bigram, and EN lexicon assets into immutable lookup snapshots.
 */
internal object LexiconLoader {

    fun loadFromAssets(context: Context): LexiconLoadResult {
        val zhLex = HashMap<String, MutableList<Pair<String, Float>>>(32768)
        val prefixes = HashMap<String, MutableList<Triple<String, String, Float>>>(4096)
        val bigramMap = HashMap<String, Float>(163840)
        val enBuckets = HashMap<String, MutableList<Pair<String, Float>>>(1024)
        val enExact = HashMap<String, Float>(65536)
        val errs = ArrayList<String>(3)
        var zhEntries = 0
        var bgEntries = 0
        var enEntries = 0

        val elapsedMs = measureTimeMillis {
            var multiWords = 0
            readLines(context, "tinyime/lexicon_zh_clean.tsv", "ZhLex", errs) { line ->
                val p1 = line.indexOf('\t')
                val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                if (p1 > 0 && p2 > p1) {
                    val w = line.substring(p1 + 1, p2)
                    if (w.length == 1 || multiWords < 120_000) {
                        val py = line.substring(0, p1)
                        val sc = line.substring(p2 + 1).toFloatOrNull() ?: -10f
                        val list = zhLex.getOrPut(py) { ArrayList(4) }
                        if (list.size < 14) {
                            list.add(w to sc)
                            zhEntries++
                            if (w.length > 1) multiWords++
                        }
                        indexPrefix(prefixes, py, w, sc)
                    }
                }
                true
            }
            readLines(context, "tinyime/bigram_zh.tsv", "Bigram", errs) { line ->
                if (bgEntries >= 80_000) return@readLines false
                val p1 = line.indexOf('\t')
                val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                if (p1 > 0 && p2 > p1) {
                    val key = line.substring(0, p1) + "\u0000" + line.substring(p1 + 1, p2)
                    bigramMap[key] = line.substring(p2 + 1).toFloatOrNull() ?: -3.0f
                    bgEntries++
                }
                true
            }
            readLines(context, "tinyime/lexicon_en.tsv", "EnLex", errs) { line ->
                if (enEntries >= 30_000) return@readLines false
                val tab = line.indexOf('\t')
                if (tab > 1) {
                    val w = line.substring(0, tab)
                    val sc = line.substring(tab + 1).toFloatOrNull() ?: 1.0f
                    enExact[w] = sc
                    val list = enBuckets.getOrPut(w.substring(0, 2)) { ArrayList(32) }
                    if (list.size < 250) list.add(w to sc)
                    enEntries++
                }
                true
            }
        }

        TinyLog.i("Decoder", "Assets read in ${elapsedMs}ms | zh=$zhEntries, bg=$bgEntries, en=$enEntries")
        return if (zhEntries > 0) {
            LexiconLoadResult(
                LexiconData(zhLex, prefixes, bigramMap, enBuckets, enExact, zhEntries, bgEntries, enEntries),
                loaded = true,
                error = errs.joinToString(" | ")
            )
        } else {
            val msg = errs.joinToString(" | ").ifEmpty { "ZH lexicon returned 0 rows" }
            TinyLog.w("Decoder", "Fallback lexicon active: $msg")
            LexiconLoadResult(buildFallbackData(), loaded = false, error = msg)
        }
    }

    private inline fun readLines(
        context: Context,
        basePath: String,
        label: String,
        errs: MutableList<String>,
        onLine: (String) -> Boolean
    ) {
        runCatching {
            val opened = AssetStreamHelper.openTextAsset(context, basePath)
            var count = 0
            opened.reader.use { reader ->
                var line: String? = reader.readLine()
                while (line != null) {
                    if (!onLine(line)) break
                    count++
                    line = reader.readLine()
                }
            }
            TinyLog.i("Decoder", "$label loaded ($count lines) from ${opened.path}")
        }.onFailure { err ->
            errs.add("$label: ${err.javaClass.simpleName}: ${err.message}")
            TinyLog.e("Decoder", "Failed $label ($basePath)", err)
        }
    }

    fun buildFallbackData(): LexiconData {
        val zh = HashMap<String, MutableList<Pair<String, Float>>>(16)
        val prefixes = HashMap<String, MutableList<Triple<String, String, Float>>>(16)
        listOf(
            "ni" to ("你" to -2.0f), "hao" to ("好" to -2.0f), "nihao" to ("你好" to -1.5f),
            "wo" to ("我" to -2.0f), "men" to ("们" to -2.5f), "women" to ("我们" to -1.8f),
            "zai" to ("在" to -2.2f), "ganma" to ("干嘛" to -2.2f), "nizaiganma" to ("你在干嘛" to -1.2f)
        ).forEach { (py, item) ->
            zh.getOrPut(py) { ArrayList(2) }.add(item)
            indexPrefix(prefixes, py, item.first, item.second)
        }
        val enB = HashMap<String, MutableList<Pair<String, Float>>>(8)
        val enE = HashMap<String, Float>(8)
        listOf("hello" to 5.5f, "wechat" to 5.0f, "ok" to 5.8f, "thanks" to 5.1f, "tomorrow" to 4.9f)
            .forEach { (w, sc) ->
                enE[w] = sc
                enB.getOrPut(w.substring(0, 2)) { ArrayList(2) }.add(w to sc)
            }
        return LexiconData(zh, prefixes, emptyMap(), enB, enE, zh.size, 0, enE.size)
    }

    private fun indexPrefix(
        prefixes: HashMap<String, MutableList<Triple<String, String, Float>>>,
        py: String,
        word: String,
        sc: Float
    ) {
        if (py.isEmpty()) return
        val b1 = prefixes.getOrPut(py.substring(0, 1)) { ArrayList(24) }
        if (b1.size < 24 && b1.none { it.second == word }) b1.add(Triple(py, word, sc))
        if (py.length >= 2) {
            val b2 = prefixes.getOrPut(py.substring(0, 2)) { ArrayList(32) }
            if (b2.size < 64 && b2.none { it.second == word }) b2.add(Triple(py, word, sc))
        }
        if (py.length >= 3) {
            val b3 = prefixes.getOrPut(py.substring(0, 3)) { ArrayList(16) }
            if (b3.size < 32 && b3.none { it.second == word }) b3.add(Triple(py, word, sc))
        }
    }
}
