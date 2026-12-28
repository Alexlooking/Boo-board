package com.tinyime.android.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R
import com.tinyime.android.engine.CandidateItem

class CandidateAdapter(
    private val onClick: (CandidateItem) -> Unit
) : RecyclerView.Adapter<CandidateAdapter.VH>() {

    private var items: List<CandidateItem> = emptyList()

    fun submitList(newItems: List<CandidateItem>) {
        items = newItems
        notifyDataSetChanged()
    }

    class VH(val tv: TextView) : RecyclerView.ViewHolder(tv)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_candidate, parent, false) as TextView
        return VH(view)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val ctx = holder.tv.context
        holder.tv.text = if (item.isCloud) "☁ ${item.display}" else item.display
        if (position == 0) {
            holder.tv.setBackgroundResource(R.drawable.bg_candidate_chip)
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_chip_selected_fg))
        } else {
            holder.tv.background = null
            holder.tv.setTextColor(ContextCompat.getColor(ctx, R.color.ime_text_primary))
        }
        holder.tv.setOnClickListener { onClick(item) }
    }

    override fun getItemCount(): Int = items.size
}
