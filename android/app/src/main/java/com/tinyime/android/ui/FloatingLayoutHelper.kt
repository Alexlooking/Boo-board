package com.tinyime.android.ui

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.tinyime.android.R
import com.tinyime.android.SmallWindowDetector
import com.tinyime.android.TinyLog
import kotlin.math.abs

/**
 * Coordinates docked, one-handed, and auto-small-window floating geometry using
 * explicit root sizing, GPU translationX/Y for smooth dragging, and aspect-locked scaling.
 */
class FloatingLayoutHelper(
    root: View,
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onLayoutChanged: () -> Unit,
    private val onPanelWidthChanged: (Int) -> Unit
) : FloatingTouchBinder.Host {

    private val imeRoot: FrameLayout = root.findViewById(R.id.imeRoot)
    private val imeCard: FrameLayout = root.findViewById(R.id.imeCard)
    private val composingTabRow: View = root.findViewById(R.id.composingTabRow)
    private val cardBodyRow: LinearLayout = root.findViewById(R.id.cardBodyRow)
    private val oneHandedGutter: View = root.findViewById(R.id.oneHandedGutter)
    private val mainColumn: LinearLayout = root.findViewById(R.id.mainColumn)
    private val floatingTopBar: View = root.findViewById(R.id.floatingTopBar)
    private val stripContainer: View = root.findViewById(R.id.stripContainer)
    private val panelHost: View = root.findViewById(R.id.panelHost)
    private val overlay: KeyPreviewOverlayView = root.findViewById(R.id.keyPreviewOverlay)
    private val floatingDragBar: View = root.findViewById(R.id.floatingDragBar)
    private val tvFloatDragHandle: TextView = root.findViewById(R.id.tvFloatDragHandle)
    private val tvResizeInfo: TextView = root.findViewById(R.id.tvResizeInfo)
    private val btnHeightMinus: TextView = root.findViewById(R.id.btnHeightMinus)
    private val btnHeightPlus: TextView = root.findViewById(R.id.btnHeightPlus)
    private val btnLangMode: View = root.findViewById(R.id.btnLangMode)
    private val tvModelBadge: View = root.findViewById(R.id.tvModelBadge)
    private val tbCompactViews: List<View> = listOf(
        R.id.btnFeatureMenu, R.id.btnClipboard, R.id.btnEmoji, R.id.btnUnicodeSymbols,
        R.id.btnTradToggle, R.id.btnSettings, R.id.btnHideKeyboard
    ).map { root.findViewById(it) }

    override val density = context.resources.displayMetrics.density
    override val isFloatingNow: Boolean get() = isFloating()
    override val baseWidthPx: Int get() = lastBaseW
    override val baseHeightPx: Int get() = lastBaseKbH
    override val currentFloatScale: Float get() = floatScale
    override val currentKbHeightDp: Int get() = kbHeightDp

    var savedUserMode: LayoutMode = LayoutMode.NORMAL; private set
    var panelWidthPx: Int = 0; private set
    private var autoSmallWindowFloating = false
    private var manualExitAutoFloat = false
    private var userPositionedFloat = false
    private var kbHeightDp = 284
    private var floatScale = 1.0f
    private var curFloatX = -1; private var curFloatY = -1
    private var lastIsLand = false; private var lastBaseW = 1; private var lastBaseKbH = 1
    private var lastFw = 0; private var lastCardH = 0; private var lastTabH = 0
    private var lastClampW = 0; private var lastClampH = 0
    private var lastEditorCenterX = -1f; private var lastFloatingApplied = false
    private val lastComputedFloatCardRect = Rect()

    init {
        imeRoot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (!isFloating() || lastFw <= 0 || lastCardH <= 0) return@addOnLayoutChangeListener
            val rw = imeRoot.width; val rh = imeRoot.height
            if (rw <= lastFw || rh <= lastCardH || (rw == lastClampW && rh == lastClampH)) return@addOnLayoutChangeListener
            lastClampW = rw; lastClampH = rh
            curFloatX = clampX(curFloatX, rw, lastFw)
            curFloatY = clampY(curFloatY, rh, lastCardH, lastIsLand)
            if (userPositionedFloat) saveFloatPos(lastIsLand, curFloatX, curFloatY)
            applyCardTranslation()
            imeRoot.post { onLayoutChanged() }
        }
    }

    fun effectiveMode(): LayoutMode = if (autoSmallWindowFloating && !manualExitAutoFloat) LayoutMode.FLOATING else savedUserMode
    fun isFloating(): Boolean = effectiveMode() == LayoutMode.FLOATING
    fun composingTabHeightPx(): Int = dp(if (isFloating()) 24f else 26f)
    fun setupDragAndResize(resizeDragBar: View, cornerHandle: View) =
        FloatingTouchBinder.bind(this, floatingTopBar, tvFloatDragHandle, cornerHandle, resizeDragBar)

    override fun beginFloatingDrag(): Pair<Int, Int> { userPositionedFloat = true; return curFloatX to curFloatY }
    override fun finishFloatingDrag() { saveFloatPos(lastIsLand, curFloatX, curFloatY); imeRoot.post { onLayoutChanged() } }
    override fun beginCornerScale(): Float { userPositionedFloat = true; return floatScale }
    override fun previewCornerScale(newScale: Float) { floatScale = newScale; applyGeometry(false) }
    override fun finishCornerScale() { prefs.edit().putFloat("float_scale", floatScale).apply(); saveFloatPos(lastIsLand, curFloatX, curFloatY); applyGeometry(true) }
    override fun previewResizeBar(floating: Boolean, newScale: Float, newHeightDp: Int) { if (floating) floatScale = newScale else kbHeightDp = newHeightDp; applyGeometry(false) }
    override fun finishResizeBar() { prefs.edit().putFloat("float_scale", floatScale).putInt("kb_height_dp", kbHeightDp).apply(); applyGeometry(true) }

    override fun moveFloatingTo(x: Int, y: Int) {
        if (lastFw <= 0 || lastCardH <= 0) return
        val cw = imeRoot.width.takeIf { it > lastFw } ?: lastClampW
        val ch = imeRoot.height.takeIf { it > lastCardH } ?: lastClampH
        curFloatX = clampX(x, cw, lastFw)
        curFloatY = clampY(y, ch, lastCardH, lastIsLand)
        applyCardTranslation()
    }

    fun reloadFromPrefs(applyNow: Boolean = true) {
        kbHeightDp = prefs.getInt("kb_height_dp", 284).coerceIn(220, 360)
        floatScale = prefs.getFloat("float_scale", 1.0f).coerceIn(0.72f, 1.38f)
        savedUserMode = runCatching { LayoutMode.valueOf(prefs.getString("kb_mode", LayoutMode.NORMAL.name) ?: LayoutMode.NORMAL.name) }.getOrDefault(LayoutMode.NORMAL)
        val (dw, dh) = SmallWindowDetector.getDisplaySize(context)
        lastIsLand = dw > dh; readSavedFloatPos(lastIsLand)
        if (applyNow) applyGeometry(notifyInsets = false)
    }

    fun onInputStart(isSmallWindow: Boolean, editorCenterX: Float, resetManualExit: Boolean, preserveAutoFloat: Boolean = false) {
        if (resetManualExit) manualExitAutoFloat = false
        if (!preserveAutoFloat || editorCenterX >= 0f) lastEditorCenterX = editorCenterX
        if (!preserveAutoFloat) autoSmallWindowFloating = isSmallWindow
        val (dw, dh) = SmallWindowDetector.getDisplaySize(context)
        val isLand = dw > dh
        if (isLand != lastIsLand || resetManualExit) { lastIsLand = isLand; readSavedFloatPos(isLand) }
        applyGeometry(notifyInsets = true)
    }

    fun onCursorSmallWindowUpdate(isSmallWindow: Boolean, editorCenterX: Float) {
        var needApply = isSmallWindow != autoSmallWindowFloating
        if (editorCenterX >= 0f) {
            if (!userPositionedFloat && abs(lastEditorCenterX - editorCenterX) > dp(24f)) needApply = true
            lastEditorCenterX = editorCenterX
        }
        autoSmallWindowFloating = isSmallWindow
        if (needApply) applyGeometry(notifyInsets = true)
    }

    fun onDisplayConfigChanged() {
        val (dw, dh) = SmallWindowDetector.getDisplaySize(context)
        lastIsLand = dw > dh; readSavedFloatPos(lastIsLand); applyGeometry(notifyInsets = true)
    }

    fun setManualMode(mode: LayoutMode) {
        if (mode == LayoutMode.NORMAL) { if (autoSmallWindowFloating) manualExitAutoFloat = true; savedUserMode = LayoutMode.NORMAL }
        else { manualExitAutoFloat = false; savedUserMode = mode }
        prefs.edit().putString("kb_mode", savedUserMode.name).apply(); applyGeometry(notifyInsets = true)
    }

    fun adjustSize(step: Int) {
        if (isFloating()) { floatScale = (floatScale + step * 0.08f).coerceIn(0.72f, 1.38f); prefs.edit().putFloat("float_scale", floatScale).apply() }
        else { kbHeightDp = (kbHeightDp + step * 16).coerceIn(220, 360); prefs.edit().putInt("kb_height_dp", kbHeightDp).apply() }
        applyGeometry(notifyInsets = true)
    }

    fun resetSize() {
        if (isFloating()) { floatScale = 1.0f; prefs.edit().putFloat("float_scale", 1.0f).apply() }
        else { kbHeightDp = 284; prefs.edit().putInt("kb_height_dp", 284).apply() }
        applyGeometry(notifyInsets = true)
    }

    fun getFloatingCardRectInWindow(outRect: Rect): Boolean {
        if (!isFloating()) return false
        if (cardBodyRow.width > 0 && cardBodyRow.height > 0) {
            val loc = IntArray(2); cardBodyRow.getLocationInWindow(loc)
            outRect.set(loc[0], loc[1], loc[0] + cardBodyRow.width, loc[1] + cardBodyRow.height); return true
        }
        return if (!lastComputedFloatCardRect.isEmpty) { outRect.set(lastComputedFloatCardRect); true } else false
    }

    fun applyGeometry(notifyInsets: Boolean = true) {
        val floating = isFloating()
        val (dw, dh) = SmallWindowDetector.getDisplaySize(context)
        val isLand = dw > dh; lastIsLand = isLand
        val transitioning = floating != lastFloatingApplied; lastFloatingApplied = floating
        imeRoot.setBackgroundColor(Color.TRANSPARENT); imeCard.setBackgroundColor(Color.TRANSPARENT)
        val newW = if (floating) applyFloatingGeometry(dw, dh, isLand, transitioning) else applyDockedGeometry(dw, dh, isLand)
        if (newW != panelWidthPx) { panelWidthPx = newW; onPanelWidthChanged(newW) }
        imeRoot.requestLayout()
        if (notifyInsets || transitioning) imeRoot.post { onLayoutChanged() }
    }

    private fun applyFloatingGeometry(dw: Int, dh: Int, isLand: Boolean, logNow: Boolean): Int {
        val baseW = if (isLand) minOf(dp(332f), (dw * 0.46f).toInt()) else minOf(dp(320f), (dw * 0.84f).toInt())
        val baseKbH = if (isLand) minOf(dp(190f), (dh * 0.52f).toInt()) else dp(216f)
        lastBaseW = baseW.coerceAtLeast(1); lastBaseKbH = baseKbH.coerceAtLeast(1)

        val minW = dp(236f); val maxW = (dw * if (isLand) 0.66f else 0.94f).toInt().coerceAtLeast(minW)
        val minKbH = dp(138f); val maxKbH = (dh * if (isLand) 0.64f else 0.56f).toInt().coerceAtLeast(minKbH)
        var fw = (baseW * floatScale).toInt().coerceIn(minW, maxW)
        var kbH = (baseKbH * floatScale).toInt().coerceIn(minKbH, maxKbH)
        val s = minOf(fw.toFloat() / lastBaseW, kbH.toFloat() / lastBaseKbH)
        fw = (baseW * s).toInt().coerceIn(minW, maxW); kbH = (baseKbH * s).toInt().coerceIn(minKbH, maxKbH)

        val stripH = (dp(44f) * s.coerceIn(0.78f, 1.15f)).toInt().coerceIn(dp(34f), dp(52f))
        val topPillH = dp(18f); val bottomH = dp(32f); val tabH = dp(24f)
        var cardH = tabH + topPillH + stripH + kbH + bottomH
        val maxCardH = (dh * 0.88f).toInt().coerceAtLeast(dp(220f))
        if (cardH > maxCardH) {
            val availKb = (maxCardH - tabH - topPillH - stripH - bottomH).coerceAtLeast(minKbH)
            fw = (fw * availKb.toFloat() / kbH.coerceAtLeast(1)).toInt().coerceIn(minW, maxW)
            kbH = availKb; cardH = tabH + topPillH + stripH + kbH + bottomH
        }
        lastFw = fw; lastCardH = cardH; lastTabH = tabH
        val clampW = imeRoot.width.takeIf { it >= dw * 0.72f && it > fw } ?: dw
        val clampH = imeRoot.height.takeIf { it >= dh * 0.72f && it > cardH } ?: dh
        lastClampW = clampW; lastClampH = clampH

        if (!userPositionedFloat) {
            val targetCx = when {
                isLand && lastEditorCenterX >= 0f && lastEditorCenterX < dw * 0.45f -> dw * 0.58f
                isLand && lastEditorCenterX > dw * 0.55f -> dw * 0.42f
                else -> dw * 0.50f
            }
            curFloatX = (targetCx - fw / 2f).toInt()
            curFloatY = if (isLand) ((clampH - cardH) / 2 + dp(8f)) else (clampH - cardH - dp(68f))
        }
        curFloatX = clampX(curFloatX, clampW, fw); curFloatY = clampY(curFloatY, clampH, cardH, isLand)

        updateChildHeights(tabH, stripH, kbH, cardH, dh)
        cardBodyRow.setBackgroundResource(R.drawable.bg_floating_card); cardBodyRow.clipToOutline = true; cardBodyRow.elevation = dp(8f).toFloat()
        mainColumn.setPadding(0, 0, 0, 0)
        imeCard.layoutParams = FrameLayout.LayoutParams(fw, cardH, Gravity.TOP or Gravity.START)
        applyCardTranslation()
        oneHandedGutter.visibility = View.GONE; floatingTopBar.visibility = View.VISIBLE; floatingDragBar.visibility = View.VISIBLE
        applyCompactToolbar(fw)
        val pct = (floatScale * 100).toInt()
        tvFloatDragHandle.text = "≡ 拖动 · $pct%"; btnHeightMinus.text = "-8%"; btnHeightPlus.text = "+8%"
        tvResizeInfo.text = "悬浮缩放: $pct% (${(fw / density).toInt()}×${(kbH / density).toInt()}dp)"
        if (logNow) TinyLog.i("FloatGeom", "dw=$dw dh=$dh root=${imeRoot.width}x${imeRoot.height} fw=$fw cardH=$cardH pos=($curFloatX,$curFloatY) scale=$pct%")
        return fw
    }

    private fun applyDockedGeometry(dw: Int, dh: Int, isLand: Boolean): Int {
        val rawKb = dp(kbHeightDp.toFloat())
        val kbH = if (isLand) minOf(rawKb, (dh * 0.48f).toInt().coerceAtLeast(dp(156f))) else rawKb
        val tabH = dp(26f); val stripH = dp(52f); val cardH = tabH + stripH + kbH + dp(10f)
        lastFw = 0; lastCardH = 0; lastClampW = 0; lastClampH = 0; imeCard.translationX = 0f; imeCard.translationY = 0f
        updateChildHeights(tabH, stripH, kbH, cardH, cardH)
        cardBodyRow.clipToOutline = false; cardBodyRow.elevation = 0f
        cardBodyRow.setBackgroundColor(ContextCompat.getColor(context, R.color.ime_bg)); mainColumn.setPadding(0, 0, 0, dp(10f))
        imeCard.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cardH, Gravity.BOTTOM)
        lastComputedFloatCardRect.setEmpty(); floatingTopBar.visibility = View.GONE; floatingDragBar.visibility = View.GONE; applyCompactToolbar(dw)
        val effMode = effectiveMode()
        if (effMode == LayoutMode.ONE_HANDED_LEFT || effMode == LayoutMode.ONE_HANDED_RIGHT) {
            oneHandedGutter.layoutParams = LinearLayout.LayoutParams((dw * 0.18f).toInt().coerceAtLeast(dp(52f)), ViewGroup.LayoutParams.MATCH_PARENT)
            oneHandedGutter.visibility = View.VISIBLE
            val wantIdx = if (effMode == LayoutMode.ONE_HANDED_RIGHT) 0 else 1
            if (cardBodyRow.indexOfChild(oneHandedGutter) != wantIdx) { cardBodyRow.removeView(oneHandedGutter); cardBodyRow.addView(oneHandedGutter, wantIdx) }
        } else oneHandedGutter.visibility = View.GONE
        tvResizeInfo.text = "当前高度: $kbHeightDp dp"; btnHeightMinus.text = "-16"; btnHeightPlus.text = "+16"
        return dw
    }

    private fun updateChildHeights(tabH: Int, stripH: Int, kbH: Int, overlayH: Int, rootH: Int) {
        (imeRoot.layoutParams ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, rootH)).let { it.height = rootH; imeRoot.layoutParams = it }
        composingTabRow.layoutParams = (composingTabRow.layoutParams as LinearLayout.LayoutParams).apply { height = tabH }
        stripContainer.layoutParams = (stripContainer.layoutParams as LinearLayout.LayoutParams).apply { height = stripH }
        panelHost.layoutParams = (panelHost.layoutParams as LinearLayout.LayoutParams).apply { height = kbH }
        overlay.layoutParams = (overlay.layoutParams as FrameLayout.LayoutParams).apply { height = overlayH }
    }

    private fun applyCardTranslation() {
        imeCard.translationX = curFloatX.toFloat(); imeCard.translationY = curFloatY.toFloat()
        lastComputedFloatCardRect.set(curFloatX, curFloatY + lastTabH, curFloatX + lastFw, curFloatY + lastCardH)
    }

    private fun applyCompactToolbar(widthPx: Int) {
        val (szDp, langDp, hideBadge) = when {
            widthPx in 1 until dp(276f) -> Triple(27f, 34f, true)
            widthPx in dp(276f) until dp(344f) -> Triple(31f, 40f, true)
            else -> Triple(36f, 48f, false)
        }
        val sz = dp(szDp)
        tbCompactViews.forEach { v -> v.layoutParams = v.layoutParams.apply { width = sz; height = sz } }
        btnLangMode.layoutParams = btnLangMode.layoutParams.apply { width = dp(langDp); height = sz }
        tvModelBadge.visibility = if (hideBadge) View.GONE else View.VISIBLE
    }

    private fun clampX(x: Int, boundW: Int, fw: Int): Int { val m = dp(4f); return x.coerceIn(m, (boundW - fw - m).coerceAtLeast(m)) }
    private fun clampY(y: Int, boundH: Int, cardH: Int, isLand: Boolean): Int { val tm = dp(4f); val bm = dp(if (isLand) 18f else 28f); return y.coerceIn(tm, (boundH - cardH - bm).coerceAtLeast(tm)) }

    private fun readSavedFloatPos(isLand: Boolean) {
        curFloatX = prefs.getInt(if (isLand) "float_x_land" else "float_x_port", -1)
        curFloatY = prefs.getInt(if (isLand) "float_y_land" else "float_y_port", -1)
        userPositionedFloat = curFloatX >= 0 && curFloatY >= 0
    }

    private fun saveFloatPos(isLand: Boolean, x: Int, y: Int) {
        userPositionedFloat = true
        prefs.edit().putInt(if (isLand) "float_x_land" else "float_x_port", x).putInt(if (isLand) "float_y_land" else "float_y_port", y).apply()
    }

    private fun dp(v: Float): Int = (v * density).toInt()
}
