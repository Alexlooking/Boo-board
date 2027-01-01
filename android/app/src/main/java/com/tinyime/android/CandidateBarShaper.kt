package com.tinyime.android

import androidx.recyclerview.widget.GridLayoutManager
import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.ui.CandidateAdapter

/**
 * Shapes candidate strip and expanded grid:
 * 1) Normal mode guarantees Local #1 and Local #2 stay in Row 1, followed by at most 1 Cloud
 *    hit (2 when local full-match <= 1) and at most 1 Emoji;
 * 2) Long-phrase mode keeps only Slot 0 full-length in the strip while expanded grid puts
 *    up to 2 runner-up full phrases at top then interleaves 2 short prefixes : 1 single char.
 */
object CandidateBarShaper {

    fun shapeStrip(
        rawItems: List<CandidateItem>,
        rawPinyin: String,
        emojis: List<CandidateItem>
    ): List<CandidateItem> {
        if (rawItems.isEmpty()) return emptyList()
        if (rawPinyin.isEmpty()) return rawItems.distinctBy { it.canonical }

        val localItems = rawItems.filter { !it.isCloud && !it.isEmoji }
        val primary = localItems.firstOrNull() ?: rawItems[0]
        val isLongMode = isLongPhraseMode(primary, rawPinyin)

        val seen = HashSet<String>(rawItems.size + 4)
        val out = ArrayList<CandidateItem>(rawItems.size + 2)
        if (seen.add(primary.canonical)) out.add(primary)

        if (isLongMode) {
            var cloudAdded = 0
            for (c in rawItems) {
                if (c.isCloud && seen.add(c.canonical)) {
                    out.add(c)
                    if (++cloudAdded >= 1) break
                }
            }
            val shortHeads = collectShortPrefixes(rawItems, rawPinyin.length, seen)
            val singles = collectSingles(rawItems, rawPinyin.length, seen)
            shortHeads.firstOrNull()?.let { if (seen.add(it.canonical)) out.add(it) }
            singles.firstOrNull()?.let { if (seen.add(it.canonical)) out.add(it) }
            for (c in shortHeads) if (seen.add(c.canonical)) out.add(c)
            for (c in singles) if (seen.add(c.canonical)) out.add(c)
            return out
        }

        val pLen = primary.canonical.length
        val localFullCount = localItems.count { it.consumedLen == rawPinyin.length }
        val secondLocal = localItems.getOrNull(1)
        if (secondLocal != null && (primary.segCount < primary.canonical.length || secondLocal.consumedLen == rawPinyin.length)) {
            if (seen.add(secondLocal.canonical)) out.add(secondLocal)
        }

        if (pLen == 4 && localFullCount >= 3) {
            localItems.getOrNull(2)?.let { if (seen.add(it.canonical)) out.add(it) }
        } else if (pLen in 5..6) {
            collectShortPrefixes(rawItems, rawPinyin.length, seen).firstOrNull()?.let {
                if (seen.add(it.canonical)) out.add(it)
            }
        }

        val maxCloud = if (localFullCount <= 1) 2 else 1
        var cloudAdded = 0
        for (c in rawItems) {
            if (c.isCloud && seen.add(c.canonical)) {
                out.add(c)
                if (++cloudAdded >= maxCloud) break
            }
        }

        localItems.getOrNull(2)?.let { if (seen.add(it.canonical)) out.add(it) }
        emojis.firstOrNull()?.let { if (seen.add(it.canonical)) out.add(it) }
        for (c in rawItems) if (seen.add(c.canonical)) out.add(c)
        return out
    }

    fun shapeGrid(
        rawItems: List<CandidateItem>,
        rawPinyin: String,
        emojis: List<CandidateItem>,
        singleCharOnly: Boolean
    ): List<CandidateItem> {
        if (singleCharOnly) return rawItems.filter { !it.isEmoji && it.canonical.length == 1 }
        if (rawItems.isEmpty() || rawPinyin.isEmpty()) return emptyList()
        val primary = rawItems.firstOrNull { !it.isCloud && !it.isEmoji } ?: rawItems[0]
        if (!isLongPhraseMode(primary, rawPinyin)) return shapeStrip(rawItems, rawPinyin, emojis)

        val seen = HashSet<String>(rawItems.size + 4)
        seen.add(primary.canonical)
        val out = ArrayList<CandidateItem>(rawItems.size)
        var cloudAdded = 0
        for (c in rawItems) {
            if (c.isCloud && seen.add(c.canonical)) {
                out.add(c)
                if (++cloudAdded >= 1) break
            }
        }
        var fullAdded = 0
        for (c in rawItems) {
            if (!c.isCloud && !c.isEmoji && c.consumedLen == rawPinyin.length && seen.add(c.canonical)) {
                out.add(c)
                if (++fullAdded >= 2) break
            }
        }
        val shortHeads = collectShortPrefixes(rawItems, rawPinyin.length, seen)
        val singles = collectSingles(rawItems, rawPinyin.length, seen)
        var si = 0; var ci = 0
        while (si < shortHeads.size || ci < singles.size) {
            if (si < shortHeads.size) shortHeads[si++].let { if (seen.add(it.canonical)) out.add(it) }
            if (si < shortHeads.size) shortHeads[si++].let { if (seen.add(it.canonical)) out.add(it) }
            if (ci < singles.size) singles[ci++].let { if (seen.add(it.canonical)) out.add(it) }
        }
        return out
    }

    private fun isLongPhraseMode(primary: CandidateItem, rawPinyin: String): Boolean =
        primary.consumedLen == rawPinyin.length && (primary.canonical.length >= 7 || rawPinyin.length >= 18)

    private fun collectShortPrefixes(rawItems: List<CandidateItem>, rawLen: Int, seen: Set<String>): List<CandidateItem> =
        rawItems.filter {
            !it.isCloud && !it.isEmoji && it.consumedLen in 1 until rawLen &&
                it.canonical.length in 2..4 && !seen.contains(it.canonical)
        }.sortedWith(compareBy<CandidateItem> { it.canonical.length }.thenByDescending { it.statScore })

    private fun collectSingles(rawItems: List<CandidateItem>, rawLen: Int, seen: Set<String>): List<CandidateItem> =
        rawItems.filter {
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
