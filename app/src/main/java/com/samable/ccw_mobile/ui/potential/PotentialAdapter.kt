package com.samable.ccw_mobile.ui.potential

import android.os.Build
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple

class PotentialAdapter(
    private val onItemClick: (CreationSimple) -> Unit,
    private val onAvatarClick: (String) -> Unit
) : RecyclerView.Adapter<PotentialAdapter.ViewHolder>() {

    private var data = listOf<CreationSimple>()

    fun submitData(newData: List<CreationSimple>) {
        data = newData
        notifyDataSetChanged()
    }

    fun addData(newData: List<CreationSimple>) {
        val startPos = data.size
        data = data + newData
        notifyItemRangeInserted(startPos, newData.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_work_card, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = data[position]
        holder.bind(item)
        holder.itemView.setOnClickListener { onItemClick(item) }
        // 点击头像/昵称跳转作者主页
        val authorOid = item.studentOid.ifBlank { item.student?.oid.orEmpty() }
        holder.avatar.setOnClickListener { onAvatarClick(authorOid) }
        holder.author.setOnClickListener { onAvatarClick(authorOid) }
    }

    override fun getItemCount(): Int = data.size

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        private val title: TextView = itemView.findViewById(R.id.tv_title)
        private val views: TextView = itemView.findViewById(R.id.tv_views)
        private val likes: TextView = itemView.findViewById(R.id.tv_likes)
        private val comments: TextView = itemView.findViewById(R.id.tv_comments)
        val avatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        val author: TextView = itemView.findViewById(R.id.tv_author)
        private val featured: ImageView = itemView.findViewById(R.id.iv_featured)

        fun bind(item: CreationSimple) {
            val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
                item.featuredCoverLink
            } else {
                item.latestCoverLink ?: ""
            }
            Glide.with(itemView.context)
                .load(coverUrl)
                .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                .into(cover)

            val titleText = item.title ?: "无标题"
            title.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(titleText, Html.FROM_HTML_MODE_LEGACY)
            } else {
                Html.fromHtml(titleText)
            }

            views.text = formatCount(item.viewCount ?: 0)
            likes.text = formatCount(item.likeCount ?: 0)
            comments.text = formatCount(item.commentCount ?: 0)

            val student = item.student
            if (student != null) {
                author.text = student.name ?: "未知作者"
                Glide.with(itemView.context)
                    .load(student.avatar)
                    .placeholder(ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(avatar)
            } else {
                author.text = "未知作者"
                avatar.setImageResource(R.drawable.bg_avatar_placeholder)
            }

            // 精选角标
            featured.visibility = if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(itemView.context)) View.VISIBLE else View.GONE
        }

        private fun formatCount(count: Int): String {
            return when {
                count >= 1_000_000 -> {
                    val million = count / 100000.0 / 10.0
                    val formatted = String.format("%.1f", million)
                    "${formatted.replace(".0", "")}m"
                }
                count >= 10_000 -> {
                    val wan = count / 1000.0 / 10.0
                    val formatted = String.format("%.1f", wan)
                    "${formatted.replace(".0", "")}w"
                }
                count >= 1_000 -> {
                    val qian = count / 100.0 / 10.0
                    val formatted = String.format("%.1f", qian)
                    "${formatted.replace(".0", "")}k"
                }
                else -> count.toString()
            }
        }
    }
}