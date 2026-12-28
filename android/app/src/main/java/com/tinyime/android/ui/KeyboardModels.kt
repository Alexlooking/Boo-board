package com.tinyime.android.ui

import android.graphics.RectF

enum class KeyboardPage { ALPHA, SYMBOLS, NUMPAD }

enum class KeyAction {
    CHAR, SHIFT, BACKSPACE, MODE_SYMBOLS, MODE_ALPHA, MODE_NUMPAD, LANG_SWITCH, SPACE, ENTER
}

data class KeySpec(
    val label: String,
    val output: String = label,
    val subHint: String = "",
    val longPressOutput: String = "",
    val weight: Float = 1f,
    val isFunc: Boolean = false,
    val isAccent: Boolean = false,
    val action: KeyAction = KeyAction.CHAR
)

data class DrawnKey(val spec: KeySpec, val rect: RectF)

object KeyboardLayouts {
    private val row0Alpha = listOf(
        KeySpec("q", "q", "1", "1"), KeySpec("w", "w", "2", "2"), KeySpec("e", "e", "3", "3"),
        KeySpec("r", "r", "4", "4"), KeySpec("t", "t", "5", "5"), KeySpec("y", "y", "6", "6"),
        KeySpec("u", "u", "7", "7"), KeySpec("i", "i", "8", "8"), KeySpec("o", "o", "9", "9"),
        KeySpec("p", "p", "0", "0")
    )

    private val row1Alpha = "asdfghjkl".map { KeySpec(it.toString()) }

    private val row2Alpha = listOf(
        KeySpec("⇧", "", weight = 1.45f, isFunc = true, action = KeyAction.SHIFT),
        KeySpec("z"), KeySpec("x"), KeySpec("c"), KeySpec("v"), KeySpec("b"), KeySpec("n"), KeySpec("m"),
        KeySpec("⌫", "", weight = 1.45f, isFunc = true, action = KeyAction.BACKSPACE)
    )

    fun buildAlphaRows(shifted: Boolean, langLabel: String, spaceLabel: String, enterLabel: String, comma: String, period: String): List<List<KeySpec>> {
        val r0 = if (shifted) row0Alpha.map { it.copy(label = it.label.uppercase(), output = it.output.uppercase()) } else row0Alpha
        val r1 = if (shifted) row1Alpha.map { it.copy(label = it.label.uppercase(), output = it.output.uppercase()) } else row1Alpha
        val r2 = row2Alpha.map {
            if (it.action == KeyAction.CHAR && shifted) it.copy(label = it.label.uppercase(), output = it.output.uppercase()) else it
        }
        val r3 = listOf(
            KeySpec("?123", "", weight = 1.45f, isFunc = true, action = KeyAction.MODE_SYMBOLS),
            KeySpec(comma, comma, weight = 0.95f, isFunc = true),
            KeySpec(langLabel, "", weight = 1.05f, isFunc = true, action = KeyAction.LANG_SWITCH),
            KeySpec(spaceLabel, " ", weight = 4.15f, action = KeyAction.SPACE),
            KeySpec(period, period, weight = 0.95f, isFunc = true),
            KeySpec(enterLabel, "", weight = 1.45f, isAccent = true, action = KeyAction.ENTER)
        )
        return listOf(r0, r1, r2, r3)
    }

    fun buildSymbolRows(isChinese: Boolean, enterLabel: String): List<List<KeySpec>> {
        val r0 = "1234567890".map { KeySpec(it.toString()) }
        val r1 = (if (isChinese) "@#￥%&-+()/" else "@#\$_&-+()/").map { KeySpec(it.toString()) }
        val r2Chars = (if (isChinese) "，。？！：；“”" else "*\"':;!?~").map { KeySpec(it.toString()) }
        val r2 = listOf(KeySpec("123", "", weight = 1.35f, isFunc = true, action = KeyAction.MODE_NUMPAD)) +
            r2Chars +
            listOf(KeySpec("⌫", "", weight = 1.35f, isFunc = true, action = KeyAction.BACKSPACE))
        val r3 = listOf(
            KeySpec("ABC", "", weight = 1.5f, isFunc = true, action = KeyAction.MODE_ALPHA),
            KeySpec(if (isChinese) "、" else "~"),
            KeySpec(if (isChinese) "《" else "<"),
            KeySpec("空格", " ", weight = 3.5f, action = KeyAction.SPACE),
            KeySpec(if (isChinese) "》" else ">"),
            KeySpec(if (isChinese) "……" else "..."),
            KeySpec(enterLabel, "", weight = 1.5f, isAccent = true, action = KeyAction.ENTER)
        )
        return listOf(r0, r1, r2, r3)
    }

    fun buildNumpadRows(enterLabel: String): List<List<KeySpec>> = listOf(
        listOf(KeySpec("1"), KeySpec("2"), KeySpec("3"), KeySpec("-", "-", isFunc = true)),
        listOf(KeySpec("4"), KeySpec("5"), KeySpec("6"), KeySpec("空格", " ", isFunc = true, action = KeyAction.SPACE)),
        listOf(KeySpec("7"), KeySpec("8"), KeySpec("9"), KeySpec("⌫", "", isFunc = true, action = KeyAction.BACKSPACE)),
        listOf(
            KeySpec("ABC", "", isFunc = true, action = KeyAction.MODE_ALPHA),
            KeySpec("0"),
            KeySpec(".", "."),
            KeySpec(enterLabel, "", isAccent = true, action = KeyAction.ENTER)
        )
    )
}
