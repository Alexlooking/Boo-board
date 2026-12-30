package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog
import kotlin.system.measureTimeMillis

internal class LexiconData(
    val zhLexicon: Map<String, List<Pair<String, Float>>>,
    val singleCharLexicon: Map<String, List<Pair<String, Float>>>,
    val fuzzyZhLexicon: Map<String, List<Pair<String, Float>>>,
    val abbrLexicon: Map<String, List<Pair<String, Float>>>,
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
 * Loads compressed V2 ZH lexicon, full Unicode Unihan polyphone readings,
 * curated proper nouns, fuzzy/initials indexes, Bigram, and EN lexicon.
 */
internal object LexiconLoader {

    private val singleCharPatches = listOf(
        "bo" to "柏", "ni" to "妮", "si" to "思", "bang" to "邦", "bu" to "布",
        "shi" to "什", "bi" to "秘", "piao" to "朴", "zeng" to "曾", "shan" to "单",
        "zha" to "查", "xie" to "解", "ou" to "区", "qiu" to "仇", "zang" to "藏",
        "en" to "嗯", "o" to "哦", "wa" to "哇", "sha" to "啥", "zan" to "咱",
        "ei" to "诶", "ma" to "嘛", "da" to "哒", "miao" to "喵", "za" to "咋",
        "bei" to "呗", "na" to "呐", "ai" to "唉", "hei" to "嘿", "ha" to "哈",
        "yo" to "哟", "ya" to "呀"
    )

    fun loadFromAssets(context: Context): LexiconLoadResult {
        val zhLex = HashMap<String, MutableList<Pair<String, Float>>>(40960)
        val singleChars = HashMap<String, MutableList<Pair<String, Float>>>(512)
        val fuzzyZh = HashMap<String, MutableList<Pair<String, Float>>>(40960)
        val abbrLex = HashMap<String, MutableList<Pair<String, Float>>>(20480)
        val prefixes = HashMap<String, MutableList<Triple<String, String, Float>>>(4096)
        val bigramMap = HashMap<String, Float>(98304)
        val enBuckets = HashMap<String, MutableList<Pair<String, Float>>>(1024)
        val enExact = HashMap<String, Float>(32768)
        val errs = ArrayList<String>(3)
        var zhEntries = 0; var bgEntries = 0; var enEntries = 0; var polyAdded = 0; var properAdded = 0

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
                        indexFuzzy(fuzzyZh, py, w, sc); indexPrefix(prefixes, py, w, sc)
                    } else if (multiWords < multiCap) {
                        val zList = zhLex.getOrPut(py) { ArrayList(6) }
                        if (zList.size < 24) { zList.add(w to sc); zhEntries++; multiWords++ }
                        if (multiWords <= 80_000) indexFuzzy(fuzzyZh, py, w, sc)
                        if (multiWords <= 60_000 && w.length in 2..6) indexAbbr(abbrLex, py, w, sc)
                        indexPrefix(prefixes, py, w, sc)
                    }
                }
                true
            }
            applySinglePatches(zhLex, singleChars, fuzzyZh)
            polyAdded = loadPolyphoneChars(context, zhLex, singleChars, fuzzyZh)
            properAdded = loadProperNounsAndPhrases(context, zhLex, fuzzyZh, abbrLex, prefixes)
            zhEntries += properAdded
            readLines(context, "tinyime/bigram_zh.tsv", "Bigram", errs) { line ->
                if (bgEntries >= 80_000) return@readLines false
                val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                if (p1 > 0 && p2 > p1) {
                    bigramMap[line.substring(0, p1) + "\u0000" + line.substring(p1 + 1, p2)] =
                        line.substring(p2 + 1).toFloatOrNull() ?: -3.0f
                    bgEntries++
                }
                true
            }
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
        TinyLog.i(
            "Decoder",
            "Assets read in ${elapsedMs}ms | zh=$zhEntries, poly=$polyAdded, proper=$properAdded, fuzzy=${fuzzyZh.size}, abbr=${abbrLex.size}, bg=$bgEntries"
        )
        return if (zhEntries > 0) {
            LexiconLoadResult(
                LexiconData(zhLex, singleChars, fuzzyZh, abbrLex, prefixes, bigramMap, enBuckets, enExact, zhEntries, bgEntries, enEntries),
                loaded = true, error = errs.joinToString(" | ")
            )
        } else {
            val msg = errs.joinToString(" | ").ifEmpty { "ZH lexicon returned 0 rows" }
            TinyLog.w("Decoder", "Fallback lexicon active: $msg")
            LexiconLoadResult(buildFallbackData(), loaded = false, error = msg)
        }
    }

    private fun loadPolyphoneChars(
        context: Context,
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        singleChars: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>
    ): Int {
        var added = 0
        runCatching {
            context.assets.open("dict/polyphone_chars.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t')
                    val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val py = line.substring(0, p1); val ch = line.substring(p1 + 1, p2)
                    val isPoly = line.substring(p2 + 1) == "1"
                    val sc = if (isPoly) -9.8f else -11.2f
                    val sList = singleChars.getOrPut(py) { ArrayList(16) }
                    if (sList.size < 420 && sList.none { it.first == ch }) {
                        sList.add(ch to sc)
                        added++
                    }
                    if (isPoly) {
                        val zList = zhLex.getOrPut(py) { ArrayList(8) }
                        if (zList.size < 32 && zList.none { it.first == ch }) zList.add(ch to sc)
                        indexFuzzy(fuzzyZh, py, ch, sc)
                    }
                }
            }
        }
        return added
    }

    private fun loadProperNounsAndPhrases(
        context: Context,
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>,
        abbrLex: HashMap<String, MutableList<Pair<String, Float>>>,
        prefixes: HashMap<String, MutableList<Triple<String, String, Float>>>
    ): Int {
        var added = 0
        runCatching {
            context.assets.open("dict/proper_nouns_polyphones.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t')
                    val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val py = line.substring(0, p1); val w = line.substring(p1 + 1, p2)
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: -6.0f
                    val zList = zhLex.getOrPut(py) { ArrayList(8) }
                    val existing = zList.indexOfFirst { it.first == w }
                    if (existing >= 0) {
                        if (sc > zList[existing].second) { zList[existing] = w to sc; zList.sortByDescending { it.second } }
                    } else {
                        if (zList.size < 32) { zList.add(w to sc); added++ }
                        else if (sc > zList.last().second) { zList[zList.lastIndex] = w to sc }
                        zList.sortByDescending { it.second }
                    }
                    indexFuzzy(fuzzyZh, py, w, sc); indexAbbr(abbrLex, py, w, sc); indexPrefix(prefixes, py, w, sc)
                }
            }
        }
        return added
    }

    private fun indexFuzzy(dst: HashMap<String, MutableList<Pair<String, Float>>>, py: String, w: String, sc: Float) {
        val norm = FuzzyPinyinMatcher.normalizeFuzzyKey(py)
        if (norm != py) {
            val list = dst.getOrPut(norm) { ArrayList(6) }
            if (list.size < 18 && list.none { it.first == w }) list.add(w to sc)
        }
    }

    private fun indexAbbr(dst: HashMap<String, MutableList<Pair<String, Float>>>, py: String, w: String, sc: Float) {
        val abbr = FuzzyPinyinMatcher.extractInitials(py, w.length) ?: return
        val list = dst.getOrPut(abbr) { ArrayList(6) }
        if (list.size < 16 && list.none { it.first == w }) list.add(w to sc)
    }

    private fun applySinglePatches(
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        singleChars: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>
    ) {
        for ((py, ch) in singleCharPatches) {
            val sList = singleChars.getOrPut(py) { ArrayList(8) }
            if (sList.none { it.first == ch }) {
                sList.add(ch to -9.5f)
                sList.sortByDescending { it.second }
            }
            val zList = zhLex.getOrPut(py) { ArrayList(4) }
            if (zList.size < 24 && zList.none { it.first == ch }) {
                zList.add(ch to -9.5f)
                zList.sortByDescending { it.second }
            }
            indexFuzzy(fuzzyZh, py, ch, -9.5f)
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
        val zh = HashMap<String, MutableList<Pair<String, Float>>>(32)
        val single = HashMap<String, MutableList<Pair<String, Float>>>(32)
        val fuzzy = HashMap<String, MutableList<Pair<String, Float>>>(16)
        val abbr = HashMap<String, MutableList<Pair<String, Float>>>(16)
        val prefixes = HashMap<String, MutableList<Triple<String, String, Float>>>(32)
        listOf(
            "ni" to ("你" to -2.0f), "hao" to ("好" to -2.0f), "nihao" to ("你好" to -1.5f),
            "wo" to ("我" to -2.0f), "men" to ("们" to -2.5f), "women" to ("我们" to -1.8f),
            "zai" to ("在" to -2.2f), "ganma" to ("干嘛" to -2.2f), "nizaiganma" to ("你在干嘛" to -1.2f)
        ).forEach { (py, item) ->
            zh.getOrPut(py) { ArrayList(2) }.add(item)
            if (item.first.length == 1) single.getOrPut(py) { ArrayList(2) }.add(item) else indexAbbr(abbr, py, item.first, item.second)
            indexFuzzy(fuzzy, py, item.first, item.second); indexPrefix(prefixes, py, item.first, item.second)
        }
        applySinglePatches(zh, single, fuzzy)
        val enB = HashMap<String, MutableList<Pair<String, Float>>>(8); val enE = HashMap<String, Float>(8)
        listOf("hello" to 5.5f, "wechat" to 5.0f, "ok" to 5.8f, "thanks" to 5.1f, "tomorrow" to 4.9f)
            .forEach { (w, sc) -> enE[w] = sc; enB.getOrPut(w.substring(0, 2)) { ArrayList(2) }.add(w to sc) }
        return LexiconData(zh, single, fuzzy, abbr, prefixes, emptyMap(), enB, enE, zh.size, 0, enE.size)
    }

    private fun indexPrefix(prefixes: HashMap<String, MutableList<Triple<String, String, Float>>>, py: String, word: String, sc: Float) {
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
