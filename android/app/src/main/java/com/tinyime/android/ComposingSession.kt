package com.tinyime.android

import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.FuzzyPinyinMatcher
import com.tinyime.android.engine.OpenCcConverter
import com.tinyime.android.engine.PickSource

data class CompletedCommit(
    val fullPinyin: String,
    val fullCanonical: String,
    val isMultiStep: Boolean,
    val isCloud: Boolean,
    val isEmoji: Boolean = false
)

/**
 * Manages segmented multi-step composing, post-commit next-word association state,
 * cross-message context validation, and undo-window metadata.
 */
class ComposingSession {
    private val lockedSegments = ArrayList<Pair<String, String>>(6)
    private val remaining = StringBuilder()

    var activePrevWord: String = ""
    var nextSuggestions: List<CandidateItem> = emptyList()
    var lastAssocPrevWord: String = ""
    var lastCommitPinyin: String = ""; private set
    var lastCommitCanonical: String = ""; private set
    var lastCommitDisplay: String = ""; private set
    var lastCommitPrevWord: String = ""; private set
    var lastFreqDelta: Int = 1; private set
    var lastManualDelta: Int = 1; private set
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

    fun recordLastCommit(
        pinyin: String, canonical: String, prevWord: String, fieldKey: String,
        freqDelta: Int = 1, manualDelta: Int = 1, display: String = canonical, nowMs: Long = System.currentTimeMillis()
    ) {
        lastCommitPinyin = pinyin; lastCommitCanonical = canonical; lastCommitDisplay = display
        lastCommitPrevWord = prevWord; lastFreqDelta = freqDelta; lastManualDelta = manualDelta
        lastCommitFieldKey = fieldKey; lastCommitAtMs = nowMs
    }

    fun validatePrevCommitAgainstHost(cleanBeforeComposing: String, fieldKey: String) {
        if (lastCommitCanonical.isEmpty() || hasLockedSegments()) return
        val trimmed = cleanBeforeComposing.trimEnd()
        val matched = trimmed.endsWith(lastCommitCanonical) ||
            (lastCommitDisplay.isNotEmpty() && trimmed.endsWith(lastCommitDisplay))
        if (fieldKey != lastCommitFieldKey || !matched) {
            clearLastCommitMeta()
        }
    }

    fun computeCommitDeltas(done: CompletedCommit, source: PickSource, autoCommit: Boolean): Pair<Int, Int> = when {
        done.fullCanonical.length >= 2 && (done.isMultiStep || done.isCloud) -> 2 to 2
        autoCommit || source == PickSource.TOP1 -> 1 to 0
        else -> 1 to 1
    }

    fun clearLastCommitMeta() { lastCommitCanonical = ""; lastCommitDisplay = ""; lastCommitPrevWord = "" }

    fun canPenalizeLastCommit(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastCommitCanonical.isNotEmpty() && nowMs - lastCommitAtMs <= 4500L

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
            val localList = existing.filter { !it.isCloud && !it.isEmoji }
            val first = localList.firstOrNull()
            if (first != null && seen.add(first.canonical)) out.add(first)
            if (first != null && first.canonical.length >= 4) {
                localList.getOrNull(1)?.let { if (seen.add(it.canonical)) out.add(it) }
            }
            var cloudAdded = 0
            for (c in cloud) {
                if (seen.add(c.canonical)) { out.add(c); if (++cloudAdded >= 2) break }
            }
            for (c in existing) if (seen.add(c.canonical)) out.add(c)
            return out
        }
    }
}
