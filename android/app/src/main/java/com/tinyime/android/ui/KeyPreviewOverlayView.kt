package com.tinyime.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.tinyime.android.R

/**
 * Lightweight in-process key preview bubble overlay (eliminates WindowManager PopupWindow IPC jank).
 */
class KeyPreviewOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val bubbleRect = RectF()
    private val cornerR = 10f * resources.displayMetrics.density
    private var bubbleW = 46f * resources.displayMetrics.density
    private var bubbleH = 50f * resources.displayMetrics.density
    private val marginPx = 4f * resources.displayMetrics.density

    private var activeLabel: String = ""

    init {
        isClickable = false
        isFocusable = false
        bgPaint.color = ContextCompat.getColor(context, R.color.ime_key_pressed)
        borderPaint.color = ContextCompat.getColor(context, R.color.ime_divider)
        borderPaint.strokeWidth = 1f * resources.displayMetrics.density
        textPaint.color = ContextCompat.getColor(context, R.color.ime_text_primary)
        textPaint.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textPaint.textSize = 26f * resources.displayMetrics.scaledDensity
    }

    fun setUiScale(scale: Float) {
        val s = scale.coerceIn(0.68f, 1.0f)
        val dm = resources.displayMetrics
        bubbleW = 46f * dm.density * s
        bubbleH = 50f * dm.density * s
        textPaint.textSize = 26f * dm.scaledDensity * s
    }

    fun show(label: String, anchorLeft: Float, anchorTop: Float, anchorRight: Float) {
        if (label.isEmpty() || width <= 0 || height <= 0) return
        val maxLeft = (width - bubbleW - marginPx).coerceAtLeast(marginPx)
        val left = ((anchorLeft + anchorRight - bubbleW) / 2f).coerceIn(marginPx, maxLeft)
        val top = (anchorTop - bubbleH - marginPx).coerceAtLeast(2f * resources.displayMetrics.density)
        bubbleRect.set(left, top, left + bubbleW, top + bubbleH)
        activeLabel = label
        invalidate()
    }

    fun hide() {
        if (activeLabel.isNotEmpty()) {
            activeLabel = ""
            invalidate()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = getDefaultSize(suggestedMinimumWidth, widthMeasureSpec)
        val h = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(heightMeasureSpec)
        } else 0
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        if (activeLabel.isEmpty()) return
        canvas.drawRoundRect(bubbleRect, cornerR, cornerR, bgPaint)
        canvas.drawRoundRect(bubbleRect, cornerR, cornerR, borderPaint)
        val y = bubbleRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
        canvas.drawText(activeLabel, bubbleRect.centerX(), y, textPaint)
    }
}
