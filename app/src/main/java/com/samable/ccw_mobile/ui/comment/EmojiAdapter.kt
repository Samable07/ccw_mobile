package com.samable.ccw_mobile.ui.comment

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.EmojiEntry

/** 表情面板网格适配器：点击回调「分类名_表情名」对应的表情项；长按回调用于显示名称气泡 */
class EmojiAdapter(
    private val onPick: (EmojiEntry) -> Unit,
    private val onLongPress: (EmojiEntry, View) -> Unit = { _, _ -> }
) : RecyclerView.Adapter<EmojiAdapter.ViewHolder>() {

    private var items: List<EmojiEntry> = emptyList()

    fun submitData(newItems: List<EmojiEntry>) {
        items = newItems
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_emoji, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val icon: ImageView = itemView.findViewById(R.id.iv_emoji)

        fun bind(item: EmojiEntry) {
            Glide.with(itemView.context)
                .load(item.url)
                .override(160, 160)
                .centerInside()
                .into(icon)
            itemView.contentDescription = item.name
            itemView.setOnClickListener { onPick(item) }
            itemView.setOnLongClickListener {
                onLongPress(item, itemView)
                true
            }
        }
    }
}
