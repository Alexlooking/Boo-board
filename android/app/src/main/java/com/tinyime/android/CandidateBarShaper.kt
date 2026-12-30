package com.tinyime.android

import androidx.recyclerview.widget.GridLayoutManager
import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.ui.CandidateAdapter

/**
 * Shapes candidate strip and expanded grid to guarantee:
 * 1) Cloud results hold up to 1-2 visible slots right behind Slot 0;
 * 2) Contextual emojis sit inline right in the first visible bar;
 * 3) Long phrases (>=5 chars) appear only at Slot 0, followed by short prefixes + single chars.
 */
object CandidateBarShaper {

    fun shapeStrip(
        rawItems: List<CandidateItem>,
        rawPinyin: String,
        emojis: List<CandidateItem>
    ): List<CandidateItem> {
        if (rawItems.isEmpty()) return emptyList()
        val primary = rawItems.firstOrNull { !it.isCloud && !it.isEmoji } ?: rawItems[0]
        val isLongMode = isLongPhraseMode(primary, rawPinyin)

        val seen = HashSet<String>(rawItems.size + 4)
        val out = ArrayList<CandidateItem>(rawItems.size + 2)
        if (seen.add(primary.canonical)) out.add(primary)

        var cloudAdded = 0
        for (c in rawItems) {
            if (c.isCloud && seen.add(c.canonical)) {
                out.add(c)
                if (++cloudAdded >= 2) break
            }
        }

        if (isLongMode) {
            val shortHeads = collectShortPrefixes(rawItems, rawPinyin.length, seen)
            val singles = collectSingles(rawItems, rawPinyin.length, seen)
            shortHeads.firstOrNull()?.let { if (seen.add(it.canonical)) out.add(it) }
            singles.firstOrNull()?.let { if (seen.add(it.canonical)) out.add(it) }
            for (c in shortHeads) if (seen.add(c.canonical)) out.add(c)
            for (c in singles) if (seen.add(c.canonical)) out.add(c)
            return out
        }

        var emojiAdded = 0
        for (em in emojis) {
            if (seen.add(em.canonical)) {
                out.add(em)
                if (++emojiAdded >= 2) break
            }
        }
        for (c in rawItems) {
            if (seen.add(c.canonical)) out.add(c)
        }
        return out
    }

    fun shapeGrid(
        rawItems: List<CandidateItem>,
        rawPinyin: String,
        emojis: List<CandidateItem>,
        singleCharOnly: Boolean
    ): List<CandidateItem> {
        if (singleCharOnly) return rawItems.filter { !it.isEmoji && it.canonical.length == 1 }
        if (rawItems.isEmpty()) return emptyList()
        val primary = rawItems.firstOrNull { !it.isCloud && !it.isEmoji } ?: rawItems[0]
        if (!isLongPhraseMode(primary, rawPinyin)) return shapeStrip(rawItems, rawPinyin, emojis)

        val seen = HashSet<String>(rawItems.size + 4)
        seen.add(primary.canonical)
        val out = ArrayList<CandidateItem>(rawItems.size)
        var cloudAdded = 0
        for (c in rawItems) {
            if (c.isCloud && seen.add(c.canonical)) {
                out.add(c)
                if (++cloudAdded >= 2) break
            }
        }
        val shortHeads = collectShortPrefixes(rawItems, rawPinyin.length, seen)
        val singles = collectSingles(rawItems, rawPinyin.length, seen)
        var si = 0; var ci = 0
        while (si < shortHeads.size || ci < singles.size) {
            if (ci < singles.size) singles[ci++].let { if (seen.add(it.canonical)) out.add(it) }
            if (si < shortHeads.size) shortHeads[si++].let { if (seen.add(it.canonical)) out.add(it) }
            if (ci < singles.size) singles[ci++].let { if (seen.add(it.canonical)) out.add(it) }
        }
        return out
    }

    private fun isLongPhraseMode(primary: CandidateItem, rawPinyin: String): Boolean =
        rawPinyin.length >= 10 && primary.consumedLen == rawPinyin.length && primary.canonical.length >= 5

    private fun collectShortPrefixes(
        rawItems: List<CandidateItem>,
        rawLen: Int,
        seen: Set<String>
    ): List<CandidateItem> = rawItems.filter {
        !it.isCloud && !it.isEmoji && it.consumedLen in 1 until rawLen &&
            it.canonical.length in 2..4 && !seen.contains(it.canonical)
    }.sortedWith(compareBy<CandidateItem> { it.canonical.length }.thenByDescending { it.statScore })

    private fun collectSingles(
        rawItems: List<CandidateItem>,
        rawLen: Int,
        seen: Set<String>
    ): List<CandidateItem> = rawItems.filter {
        !it.isCloud && !it.isEmoji && it.consumedLen in 1 until rawLen &&
            it.canonical.length == 1 && !seen.contains(it.canonical)
    }

    fun createSpanLookup(adapter: CandidateAdapter): GridLayoutManager.SpanSizeLookup =
        object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                val item = adapter.itemAt(position) ?: return 1
                val len = item.display.length + if (item.isCloud) 2 else 0
                return when {
                    len >= 9 -> 5
                    len >= 6 -> 3
                    len >= 4 -> 2
                    else -> 1
                }
            }
        }
}
