package com.samable.ccw_mobile.ui.creation

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationReleaseItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 迭代详情列表适配器：展示每个版本的版本号、更新时间、修改积木/角色数、更新内容
 */
class VersionAdapter : RecyclerView.Adapter<VersionAdapter.ViewHolder>() {

    private val data = mutableListOf<CreationReleaseItem>()

    fun submitData(newData: List<CreationReleaseItem>) {
        data.clear()
        data.addAll(newData)
        notifyDataSetChanged()
    }

    /** 分页追加下一页数据 */
    fun addData(newData: List<CreationReleaseItem>) {
        val startPos = data.size
        data.addAll(newData)
        notifyItemRangeInserted(startPos, newData.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_version, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(data[position])
    }

    override fun getItemCount(): Int = data.size

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvVersion: TextView = itemView.findViewById(R.id.tv_version)
        private val tvUpdateTime: TextView = itemView.findViewById(R.id.tv_update_time)
        private val tvBlockChange: TextView = itemView.findViewById(R.id.tv_block_change)
        private val tvSpriteChange: TextView = itemView.findViewById(R.id.tv_sprite_change)
        private val tvDescription: TextView = itemView.findViewById(R.id.tv_description)

        fun bind(item: CreationReleaseItem) {
            tvVersion.text = item.customVersion?.takeIf { it.isNotBlank() }
                ?.let { "V$it" }
                ?: "V1.0"
            tvUpdateTime.text = formatDate(item.submittedAt)
            tvBlockChange.text = "修改积木 ${item.profiling?.blockChangeCount ?: "0"}"
            tvSpriteChange.text = "修改角色 ${item.profiling?.spriteChangeCount ?: "0"}"
            tvDescription.text = item.description?.takeIf { it.isNotBlank() } ?: "暂无更新说明"
        }

        private fun formatDate(timestamp: Long): String {
            if (timestamp <= 0) return "--"
            return SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()).format(Date(timestamp))
        }
    }
}