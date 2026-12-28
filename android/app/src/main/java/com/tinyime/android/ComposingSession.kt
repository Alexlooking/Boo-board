package com.tinyime.android

import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.FuzzyPinyinMatcher
import com.tinyime.android.engine.OpenCcConverter

data class CompletedCommit(
    val fullPinyin: String,
    val fullCanonical: String,
    val isMultiStep: Boolean,
    val isCloud: Boolean
)

/**
 * Manages segmented multi-step composing (e.g. "bonisi" -> pick "柏" -> remaining "nisi")
 * so users can assemble out-of-vocabulary words char-by-char and auto-learn them on commit.
 */
class ComposingSession {
    private val lockedSegments = ArrayList<Pair<String, String>>(6)
    private val remaining = StringBuilder()

    fun isEmpty(): Boolean = lockedSegments.isEmpty() && remaining.isEmpty()

    fun isNotEmpty(): Boolean = !isEmpty()

    fun hasLockedSegments(): Boolean = lockedSegments.isNotEmpty()

    fun remainingText(): String = remaining.toString()

    fun lockedCanonical(): String = buildString {
        for (seg in lockedSegments) append(seg.second)
    }

    fun fullPinyin(): String = buildString {
        for (seg in lockedSegments) append(seg.first)
        append(remaining)
    }

    fun append(text: String) {
        remaining.append(text)
    }

    fun selectCandidate(item: CandidateItem): CompletedCommit? {
        val rem = remaining.toString()
        if (rem.isEmpty()) {
            val fullPy = fullPinyin()
            val fullWord = lockedCanonical()
            clear()
            return CompletedCommit(fullPy, fullWord, isMultiStep = true, isCloud = item.isCloud)
        }
        val take = item.consumedLen.coerceIn(1, rem.length)
        val pySlice = rem.substring(0, take).lowercase()
        lockedSegments.add(pySlice to item.canonical)
        remaining.delete(0, take)
        if (remaining.isEmpty()) {
            val fullPy = fullPinyin()
            val fullWord = lockedCanonical()
            val multi = lockedSegments.size > 1
            clear()
            return CompletedCommit(fullPy, fullWord, isMultiStep = multi, isCloud = item.isCloud)
        }
        return null
    }

    fun finalizeLocked(): CompletedCommit? {
        if (lockedSegments.isEmpty()) return null
        val fullPy = fullPinyin()
        val fullWord = lockedCanonical()
        val multi = lockedSegments.size > 1
        clear()
        return CompletedCommit(fullPy, fullWord, isMultiStep = multi, isCloud = false)
    }

    fun backspace(): Boolean {
        if (remaining.isNotEmpty()) {
            remaining.deleteCharAt(remaining.length - 1)
            return true
        }
        if (lockedSegments.isNotEmpty()) {
            val last = lockedSegments.removeAt(lockedSegments.lastIndex)
            remaining.append(last.first)
            return true
        }
        return false
    }

    fun clear() {
        lockedSegments.clear()
        remaining.setLength(0)
    }

    fun lockedDisplay(isTrad: Boolean, openCc: OpenCcConverter): String =
        if (isTrad) openCc.convert(lockedCanonical()) else lockedCanonical()

    fun composingLine(isSecure: Boolean, isTrad: Boolean, openCc: OpenCcConverter): String {
        val locked = lockedDisplay(isTrad, openCc)
        val remRaw = remainingText()
        val rem = if (remRaw.isEmpty()) "" else FuzzyPinyinMatcher.formatPinyinWithSpaces(remRaw)
        val text = when {
            locked.isEmpty() -> rem
            rem.isEmpty() -> locked
            else -> "$locked $rem"
        }
        return if (isSecure) "🔒 $text" else text
    }

    companion object {
        fun mergeCloudCandidates(existing: List<CandidateItem>, cloud: List<CandidateItem>): List<CandidateItem> {
            val seen = HashSet<String>(existing.size + cloud.size + 4)
            val out = ArrayList<CandidateItem>(existing.size + 2)
            for (c in existing) if (c.isUserExact && seen.add(c.display)) out.add(c)
            val localTop1 = existing.firstOrNull { !it.isUserExact && !it.isCloud }
            if (localTop1 != null && seen.add(localTop1.display)) out.add(localTop1)
            var cloudAdded = 0
            for (c in cloud) {
                if (seen.add(c.display)) {
                    out.add(c)
                    if (++cloudAdded >= 2) break
                }
            }
            for (c in existing) if (seen.add(c.display)) out.add(c)
            return out
        }
    }
}
