package com.tinyime.android.ui

import android.annotation.SuppressLint
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Rect
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R

enum class ActivePanel { KEYBOARD, EXPANDED, MENU, RESIZE, CLIPBOARD, EMOJI }
enum class LayoutMode { NORMAL, ONE_HANDED_LEFT, ONE_HANDED_RIGHT, FLOATING }

/**
 * Coordinates Gboard panels (Expanded Single-Char, Menu, Height Resize, Clipboard, Emoji)
 * and layout modes (Normal, Left/Right One-Handed, Draggable Floating).
 */
@SuppressLint("ClickableViewAccessibility")
class KeyboardPanelController(
    private val root: View,
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onCommitText: (String) -> Unit,
    private val onBackspace: () -> Unit,
    private val onToggleTrad: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onFilterChanged: (Boolean) -> Unit,
    private val onLayoutChanged: () -> Unit
) {
    private val imeRoot: FrameLayout = root.findViewById(R.id.imeRoot)
    private val imeCard: FrameLayout = root.findViewById(R.id.imeCard)
    private val cardBodyRow: LinearLayout = root.findViewById(R.id.cardBodyRow)
    private val oneHandedGutter: View = root.findViewById(R.id.oneHandedGutter)
    private val panelHost: View = root.findViewById(R.id.panelHost)
    private val overlay: KeyPreviewOverlayView = root.findViewById(R.id.keyPreviewOverlay)
    private val floatingDragBar: View = root.findViewById(R.id.floatingDragBar)
    private val btnExpand: ImageView = root.findViewById(R.id.btnExpand)
    private val tvResizeInfo: TextView = root.findViewById(R.id.tvResizeInfo)
    private val tileCloudToggle: TextView = root.findViewById(R.id.tileCloudToggle)
    private val btnFilterAll: TextView = root.findViewById(R.id.btnFilterAll)
    private val btnFilterSingle: TextView = root.findViewById(R.id.btnFilterSingle)
    private val tvClipEmpty: View = root.findViewById(R.id.tvClipEmpty)

    private val panelViews: Map<ActivePanel, View> = mapOf(
        ActivePanel.KEYBOARD to root.findViewById(R.id.keyboardView),
        ActivePanel.EXPANDED to root.findViewById(R.id.expandedPanel),
        ActivePanel.MENU to root.findViewById(R.id.featureMenuPanel),
        ActivePanel.RESIZE to root.findViewById(R.id.resizePanel),
        ActivePanel.CLIPBOARD to root.findViewById(R.id.clipboardPanel),
        ActivePanel.EMOJI to root.findViewById(R.id.emojiPanel)
    )

    val clipStore = ClipboardStore(context)
    private val emojiCatalog = EmojiCatalog(prefs)
    private val clipAdapter = ClipboardAdapter(
        onPaste = { onCommitText(it.text); showPanel(ActivePanel.KEYBOARD) },
        onPin = { clipStore.togglePin(it.id); refreshClipboard() },
        onDelete = { clipStore.delete(it.id); refreshClipboard() }
    )
    private val emojiAdapter = EmojiAdapter { emojiCatalog.recordUse(it); onCommitText(it) }

    var activePanel: ActivePanel = ActivePanel.KEYBOARD; private set
    var singleCharOnly: Boolean = false; private set
    var layoutMode: LayoutMode = LayoutMode.NORMAL; private set
    private var kbHeightDp = 284
    private var floatX = -1
    private var floatY = -1
    private var currentEmojiCatId = "recent"
    private val emojiTabViews = ArrayList<TextView>(8)
    private val density = context.resources.displayMetrics.density

    init {
        setupAdaptersAndTabs()
        bindButtons()
        setupDragHandlers()
        reloadFromPrefs()
        showPanel(ActivePanel.KEYBOARD)
    }

    fun isFloating(): Boolean = layoutMode == LayoutMode.FLOATING

    fun composingTabHeightPx(): Int = dp(26f)

    fun getFloatingCardRectInWindow(outRect: Rect): Boolean {
        if (layoutMode != LayoutMode.FLOATING || cardBodyRow.width <= 0 || cardBodyRow.height <= 0) return false
        val loc = IntArray(2)
        cardBodyRow.getLocationInWindow(loc)
        outRect.set(loc[0], loc[1], loc[0] + cardBodyRow.width, loc[1] + cardBodyRow.height)
        return true
    }

    fun reloadFromPrefs() {
        kbHeightDp = prefs.getInt("kb_height_dp", 284).coerceIn(220, 360)
        layoutMode = runCatching {
            LayoutMode.valueOf(prefs.getString("kb_mode", LayoutMode.NORMAL.name) ?: LayoutMode.NORMAL.name)
        }.getOrDefault(LayoutMode.NORMAL)
        floatX = prefs.getInt("float_x", -1)
        floatY = prefs.getInt("float_y", -1)
        refreshCloudTile()
        applyLayoutGeometry()
    }

    fun showPanel(panel: ActivePanel) {
        activePanel = panel
        panelViews.forEach { (p, v) -> v.visibility = if (p == panel) View.VISIBLE else View.GONE }
        btnExpand.rotation = if (panel == ActivePanel.EXPANDED) 180f else 0f
        if (panel == ActivePanel.CLIPBOARD) refreshClipboard()
        if (panel == ActivePanel.EMOJI) selectEmojiCategory(currentEmojiCatId)
        if (panel == ActivePanel.MENU) refreshCloudTile()
    }

    fun setSingleCharFilter(singleOnly: Boolean) {
        singleCharOnly = singleOnly
        val fgSel = ContextCompat.getColor(context, R.color.ime_chip_selected_fg)
        val fgNorm = ContextCompat.getColor(context, R.color.ime_text_primary)
        btnFilterAll.setBackgroundResource(if (!singleOnly) R.drawable.bg_candidate_chip else R.drawable.bg_panel_tile)
        btnFilterAll.setTextColor(if (!singleOnly) fgSel else fgNorm)
        btnFilterSingle.setBackgroundResource(if (singleOnly) R.drawable.bg_candidate_chip else R.drawable.bg_panel_tile)
        btnFilterSingle.setTextColor(if (singleOnly) fgSel else fgNorm)
        onFilterChanged(singleOnly)
    }

    fun captureClipboard(cm: ClipboardManager?) {
        clipStore.captureFromManager(cm)
        if (activePanel == ActivePanel.CLIPBOARD) refreshClipboard()
    }

    private fun refreshClipboard() {
        val list = clipStore.entries()
        clipAdapter.submitList(list)
        tvClipEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun setupAdaptersAndTabs() {
        root.findViewById<RecyclerView>(R.id.rvClipboard).apply {
            layoutManager = GridLayoutManager(context, 2); adapter = clipAdapter
        }
        root.findViewById<RecyclerView>(R.id.rvEmoji).apply {
            layoutManager = GridLayoutManager(context, 7); adapter = emojiAdapter
        }
        val tabRow = root.findViewById<LinearLayout>(R.id.emojiTabRow)
        for (cat in emojiCatalog.categories) {
            val tv = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                text = cat.icon; textSize = 17f; gravity = Gravity.CENTER
                setOnClickListener { selectEmojiCategory(cat.id) }
            }
            emojiTabViews.add(tv); tabRow.addView(tv)
        }
    }

    private fun selectEmojiCategory(catId: String) {
        currentEmojiCatId = catId
        emojiAdapter.submitList(emojiCatalog.emojisFor(catId))
        emojiCatalog.categories.forEachIndexed { idx, cat ->
            emojiTabViews[idx].setBackgroundResource(if (cat.id == catId) R.drawable.bg_candidate_chip else R.drawable.bg_candidate_item)
        }
    }

    private fun bindButtons() {
        root.findViewById<View>(R.id.btnFeatureMenu).setOnClickListener { togglePanel(ActivePanel.MENU) }
        root.findViewById<View>(R.id.btnClipboard).setOnClickListener { togglePanel(ActivePanel.CLIPBOARD) }
        root.findViewById<View>(R.id.btnEmoji).setOnClickListener { togglePanel(ActivePanel.EMOJI) }
        btnExpand.setOnClickListener { togglePanel(ActivePanel.EXPANDED) }
        root.findViewById<View>(R.id.btnExpandedClose).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        btnFilterAll.setOnClickListener { setSingleCharFilter(false) }
        btnFilterSingle.setOnClickListener { setSingleCharFilter(true) }
        root.findViewById<View>(R.id.tileResize).setOnClickListener { showPanel(ActivePanel.RESIZE) }
        root.findViewById<View>(R.id.btnQuickResize).setOnClickListener { showPanel(ActivePanel.RESIZE) }
        root.findViewById<View>(R.id.tileOneHand).setOnClickListener {
            val isOneHand = layoutMode == LayoutMode.ONE_HANDED_RIGHT || layoutMode == LayoutMode.ONE_HANDED_LEFT
            setLayoutMode(if (isOneHand) LayoutMode.NORMAL else LayoutMode.ONE_HANDED_RIGHT); showPanel(ActivePanel.KEYBOARD)
        }
        root.findViewById<View>(R.id.tileFloating).setOnClickListener {
            setLayoutMode(if (isFloating()) LayoutMode.NORMAL else LayoutMode.FLOATING); showPanel(ActivePanel.KEYBOARD)
        }
        root.findViewById<View>(R.id.btnExitFloat).setOnClickListener { setLayoutMode(LayoutMode.NORMAL) }
        root.findViewById<View>(R.id.btnSwapHand).setOnClickListener {
            setLayoutMode(if (layoutMode == LayoutMode.ONE_HANDED_RIGHT) LayoutMode.ONE_HANDED_LEFT else LayoutMode.ONE_HANDED_RIGHT)
        }
        root.findViewById<View>(R.id.btnExitOneHand).setOnClickListener { setLayoutMode(LayoutMode.NORMAL) }
        tileCloudToggle.setOnClickListener {
            prefs.edit().putBoolean("cloud_search", !prefs.getBoolean("cloud_search", true)).apply(); refreshCloudTile()
        }
        root.findViewById<View>(R.id.tileTradToggle).setOnClickListener { onToggleTrad(); showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.tileFullSettings).setOnClickListener { onOpenSettings() }
        root.findViewById<View>(R.id.btnHeightMinus).setOnClickListener { adjustHeightDp(-16) }
        root.findViewById<View>(R.id.btnHeightPlus).setOnClickListener { adjustHeightDp(16) }
        root.findViewById<View>(R.id.btnHeightReset).setOnClickListener { kbHeightDp = 284; saveHeightAndApply() }
        root.findViewById<View>(R.id.btnResizeDone).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnClipClear).setOnClickListener { clipStore.clearUnpinned(); refreshClipboard() }
        root.findViewById<View>(R.id.btnClipClose).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnEmojiBack).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnEmojiBackspace).setOnClickListener { onBackspace() }
    }

    private fun togglePanel(target: ActivePanel) = showPanel(if (activePanel == target) ActivePanel.KEYBOARD else target)

    private fun setupDragHandlers() {
        var rStartY = 0f; var rStartDp = 284
        root.findViewById<View>(R.id.resizeDragBar).setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { rStartY = ev.rawY; rStartDp = kbHeightDp; true }
                MotionEvent.ACTION_MOVE -> {
                    kbHeightDp = (rStartDp + ((rStartY - ev.rawY) / density).toInt()).coerceIn(220, 360)
                    applyLayoutGeometry(); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> { saveHeightAndApply(); true }
                else -> false
            }
        }
        var dDownX = 0f; var dDownY = 0f; var oX = 0; var oY = 0
        root.findViewById<View>(R.id.tvFloatDragHandle).setOnTouchListener { _, ev ->
            if (!isFloating()) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dDownX = ev.rawX; dDownY = ev.rawY; oX = floatX; oY = floatY; true }
                MotionEvent.ACTION_MOVE -> {
                    floatX = oX + (ev.rawX - dDownX).toInt(); floatY = oY + (ev.rawY - dDownY).toInt()
                    applyLayoutGeometry(); true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    prefs.edit().putInt("float_x", floatX).putInt("float_y", floatY).apply(); true
                }
                else -> false
            }
        }
    }

    private fun adjustHeightDp(delta: Int) { kbHeightDp = (kbHeightDp + delta).coerceIn(220, 360); saveHeightAndApply() }
    private fun saveHeightAndApply() { prefs.edit().putInt("kb_height_dp", kbHeightDp).apply(); applyLayoutGeometry() }
    private fun setLayoutMode(mode: LayoutMode) { layoutMode = mode; prefs.edit().putString("kb_mode", mode.name).apply(); applyLayoutGeometry() }
    private fun refreshCloudTile() { tileCloudToggle.text = "☁\n联网搜词: ${if (prefs.getBoolean("cloud_search", true)) "开" else "关"}" }

    private fun applyLayoutGeometry() {
        val dm = context.resources.displayMetrics
        val sw = dm.widthPixels; val sh = dm.heightPixels; val floating = isFloating()
        val panelPx = dp(kbHeightDp.toFloat())
        val cardH = dp(26f) + dp(52f) + panelPx + dp(if (floating) 38f else 10f)
        tvResizeInfo.text = "当前高度: $kbHeightDp dp"
        panelHost.layoutParams = (panelHost.layoutParams as LinearLayout.LayoutParams).apply { height = panelPx }
        overlay.layoutParams = (overlay.layoutParams as FrameLayout.LayoutParams).apply { height = cardH }

        val rootLp = imeRoot.layoutParams ?: ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cardH)
        imeRoot.setBackgroundColor(Color.TRANSPARENT)
        imeCard.setBackgroundColor(Color.TRANSPARENT)
        if (floating) {
            val fw = (sw * 0.84f).toInt().coerceAtLeast(dp(260f))
            if (floatX < 0) floatX = (sw - fw) / 2
            if (floatY < 0) floatY = (sh - cardH - dp(96f)).coerceAtLeast(dp(48f))
            floatX = floatX.coerceIn(0, (sw - fw).coerceAtLeast(0))
            floatY = floatY.coerceIn(dp(48f), ((sh * 0.90f).toInt() - cardH).coerceAtLeast(dp(48f)))
            rootLp.height = ViewGroup.LayoutParams.MATCH_PARENT
            imeRoot.layoutParams = rootLp
            cardBodyRow.setBackgroundResource(R.drawable.bg_floating_card)
            imeCard.layoutParams = FrameLayout.LayoutParams(fw, cardH, Gravity.TOP or Gravity.START).apply { leftMargin = floatX; topMargin = floatY }
            oneHandedGutter.visibility = View.GONE; floatingDragBar.visibility = View.VISIBLE
        } else {
            val bgColor = ContextCompat.getColor(context, R.color.ime_bg)
            rootLp.height = cardH
            imeRoot.layoutParams = rootLp
            cardBodyRow.setBackgroundColor(bgColor)
            imeCard.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cardH, Gravity.BOTTOM)
            floatingDragBar.visibility = View.GONE
            applyOneHandedGutter(sw)
        }
        imeRoot.requestLayout()
        imeRoot.post { onLayoutChanged() }
    }

    private fun applyOneHandedGutter(screenW: Int) {
        if (layoutMode == LayoutMode.ONE_HANDED_LEFT || layoutMode == LayoutMode.ONE_HANDED_RIGHT) {
            oneHandedGutter.layoutParams = LinearLayout.LayoutParams((screenW * 0.18f).toInt().coerceAtLeast(dp(52f)), ViewGroup.LayoutParams.MATCH_PARENT)
            oneHandedGutter.visibility = View.VISIBLE
            val wantIdx = if (layoutMode == LayoutMode.ONE_HANDED_RIGHT) 0 else 1
            if (cardBodyRow.indexOfChild(oneHandedGutter) != wantIdx) {
                cardBodyRow.removeView(oneHandedGutter); cardBodyRow.addView(oneHandedGutter, wantIdx)
            }
        } else oneHandedGutter.visibility = View.GONE
    }

    private fun dp(v: Float): Int = (v * density).toInt()
}
