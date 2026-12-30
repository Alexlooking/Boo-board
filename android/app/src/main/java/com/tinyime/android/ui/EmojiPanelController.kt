package com.tinyime.android.ui

import android.content.Context
import android.content.SharedPreferences
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R

/**
 * Full-catalog Gboard-style Emoji panel: 10 category tabs, bidirectional section scroll sync,
 * adaptive grid column count, and crash-proof in-panel long-press skin-tone selector.
 */
class EmojiPanelController(
    private val context: Context,
    prefs: SharedPreferences,
    private val tabRow: LinearLayout,
    private val variantBar: LinearLayout,
    private val rvEmoji: RecyclerView,
    private val onCommitEmoji: (String) -> Unit
) {
    private sealed class EmojiRow {
        data class Header(val title: String) : EmojiRow()
        data class Tile(val entry: EmojiEntry) : EmojiRow()
    }

    private inner class GridAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var rows: List<EmojiRow> = emptyList()
            private set

        fun submitRows(newRows: List<EmojiRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        fun isHeader(pos: Int): Boolean = rows.getOrNull(pos) is EmojiRow.Header

        override fun getItemViewType(position: Int): Int = if (rows[position] is EmojiRow.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == 0) {
                object : RecyclerView.ViewHolder(inf.inflate(R.layout.item_emoji_header, parent, false)) {}
            } else {
                object : RecyclerView.ViewHolder(inf.inflate(R.layout.item_emoji, parent, false)) {}
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is EmojiRow.Header -> (holder.itemView as TextView).text = row.title
                is EmojiRow.Tile -> {
                    val tv = holder.itemView as TextView
                    tv.text = row.entry.emoji
                    tv.setOnClickListener { pickEmoji(row.entry.emoji) }
                    if (row.entry.variants.isNotEmpty()) {
                        tv.setOnLongClickListener {
                            tv.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            showVariantBar(row.entry)
                            true
                        }
                    } else {
                        tv.setOnLongClickListener(null)
                        tv.isLongClickable = false
                    }
                }
            }
        }

        override fun getItemCount(): Int = rows.size
    }

    private val catalog = EmojiCatalog(prefs)
    private val adapter = GridAdapter()
    private val gridLm = GridLayoutManager(context, 7)
    private val tabViews = ArrayList<TextView>(10)
    private val density = context.resources.displayMetrics.density

    private var loaded = false
    private var recentDirty = false
    private var activeTabIdx = 0
    private var suppressScrollSync = false
    private var groupStartPos = IntArray(10)
    private var posToGroupIdx = IntArray(0)

    init {
        gridLm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int = if (adapter.isHeader(position)) gridLm.spanCount else 1
        }
        rvEmoji.layoutManager = gridLm
        rvEmoji.adapter = adapter
        rvEmoji.setItemViewCacheSize(24)
        rvEmoji.addOnScrollListener(object : RecyclerView.OnScrollListener() {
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
        hideVariantBar()
        if (!loaded || recentDirty) rebuildCatalog()
        updateForWidth(panelWidthPx)
    }

    fun updateForWidth(panelWidthPx: Int) {
        if (panelWidthPx <= 0) return
        val targetSpan = (panelWidthPx / (44f * density)).toInt().coerceIn(6, 14)
        if (targetSpan != gridLm.spanCount) {
            gridLm.spanCount = targetSpan
            if (loaded) adapter.notifyDataSetChanged()
        }
    }

    fun hideVariantBar() {
        if (variantBar.visibility != View.GONE) {
            variantBar.visibility = View.GONE
            variantBar.removeAllViews()
        }
    }

    private fun rebuildCatalog() {
        val groups = catalog.buildAllGroups(context)
        loaded = true
        recentDirty = false
        val flat = ArrayList<EmojiRow>(2100)
        val starts = IntArray(groups.size)
        val p2g = ArrayList<Int>(2100)
        groups.forEachIndexed { idx, group ->
            starts[idx] = flat.size
            flat.add(EmojiRow.Header(group.title))
            p2g.add(idx)
            for (entry in group.entries) {
                flat.add(EmojiRow.Tile(entry))
                p2g.add(idx)
            }
        }
        groupStartPos = starts
        posToGroupIdx = p2g.toIntArray()
        if (tabViews.isEmpty()) buildTabs(groups)
        adapter.submitRows(flat)
        highlightTab(activeTabIdx.coerceIn(0, (tabViews.size - 1).coerceAtLeast(0)))
    }

    private fun buildTabs(groups: List<EmojiGroup>) {
        tabRow.removeAllViews()
        tabViews.clear()
        groups.forEachIndexed { idx, group ->
            val tv = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                text = group.icon
                textSize = 15.5f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setOnClickListener { jumpToGroup(idx) }
            }
            tabViews.add(tv)
            tabRow.addView(tv)
        }
    }

    private fun jumpToGroup(idx: Int) {
        if (idx !in groupStartPos.indices) return
        hideVariantBar()
        highlightTab(idx)
        suppressScrollSync = true
        gridLm.scrollToPositionWithOffset(groupStartPos[idx], 0)
        rvEmoji.post { suppressScrollSync = false }
    }

    private fun highlightTab(idx: Int) {
        activeTabIdx = idx
        tabViews.forEachIndexed { i, tv ->
            tv.setBackgroundResource(if (i == idx) R.drawable.bg_candidate_chip else R.drawable.bg_candidate_item)
        }
    }

    private fun showVariantBar(entry: EmojiEntry) {
        variantBar.removeAllViews()
        val choices = listOf(entry.emoji) + entry.variants
        for (choice in choices) {
            val tv = TextView(context).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
                text = choice
                textSize = 23f
                gravity = Gravity.CENTER
                includeFontPadding = false
                setBackgroundResource(R.drawable.bg_candidate_item)
                setOnClickListener { pickEmoji(choice); hideVariantBar() }
            }
            variantBar.addView(tv)
        }
        val closeBtn = TextView(context).apply {
            layoutParams = LinearLayout.LayoutParams((34f * density).toInt(), ViewGroup.LayoutParams.MATCH_PARENT)
            text = "✕"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(context, R.color.ime_text_secondary))
            setOnClickListener { hideVariantBar() }
        }
        variantBar.addView(closeBtn)
        variantBar.visibility = View.VISIBLE
    }

    fun recordExternalUse(emoji: String) {
        catalog.recordUse(emoji)
        recentDirty = true
    }

    private fun pickEmoji(emoji: String) {
        catalog.recordUse(emoji)
        recentDirty = true
        onCommitEmoji(emoji)
    }
}
