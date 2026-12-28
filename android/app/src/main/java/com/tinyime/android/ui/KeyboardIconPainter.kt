package com.tinyime.android.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Crisp geometric vector icon painter for Gboard-style Shift, Backspace, Globe, and Enter/Send keys.
 */
object KeyboardIconPainter {
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val miniStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val miniRect = RectF()
    private val path = Path()

    fun draw(canvas: Canvas, icon: KeyIcon, rect: RectF, color: Int, density: Float) {
        val cx = rect.centerX()
        val cy = rect.centerY()
        val u = minOf(rect.width(), rect.height()) * 0.255f
        strokePaint.color = color
        strokePaint.strokeWidth = 2.1f * density
        fillPaint.color = color

        when (icon) {
            KeyIcon.SHIFT, KeyIcon.SHIFT_LOCKED -> drawShift(canvas, cx, cy, u, icon == KeyIcon.SHIFT_LOCKED)
            KeyIcon.BACKSPACE -> drawBackspace(canvas, cx, cy, u)
            KeyIcon.GLOBE -> drawGlobe(canvas, cx, cy, u * 1.05f)
            KeyIcon.ENTER -> drawEnter(canvas, cx, cy, u)
            KeyIcon.SEND -> drawSend(canvas, cx, cy, u)
            KeyIcon.SEARCH -> drawSearch(canvas, cx, cy, u)
            KeyIcon.NONE -> Unit
        }
    }

    private fun drawShift(canvas: Canvas, cx: Float, cy: Float, u: Float, filled: Boolean) {
        path.reset()
        path.moveTo(cx, cy - u * 0.95f)
        path.lineTo(cx + u * 0.95f, cy + u * 0.1f)
        path.lineTo(cx + u * 0.42f, cy + u * 0.1f)
        path.lineTo(cx + u * 0.42f, cy + u * 0.85f)
        path.lineTo(cx - u * 0.42f, cy + u * 0.85f)
        path.lineTo(cx - u * 0.42f, cy + u * 0.1f)
        path.lineTo(cx - u * 0.95f, cy + u * 0.1f)
        path.close()
        canvas.drawPath(path, if (filled) fillPaint else strokePaint)
    }

    private fun drawBackspace(canvas: Canvas, cx: Float, cy: Float, u: Float) {
        path.reset()
        val left = cx - u * 1.15f
        val right = cx + u * 1.1f
        val top = cy - u * 0.72f
        val bot = cy + u * 0.72f
        path.moveTo(left, cy)
        path.lineTo(left + u * 0.65f, top)
        path.lineTo(right, top)
        path.lineTo(right, bot)
        path.lineTo(left + u * 0.65f, bot)
        path.close()
        canvas.drawPath(path, strokePaint)
        val xr = u * 0.34f
        val xcx = cx + u * 0.22f
        canvas.drawLine(xcx - xr, cy - xr, xcx + xr, cy + xr, strokePaint)
        canvas.drawLine(xcx + xr, cy - xr, xcx - xr, cy + xr, strokePaint)
    }

    private fun drawGlobe(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawCircle(cx, cy, r, strokePaint)
        canvas.drawOval(RectF(cx - r * 0.46f, cy - r, cx + r * 0.46f, cy + r), strokePaint)
        canvas.drawLine(cx - r * 0.95f, cy, cx + r * 0.95f, cy, strokePaint)
        canvas.drawLine(cx - r * 0.8f, cy - r * 0.45f, cx + r * 0.8f, cy - r * 0.45f, strokePaint)
        canvas.drawLine(cx - r * 0.8f, cy + r * 0.45f, cx + r * 0.8f, cy + r * 0.45f, strokePaint)
    }

    private fun drawEnter(canvas: Canvas, cx: Float, cy: Float, u: Float) {
        path.reset()
        val right = cx + u * 0.9f
        val left = cx - u * 0.85f
        path.moveTo(right, cy - u * 0.55f)
        path.lineTo(right, cy + u * 0.2f)
        path.lineTo(left, cy + u * 0.2f)
        canvas.drawPath(path, strokePaint)
        path.reset()
        path.moveTo(left + u * 0.48f, cy - u * 0.25f)
        path.lineTo(left, cy + u * 0.2f)
        path.lineTo(left + u * 0.48f, cy + u * 0.65f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawSend(canvas: Canvas, cx: Float, cy: Float, u: Float) {
        path.reset()
        path.moveTo(cx - u * 0.9f, cy - u * 0.75f)
        path.lineTo(cx + u * 1.0f, cy)
        path.lineTo(cx - u * 0.9f, cy + u * 0.75f)
        path.lineTo(cx - u * 0.45f, cy)
        path.close()
        canvas.drawPath(path, fillPaint)
    }

    private fun drawSearch(canvas: Canvas, cx: Float, cy: Float, u: Float) {
        val r = u * 0.62f
        canvas.drawCircle(cx - u * 0.15f, cy - u * 0.15f, r, strokePaint)
        canvas.drawLine(cx + u * 0.28f, cy + u * 0.28f, cx + u * 0.85f, cy + u * 0.85f, strokePaint)
    }

    fun drawMiniSmiley(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, density: Float) {
        miniStrokePaint.color = color
        miniStrokePaint.strokeWidth = 1.15f * density
        fillPaint.color = color
        canvas.drawCircle(cx, cy, r, miniStrokePaint)
        val dotR = r * 0.14f
        canvas.drawCircle(cx - r * 0.34f, cy - r * 0.22f, dotR, fillPaint)
        canvas.drawCircle(cx + r * 0.34f, cy - r * 0.22f, dotR, fillPaint)
        miniRect.set(cx - r * 0.52f, cy - r * 0.38f, cx + r * 0.52f, cy + r * 0.56f)
        canvas.drawArc(miniRect, 20f, 140f, false, miniStrokePaint)
    }
}
