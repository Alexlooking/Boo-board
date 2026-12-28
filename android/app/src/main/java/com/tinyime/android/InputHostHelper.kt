package com.tinyime.android

import android.text.InputType
import android.view.inputmethod.EditorInfo
import com.tinyime.android.engine.InputLangMode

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

    fun resolveEnterLabel(info: EditorInfo?): String {
        val opts = info?.imeOptions ?: 0
        if ((opts and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0) return "换行"
        return when (opts and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEND -> "发送"
            EditorInfo.IME_ACTION_SEARCH -> "搜索"
            EditorInfo.IME_ACTION_GO -> "前往"
            EditorInfo.IME_ACTION_DONE -> "完成"
            EditorInfo.IME_ACTION_NEXT -> "下一项"
            else -> "换行"
        }
    }

    fun spaceLabelFor(mode: InputLangMode): String = when (mode) {
        InputLangMode.ZH_HANS -> "简体全拼"
        InputLangMode.ZH_HANT -> "繁體全拼"
        InputLangMode.EN -> "English"
    }
}
