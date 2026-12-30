package com.tinyime.android.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Rect
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R

enum class ActivePanel { KEYBOARD, EXPANDED, MENU, RESIZE, CLIPBOARD, EMOJI, UNICODE }
enum class LayoutMode { NORMAL, ONE_HANDED_LEFT, ONE_HANDED_RIGHT, FLOATING }

/**
 * Coordinates Gboard panels (Expanded Single-Char, Menu, Resize, Clipboard, Full Emoji)
 * and delegates responsive/floating geometry to FloatingLayoutHelper.
 */
class KeyboardPanelController(
    private val root: View,
    private val context: Context,
    private val prefs: SharedPreferences,
    private val onCommitText: (String) -> Unit,
    private val onBackspace: () -> Unit,
    private val onToggleTrad: () -> Unit,
    private val onOpenSettings: () -> Unit,
    private val onFilterChanged: (Boolean) -> Unit,
    onLayoutChanged: () -> Unit
) {
    private val btnExpand: ImageView = root.findViewById(R.id.btnExpand)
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
        ActivePanel.EMOJI to root.findViewById(R.id.emojiPanel),
        ActivePanel.UNICODE to root.findViewById(R.id.unicodePanel)
    )

    val clipStore = ClipboardStore(context)
    private val clipAdapter = ClipboardAdapter(
        onPaste = { onCommitText(it.text); showPanel(ActivePanel.KEYBOARD) },
        onPin = { clipStore.togglePin(it.id); refreshClipboard() },
        onDelete = { clipStore.delete(it.id); refreshClipboard() }
    )
    private val emojiPanel = EmojiPanelController(
        context = context,
        prefs = prefs,
        tabRow = root.findViewById(R.id.emojiTabRow),
        variantBar = root.findViewById(R.id.emojiVariantBar),
        rvEmoji = root.findViewById(R.id.rvEmoji),
        onCommitEmoji = onCommitText
    )
    private val unicodePanel = UnicodeSymbolPanelController(
        context = context,
        prefs = prefs,
        tabScroll = root.findViewById(R.id.unicodeTabScroll),
        tabRow = root.findViewById(R.id.unicodeTabRow),
        rvSymbols = root.findViewById(R.id.rvUnicode),
        onCommitSymbol = onCommitText
    )
    private val layoutHelper = FloatingLayoutHelper(
        root = root,
        context = context,
        prefs = prefs,
        onLayoutChanged = onLayoutChanged,
        onPanelWidthChanged = { widthPx ->
            emojiPanel.updateForWidth(widthPx)
            unicodePanel.updateForWidth(widthPx)
        }
    )

    var activePanel: ActivePanel = ActivePanel.KEYBOARD; private set
    var singleCharOnly: Boolean = false; private set

    init {
        root.findViewById<RecyclerView>(R.id.rvClipboard).apply {
            layoutManager = GridLayoutManager(context, 2)
            adapter = clipAdapter
        }
        bindButtons()
        layoutHelper.setupDragAndResize(
            resizeDragBar = root.findViewById(R.id.resizeDragBar),
            cornerHandle = root.findViewById(R.id.btnFloatResizeHandle)
        )
        refreshCloudTile()
        layoutHelper.reloadFromPrefs(applyNow = true)
        showPanel(ActivePanel.KEYBOARD)
    }

    fun isFloating(): Boolean = layoutHelper.isFloating()

    fun composingTabHeightPx(): Int = layoutHelper.composingTabHeightPx()

    fun getFloatingCardRectInWindow(outRect: Rect): Boolean = layoutHelper.getFloatingCardRectInWindow(outRect)

    fun reloadFromPrefs(applyNow: Boolean = true) {
        refreshCloudTile()
        layoutHelper.reloadFromPrefs(applyNow)
    }

    fun onInputStart(isSmallWindow: Boolean, editorCenterX: Float, resetManualExit: Boolean, preserveAutoFloat: Boolean = false) {
        layoutHelper.onInputStart(isSmallWindow, editorCenterX, resetManualExit, preserveAutoFloat)
    }

    fun recordEmojiUse(emoji: String) = emojiPanel.recordExternalUse(emoji)

    fun onCursorSmallWindowUpdate(isSmallWindow: Boolean, editorCenterX: Float) {
        layoutHelper.onCursorSmallWindowUpdate(isSmallWindow, editorCenterX)
    }

    fun onDisplayConfigChanged() {
        layoutHelper.onDisplayConfigChanged()
    }

    fun showPanel(panel: ActivePanel) {
        activePanel = panel
        panelViews.forEach { (p, v) -> v.visibility = if (p == panel) View.VISIBLE else View.GONE }
        btnExpand.rotation = if (panel == ActivePanel.EXPANDED) 180f else 0f
        if (panel == ActivePanel.CLIPBOARD) refreshClipboard()
        if (panel == ActivePanel.EMOJI) emojiPanel.onPanelShown(layoutHelper.panelWidthPx)
        else emojiPanel.hideVariantBar()
        if (panel == ActivePanel.UNICODE) unicodePanel.onPanelShown(layoutHelper.panelWidthPx)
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

    private fun bindButtons() {
        root.findViewById<View>(R.id.btnFeatureMenu).setOnClickListener { togglePanel(ActivePanel.MENU) }
        root.findViewById<View>(R.id.btnClipboard).setOnClickListener { togglePanel(ActivePanel.CLIPBOARD) }
        root.findViewById<View>(R.id.btnEmoji).setOnClickListener { togglePanel(ActivePanel.EMOJI) }
        root.findViewById<View>(R.id.btnUnicodeSymbols).setOnClickListener { togglePanel(ActivePanel.UNICODE) }
        btnExpand.setOnClickListener { togglePanel(ActivePanel.EXPANDED) }
        root.findViewById<View>(R.id.btnExpandedClose).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        btnFilterAll.setOnClickListener { setSingleCharFilter(false) }
        btnFilterSingle.setOnClickListener { setSingleCharFilter(true) }
        root.findViewById<View>(R.id.tileResize).setOnClickListener { showPanel(ActivePanel.RESIZE) }
        root.findViewById<View>(R.id.btnQuickResize).setOnClickListener { showPanel(ActivePanel.RESIZE) }
        root.findViewById<View>(R.id.tileOneHand).setOnClickListener {
            val eff = layoutHelper.effectiveMode()
            val isOneHand = eff == LayoutMode.ONE_HANDED_RIGHT || eff == LayoutMode.ONE_HANDED_LEFT
            layoutHelper.setManualMode(if (isOneHand) LayoutMode.NORMAL else LayoutMode.ONE_HANDED_RIGHT)
            showPanel(ActivePanel.KEYBOARD)
        }
        root.findViewById<View>(R.id.tileFloating).setOnClickListener {
            layoutHelper.setManualMode(if (isFloating()) LayoutMode.NORMAL else LayoutMode.FLOATING)
            showPanel(ActivePanel.KEYBOARD)
        }
        root.findViewById<View>(R.id.btnExitFloat).setOnClickListener { layoutHelper.setManualMode(LayoutMode.NORMAL) }
        root.findViewById<View>(R.id.btnSwapHand).setOnClickListener {
            val next = if (layoutHelper.effectiveMode() == LayoutMode.ONE_HANDED_RIGHT) {
                LayoutMode.ONE_HANDED_LEFT
            } else LayoutMode.ONE_HANDED_RIGHT
            layoutHelper.setManualMode(next)
        }
        root.findViewById<View>(R.id.btnExitOneHand).setOnClickListener { layoutHelper.setManualMode(LayoutMode.NORMAL) }
        tileCloudToggle.setOnClickListener {
            prefs.edit().putBoolean("cloud_search", !prefs.getBoolean("cloud_search", true)).apply()
            refreshCloudTile()
        }
        root.findViewById<View>(R.id.tileTradToggle).setOnClickListener { onToggleTrad(); showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.tileFullSettings).setOnClickListener { onOpenSettings() }
        root.findViewById<View>(R.id.btnHeightMinus).setOnClickListener { layoutHelper.adjustSize(-1) }
        root.findViewById<View>(R.id.btnHeightPlus).setOnClickListener { layoutHelper.adjustSize(+1) }
        root.findViewById<View>(R.id.btnHeightReset).setOnClickListener { layoutHelper.resetSize() }
        root.findViewById<View>(R.id.btnResizeDone).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnClipClear).setOnClickListener { clipStore.clearUnpinned(); refreshClipboard() }
        root.findViewById<View>(R.id.btnClipClose).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnEmojiBack).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnEmojiBackspace).setOnClickListener { onBackspace() }
        root.findViewById<View>(R.id.btnUnicodeBack).setOnClickListener { showPanel(ActivePanel.KEYBOARD) }
        root.findViewById<View>(R.id.btnUnicodeBackspace).setOnClickListener { onBackspace() }
    }

    private fun togglePanel(target: ActivePanel) = showPanel(if (activePanel == target) ActivePanel.KEYBOARD else target)

    private fun refreshCloudTile() {
        tileCloudToggle.text = "☁\n联网搜词: ${if (prefs.getBoolean("cloud_search", true)) "开" else "关"}"
    }
}
