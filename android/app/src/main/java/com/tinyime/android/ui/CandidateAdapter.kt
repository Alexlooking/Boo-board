package com.tinyime.android.ui

import android.graphics.Typeface
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R
import com.tinyime.android.engine.CandidateItem

class CandidateAdapter(
    private val isGrid: Boolean = false,
    private val onClick: (CandidateItem) -> Unit
) : RecyclerView.Adapter<CandidateAdapter.VH>() {

    private var items: List<CandidateItem> = emptyList()
    private var attachedRv: RecyclerView? = null
    private var isTouchActive: Boolean = false
    private var pendingItems: List<CandidateItem>? = null
    private val tfMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfRegular: Typeface = Typeface.SANS_SERIF

    fun itemAt(pos: Int): CandidateItem? = items.getOrNull(pos)

    fun attachTo(rv: RecyclerView) {
        attachedRv = rv
        rv.itemAnimator = null
        rv.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(view: RecyclerView, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> isTouchActive = true
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isTouchActive = false
                        view.post { flushPendingIfIdle() }
                    }
                }
                return false
            }
        })
    }

    fun submitList(newItems: List<CandidateItem>, immediate: Boolean = true) {
        if (!immediate && isTouchActive) {
            pendingItems = newItems
            return
        }
        if (immediate) pendingItems = null
        if (items == newItems) return
        val oldList = items
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldList.size
            override fun getNewListSize(): Int = newItems.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldList[oldPos]; val n = newItems[newPos]
                return o.canonical == n.canonical && o.isCloud == n.isCloud && o.isEmoji == n.isEmoji
            }
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                val o = oldList[oldPos]; val n = newItems[newPos]
                return o.display == n.display && o.consumedLen == n.consumedLen && (oldPos == 0) == (newPos == 0)
            }
        })
        items = newItems
        diff.dispatchUpdatesTo(this)
        if (immediate && newItems.isNotEmpty()) {
            attachedRv?.scrollToPosition(0)
        }
    }

    private fun flushPendingIfIdle() {
        if (!isTouchActive) {
            val next = pendingItems ?: return
            pendingItems = null
            submitList(next, immediate = false)
        }
    }

    inner class VH(root: View) : RecyclerView.ViewHolder(root) {
        val tv: TextView = root.findViewById(R.id.tvCandidate)
        val divider: View? = root.findViewById(R.id.candDivider)

        init {
            root.setOnClickListener {
                val pos = bindingAdapterPosition
                if (pos in items.indices) onClick(items[pos])
            }
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layoutId = if (isGrid) R.layout.item_candidate_grid else R.layout.item_candidate
        return VH(LayoutInflater.from(parent.context).inflate(layoutId, parent, false))
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val ctx = holder.tv.context
        val density = ctx.resources.displayMetrics.density
        holder.tv.text = if (item.isCloud) "☁ ${item.display}" else item.display
        val len = item.display.length
        if (!isGrid) {
            val effLen = len + if (item.isCloud) 1 else 0
            val (sp, padDp, minDp) = when {
                item.isEmoji -> Triple(22.0f, 12f, 48f)
                effLen <= 3 -> Triple(20.5f, 14f, 56f)
                effLen == 4 -> Triple(19.0f, 11.5f, 56f)
                effLen <= 6 -> Triple(18.0f, 10f, 56f)
                effLen <= 9 -> Triple(17.0f, 10f, 56f)
                effLen <= 12 -> Triple(16.0f, 9f, 56f)
                else -> Triple(15.0f, 8f, 56f)
            }
            holder.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
            val padPx = (padDp * density).toInt()
            holder.tv.setPadding(padPx, 0, padPx, 0)
            holder.tv.minWidth = (minDp * density).toInt()
        } else {
            val sp = when {
                item.isEmoji -> 21.0f
                len <= 3 -> 19.0f
                len <= 6 -> 16.5f
                else -> 14.5f
            }
            holder.tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        }
        if (position == 0 && item.consumedLen > 0) {
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_text_primary))
            holder.tv.typeface = tfMedium
        } else {
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_text_candidate))
            holder.tv.typeface = tfRegular
        }
        holder.divider?.visibility = if (position < items.lastIndex) View.VISIBLE else View.GONE
    }

    override fun getItemCount(): Int = items.size
}
