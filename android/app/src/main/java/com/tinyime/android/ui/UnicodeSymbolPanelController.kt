package com.tinyime.android.ui

import android.content.Context
import android.content.SharedPreferences
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R

/**
 * Gboard-style categorized Unicode symbol picker with scrollable property tabs,
 * bidirectional section scroll sync, adaptive grid columns, and recent-use memory.
 */
class UnicodeSymbolPanelController(
    private val context: Context,
    prefs: SharedPreferences,
    private val tabScroll: HorizontalScrollView,
    private val tabRow: LinearLayout,
    private val rvSymbols: RecyclerView,
    private val onCommitSymbol: (String) -> Unit
) {
    private sealed class SymbolRow {
        data class Header(val title: String) : SymbolRow()
        data class Tile(val symbol: String) : SymbolRow()
    }

    private inner class GridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<SymbolRow> = emptyList()
            private set

        fun submitRows(newRows: List<SymbolRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        fun isHeader(pos: Int): Boolean = rows.getOrNull(pos) is SymbolRow.Header

        override fun getItemViewType(position: Int): Int = if (rows[position] is SymbolRow.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            val layoutId = if (viewType == 0) R.layout.item_emoji_header else R.layout.item_unicode_symbol
            return object : RecyclerView.ViewHolder(inf.inflate(layoutId, parent, false)) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val tv = holder.itemView as TextView
            when (val row = rows[position]) {
                is SymbolRow.Header -> tv.text = row.title
                is SymbolRow.Tile -> {
                    tv.text = row.symbol
                    tv.setOnClickListener { pickSymbol(row.symbol) }
                }
            }
        }

        override fun getItemCount(): Int = rows.size
    }

    private val catalog = UnicodeSymbolCatalog(prefs)
    private val adapter = GridAdapter()
    private val gridLm = GridLayoutManager(context, 7)
    private val tabViews = ArrayList<TextView>(12)
    private val density = context.resources.displayMetrics.density

    private var loaded = false
    private var recentDirty = false
    private var activeTabIdx = 0
    private var suppressScrollSync = false
    private var groupStartPos = IntArray(0)
    private var posToGroupIdx = IntArray(0)

    init {
        gridLm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (adapter.isHeader(position)) gridLm.spanCount else 1
        }
        rvSymbols.layoutManager = gridLm
        rvSymbols.adapter = adapter
        rvSymbols.setItemViewCacheSize(24)
        rvSymbols.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (suppressScrollSync || posToGroupIdx.isEmpty()) return
                val first = gridLm.findFirstVisibleItemPosition()
                if (first in posToGroupIdx.indices) {
                    val gIdx = posToGroupIdx[first]
                    if (gIdx != activeTabIdx) highlightTab(gIdx)
                }
            }
        })
    }

    fun onPanelShown(panelWidthPx: Int) {
        if (!loaded || recentDirty) rebuildCatalog()
        updateForWidth(panelWidthPx)
    }

    fun updateForWidth(panelWidthPx: Int) {
        if (panelWidthPx <= 0) return
        val targetSpan = (panelWidthPx / (46f * density)).toInt().coerceIn(5, 12)
        if (targetSpan != gridLm.spanCount) {
            gridLm.spanCount = targetSpan
            if (loaded) adapter.notifyDataSetChanged()
        }
    }

    private fun rebuildCatalog() {
        val groups = catalog.buildAllGroups(context)
        loaded = true
        recentDirty = false
        val flat = ArrayList<SymbolRow>(720)
        val starts = IntArray(groups.size)
        val p2g = ArrayList<Int>(720)
        groups.forEachIndexed { idx, group ->
            starts[idx] = flat.size
            flat.add(SymbolRow.Header(group.title))
            p2g.add(idx)
            for (sym in group.symbols) {
                flat.add(SymbolRow.Tile(sym))
                p2g.add(idx)
            }
        }
        groupStartPos = starts
        posToGroupIdx = p2g.toIntArray()
        if (tabViews.isEmpty()) buildTabs(groups)
        adapter.submitRows(flat)
        highlightTab(activeTabIdx.coerceIn(0, (tabViews.size - 1).coerceAtLeast(0)))
    }

    private fun buildTabs(groups: List<SymbolGroup>) {
        tabRow.removeAllViews()
        tabViews.clear()
        val inf = LayoutInflater.from(context)
        groups.forEachIndexed { idx, group ->
            val tv = inf.inflate(R.layout.item_symbol_tab, tabRow, false) as TextView
            tv.text = group.title
            tv.setOnClickListener { jumpToGroup(idx) }
            tabViews.add(tv)
            tabRow.addView(tv)
        }
    }

    private fun jumpToGroup(idx: Int) {
        if (idx !in groupStartPos.indices) return
        highlightTab(idx)
        suppressScrollSync = true
        gridLm.scrollToPositionWithOffset(groupStartPos[idx], 0)
        rvSymbols.post { suppressScrollSync = false }
    }

    private fun highlightTab(idx: Int) {
        activeTabIdx = idx
        val fgSel = ContextCompat.getColor(context, R.color.ime_chip_selected_fg)
        val fgNorm = ContextCompat.getColor(context, R.color.ime_text_secondary)
        tabViews.forEachIndexed { i, tv ->
            tv.setBackgroundResource(if (i == idx) R.drawable.bg_candidate_chip else R.drawable.bg_candidate_item)
            tv.setTextColor(if (i == idx) fgSel else fgNorm)
        }
        tabViews.getOrNull(idx)?.let { sel ->
            tabScroll.post {
                val targetX = sel.left - (tabScroll.width - sel.width) / 2
                tabScroll.smoothScrollTo(targetX.coerceAtLeast(0), 0)
            }
        }
    }

    private fun pickSymbol(sym: String) {
        catalog.recordUse(sym)
        recentDirty = true
        onCommitSymbol(sym)
    }
}
