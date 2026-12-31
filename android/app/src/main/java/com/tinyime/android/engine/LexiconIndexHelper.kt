package com.tinyime.android.engine

import android.content.Context

/**
 * Helper loaders & sorted indexers for V3 Unihan polyphones, proper nouns,
 * colloquial bigrams, progressive prefix index, and abbreviations.
 */
internal object LexiconIndexHelper {

    private val singleCharPatches = listOf(
        "bo" to "柏", "ni" to "妮", "si" to "思", "bang" to "邦", "bu" to "布",
        "shi" to "什", "bi" to "秘", "piao" to "朴", "zeng" to "曾", "shan" to "单",
        "zha" to "查", "xie" to "解", "ou" to "区", "qiu" to "仇", "zang" to "藏",
        "en" to "嗯", "o" to "哦", "wa" to "哇", "sha" to "啥", "zan" to "咱",
        "ei" to "诶", "ma" to "嘛", "da" to "哒", "miao" to "喵", "za" to "咋",
        "bei" to "呗", "na" to "呐", "ai" to "唉", "hei" to "嘿", "ha" to "哈",
        "yo" to "哟", "ya" to "呀"
    )

    fun loadSingleCharCalib(
        context: Context,
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        singleChars: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>
    ): Int {
        var loaded = 0
        val dirtyKeys = HashSet<String>(512)
        runCatching {
            context.assets.open("dict/single_char_calib.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val py = line.substring(0, p1); val ch = line.substring(p1 + 1, p2)
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: continue
                    val sList = singleChars.getOrPut(py) { ArrayList(16) }
                    val sIdx = sList.indexOfFirst { it.first == ch }
                    if (sIdx >= 0) {
                        if (sc > sList[sIdx].second) sList[sIdx] = ch to sc
                    } else if (sList.size < 420) {
                        sList.add(ch to sc)
                    } else if (sc > sList.last().second) {
                        sList[sList.lastIndex] = ch to sc
                    }
                    val zList = zhLex.getOrPut(py) { ArrayList(8) }
                    val zIdx = zList.indexOfFirst { it.first == ch }
                    if (zIdx >= 0) {
                        if (sc > zList[zIdx].second) zList[zIdx] = ch to sc
                    } else if (zList.size < 28) {
                        zList.add(ch to sc)
                    } else if (sc > zList.last().second) {
                        zList[zList.lastIndex] = ch to sc
                    }
                    dirtyKeys.add(py)
                    indexFuzzy(fuzzyZh, py, ch, sc, resort = false)
                    loaded++
                }
            }
        }
        val dirtyFuzzy = HashSet<String>(dirtyKeys.size)
        for (py in dirtyKeys) {
            singleChars[py]?.sortByDescending { it.second }
            zhLex[py]?.sortByDescending { it.second }
            val norm = FuzzyPinyinMatcher.normalizeFuzzyKey(py)
            if (norm != py) dirtyFuzzy.add(norm)
        }
        for (fk in dirtyFuzzy) fuzzyZh[fk]?.sortByDescending { it.second }
        return loaded
    }

    fun loadPolyphoneChars(
        context: Context,
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        singleChars: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>
    ): Int {
        var added = 0
        runCatching {
            context.assets.open("dict/polyphone_chars.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val py = line.substring(0, p1); val ch = line.substring(p1 + 1, p2)
                    val isPoly = line.substring(p2 + 1) == "1"
                    val sc = if (isPoly) -9.8f else -11.2f
                    val sList = singleChars.getOrPut(py) { ArrayList(16) }
                    if (sList.size < 420 && sList.none { it.first == ch }) { sList.add(ch to sc); added++ }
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

    fun loadProperNounsAndPhrases(
        context: Context,
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>,
        abbrLex: HashMap<String, MutableList<Pair<String, Float>>>,
        prefixes: HashMap<String, MutableList<PrefixEntry>>
    ): Int {
        var added = 0
        runCatching {
            context.assets.open("dict/proper_nouns_polyphones.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val py = line.substring(0, p1); val w = line.substring(p1 + 1, p2)
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: -6.0f
                    val zList = zhLex.getOrPut(py) { ArrayList(8) }
                    val existing = zList.indexOfFirst { it.first == w }
                    if (existing >= 0) {
                        if (sc > zList[existing].second) zList[existing] = w to sc
                    } else if (zList.size < 32) {
                        zList.add(w to sc); added++
                    } else if (sc > zList.last().second) {
                        zList[zList.lastIndex] = w to sc
                    }
                    zList.sortByDescending { it.second }
                    indexFuzzy(fuzzyZh, py, w, sc, resort = true)
                    if (w.length in 2..6) indexAbbr(abbrLex, py, w, sc, resort = true)
                    if (py.length >= 3) indexPrefix(prefixes, py, w, sc, resort = true)
                }
            }
        }
        return added
    }

    fun mergeColloquialBigrams(
        context: Context,
        bigramMap: HashMap<String, Float>,
        bigramHeads: HashSet<String>,
        rawNextWords: HashMap<String, MutableList<String>>,
        nextWordsMap: HashMap<String, List<String>>
    ): Int {
        var added = 0
        val colNext = HashMap<String, MutableList<String>>(256)
        runCatching {
            context.assets.open("dict/colloquial_bigrams.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val p1 = line.indexOf('\t'); val p2 = if (p1 > 0) line.indexOf('\t', p1 + 1) else -1
                    if (p1 <= 0 || p2 <= p1) continue
                    val w1 = line.substring(0, p1); val w2 = line.substring(p1 + 1, p2)
                    val sc = line.substring(p2 + 1).toFloatOrNull() ?: -1.0f
                    val key = "$w1\u0000$w2"
                    val prev = bigramMap[key]
                    if (prev == null || sc > prev) {
                        if (prev == null) added++
                        bigramMap[key] = sc
                    }
                    bigramHeads.add(w1)
                    val cn = colNext.getOrPut(w1) { ArrayList(4) }
                    if (!cn.contains(w2)) cn.add(w2)
                }
            }
        }
        rawNextWords.forEach { (k, list) -> nextWordsMap[k] = list }
        colNext.forEach { (k, colList) ->
            val merged = ArrayList<String>(8)
            merged.addAll(colList.take(8))
            for (w in rawNextWords[k].orEmpty()) {
                if (merged.size >= 8) break
                if (!merged.contains(w)) merged.add(w)
            }
            nextWordsMap[k] = merged
        }
        return added
    }

    fun indexFuzzy(dst: HashMap<String, MutableList<Pair<String, Float>>>, py: String, w: String, sc: Float, resort: Boolean = false) {
        val norm = FuzzyPinyinMatcher.normalizeFuzzyKey(py)
        if (norm == py) return
        val list = dst.getOrPut(norm) { ArrayList(6) }
        val idx = list.indexOfFirst { it.first == w }
        if (idx >= 0) { if (sc > list[idx].second) list[idx] = w to sc }
        else if (list.size < 18) list.add(w to sc)
        else if (resort && sc > list.last().second) list[list.lastIndex] = w to sc
        if (resort) list.sortByDescending { it.second }
    }

    fun indexAbbr(dst: HashMap<String, MutableList<Pair<String, Float>>>, py: String, w: String, sc: Float, resort: Boolean = false) {
        val abbr = FuzzyPinyinMatcher.extractInitials(py, w.length) ?: return
        val list = dst.getOrPut(abbr) { ArrayList(6) }
        val idx = list.indexOfFirst { it.first == w }
        if (idx >= 0) { if (sc > list[idx].second) list[idx] = w to sc }
        else if (list.size < 24) list.add(w to sc)
        else if (resort && sc > list.last().second) list[list.lastIndex] = w to sc
        if (resort) list.sortByDescending { it.second }
    }

    fun indexPrefix(prefixes: HashMap<String, MutableList<PrefixEntry>>, py: String, w: String, sc: Float, resort: Boolean = false) {
        val sylCnt = if (w.endsWith("儿") && w.length >= 2) w.length - 1 else w.length
        for (plen in 2..minOf(7, py.length - 1)) {
            if (py.length - plen > 4) continue
            val list = prefixes.getOrPut(py.substring(0, plen)) { ArrayList(6) }
            val idx = list.indexOfFirst { it.fullPy == py && it.word == w }
            if (idx >= 0) { if (sc > list[idx].score) list[idx] = PrefixEntry(py, w, sc, sylCnt) }
            else if (list.size < 16) list.add(PrefixEntry(py, w, sc, sylCnt))
            else if (resort && sc > list.last().score) list[list.lastIndex] = PrefixEntry(py, w, sc, sylCnt)
            if (resort) list.sortByDescending { it.score }
        }
    }

    fun applySinglePatches(
        zhLex: HashMap<String, MutableList<Pair<String, Float>>>,
        singleChars: HashMap<String, MutableList<Pair<String, Float>>>,
        fuzzyZh: HashMap<String, MutableList<Pair<String, Float>>>
    ) {
        for ((py, ch) in singleCharPatches) {
            val sList = singleChars.getOrPut(py) { ArrayList(8) }
            if (sList.none { it.first == ch }) { sList.add(ch to -9.5f); sList.sortByDescending { it.second } }
            val zList = zhLex.getOrPut(py) { ArrayList(4) }
            if (zList.size < 24 && zList.none { it.first == ch }) { zList.add(ch to -9.5f); zList.sortByDescending { it.second } }
            indexFuzzy(fuzzyZh, py, ch, -9.5f)
        }
    }
}
