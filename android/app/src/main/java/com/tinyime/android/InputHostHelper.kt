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
 * Pure helper functions for inspecting target EditorInfo fields (WeChat, password boxes, search).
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

    fun filterForGrid(items: List<CandidateItem>, singleCharOnly: Boolean): List<CandidateItem> =
        if (singleCharOnly) items.filter { !it.isEmoji && it.canonical.length == 1 } else items

    fun shouldQueryCloud(rem: String, fast: List<CandidateItem>): Boolean {
        if (rem.length < 3) return false
        if (FuzzyPinyinMatcher.VALID_SYLLABLES.contains(rem)) return false
        val first = fast.firstOrNull { !it.isCloud && !it.isEmoji }
        if (first != null && first.canonical == rem && first.statScore >= 3.8f) return false
        return true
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
