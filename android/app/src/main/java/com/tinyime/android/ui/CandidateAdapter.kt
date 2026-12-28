package com.tinyime.android.ui

import android.graphics.Typeface
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R
import com.tinyime.android.engine.CandidateItem

class CandidateAdapter(
    private val isGrid: Boolean = false,
    private val onClick: (CandidateItem) -> Unit
) : RecyclerView.Adapter<CandidateAdapter.VH>() {

    private var items: List<CandidateItem> = emptyList()
    private val tfMedium: Typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val tfRegular: Typeface = Typeface.SANS_SERIF

    fun submitList(newItems: List<CandidateItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    class VH(root: View) : RecyclerView.ViewHolder(root) {
        val tv: TextView = root.findViewById(R.id.tvCandidate)
        val divider: View? = root.findViewById(R.id.candDivider)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val layoutId = if (isGrid) R.layout.item_candidate_grid else R.layout.item_candidate
        val view = LayoutInflater.from(parent.context).inflate(layoutId, parent, false)
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val ctx = holder.tv.context
        holder.tv.text = if (item.isCloud) "☁ ${item.display}" else item.display
        if (position == 0) {
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_text_primary))
            holder.tv.typeface = tfMedium
        } else {
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_text_candidate))
            holder.tv.typeface = tfRegular
        }
        holder.divider?.visibility = if (position < items.lastIndex) View.VISIBLE else View.GONE
        holder.itemView.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size
}
