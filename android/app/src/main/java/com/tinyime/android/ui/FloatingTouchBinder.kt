package com.tinyime.android.ui

import android.annotation.SuppressLint
import android.view.MotionEvent
import android.view.View

/**
 * Attaches touch drag-to-move, corner proportional scaling, and vertical resize bar listeners
 * for FloatingLayoutHelper.
 */
@SuppressLint("ClickableViewAccessibility")
internal object FloatingTouchBinder {

    interface Host {
        val isFloatingNow: Boolean
        val baseWidthPx: Int
        val baseHeightPx: Int
        val currentFloatScale: Float
        val currentKbHeightDp: Int
        val density: Float
        fun beginFloatingDrag(): Pair<Int, Int>
        fun moveFloatingTo(x: Int, y: Int)
        fun finishFloatingDrag()
        fun beginCornerScale(): Float
        fun previewCornerScale(newScale: Float)
        fun finishCornerScale()
        fun previewResizeBar(floating: Boolean, newScale: Float, newHeightDp: Int)
        fun finishResizeBar()
    }

    fun bind(host: Host, topDragBar: View, bottomDragHandle: View, cornerHandle: View, resizeDragBar: View) {
        val dragMove = object : View.OnTouchListener {
            var downX = 0f; var downY = 0f; var origX = 0; var origY = 0
            override fun onTouch(v: View, ev: MotionEvent): Boolean {
                if (!host.isFloatingNow) return false
                return when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        val (ox, oy) = host.beginFloatingDrag()
                        downX = ev.rawX; downY = ev.rawY; origX = ox; origY = oy; true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        host.moveFloatingTo(origX + (ev.rawX - downX).toInt(), origY + (ev.rawY - downY).toInt())
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { host.finishFloatingDrag(); true }
                    else -> false
                }
            }
        }
        topDragBar.setOnTouchListener(dragMove)
        bottomDragHandle.setOnTouchListener(dragMove)

        var cDownX = 0f; var cDownY = 0f; var cStartScale = 1f
        cornerHandle.setOnTouchListener { _, ev ->
            if (!host.isFloatingNow) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { cDownX = ev.rawX; cDownY = ev.rawY; cStartScale = host.beginCornerScale(); true }
                MotionEvent.ACTION_MOVE -> {
                    val delta = (((ev.rawX - cDownX) / host.baseWidthPx.coerceAtLeast(1)) +
                        ((ev.rawY - cDownY) / host.baseHeightPx.coerceAtLeast(1))) * 0.5f
                    host.previewCornerScale((cStartScale + delta).coerceIn(0.72f, 1.38f)); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { host.finishCornerScale(); true }
                else -> false
            }
        }

        var rStartY = 0f; var rStartScale = 1f; var rStartDp = 284
        resizeDragBar.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    rStartY = ev.rawY; rStartScale = host.currentFloatScale; rStartDp = host.currentKbHeightDp; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = rStartY - ev.rawY
                    val fl = host.isFloatingNow
                    val ns = (rStartScale + dy / (200f * host.density)).coerceIn(0.72f, 1.38f)
                    val ndp = (rStartDp + (dy / host.density).toInt()).coerceIn(220, 360)
                    host.previewResizeBar(fl, ns, ndp); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { host.finishResizeBar(); true }
                else -> false
            }
        }
    }
}
