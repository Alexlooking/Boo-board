package com.tinyime.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.tinyime.android.R
import kotlin.math.abs

/**
 * Custom 5-row Canvas keyboard view faithful to Gboard dark/light proportions:
 * top digit row, top-right symbol hints, vector function icons, pill keys, and spacebar swipe.
 */
class GboardKeyboardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        fun onKeyOutput(text: String)
        fun onAction(action: KeyAction)
        fun onMoveCursor(delta: Int)
    }

    var listener: Listener? = null
    var hapticEnabled: Boolean = true
    var popupEnabled: Boolean = true

    private var rows: List<List<KeySpec>> = emptyList()
    private val drawnKeys = ArrayList<DrawnKey>(52)
    private var pressedKey: DrawnKey? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var lastSpaceX = 0f
    private var spaceMoved = false
    private var longPressHandled = false

    private val handler = Handler(Looper.getMainLooper())
    private val previewView = TextView(context).apply {
        setBackgroundResource(R.drawable.bg_key_popup)
        setTextColor(ContextCompat.getColor(context, R.color.ime_text_primary))
        textSize = 23f
        gravity = Gravity.CENTER
    }
    private val previewPopup = PopupWindow(previewView, dp(48f).toInt(), dp(56f).toInt(), false).apply {
        isTouchable = false
        isClippingEnabled = false
    }

    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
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
    private val cursorStepPx = dp(14f)
    private val touchSlopPx = dp(18f)

    private val longPressTask = Runnable {
        val k = pressedKey ?: return@Runnable
        if (k.spec.longPressOutput.isNotEmpty()) {
            longPressHandled = true
            fireHaptic()
            previewView.text = k.spec.longPressOutput
            listener?.onKeyOutput(k.spec.longPressOutput)
        }
    }

    private val backspaceRepeatTask = object : Runnable {
        override fun run() {
            val k = pressedKey ?: return
            if (k.spec.action == KeyAction.BACKSPACE) {
                fireHaptic()
                listener?.onAction(KeyAction.BACKSPACE)
                handler.postDelayed(this, 55L)
            }
        }
    }

    fun setLayout(newRows: List<List<KeySpec>>) {
        rows = newRows
        rebuildKeyRects()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildKeyRects()
    }

    private fun rebuildKeyRects() {
        drawnKeys.clear()
        if (width <= 0 || height <= 0 || rows.isEmpty()) return
        val padH = dp(4f)
        val padTop = dp(4f)
        val padBottom = dp(4f)
        val rowCount = rows.size
        val hasTopNumRow = rowCount == 5
        val rowWeightSum = if (hasTopNumRow) 0.82f + (rowCount - 1) else rowCount.toFloat()
        val unitRowH = (height - padTop - padBottom - vGap * (rowCount - 1)) / rowWeightSum

        var curY = padTop
        for (rIdx in rows.indices) {
            val row = rows[rIdx]
            val rh = if (hasTopNumRow && rIdx == 0) unitRowH * 0.82f else unitRowH
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat()
            val usableW = width - padH * 2f
            val isMiddleLetterRow = (hasTopNumRow && rIdx == 2 && row.size == 9) || (!hasTopNumRow && rIdx == 1 && row.size == 9)
            val extraMargin = if (isMiddleLetterRow) (usableW / 10f) * 0.5f else 0f
            val rowW = usableW - extraMargin * 2f
            val unitW = (rowW - hGap * (row.size - 1)) / totalWeight
            var curX = padH + extraMargin
            for (spec in row) {
                val kw = unitW * spec.weight
                drawnKeys.add(DrawnKey(spec, RectF(curX, curY, curX + kw, curY + rh)))
                curX += kw + hGap
            }
            curY += rh + vGap
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val ctx = context
        val colPrimary = ContextCompat.getColor(ctx, R.color.ime_text_primary)
        val colSecondary = ContextCompat.getColor(ctx, R.color.ime_text_secondary)
        val colAccentFg = ContextCompat.getColor(ctx, R.color.ime_accent_fg)

        for (dk in drawnKeys) {
            val isPressed = dk == pressedKey
            val spec = dk.spec
            val r = dk.rect
            val bgColor = when {
                spec.isAccent && isPressed -> ContextCompat.getColor(ctx, R.color.ime_accent_pressed)
                spec.isAccent -> ContextCompat.getColor(ctx, R.color.ime_accent_bg)
                spec.isFunc && isPressed -> ContextCompat.getColor(ctx, R.color.ime_func_pressed)
                spec.isFunc -> ContextCompat.getColor(ctx, R.color.ime_func_bg)
                isPressed -> ContextCompat.getColor(ctx, R.color.ime_key_pressed)
                else -> ContextCompat.getColor(ctx, R.color.ime_key_bg)
            }
            val radius = if (spec.isPill) r.height() / 2f else cornerR
            keyPaint.color = bgColor
            canvas.drawRoundRect(r, radius, radius, keyPaint)

            if (spec.icon != KeyIcon.NONE) {
                val fg = if (spec.isAccent) colAccentFg else colPrimary
                KeyboardIconPainter.draw(canvas, spec.icon, r, fg, resources.displayMetrics.density)
            } else if (spec.action == KeyAction.SPACE) {
                spacePaint.color = colSecondary
                val y = r.centerY() - (spacePaint.descent() + spacePaint.ascent()) / 2f
                canvas.drawText(spec.label, r.centerX(), y, spacePaint)
            } else {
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
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                activePointerId = event.getPointerId(0)
                val k = findKey(event.x, event.y) ?: return false
                pressedKey = k; downX = event.x; lastSpaceX = event.x
                spaceMoved = false; longPressHandled = false
                fireHaptic()
                if (!k.spec.isFunc && k.spec.action == KeyAction.CHAR) showPreview(k)
                if (k.spec.longPressOutput.isNotEmpty()) handler.postDelayed(longPressTask, 420L)
                if (k.spec.action == KeyAction.BACKSPACE) {
                    listener?.onAction(KeyAction.BACKSPACE)
                    handler.postDelayed(backspaceRepeatTask, 380L)
                }
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val idx = event.findPointerIndex(activePointerId)
                if (idx < 0) return true
                val x = event.getX(idx)
                val cur = pressedKey ?: return true
                if (cur.spec.action == KeyAction.SPACE) {
                    if (!spaceMoved && abs(x - downX) > touchSlopPx) spaceMoved = true
                    if (spaceMoved) {
                        val dx = x - lastSpaceX
                        if (abs(dx) >= cursorStepPx) {
                            val steps = (dx / cursorStepPx).toInt()
                            if (steps != 0) {
                                listener?.onMoveCursor(steps)
                                lastSpaceX += steps * cursorStepPx
                            }
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressTask)
                handler.removeCallbacks(backspaceRepeatTask)
                val upKey = pressedKey; pressedKey = null; dismissPreview(); invalidate()
                if (event.actionMasked == MotionEvent.ACTION_UP && upKey != null && !longPressHandled) {
                    val spec = upKey.spec
                    when (spec.action) {
                        KeyAction.BACKSPACE -> Unit
                        KeyAction.SPACE -> if (!spaceMoved) listener?.onAction(KeyAction.SPACE)
                        KeyAction.CHAR -> listener?.onKeyOutput(spec.output)
                        else -> listener?.onAction(spec.action)
                    }
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun findKey(x: Float, y: Float): DrawnKey? = drawnKeys.firstOrNull { it.rect.contains(x, y) }

    private fun showPreview(dk: DrawnKey) {
        if (!popupEnabled || !isAttachedToWindow) return
        val loc = IntArray(2); getLocationInWindow(loc)
        previewView.text = dk.spec.label
        val px = (loc[0] + dk.rect.centerX() - previewPopup.width / 2f).toInt()
        val py = (loc[1] + dk.rect.top - previewPopup.height - dp(4f)).toInt()
        runCatching {
            if (previewPopup.isShowing) previewPopup.update(px, py, -1, -1)
            else previewPopup.showAtLocation(this, Gravity.NO_GRAVITY, px, py)
        }
    }

    private fun dismissPreview() = runCatching { if (previewPopup.isShowing) previewPopup.dismiss() }
    private fun fireHaptic() { if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP) }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null); dismissPreview(); super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity
}
