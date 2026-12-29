package com.tinyime.android.ui

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.tinyime.android.TinyLog
import kotlin.math.abs

/**
 * Touch controller for the 5-row Gboard Canvas keyboard with nearest-key snap,
 * true multi-touch rollover commit, in-process preview overlay, and zero IPC jank.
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

    private data class PointerTrack(
        var key: DrawnKey,
        val startKey: DrawnKey,
        val downX: Float,
        val downY: Float,
        var flickPreviewing: Boolean = false,
        var flickTriggered: Boolean = false,
        var longPressHandled: Boolean = false,
        var committed: Boolean = false
    )

    var listener: Listener? = null
    var previewOverlay: KeyPreviewOverlayView? = null
    var onTouchLatencyMs: ((Double) -> Unit)? = null
    var hapticEnabled: Boolean = true
    var popupEnabled: Boolean = true

    private val painter = KeyboardCanvasPainter(context)
    private var rows: List<List<KeySpec>> = emptyList()
    private var drawnKeys: List<DrawnKey> = emptyList()
    private val activePointers = HashMap<Int, PointerTrack>(4)
    private var primaryPointerId = MotionEvent.INVALID_POINTER_ID
    private var downX = 0f
    private var lastSpaceX = 0f
    private var spaceMoved = false

    private val handler = Handler(Looper.getMainLooper())
    private val cursorStepPx = dp(14f)
    private val touchSlopPx = dp(18f)
    private val flickPreviewPx = dp(14f)
    private val flickCommitPx = dp(24f)
    private val snapSlopSq = dp(22f) * dp(22f)
    private val kbLoc = IntArray(2)
    private val ovLoc = IntArray(2)

    private val longPressTask = Runnable {
        if (activePointers.size != 1) return@Runnable
        val track = activePointers[primaryPointerId] ?: return@Runnable
        if (!track.committed && track.key.spec.longPressOutput.isNotEmpty()) {
            track.longPressHandled = true
            track.committed = true
            fireHaptic()
            showOverlayPreview(track.key, track.key.spec.longPressOutput)
            listener?.onKeyOutput(track.key.spec.longPressOutput)
        }
    }

    private val backspaceRepeatTask = object : Runnable {
        override fun run() {
            val track = activePointers[primaryPointerId] ?: return
            if (track.key.spec.action == KeyAction.BACKSPACE) {
                fireHaptic()
                listener?.onAction(KeyAction.BACKSPACE)
                handler.postDelayed(this, 55L)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        painter.refreshColors(context)
        invalidate()
    }

    fun setLayout(newRows: List<List<KeySpec>>) {
        rows = newRows
        drawnKeys = painter.buildKeyRects(rows, width, height)
        previewOverlay?.setUiScale(painter.uiScale)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        drawnKeys = painter.buildKeyRects(rows, w, h)
        previewOverlay?.setUiScale(painter.uiScale)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        painter.drawKeys(canvas, drawnKeys) { dk ->
            activePointers.values.any { it.key === dk && !it.committed }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val t0 = System.nanoTime()
        val action = event.actionMasked
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                handler.removeCallbacks(longPressTask); handler.removeCallbacks(backspaceRepeatTask)
                activePointers.clear()
                val k = findKey(event.x, event.y) ?: return false
                beginPointer(event.getPointerId(0), k, event.x, event.y, allowLongPress = true)
                invalidate()
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                handler.removeCallbacks(longPressTask); handler.removeCallbacks(backspaceRepeatTask)
                commitPendingCharPointers()
                val idx = event.actionIndex
                val px = event.getX(idx)
                val py = event.getY(idx)
                findKey(px, py)?.let { beginPointer(event.getPointerId(idx), it, px, py, allowLongPress = false) }
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> handleMove(event)
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val idx = if (action == MotionEvent.ACTION_UP) 0 else event.actionIndex
                val track = activePointers.remove(event.getPointerId(idx))
                if (activePointers.isEmpty()) {
                    handler.removeCallbacks(longPressTask); handler.removeCallbacks(backspaceRepeatTask)
                    previewOverlay?.hide()
                } else {
                    primaryPointerId = activePointers.keys.first()
                }
                if (track != null && !track.committed && !track.longPressHandled) dispatchTrack(track)
                invalidate()
            }
            MotionEvent.ACTION_CANCEL -> {
                handler.removeCallbacks(longPressTask); handler.removeCallbacks(backspaceRepeatTask)
                val had = activePointers.size
                activePointers.clear(); previewOverlay?.hide(); invalidate()
                if (had > 0) TinyLog.w("Touch", "ACTION_CANCEL dropped $had pointer(s)")
            }
            else -> return super.onTouchEvent(event)
        }
        onTouchLatencyMs?.invoke((System.nanoTime() - t0) / 1_000_000.0)
        return true
    }

    private fun beginPointer(pid: Int, k: DrawnKey, x: Float, y: Float, allowLongPress: Boolean) {
        activePointers[pid] = PointerTrack(k, k, x, y)
        primaryPointerId = pid; downX = x; lastSpaceX = x; spaceMoved = false
        fireHaptic()
        if (!k.spec.isFunc && k.spec.action == KeyAction.CHAR) showOverlayPreview(k, k.spec.label)
        if (allowLongPress && k.spec.longPressOutput.isNotEmpty()) handler.postDelayed(longPressTask, 320L)
        if (k.spec.action == KeyAction.BACKSPACE) {
            listener?.onAction(KeyAction.BACKSPACE)
            handler.postDelayed(backspaceRepeatTask, 380L)
        }
    }

    private fun commitPendingCharPointers() {
        val it = activePointers.entries.iterator()
        while (it.hasNext()) {
            val track = it.next().value
            if (!track.committed && !track.longPressHandled && track.key.spec.action == KeyAction.CHAR) {
                track.committed = true
                val out = if (track.flickTriggered && track.startKey.spec.longPressOutput.isNotEmpty()) {
                    track.startKey.spec.longPressOutput
                } else track.key.spec.output
                listener?.onKeyOutput(out)
                it.remove()
            }
        }
    }

    private fun handleMove(event: MotionEvent) {
        val idx = event.findPointerIndex(primaryPointerId)
        if (idx < 0) return
        val x = event.getX(idx)
        val y = event.getY(idx)
        val track = activePointers[primaryPointerId] ?: return
        if (track.key.spec.action == KeyAction.SPACE) {
            previewOverlay?.hide()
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
            return
        }
        if (activePointers.size == 1 && !track.committed && !track.longPressHandled) {
            if (track.startKey.spec.longPressOutput.isNotEmpty()) {
                val dyUp = track.downY - y
                val dxAbs = abs(x - track.downX)
                if (dyUp >= flickPreviewPx && dyUp > dxAbs * 1.2f) {
                    handler.removeCallbacks(longPressTask)
                    track.flickPreviewing = true
                    track.key = track.startKey
                    showOverlayPreview(track.startKey, track.startKey.spec.longPressOutput)
                    if (dyUp >= flickCommitPx && !track.flickTriggered) {
                        track.flickTriggered = true
                        fireHaptic()
                    }
                    invalidate()
                    return
                }
                if (track.flickPreviewing) {
                    track.flickPreviewing = false
                    track.flickTriggered = false
                    if (!track.startKey.spec.isFunc) showOverlayPreview(track.startKey, track.startKey.spec.label)
                    else previewOverlay?.hide()
                }
            }
            if (track.key.spec.action == KeyAction.CHAR) {
                val slid = findKey(x, y)
                if (slid != null && !slid.spec.isFunc && slid.spec.action == KeyAction.CHAR && slid !== track.key) {
                    handler.removeCallbacks(longPressTask)
                    track.key = slid
                    showOverlayPreview(slid, slid.spec.label)
                    if (slid.spec.longPressOutput.isNotEmpty()) handler.postDelayed(longPressTask, 320L)
                    invalidate()
                }
            }
        }
    }

    private fun dispatchTrack(track: PointerTrack) {
        track.committed = true
        if (track.flickTriggered && track.startKey.spec.longPressOutput.isNotEmpty()) {
            listener?.onKeyOutput(track.startKey.spec.longPressOutput)
            return
        }
        when (val action = track.key.spec.action) {
            KeyAction.BACKSPACE -> Unit
            KeyAction.SPACE -> if (!spaceMoved) listener?.onAction(KeyAction.SPACE)
            KeyAction.CHAR -> listener?.onKeyOutput(track.key.spec.output)
            else -> listener?.onAction(action)
        }
    }

    private fun findKey(x: Float, y: Float): DrawnKey? {
        drawnKeys.firstOrNull { it.rect.contains(x, y) }?.let { return it }
        var best: DrawnKey? = null
        var bestDistSq = snapSlopSq
        for (dk in drawnKeys) {
            val r = dk.rect
            val dx = if (x < r.left) r.left - x else if (x > r.right) x - r.right else 0f
            val dy = if (y < r.top) r.top - y else if (y > r.bottom) y - r.bottom else 0f
            val d2 = dx * dx + dy * dy
            if (d2 < bestDistSq) {
                bestDistSq = d2
                best = dk
            }
        }
        return best
    }

    private fun showOverlayPreview(dk: DrawnKey, label: String) {
        val ov = previewOverlay ?: return
        if (!popupEnabled || !isAttachedToWindow || !ov.isAttachedToWindow) return
        getLocationInWindow(kbLoc)
        ov.getLocationInWindow(ovLoc)
        val dx = (kbLoc[0] - ovLoc[0]).toFloat()
        val dy = (kbLoc[1] - ovLoc[1]).toFloat()
        ov.show(label, dk.rect.left + dx, dk.rect.top + dy, dk.rect.right + dx)
    }

    private fun fireHaptic() {
        if (hapticEnabled) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
    }

    override fun onDetachedFromWindow() {
        handler.removeCallbacksAndMessages(null)
        activePointers.clear()
        previewOverlay?.hide()
        super.onDetachedFromWindow()
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
}
