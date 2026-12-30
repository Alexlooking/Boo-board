package com.tinyime.android.engine

import android.content.Context
import com.tinyime.android.TinyLog

/**
 * Offline emoji keyword suggester backed by Unicode CLDR zh.xml + curated WeChat triggers.
 */
class EmojiSuggester {
    private val keywordMap = HashMap<String, List<String>>(6144)

    @Volatile
    var isLoaded: Boolean = false
        private set

    @Volatile
    var entryCount: Int = 0
        private set

    fun loadFromAssets(context: Context) {
        val loaded = HashMap<String, List<String>>(6144)
        runCatching {
            context.assets.open("emoji/emoji_keywords_zh.tsv").bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    if (line.isBlank()) continue
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val key = line.substring(0, tab).trim()
                    val emojis = line.substring(tab + 1).trim().split(' ').filter { it.isNotEmpty() }.take(3)
                    if (key.isNotEmpty() && emojis.isNotEmpty()) {
                        loaded[key] = emojis
                    }
                }
            }
        }.onFailure { err ->
            TinyLog.w("EmojiSuggest", "Skipped keyword load: ${err.javaClass.simpleName}: ${err.message}")
        }
        if (loaded.isNotEmpty()) {
            keywordMap.clear()
            keywordMap.putAll(loaded)
            entryCount = keywordMap.size
            isLoaded = true
            TinyLog.i("EmojiSuggest", "Loaded $entryCount emoji keyword mappings")
        }
    }

    fun suggest(
        rawPinyin: String,
        candidates: List<CandidateItem>,
        isSecure: Boolean,
        mode: InputLangMode
    ): List<CandidateItem> {
        if (isSecure || !isLoaded || rawPinyin.isEmpty() || rawPinyin.length > 16) return emptyList()
        val lower = rawPinyin.lowercase()
        val out = ArrayList<CandidateItem>(2)
        val seen = HashSet<String>(4)

        fun addEmojis(list: List<String>?) {
            if (list == null) return
            for (em in list) {
                if (seen.add(em)) {
                    out.add(CandidateItem(em, em, 15f, rawPinyin.length, isEmoji = true))
                    if (out.size >= 2) return
                }
            }
        }

        if (mode == InputLangMode.EN) {
            addEmojis(keywordMap[lower])
            return out
        }

        val directPy = keywordMap[lower]
        val primary = candidates.firstOrNull { !it.isCloud && !it.isEmoji }
        if (primary != null && primary.canonical.length >= 5) {
            addEmojis(directPy)
            return out
        }

        var checked = 0
        for (cand in candidates) {
            if (cand.isCloud || cand.isEmoji) continue
            if (cand.consumedLen == rawPinyin.length && cand.canonical.length in 1..4) {
                addEmojis(keywordMap[cand.canonical])
                if (out.size >= 2) return out
                if (++checked >= 3) break
            }
        }
        if (out.size < 2) addEmojis(directPy)
        return out
    }
}
