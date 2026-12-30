package com.tinyime.android

import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.FuzzyPinyinMatcher
import com.tinyime.android.engine.OpenCcConverter

data class CompletedCommit(
    val fullPinyin: String,
    val fullCanonical: String,
    val isMultiStep: Boolean,
    val isCloud: Boolean,
    val isEmoji: Boolean = false
)

/**
 * Manages segmented multi-step composing, post-commit next-word association state,
 * and cross-word bigram metadata within a 15s / 2s-undo conversation window.
 */
class ComposingSession {
    private val lockedSegments = ArrayList<Pair<String, String>>(6)
    private val remaining = StringBuilder()

    var activePrevWord: String = ""
    var nextSuggestions: List<CandidateItem> = emptyList()
    var lastAssocPrevWord: String = ""
    var lastCommitPinyin: String = ""; private set
    var lastCommitCanonical: String = ""; private set
    var lastCommitPrevWord: String = ""; private set
    private var lastCommitFieldKey: String = ""
    private var lastCommitAtMs: Long = 0L

    fun isEmpty(): Boolean = lockedSegments.isEmpty() && remaining.isEmpty()
    fun isNotEmpty(): Boolean = !isEmpty()
    fun hasLockedSegments(): Boolean = lockedSegments.isNotEmpty()
    fun remainingText(): String = remaining.toString()

    fun lockedCanonical(): String = buildString { for (seg in lockedSegments) append(seg.second) }

    fun fullPinyin(): String = buildString {
        for (seg in lockedSegments) append(seg.first)
        append(remaining)
    }

    fun append(text: String) { remaining.append(text) }

    fun selectCandidate(item: CandidateItem): CompletedCommit? {
        val rem = remaining.toString()
        if (rem.isEmpty()) {
            val fullPy = fullPinyin(); val fullWord = lockedCanonical(); clear()
            return CompletedCommit(fullPy, fullWord, isMultiStep = true, isCloud = item.isCloud, isEmoji = item.isEmoji)
        }
        val take = item.consumedLen.coerceIn(1, rem.length)
        lockedSegments.add(rem.substring(0, take).lowercase() to item.canonical)
        remaining.delete(0, take)
        if (remaining.isEmpty()) {
            val fullPy = fullPinyin(); val fullWord = lockedCanonical(); val multi = lockedSegments.size > 1; clear()
            return CompletedCommit(fullPy, fullWord, isMultiStep = multi, isCloud = item.isCloud, isEmoji = item.isEmoji)
        }
        return null
    }

    fun finalizeLocked(): CompletedCommit? {
        if (lockedSegments.isEmpty()) return null
        val fullPy = fullPinyin(); val fullWord = lockedCanonical(); val multi = lockedSegments.size > 1; clear()
        return CompletedCommit(fullPy, fullWord, isMultiStep = multi, isCloud = false)
    }

    fun backspace(): Boolean {
        if (remaining.isNotEmpty()) { remaining.deleteCharAt(remaining.length - 1); return true }
        if (lockedSegments.isNotEmpty()) { remaining.append(lockedSegments.removeAt(lockedSegments.lastIndex).first); return true }
        return false
    }

    fun clear() { lockedSegments.clear(); remaining.setLength(0) }

    fun clearSuggestions() { nextSuggestions = emptyList(); lastAssocPrevWord = "" }

    fun resolveCommitPrevWord(fieldKey: String, nowMs: Long = System.currentTimeMillis()): String =
        if (lastCommitCanonical.isNotEmpty() && nowMs - lastCommitAtMs <= 15_000L && lastCommitFieldKey == fieldKey) lastCommitCanonical
        else activePrevWord

    fun resolveAssocChainPrevWord(fieldKey: String, nowMs: Long = System.currentTimeMillis()): String =
        if (nowMs - lastCommitAtMs <= 15_000L && lastCommitFieldKey == fieldKey && lastAssocPrevWord.isNotEmpty()) lastAssocPrevWord else ""

    fun recordLastCommit(pinyin: String, canonical: String, prevWord: String, fieldKey: String, nowMs: Long = System.currentTimeMillis()) {
        lastCommitPinyin = pinyin; lastCommitCanonical = canonical
        lastCommitPrevWord = prevWord; lastCommitFieldKey = fieldKey; lastCommitAtMs = nowMs
    }

    fun clearLastCommitMeta() { lastCommitCanonical = ""; lastCommitPrevWord = "" }

    fun canPenalizeLastCommit(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastCommitCanonical.isNotEmpty() && nowMs - lastCommitAtMs <= 2000L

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
            val first = existing.firstOrNull { !it.isCloud && !it.isEmoji }
            if (first != null && seen.add(first.canonical)) out.add(first)
            var cloudAdded = 0
            for (c in cloud) {
                if (seen.add(c.canonical)) { out.add(c); if (++cloudAdded >= 2) break }
            }
            for (c in existing) if (seen.add(c.canonical)) out.add(c)
            return out
        }
    }
}
