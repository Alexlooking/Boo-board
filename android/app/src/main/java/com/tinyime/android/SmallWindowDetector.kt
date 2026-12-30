package com.tinyime.android

import android.content.Context
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.RectF
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import kotlin.math.abs
import kotlin.math.hypot

data class SmallWindowSignal(
    val isSmallWindow: Boolean,
    val reason: String,
    val editorCenterX: Float = -1f
)

/**
 * Multi-signal detector for HyperOS/MIUI freeform small windows and AOSP freeform containers.
 * Combines immediate Settings/EditorInfo/Window checks with CursorAnchorInfo scale & bounds signals.
 */
object SmallWindowDetector {

    private val matrixVals = FloatArray(9)
    private var lastInitSig = ""
    private var lastCursorSig = ""

    fun detectImmediate(
        service: InputMethodService,
        info: EditorInfo?,
        currentlyFloating: Boolean = false
    ): SmallWindowSignal {
        val focusedPkg = info?.packageName.orEmpty()
        val ffState = readFreeformState(service)
        val ffPkgs = readFreeformPackages(service)
        val pkgMatched = focusedPkg.isNotEmpty() && ffPkgs.contains(focusedPkg) && ffState != -1

        val (extrasHint, extraKeys) = inspectExtras(info?.extras)
        val (realW, realH) = getDisplaySize(service)
        val decorW = service.window?.window?.decorView?.width ?: 0
        val decorConstrained = !currentlyFloating && realW > 0 &&
            decorW in 1 until (realW * 0.85f).toInt() && decorW != realH

        val result = when {
            pkgMatched -> SmallWindowSignal(true, "miui_pkg")
            extrasHint -> SmallWindowSignal(true, "editor_extras")
            decorConstrained -> SmallWindowSignal(true, "ime_win_constrained")
            else -> SmallWindowSignal(false, "normal_init")
        }
        val initSig = "$focusedPkg|${result.isSmallWindow}|${result.reason}|$ffState"
        if (initSig != lastInitSig) {
            lastInitSig = initSig
            TinyLog.i(
                "WinDetect",
                "init pkg=$focusedPkg ffState=$ffState ffPkgs=${ffPkgs.joinToString("/")} " +
                    "ext=${extraKeys.take(6).joinToString(",")} decorW=$decorW/$realW -> " +
                    "${result.isSmallWindow}(${result.reason})"
            )
        }
        return result
    }

    fun requestCursorUpdatesSafely(ic: InputConnection?) {
        if (ic == null) return
        val baseMode = InputConnection.CURSOR_UPDATE_IMMEDIATE or InputConnection.CURSOR_UPDATE_MONITOR
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val filter = InputConnection.CURSOR_UPDATE_FILTER_EDITOR_BOUNDS or
                InputConnection.CURSOR_UPDATE_FILTER_INSERTION_MARKER
            val ok = runCatching { ic.requestCursorUpdates(baseMode, filter) }.getOrDefault(false)
            if (ok) return
        }
        runCatching { ic.requestCursorUpdates(baseMode) }
    }

    fun detectFromCursor(
        service: InputMethodService,
        cursorInfo: CursorAnchorInfo,
        info: EditorInfo?
    ): SmallWindowSignal? {
        val m: Matrix = cursorInfo.matrix
        m.getValues(matrixVals)
        val scaleX = hypot(matrixVals[Matrix.MSCALE_X].toDouble(), matrixVals[Matrix.MSKEW_Y].toDouble()).toFloat()
        val scaleY = hypot(matrixVals[Matrix.MSKEW_X].toDouble(), matrixVals[Matrix.MSCALE_Y].toDouble()).toFloat()

        var screenEditorRect: RectF? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val eb = cursorInfo.editorBoundsInfo?.editorBounds
            if (eb != null && !eb.isEmpty) {
                val r = RectF(eb)
                m.mapRect(r)
                screenEditorRect = r
            }
        }
        val editorCenterX = resolveEditorCenterX(cursorInfo, m, screenEditorRect)
        val (screenW, _) = getDisplaySize(service)
        val focusedPkg = info?.packageName.orEmpty()
        val ffState = readFreeformState(service)
        val pkgMatched = focusedPkg.isNotEmpty() && readFreeformPackages(service).contains(focusedPkg) && ffState != -1

        val result = when {
            scaleX in 0.15f..0.93f && scaleY in 0.15f..0.93f && abs(scaleX - scaleY) < 0.10f ->
                SmallWindowSignal(true, "cursor_scale=${"%.2f".format(scaleX)}", editorCenterX)
            ffState >= 0 && screenEditorRect != null && screenEditorRect.width() > 0f &&
                screenW > 0 && screenEditorRect.width() < screenW * 0.62f ->
                SmallWindowSignal(true, "ff_bounds", editorCenterX)
            !pkgMatched && scaleX >= 0.95f && scaleY >= 0.95f ->
                SmallWindowSignal(false, "scale1", editorCenterX)
            else -> null
        } ?: return null

        val sig = "$focusedPkg|${result.isSmallWindow}|${result.reason}"
        if (sig != lastCursorSig) {
            lastCursorSig = sig
            val ew = screenEditorRect?.width()?.toInt() ?: -1
            TinyLog.i(
                "WinDetect",
                "cursor pkg=$focusedPkg scale=${"%.2f".format(scaleX)}x${"%.2f".format(scaleY)} " +
                    "ffState=$ffState edW=$ew/$screenW cx=${editorCenterX.toInt()} -> " +
                    "${result.isSmallWindow}(${result.reason})"
            )
        }
        return result
    }

    fun getDisplaySize(context: Context): Pair<Int, Int> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b: Rect? = runCatching {
                (context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager)?.maximumWindowMetrics?.bounds
            }.getOrNull()
            if (b != null && b.width() > 0 && b.height() > 0) return b.width() to b.height()
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    private fun resolveEditorCenterX(
        cursorInfo: CursorAnchorInfo,
        m: Matrix,
        screenEditorRect: RectF?
    ): Float {
        if (screenEditorRect != null && screenEditorRect.width() > 0f) return screenEditorRect.centerX()
        val lx = cursorInfo.insertionMarkerHorizontal
        val ly = cursorInfo.insertionMarkerTop
        if (!lx.isNaN() && !ly.isNaN()) {
            val pts = floatArrayOf(lx, ly)
            m.mapPoints(pts)
            return pts[0]
        }
        return -1f
    }

    private fun readFreeformState(context: Context): Int = runCatching {
        val cr = context.contentResolver
        val sec = runCatching { Settings.Secure.getInt(cr, "freeform_window_state", -1) }.getOrDefault(-1)
        if (sec != -1) sec else runCatching { Settings.Global.getInt(cr, "freeform_window_state", -1) }.getOrDefault(-1)
    }.getOrDefault(-1)

    private fun readFreeformPackages(context: Context): Set<String> = runCatching {
        val cr = context.contentResolver
        listOfNotNull(
            runCatching { Settings.Secure.getString(cr, "freeform_package_name") }.getOrNull(),
            runCatching { Settings.Global.getString(cr, "freeform_package_name") }.getOrNull(),
            runCatching { Settings.Secure.getString(cr, "miui_freeform_package_name") }.getOrNull()
        )
            .flatMap { it.split(',', ';', ' ', '\n') }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }.getOrDefault(emptySet())

    @Suppress("DEPRECATION")
    private fun inspectExtras(extras: Bundle?): Pair<Boolean, List<String>> {
        if (extras == null || extras.isEmpty) return false to emptyList()
        val keys = runCatching { extras.keySet().toList() }.getOrDefault(emptyList())
        val hint = keys.any { k ->
            val lk = k.lowercase()
            if (!lk.contains("freeform") && !lk.contains("small_window") && !lk.contains("mini_window")) {
                false
            } else {
                when (val v = runCatching { extras.get(k) }.getOrNull()) {
                    is Boolean -> v
                    is Number -> v.toInt() != 0
                    is String -> v.isNotBlank() && !v.equals("false", true) && v != "0"
                    else -> false
                }
            }
        }
        return hint to keys
    }
}
