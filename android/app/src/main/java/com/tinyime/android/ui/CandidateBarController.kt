package com.tinyime.android.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.CandidateBarShaper
import com.tinyime.android.ComposingSession
import com.tinyime.android.InputHostHelper
import com.tinyime.android.R
import com.tinyime.android.engine.CandidateItem
import com.tinyime.android.engine.ImeEngine
import com.tinyime.android.engine.InputLangMode
import com.tinyime.android.engine.PickSource

/**
 * Owns the candidate strip, toolbar controls, 5-column expanded grid,
 * composing pill, and post-commit next-word bar toggling.
 */
class CandidateBarController(
    root: View,
    context: Context,
    private val engine: ImeEngine,
    private val onCandidatePicked: (CandidateItem, PickSource) -> Unit,
    onDismissSuggestions: () -> Unit,
    onToggleTrad: () -> Unit,
    onToggleZhEn: () -> Unit,
    onOpenSettings: () -> Unit,
    onHideKeyboard: () -> Unit
) {
    private val tvComposing: TextView = root.findViewById(R.id.tvComposing)
    private val toolbarRow: View = root.findViewById(R.id.toolbarRow)
    private val candidateContainer: View = root.findViewById(R.id.candidateContainer)
    private val btnDismissSuggest: View = root.findViewById(R.id.btnDismissSuggest)
    private val btnExpand: View = root.findViewById(R.id.btnExpand)
    private val btnTradToggle: TextView = root.findViewById(R.id.btnTradToggle)
    private val btnLangMode: TextView = root.findViewById(R.id.btnLangMode)
    private val tvModelBadge: TextView = root.findViewById(R.id.tvModelBadge)
    private val stripRv: RecyclerView = root.findViewById(R.id.rvCandidates)

    private val stripAdapter = CandidateAdapter(isGrid = false) { item -> onCandidatePicked(item, resolvePickSource(item, false)) }
    private val expandedAdapter = CandidateAdapter(isGrid = true) { item -> onCandidatePicked(item, PickSource.SCROLLED_OR_EXPANDED) }

    var displayedStrip: List<CandidateItem> = emptyList()
        private set

    init {
        stripRv.apply {
            layoutManager = LinearLayoutManager(context, RecyclerView.HORIZONTAL, false)
            adapter = stripAdapter
            stripAdapter.attachTo(this)
        }
        root.findViewById<RecyclerView>(R.id.rvExpandedCandidates).apply {
            layoutManager = GridLayoutManager(context, 5).apply {
                spanSizeLookup = CandidateBarShaper.createSpanLookup(expandedAdapter)
            }
            adapter = expandedAdapter
            expandedAdapter.attachTo(this)
        }
        btnDismissSuggest.setOnClickListener { onDismissSuggestions() }
        btnTradToggle.setOnClickListener { onToggleTrad() }
        btnLangMode.setOnClickListener { onToggleZhEn() }
        root.findViewById<View>(R.id.btnSettings).setOnClickListener { onOpenSettings() }
        root.findViewById<View>(R.id.btnHideKeyboard).setOnClickListener { onHideKeyboard() }
    }

    fun updateToolbarLabels(langMode: InputLangMode, isSecure: Boolean) {
        btnTradToggle.text = if (langMode == InputLangMode.ZH_HANT) "繁" else "简"
        btnLangMode.text = if (langMode != InputLangMode.EN) "中/En" else "En/中"
        tvModelBadge.text = InputHostHelper.resolveBadge(isSecure, engine.isInitialized, engine.getMetrics())
    }

    fun updateModelBadge(isSecure: Boolean) {
        tvModelBadge.text = InputHostHelper.resolveBadge(isSecure, engine.isInitialized, engine.getMetrics())
    }

    fun resolvePickSource(item: CandidateItem, fromGrid: Boolean): PickSource {
        if (fromGrid) return PickSource.SCROLLED_OR_EXPANDED
        val idx = displayedStrip.indexOfFirst {
            it.canonical == item.canonical && it.isCloud == item.isCloud && it.isEmoji == item.isEmoji
        }
        if (idx <= 0) return if (idx == 0) PickSource.TOP1 else PickSource.SCROLLED_OR_EXPANDED
        val lm = stripRv.layoutManager as? LinearLayoutManager ?: return PickSource.SCROLLED_OR_EXPANDED
        val firstVis = lm.findFirstVisibleItemPosition()
        val lastComp = lm.findLastCompletelyVisibleItemPosition()
        val lastVis = lm.findLastVisibleItemPosition()
        val visCap = if (lastComp > 0) lastComp else (lastVis - 1).coerceAtLeast(1)
        return if (firstVis == 0 && idx <= visCap) PickSource.ROW1_VISIBLE else PickSource.SCROLLED_OR_EXPANDED
    }

    fun render(
        session: ComposingSession,
        currentCandidates: List<CandidateItem>,
        langMode: InputLangMode,
        isSecure: Boolean,
        panelController: KeyboardPanelController?,
        immediate: Boolean = true
    ) {
        val hasComp = session.isNotEmpty()
        val rem = session.remainingText()
        val isAssoc = !hasComp && session.nextSuggestions.isNotEmpty()

        tvComposing.text = session.composingLine(isSecure, langMode == InputLangMode.ZH_HANT, engine.openCc)
        tvComposing.visibility = if (hasComp) View.VISIBLE else View.INVISIBLE
        toolbarRow.visibility = if (hasComp || isAssoc) View.GONE else View.VISIBLE
        candidateContainer.visibility = if (hasComp || isAssoc) View.VISIBLE else View.GONE
        btnDismissSuggest.visibility = if (isAssoc) View.VISIBLE else View.GONE
        btnExpand.visibility = if (isAssoc) View.GONE else View.VISIBLE

        if (hasComp) {
            val emojis = engine.emojiSuggester.suggest(rem, currentCandidates, isSecure, langMode)
            displayedStrip = CandidateBarShaper.shapeStrip(currentCandidates, rem, emojis)
            stripAdapter.submitList(displayedStrip, immediate)
            renderExpanded(
                currentCandidates = currentCandidates,
                rem = rem,
                precomputedEmojis = emojis,
                singleCharOnly = panelController?.singleCharOnly == true,
                isSecure = isSecure,
                langMode = langMode,
                immediate = immediate
            )
        } else if (isAssoc) {
            displayedStrip = session.nextSuggestions
            stripAdapter.submitList(displayedStrip, immediate)
            expandedAdapter.submitList(emptyList(), true)
        } else {
            displayedStrip = emptyList()
            stripAdapter.submitList(emptyList(), true)
            expandedAdapter.submitList(emptyList(), true)
        }

        if (!hasComp && panelController?.activePanel == ActivePanel.EXPANDED) {
            panelController.showPanel(ActivePanel.KEYBOARD)
        }
    }

    fun renderExpanded(
        currentCandidates: List<CandidateItem>,
        rem: String,
        precomputedEmojis: List<CandidateItem>? = null,
        singleCharOnly: Boolean = false,
        isSecure: Boolean = false,
        langMode: InputLangMode = InputLangMode.ZH_HANS,
        immediate: Boolean = true
    ) {
        val emojis = precomputedEmojis ?: engine.emojiSuggester.suggest(rem, currentCandidates, isSecure, langMode)
        expandedAdapter.submitList(CandidateBarShaper.shapeGrid(currentCandidates, rem, emojis, singleCharOnly), immediate)
    }

    fun clearDisplay() {
        displayedStrip = emptyList()
    }
}
