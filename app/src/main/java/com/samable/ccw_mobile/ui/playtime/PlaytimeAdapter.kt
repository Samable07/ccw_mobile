package com.samable.ccw_mobile.ui.playtime

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.ThemePlaceholder

/**
 * 游玩时长页一行数据：作品信息 + 总时长 + 两周内时长（分钟）。
 * 名称/封面拉取失败时 title 为占位文案、coverUrl 为空。
 */
data class PlaytimeRow(
    val oid: String,
    val title: String,
    val coverUrl: String?,
    val totalMinutes: Int,
    val recentMinutes: Int
)

class PlaytimeAdapter(
    private val formatDuration: (Int) -> String,
    private val onItemClick: (PlaytimeRow) -> Unit
) : RecyclerView.Adapter<PlaytimeAdapter.ViewHolder>() {

    private val items = mutableListOf<PlaytimeRow>()

    /** 整表替换（列表规模小，直接刷新即可） */
    fun submit(rows: List<PlaytimeRow>) {
        items.clear()
        items.addAll(rows)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_playtime_work, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(items[position])
    }

    override fun getItemCount(): Int = items.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        private val title: TextView = itemView.findViewById(R.id.tv_title)
        private val total: TextView = itemView.findViewById(R.id.tv_total)
        private val recent: TextView = itemView.findViewById(R.id.tv_recent)

        fun bind(row: PlaytimeRow) {
            Glide.with(itemView.context)
                .load(row.coverUrl)
                .placeholder(ThemePlaceholder.color(itemView.context, R.color.surface_raised))
                .into(cover)
            title.text = row.title
            total.text = formatDuration(row.totalMinutes)
            recent.text = formatDuration(row.recentMinutes)
            itemView.setOnClickListener { onItemClick(row) }
        }
    }
}
