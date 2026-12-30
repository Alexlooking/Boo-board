package com.tinyime.android

import android.graphics.Rect
import android.inputmethodservice.InputMethodService
import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.EngineMetrics
import com.tinyime.android.engine.FuzzyPinyinMatcher
import com.tinyime.android.engine.InputLangMode
import com.tinyime.android.ui.KeyIcon

/**
 * Pure helper functions for host EditorInfo inspection, clean Chinese context extraction,
 * diagnostic formatting, and IME window insets.
 */
object InputHostHelper {

    fun detectSecureInput(info: EditorInfo?): Boolean {
        if (info == null) return false
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        val vari = info.inputType and InputType.TYPE_MASK_VARIATION
        return (cls == InputType.TYPE_CLASS_TEXT && (
            vari == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                vari == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                vari == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            )) || (cls == InputType.TYPE_CLASS_NUMBER && vari == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
    }

    fun resolveEnterIcon(info: EditorInfo?): KeyIcon {
        val opts = info?.imeOptions ?: 0
        if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return KeyIcon.ENTER
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> KeyIcon.SEND
            EditorInfo.IME_ACTION_SEARCH -> KeyIcon.SEARCH
            else -> KeyIcon.ENTER
        }
    }

    fun spaceLabelFor(mode: InputLangMode): String = when (mode) {
        InputLangMode.ZH_HANS -> "拼音"
        InputLangMode.ZH_HANT -> "繁體"
        InputLangMode.EN -> "English"
    }

    fun nextTraditionalMode(langMode: InputLangMode, lastZhMode: InputLangMode): InputLangMode =
        if (langMode == InputLangMode.EN) {
            if (lastZhMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS
        } else if (langMode == InputLangMode.ZH_HANS) InputLangMode.ZH_HANT else InputLangMode.ZH_HANS

    fun resolveBadge(isSecure: Boolean, initialized: Boolean, m: EngineMetrics): String = when {
        isSecure -> "🔒 无痕"
        !initialized -> "加载中..."
        m.assetsLoaded && m.neuralReady -> "12.6M"
        !m.assetsLoaded -> "⚠️缺词库"
        else -> "仅词库"
    }

    fun shouldQueryCloud(rem: String, fast: List<CandidateItem>): Boolean {
        if (rem.length < 3) return false
        if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(rem)) return false
        val first = fast.firstOrNull { !it.isCloud && !it.isEmoji }
        if (first != null && first.canonical == rem && first.statScore >= 3.8f) return false
        return true
    }

    fun extractCleanPrefixContext(rawBeforeCursor: String, lockedDisp: String, rem: String, maxChars: Int = 8): String {
        var s = rawBeforeCursor
        if (rem.isNotEmpty()) {
            val prevRem = if (rem.length > 1) rem.dropLast(1) else ""
            s = when {
                s.endsWith(rem) -> s.dropLast(rem.length)
                prevRem.isNotEmpty() && s.endsWith(prevRem) -> s.dropLast(prevRem.length)
                else -> s.trimEnd { it in 'a'..'z' || it in 'A'..'Z' }
            }
        }
        if (lockedDisp.isNotEmpty() && s.endsWith(lockedDisp)) {
            s = s.dropLast(lockedDisp.length)
        }
        return (s.trimEnd() + lockedDisp).takeLast(maxChars)
    }

    fun extractPrevChineseWord(cleanCtx: String, isKnownHead: (String) -> Boolean): String {
        if (cleanCtx.isEmpty()) return ""
        var end = cleanCtx.length
        while (end > 0 && cleanCtx[end - 1].isWhitespace()) end--
        if (end == 0) return ""
        var start = end
        while (start > 0 && end - start < 4 && cleanCtx[start - 1] in '\u4e00'..'\u9fff') start--
        val run = cleanCtx.substring(start, end)
        if (run.isEmpty()) return ""
        for (len in minOf(4, run.length) downTo 1) {
            val sub = run.substring(run.length - len)
            if (isKnownHead(sub)) return sub
        }
        return run.takeLast(minOf(2, run.length))
    }

    fun formatSelectionStats(m: EngineMetrics): String {
        val total = m.clickTop1Count + m.clickRow1Count + m.clickRow2PlusCount
        if (total == 0 && m.clickAssocCount == 0 && m.undoBackspaceCount == 0 && m.nnFlipCount == 0) {
            return "暂无选词样本"
        }
        val denom = total.coerceAtLeast(1)
        val p1 = m.clickTop1Count * 100 / denom
        val pr1 = m.clickRow1Count * 100 / denom
        val pr2 = m.clickRow2PlusCount * 100 / denom
        return "首选=$p1% (${m.clickTop1Count}/$total) | 首排2-5=$pr1% | 二三排=$pr2% | 联想连点=${m.clickAssocCount} | 2s回删=${m.undoBackspaceCount} | 神经改首=${m.nnFlipCount}"
    }

    fun applyImeInsets(
        outInsets: InputMethodService.Insets,
        decorH: Int,
        isFloating: Boolean,
        hasFloatRect: Boolean,
        floatRect: Rect,
        tabHeightPx: Int
    ) {
        if (decorH <= 0) return
        if (isFloating) {
            outInsets.contentTopInsets = decorH
            outInsets.visibleTopInsets = decorH
            if (hasFloatRect) {
                outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_REGION
                outInsets.touchableRegion.set(floatRect)
            }
            return
        }
        if (outInsets.contentTopInsets < decorH) {
            val top = (outInsets.contentTopInsets + tabHeightPx).coerceAtMost(decorH)
            outInsets.contentTopInsets = top
            outInsets.visibleTopInsets = top
            outInsets.touchableRegion.setEmpty()
            outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_VISIBLE
        }
    }
}
