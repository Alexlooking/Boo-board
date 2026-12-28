package com.tinyime.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.content.ContextCompat
import com.tinyime.android.R

/**
 * Stateless layout rectangle builder and cached-color Canvas renderer for Gboard 5-row keys.
 */
internal class KeyboardCanvasPainter(context: Context) {

    private var density = context.resources.displayMetrics.density
    private var scaledDensity = context.resources.displayMetrics.scaledDensity

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        textSize = sp(10.5f)
    }
    private val spacePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = sp(13.5f)
    }

    private val cornerR = dp(8f)
    private val hGap = dp(5f)
    private val vGap = dp(7.5f)

    private var colKeyBg = 0
    private var colKeyPressed = 0
    private var colFuncBg = 0
    private var colFuncPressed = 0
    private var colAccentBg = 0
    private var colAccentPressed = 0
    private var colAccentFg = 0
    private var colPrimary = 0
    private var colSecondary = 0

    init {
        refreshColors(context)
    }

    fun refreshColors(context: Context) {
        density = context.resources.displayMetrics.density
        scaledDensity = context.resources.displayMetrics.scaledDensity
        colKeyBg = ContextCompat.getColor(context, R.color.ime_key_bg)
        colKeyPressed = ContextCompat.getColor(context, R.color.ime_key_pressed)
        colFuncBg = ContextCompat.getColor(context, R.color.ime_func_bg)
        colFuncPressed = ContextCompat.getColor(context, R.color.ime_func_pressed)
        colAccentBg = ContextCompat.getColor(context, R.color.ime_accent_bg)
        colAccentPressed = ContextCompat.getColor(context, R.color.ime_accent_pressed)
        colAccentFg = ContextCompat.getColor(context, R.color.ime_accent_fg)
        colPrimary = ContextCompat.getColor(context, R.color.ime_text_primary)
        colSecondary = ContextCompat.getColor(context, R.color.ime_text_secondary)
    }

    fun buildKeyRects(rows: List<List<KeySpec>>, width: Int, height: Int): List<DrawnKey> {
        if (width <= 0 || height <= 0 || rows.isEmpty()) return emptyList()
        val out = ArrayList<DrawnKey>(52)
        val padH = dp(4f)
        val padTop = dp(4f)
        val padBottom = dp(4f)
        val rowCount = rows.size
        val hasTopNum = rowCount == 5
        val rowWeightSum = if (hasTopNum) 0.82f + (rowCount - 1) else rowCount.toFloat()
        val unitRowH = (height - padTop - padBottom - vGap * (rowCount - 1)) / rowWeightSum

        var curY = padTop
        for (rIdx in rows.indices) {
            val row = rows[rIdx]
            val rh = if (hasTopNum && rIdx == 0) unitRowH * 0.82f else unitRowH
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val usableW = width - padH * 2f
            val isMid = (hasTopNum && rIdx == 2 && row.size == 9) || (!hasTopNum && rIdx == 1 && row.size == 9)
            val extraMargin = if (isMid) (usableW / 10f) * 0.5f else 0f
            val unitW = (usableW - extraMargin * 2f - hGap * (row.size - 1)) / totalWeight
            var curX = padH + extraMargin
            for (spec in row) {
                val kw = unitW * spec.weight
                out.add(DrawnKey(spec, RectF(curX, curY, curX + kw, curY + rh)))
                curX += kw + hGap
            }
            curY += rh + vGap
        }
        return out
    }

    fun drawKeys(canvas: Canvas, drawnKeys: List<DrawnKey>, isPressed: (DrawnKey) -> Boolean) {
        for (dk in drawnKeys) {
            val pressed = isPressed(dk)
            val spec = dk.spec
            val r = dk.rect
            keyPaint.color = when {
                spec.isAccent && pressed -> colAccentPressed
                spec.isAccent -> colAccentBg
                spec.isFunc && pressed -> colFuncPressed
                spec.isFunc -> colFuncBg
                pressed -> colKeyPressed
                else -> colKeyBg
            }
            val radius = if (spec.isPill) r.height() / 2f else cornerR
            canvas.drawRoundRect(r, radius, radius, keyPaint)

            if (spec.icon != KeyIcon.NONE) {
                KeyboardIconPainter.draw(canvas, spec.icon, r, if (spec.isAccent) colAccentFg else colPrimary, density)
            } else if (spec.action == KeyAction.SPACE) {
                spacePaint.color = colSecondary
                val y = r.centerY() - (spacePaint.descent() + spacePaint.ascent()) / 2f
                canvas.drawText(spec.label, r.centerX(), y, spacePaint)
            } else {
                drawKeyLabel(canvas, spec, r)
            }
        }
    }

    private fun drawKeyLabel(canvas: Canvas, spec: KeySpec, r: RectF) {
        textPaint.color = if (spec.isAccent) colAccentFg else colPrimary
        textPaint.textSize = when {
            spec.label.length >= 2 -> sp(14f)
            spec.isFunc -> sp(18f)
            else -> sp(20.5f)
        }
        val yOffset = if (spec.subHint.isNotEmpty() && !spec.isFunc) dp(2.5f) else 0f
        val y = r.centerY() + yOffset - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(spec.label, r.centerX(), y, textPaint)
        if (spec.subHint.isNotEmpty()) {
            subPaint.color = colSecondary
            if (spec.isFunc) {
                subPaint.textAlign = Paint.Align.CENTER
                canvas.drawText(spec.subHint, r.centerX(), r.top + dp(13.5f), subPaint)
                subPaint.textAlign = Paint.Align.RIGHT
            } else {
                canvas.drawText(spec.subHint, r.right - dp(4.5f), r.top + dp(12.5f), subPaint)
            }
        }
    }

    private fun dp(v: Float): Float = v * density
    private fun sp(v: Float): Float = v * scaledDensity
}
