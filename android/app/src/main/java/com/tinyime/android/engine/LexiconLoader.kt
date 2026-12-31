package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog
import kotlin.system.measureTimeMillis

internal data class PrefixEntry(val fullPy: String, val word: String, val score: Float, val sylCount: Int)

internal class LexiconData(
    val zhLexicon: Map<String, List<Pair<String, Float>>>,
    val singleCharLexicon: Map<String, List<Pair<String, Float>>>,
    val fuzzyZhLexicon: Map<String, List<Pair<String, Float>>>,
    val abbrLexicon: Map<String, List<Pair<String, Float>>>,
    val prefixIndex: Map<String, List<PrefixEntry>>,
    val bigrams: Map<String, Float>,
    val bigramHeads: Set<String>,
    val nextWordsMap: Map<String, List<String>>,
    val enBuckets: Map<String, List<Pair<String, Float>>>,
    val enExact: Map<String, Float>,
    val knownMultiWords: Set<String>,
    val zhEntryCount: Int,
    val bigramCount: Int,
    val enEntryCount: Int
)

internal data class LexiconLoadResult(val data: LexiconData, val loaded: Boolean, val error: String)

/**
 * Loads compressed V3 L1 ZH lexicon, Unihan polyphones, proper nouns/colloquial overrides,
 * progressive prefix/abbr indexes, filtered Bigram + colloquial bigrams, and EN lexicon.
 */
internal object LexiconLoader {

    fun loadFromAssets(context: Context): LexiconLoadResult {
        val zhLex = HashMap<String, MutableList<Pair<String, Float>>>(40960)
        val singleChars = HashMap<String, MutableList<Pair<String, Float>>>(512)
        val fuzzyZh = HashMap<String, MutableList<Pair<String, Float>>>(40960)
        val abbrLex = HashMap<String, MutableList<Pair<String, Float>>>(20480)
        val prefixes = HashMap<String, MutableList<PrefixEntry>>(32768)
        val bigramMap = HashMap<String, Float>(131072)
        val bigramHeads = HashSet<String>(40960)
        val rawNextWords = HashMap<String, MutableList<String>>(24576)
        val nextWordsMap = HashMap<String, List<String>>(24576)
        val enBuckets = HashMap<String, MutableList<Pair<String, Float>>>(1024)
        val enExact = HashMap<String, Float>(32768)
        val knownMulti = HashSet<String>(40960)
        val errs = ArrayList<String>(3)
        var zhEntries = 0; var bgEntries = 0; var enEntries = 0; var calibChars = 0; var polyAdded = 0; var properAdded = 0

        val elapsedMs = measureTimeMillis {
            val hasExtDb = AssetStreamHelper.listTinyImeAssets(context).any { it.startsWith("ext_lexicon.db") }
            val multiCap = if (hasExtDb) 165_000 else 210_000
            var multiWords = 0
            readLines(context, "tinyime/lexicon_zh_clean.tsv", "ZhLex", errs) { line ->
                val p1 = line.indexOf('\t')
                val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                if (p1 > 0 && p2 > p1) {
                    val py = line.substring(0, p1); val w = line.substring(p1 + 1, p2)
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: -10f
                    if (w.length == 1) {
                        val sList = singleChars.getOrPut(py) { ArrayList(16) }
                        if (sList.size < 400) { sList.add(w to sc); zhEntries++ }
                        val zList = zhLex.getOrPut(py) { ArrayList(6) }
                        if (zList.size < 24) zList.add(w to sc)
                        LexiconIndexHelper.indexFuzzy(fuzzyZh, py, w, sc)
                    } else if (multiWords < multiCap) {
                        val zList = zhLex.getOrPut(py) { ArrayList(6) }
                        if (zList.size < 24) { zList.add(w to sc); zhEntries++; multiWords++ }
                        if (sc >= -7.2f) knownMulti.add(w)
                        if (multiWords <= 80_000) LexiconIndexHelper.indexFuzzy(fuzzyZh, py, w, sc)
                        if (multiWords <= 85_000 && w.length in 2..6) LexiconIndexHelper.indexAbbr(abbrLex, py, w, sc)
                        if (multiWords <= 75_000 && py.length >= 3) LexiconIndexHelper.indexPrefix(prefixes, py, w, sc)
                    }
                }
                true
            }
            calibChars = LexiconIndexHelper.loadSingleCharCalib(context, zhLex, singleChars, fuzzyZh)
            LexiconIndexHelper.applySinglePatches(zhLex, singleChars, fuzzyZh)
            polyAdded = LexiconIndexHelper.loadPolyphoneChars(context, zhLex, singleChars, fuzzyZh)
            properAdded = LexiconIndexHelper.loadProperNounsAndPhrases(context, zhLex, fuzzyZh, abbrLex, prefixes)
            zhEntries += properAdded

            var scanned = 0
            readLines(context, "tinyime/bigram_zh.tsv", "Bigram", errs) { line ->
                if (scanned >= 150_000 || bgEntries >= 105_000) return@readLines false
                scanned++
                val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                if (p1 > 0 && p2 > p1) {
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: -9.0f
                    if (sc > -8.2f) {
                        val w1 = line.substring(0, p1); val w2 = line.substring(p1 + 1, p2)
                        bigramMap["$w1\u0000$w2"] = sc
                        bigramHeads.add(w1)
                        if (w2.length >= 2 && w2 != w1) {
                            val nw = rawNextWords.getOrPut(w1) { ArrayList(4) }
                            if (nw.size < 8 && !nw.contains(w2)) nw.add(w2)
                        }
                        bgEntries++
                    }
                }
                true
            }
            bgEntries += LexiconIndexHelper.mergeColloquialBigrams(context, bigramMap, bigramHeads, rawNextWords, nextWordsMap)

            readLines(context, "tinyime/lexicon_en.tsv", "EnLex", errs) { line ->
                if (enEntries >= 30_000) return@readLines false
                val tab = line.indexOf('\t')
                if (tab > 1) {
                    val w = line.substring(0, tab); val sc = line.substring(tab + 1).toFloatOrNull() ?: 1.0f
                    enExact[w] = sc
                    val list = enBuckets.getOrPut(w.substring(0, 2)) { ArrayList(32) }
                    if (list.size < 250) list.add(w to sc)
                    enEntries++
                }
                true
            }
        }
        TinyLog.i("Decoder", "Assets ${elapsedMs}ms | zh=$zhEntries, calib=$calibChars, poly=$polyAdded, proper=$properAdded, prefix=${prefixes.size}, bg=$bgEntries")
        return if (zhEntries > 0) {
            LexiconLoadResult(
                LexiconData(zhLex, singleChars, fuzzyZh, abbrLex, prefixes, bigramMap, bigramHeads, nextWordsMap, enBuckets, enExact, knownMulti, zhEntries, bgEntries, enEntries),
                loaded = true, error = errs.joinToString(" | ")
            )
        } else {
            val msg = errs.joinToString(" | ").ifEmpty { "ZH lexicon returned 0 rows" }
            TinyLog.w("Decoder", "Fallback lexicon active: $msg")
            LexiconLoadResult(buildFallbackData(), loaded = false, error = msg)
        }
    }

    private inline fun readLines(context: Context, basePath: String, label: String, errs: MutableList<String>, onLine: (String) -> Boolean) {
        runCatching {
            val opened = AssetStreamHelper.openTextAsset(context, basePath)
            var count = 0
            opened.reader.use { reader ->
                var line: String? = reader.readLine()
                while (line != null && onLine(line)) { count++; line = reader.readLine() }
            }
            TinyLog.i("Decoder", "$label loaded ($count lines) from ${opened.path}")
        }.onFailure { err -> errs.add("$label: ${err.javaClass.simpleName}: ${err.message}"); TinyLog.e("Decoder", "Failed $label", err) }
    }

    fun buildFallbackData(): LexiconData {
        val zh = HashMap<String, MutableList<Pair<String, Float>>>(16)
        val single = HashMap<String, MutableList<Pair<String, Float>>>(16)
        val fuzzy = HashMap<String, MutableList<Pair<String, Float>>>(8)
        val abbr = HashMap<String, MutableList<Pair<String, Float>>>(8)
        val prefixes = HashMap<String, MutableList<PrefixEntry>>(16)
        listOf(
            "ni" to ("你" to -2.0f), "hao" to ("好" to -2.0f), "nihao" to ("你好" to -1.5f),
            "wo" to ("我" to -2.0f), "men" to ("们" to -2.5f), "women" to ("我们" to -1.8f),
            "zai" to ("在" to -2.2f), "ganma" to ("干嘛" to -2.2f), "nizaiganma" to ("你在干嘛" to -1.2f)
        ).forEach { (py, item) ->
            zh.getOrPut(py) { ArrayList(2) }.add(item)
            if (item.first.length == 1) single.getOrPut(py) { ArrayList(2) }.add(item)
            else {
                LexiconIndexHelper.indexAbbr(abbr, py, item.first, item.second)
                if (py.length >= 3) LexiconIndexHelper.indexPrefix(prefixes, py, item.first, item.second)
            }
            LexiconIndexHelper.indexFuzzy(fuzzy, py, item.first, item.second)
        }
        LexiconIndexHelper.applySinglePatches(zh, single, fuzzy)
        val enB = HashMap<String, MutableList<Pair<String, Float>>>(8); val enE = HashMap<String, Float>(8)
        listOf("hello" to 5.5f, "wechat" to 5.0f, "ok" to 5.8f, "thanks" to 5.1f, "tomorrow" to 4.9f)
            .forEach { (w, sc) -> enE[w] = sc; enB.getOrPut(w.substring(0, 2)) { ArrayList(2) }.add(w to sc) }
        return LexiconData(zh, single, fuzzy, abbr, prefixes, emptyMap(), emptySet(), emptyMap(), enB, enE, emptySet(), zh.size, 0, enE.size)
    }
}
