package com.tinyime.android.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.tinyime.android.R

/**
 * RecyclerView adapter for Gboard-style Clipboard cards.
 */
class ClipboardAdapter(
    private val onPaste: (ClipEntry) -> Unit,
    private val onPin: (ClipEntry) -> Unit,
    private val onDelete: (ClipEntry) -> Unit
) : RecyclerView.Adapter<ClipboardAdapter.VH>() {

    private var items: List<ClipEntry> = emptyList()

    fun submitList(newItems: List<ClipEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    class VH(root: View) : RecyclerView.ViewHolder(root) {
        val tvText: TextView = root.findViewById(R.id.tvClipText)
        val btnPin: TextView = root.findViewById(R.id.btnClipPin)
        val btnDelete: TextView = root.findViewById(R.id.btnClipDelete)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_clipboard, parent, false)
        return VH(v)
    }

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val ctx = holder.itemView.context
        holder.tvText.text = item.text
        holder.btnPin.text = if (item.pinned) "📌" else "置顶"
        holder.btnPin.setTextColor(
            ContextCompat.getColor(ctx, if (item.pinned) R.color.ime_accent_bg else R.color.ime_text_secondary)
        )
        holder.itemView.setOnClickListener { onPaste(item) }
        holder.btnPin.setOnClickListener { onPin(item) }
        holder.btnDelete.setOnClickListener { onDelete(item) }
    }

    override fun getItemCount(): Int = items.size
}
