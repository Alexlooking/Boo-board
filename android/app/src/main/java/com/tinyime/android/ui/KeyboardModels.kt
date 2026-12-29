package com.tinyime.android.ui

import android.graphics.RectF

enum class KeyboardPage { ALPHA, SYMBOLS, SYMBOLS_MORE, NUMPAD }

enum class KeyAction {
    CHAR, SHIFT, BACKSPACE, MODE_SYMBOLS, MODE_SYMBOLS_MORE, MODE_ALPHA, MODE_NUMPAD, LANG_SWITCH, SPACE, ENTER
}

enum class KeyIcon { NONE, SHIFT, SHIFT_LOCKED, BACKSPACE, GLOBE, ENTER, SEND, SEARCH }

data class KeySpec(
    val label: String,
    val output: String = label,
    val subHint: String = "",
    val longPressOutput: String = "",
    val weight: Float = 1f,
    val isFunc: Boolean = false,
    val isAccent: Boolean = false,
    val isPill: Boolean = false,
    val icon: KeyIcon = KeyIcon.NONE,
    val action: KeyAction = KeyAction.CHAR
)

data class DrawnKey(val spec: KeySpec, val rect: RectF)

object KeyboardLayouts {
    private val numRow = "1234567890".map { KeySpec(it.toString()) }

    private val row1Alpha = listOf(
        KeySpec("q", "q", "%", "%"), KeySpec("w", "w", "\\", "\\"), KeySpec("e", "e", "|", "|"),
        KeySpec("r", "r", "=", "="), KeySpec("t", "t", "[", "["), KeySpec("y", "y", "]", "]"),
        KeySpec("u", "u", "<", "<"), KeySpec("i", "i", ">", ">"), KeySpec("o", "o", "{", "{"),
        KeySpec("p", "p", "}", "}")
    )

    private val row2Alpha = listOf(
        KeySpec("a", "a", "@", "@"), KeySpec("s", "s", "#", "#"), KeySpec("d", "d", "$", "$"),
        KeySpec("f", "f", "_", "_"), KeySpec("g", "g", "&", "&"), KeySpec("h", "h", "-", "-"),
        KeySpec("j", "j", "+", "+"), KeySpec("k", "k", "(", "("), KeySpec("l", "l", ")", ")")
    )

    private val row3Letters = listOf(
        KeySpec("z", "z", "*", "*"), KeySpec("x", "x", "\"", "\""), KeySpec("c", "c", "'", "'"),
        KeySpec("v", "v", ":", ":"), KeySpec("b", "b", ";", ";"), KeySpec("n", "n", "!", "!"),
        KeySpec("m", "m", "?", "?")
    )

    private val cnPunctMap = mapOf(
        "!" to "！", "?" to "？", ":" to "：", ";" to "；", "(" to "（", ")" to "）"
    )

    private fun localizeRow(row: List<KeySpec>, shifted: Boolean, isChinese: Boolean): List<KeySpec> =
        row.map { k ->
            val lp = if (isChinese) cnPunctMap[k.longPressOutput] ?: k.longPressOutput else k.longPressOutput
            k.copy(
                label = if (shifted) k.label.uppercase() else k.label,
                output = if (shifted) k.output.uppercase() else k.output,
                subHint = if (k.subHint.isEmpty()) "" else lp,
                longPressOutput = lp
            )
        }

    fun buildPageRows(
        page: KeyboardPage,
        shifted: Boolean,
        spaceLabel: String,
        enterIcon: KeyIcon,
        isChinese: Boolean
    ): List<List<KeySpec>> = when (page) {
        KeyboardPage.ALPHA -> buildAlphaRows(
            shifted, spaceLabel, enterIcon, if (isChinese) "，" else ",", if (isChinese) "。" else ".", isChinese
        )
        KeyboardPage.SYMBOLS -> buildSymbolRows(isChinese, spaceLabel, enterIcon)
        KeyboardPage.SYMBOLS_MORE -> buildSymbolMoreRows(isChinese, spaceLabel, enterIcon)
        KeyboardPage.NUMPAD -> buildNumpadRows(isChinese, enterIcon)
    }

    fun buildAlphaRows(
        shifted: Boolean,
        spaceLabel: String,
        enterIcon: KeyIcon,
        comma: String,
        period: String,
        isChinese: Boolean = true
    ): List<List<KeySpec>> {
        val r1 = localizeRow(row1Alpha, shifted, isChinese)
        val r2 = localizeRow(row2Alpha, shifted, isChinese)
        val r3Letters = localizeRow(row3Letters, shifted, isChinese)
        val r3 = listOf(
            KeySpec("", "", weight = 1.45f, isFunc = true, icon = if (shifted) KeyIcon.SHIFT_LOCKED else KeyIcon.SHIFT, action = KeyAction.SHIFT)
        ) + r3Letters + listOf(
            KeySpec("", "", weight = 1.45f, isFunc = true, icon = KeyIcon.BACKSPACE, action = KeyAction.BACKSPACE)
        )
        val r4 = listOf(
            KeySpec("?123", "", weight = 1.45f, isFunc = true, isPill = true, action = KeyAction.MODE_SYMBOLS),
            KeySpec(comma, comma, subHint = "☺", longPressOutput = "😊", weight = 0.95f, isFunc = true),
            KeySpec("", "", weight = 1.0f, isFunc = true, icon = KeyIcon.GLOBE, action = KeyAction.LANG_SWITCH),
            KeySpec(spaceLabel, " ", weight = 4.1f, action = KeyAction.SPACE),
            KeySpec(period, period, subHint = "…", longPressOutput = "……", weight = 0.95f, isFunc = true),
            KeySpec("", "", weight = 1.55f, isAccent = true, isPill = true, icon = enterIcon, action = KeyAction.ENTER)
        )
        return listOf(numRow, r1, r2, r3, r4)
    }

    fun buildSymbolRows(isChinese: Boolean, spaceLabel: String, enterIcon: KeyIcon): List<List<KeySpec>> {
        val r2 = listOf(
            KeySpec("@"), KeySpec("#"), KeySpec("$"), KeySpec("_"), KeySpec("&"), KeySpec("-"), KeySpec("+"),
            KeySpec("(", if (isChinese) "（" else "(", longPressOutput = if (isChinese) "(" else "（"),
            KeySpec(")", if (isChinese) "）" else ")", longPressOutput = if (isChinese) ")" else "）"),
            KeySpec("/")
        )
        val r3Mid = if (isChinese) {
            listOf(
                KeySpec("、", "、", longPressOutput = "*"),
                KeySpec("“", "“", longPressOutput = "\""),
                KeySpec("”", "”", longPressOutput = "\""),
                KeySpec(":", "：", longPressOutput = ":"),
                KeySpec(";", "；", longPressOutput = ";"),
                KeySpec("!", "！", longPressOutput = "!"),
                KeySpec("?", "？", longPressOutput = "?")
            )
        } else {
            "*\"':;!?".map { KeySpec(it.toString()) }
        }
        val r3 = listOf(KeySpec("=\\<", "", weight = 1.45f, isFunc = true, action = KeyAction.MODE_SYMBOLS_MORE)) +
            r3Mid +
            listOf(KeySpec("", "", weight = 1.45f, isFunc = true, icon = KeyIcon.BACKSPACE, action = KeyAction.BACKSPACE))
        val r4 = buildSymbolBottomRow(
            isChinese, spaceLabel, enterIcon,
            KeySpec(",", ",", longPressOutput = "，", weight = 0.95f, isFunc = true),
            KeySpec(".", ".", longPressOutput = "。", weight = 0.95f, isFunc = true)
        )
        return listOf(numRow, r2, r3, r4)
    }

    fun buildSymbolMoreRows(isChinese: Boolean, spaceLabel: String, enterIcon: KeyIcon): List<List<KeySpec>> {
        val r1 = listOf(
            KeySpec("~"), KeySpec("`"), KeySpec("|"), KeySpec("•", "•", longPressOutput = "·"),
            KeySpec("√"), KeySpec("π"), KeySpec("÷"), KeySpec("×"), KeySpec("*"), KeySpec("§")
        )
        val brackets = if (isChinese) {
            listOf(KeySpec("「", "「", longPressOutput = "{"), KeySpec("」", "」", longPressOutput = "}"))
        } else {
            listOf(KeySpec("{", "{", longPressOutput = "「"), KeySpec("}", "}", longPressOutput = "」"))
        }
        val r2 = listOf(
            KeySpec("£"), KeySpec("¢"), KeySpec("€"), KeySpec("¥", "¥", longPressOutput = "￥"),
            KeySpec("^"), KeySpec("°"), KeySpec("=")
        ) + brackets + listOf(KeySpec("\\"))
        val r3Mid = if (isChinese) {
            listOf(
                KeySpec("%"),
                KeySpec("‘", "‘", longPressOutput = "'"),
                KeySpec("’", "’", longPressOutput = "'"),
                KeySpec("™"), KeySpec("✓"),
                KeySpec("[", "[", longPressOutput = "【"),
                KeySpec("]", "]", longPressOutput = "】")
            )
        } else {
            listOf("%", "©", "®", "™", "✓", "[", "]").map { KeySpec(it) }
        }
        val r3 = listOf(KeySpec("?123", "", weight = 1.45f, isFunc = true, action = KeyAction.MODE_SYMBOLS)) +
            r3Mid +
            listOf(KeySpec("", "", weight = 1.45f, isFunc = true, icon = KeyIcon.BACKSPACE, action = KeyAction.BACKSPACE))
        val r4 = buildSymbolBottomRow(
            isChinese, spaceLabel, enterIcon,
            KeySpec("<", "<", longPressOutput = "《", weight = 0.95f, isFunc = true),
            KeySpec(">", ">", longPressOutput = "》", weight = 0.95f, isFunc = true)
        )
        return listOf(r1, r2, r3, r4)
    }

    private fun buildSymbolBottomRow(
        isChinese: Boolean,
        spaceLabel: String,
        enterIcon: KeyIcon,
        leftExtra: KeySpec,
        rightExtra: KeySpec
    ): List<KeySpec> = listOf(
        KeySpec(if (isChinese) "返回" else "ABC", "", weight = 1.45f, isFunc = true, isPill = true, action = KeyAction.MODE_ALPHA),
        leftExtra,
        KeySpec("12\n34", "", weight = 0.95f, isFunc = true, action = KeyAction.MODE_NUMPAD),
        KeySpec(spaceLabel, " ", weight = 4.15f, action = KeyAction.SPACE),
        rightExtra,
        KeySpec("", "", weight = 1.55f, isAccent = true, isPill = true, icon = enterIcon, action = KeyAction.ENTER)
    )

    fun buildNumpadRows(isChinese: Boolean, enterIcon: KeyIcon): List<List<KeySpec>> = listOf(
        listOf(KeySpec("1"), KeySpec("2"), KeySpec("3"), KeySpec("-", "-", isFunc = true)),
        listOf(KeySpec("4"), KeySpec("5"), KeySpec("6"), KeySpec("空格", " ", isFunc = true, action = KeyAction.SPACE)),
        listOf(KeySpec("7"), KeySpec("8"), KeySpec("9"), KeySpec("", "", isFunc = true, icon = KeyIcon.BACKSPACE, action = KeyAction.BACKSPACE)),
        listOf(
            KeySpec(if (isChinese) "返回" else "ABC", "", isFunc = true, isPill = true, action = KeyAction.MODE_ALPHA),
            KeySpec("0"),
            KeySpec(".", "."),
            KeySpec("", "", isAccent = true, isPill = true, icon = enterIcon, action = KeyAction.ENTER)
        )
    )
}
