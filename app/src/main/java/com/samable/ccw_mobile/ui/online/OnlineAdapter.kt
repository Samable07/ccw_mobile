package com.samable.ccw_mobile.ui.online

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import com.samable.ccw_mobile.utils.CoverThemeColor
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple

private const val TYPE_LARGE = 0
private const val TYPE_GRID = 1

class OnlineAdapter(
    private val onItemClick: (CreationSimple) -> Unit,
    private val onAvatarClick: (String) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val items = mutableListOf<Item>()

    sealed class Item {
        /** 大卡片：作品 + 模块推荐语（标题行小字 + 副标题行大字加粗） */
        data class Large(val creation: CreationSimple, val noteTitle: String, val noteSubtitle: String) : Item()
        data class Grid(val creation: CreationSimple) : Item()
    }

    /** 返回指定位置 item 的类型 */
    fun itemAt(pos: Int): Item = items[pos]

    /** span（网格布局用） */
    fun spanSizeOf(pos: Int): Int {
        return when (items[pos]) {
            is Item.Large -> 2 // 占满一行
            is Item.Grid -> 1  // 半行（网格）
        }
    }

    /** 刷新第一页：大卡片（含推荐语）+ 网格卡片 */
    fun submitFirstPage(
        largeCreations: List<CreationSimple>,
        largeTitles: List<String>,
        largeSubtitles: List<String>,
        gridCreations: List<CreationSimple>
    ) {
        items.clear()
        for (i in largeCreations.indices) {
            items.add(
                Item.Large(
                    largeCreations[i],
                    largeTitles.getOrNull(i).orEmpty(),
                    largeSubtitles.getOrNull(i).orEmpty()
                )
            )
        }
        gridCreations.forEach { items.add(Item.Grid(it)) }
        notifyDataSetChanged()
    }

    /** 后续页：追加网格卡片 */
    fun addGridItems(gridCreations: List<CreationSimple>) {
        val startPos = items.size
        gridCreations.forEach { items.add(Item.Grid(it)) }
        notifyItemRangeInserted(startPos, gridCreations.size)
    }

    override fun getItemViewType(position: Int): Int {
        return when (items[position]) {
            is Item.Large -> TYPE_LARGE
            is Item.Grid -> TYPE_GRID
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_LARGE -> {
                val v = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_online_work_card, parent, false)
                LargeViewHolder(v)
            }
            else -> {
                val v = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_work_card, parent, false)
                GridViewHolder(v)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        when (item) {
            is Item.Large -> {
                (holder as LargeViewHolder).bind(item.creation, item.noteTitle, item.noteSubtitle)
                holder.itemView.setOnClickListener { onItemClick(item.creation) }
            }
            is Item.Grid -> {
                (holder as GridViewHolder).bind(item.creation)
                holder.itemView.setOnClickListener { onItemClick(item.creation) }
            }
        }
    }

    override fun getItemCount(): Int = items.size

    // ===== Large Card =====
    inner class LargeViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val card: CardView = itemView as CardView
        private val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        private val coverFade: View = itemView.findViewById(R.id.v_cover_fade)
        private val info: View = itemView.findViewById(R.id.ll_info)
        private val noteTitle: TextView = itemView.findViewById(R.id.tv_note_title)
        private val noteSubtitle: TextView = itemView.findViewById(R.id.tv_note_subtitle)
        private val title: TextView = itemView.findViewById(R.id.tv_title)
        private val author: TextView = itemView.findViewById(R.id.tv_author)
        private val featured: ImageView = itemView.findViewById(R.id.iv_featured)

        /** 记录当前绑定的作品 oid，用于判定主题色异步回调是否过期 */
        private var boundOid: String = ""

        fun bind(item: CreationSimple, noteTitleText: String, noteSubtitleText: String) {
            boundOid = item.oid
            val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) item.featuredCoverLink
            else item.latestCoverLink ?: ""
            Glide.with(itemView.context).load(coverUrl).placeholder(ThemePlaceholder.color(itemView.context, R.color.divider)).into(cover)

            // 底部纯色区随封面主题色：渐变终点、信息区、卡片底色三处保持一致，
            // 使「图片 → 渐变 → 纯色」无缝衔接
            val fallback = CoverThemeColor.fallback(itemView.context)
            applyScrim(fallback) // 先落兜底色，避免图片加载期间闪白
            CoverThemeColor.of(itemView.context, coverUrl) { color ->
                // 卡片可能已被复用绑定到别的作品，丢弃过期回调
                if (item.oid == boundOid) applyScrim(color)
            }

            noteTitle.text = noteTitleText
            noteTitle.visibility = if (noteTitleText.isBlank()) View.GONE else View.VISIBLE
            noteSubtitle.text = noteSubtitleText
            noteSubtitle.visibility = if (noteSubtitleText.isBlank()) View.GONE else View.VISIBLE

            title.text = item.title ?: "无标题"

            val student = item.student
            author.text = student?.name ?: "未知作者"

            featured.visibility = if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(itemView.context)) View.VISIBLE else View.GONE

            val authorOid = item.studentOid.ifBlank { student?.oid.orEmpty() }
            author.setOnClickListener { onAvatarClick(authorOid) }
        }

        /** 把 scrim 色应用到渐变终点 + 信息区 + 卡片底 */
        private fun applyScrim(color: Int) {
            val transparent = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
            coverFade.background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(color, transparent)
            )
            info.setBackgroundColor(color)
            card.setCardBackgroundColor(color)
        }
    }

    // ===== Grid Card =====
    inner class GridViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        private val title: TextView = itemView.findViewById(R.id.tv_title)
        private val views: TextView = itemView.findViewById(R.id.tv_views)
        private val likes: TextView = itemView.findViewById(R.id.tv_likes)
        private val comments: TextView = itemView.findViewById(R.id.tv_comments)
        val avatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        val author: TextView = itemView.findViewById(R.id.tv_author)
        private val featured: ImageView = itemView.findViewById(R.id.iv_featured)

        fun bind(item: CreationSimple) {
            val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) item.featuredCoverLink
            else item.latestCoverLink ?: ""
            Glide.with(itemView.context).load(coverUrl).placeholder(ThemePlaceholder.color(itemView.context, R.color.divider)).into(cover)

            title.text = item.title ?: "无标题"

            views.text = formatCount(item.viewCount)
            likes.text = formatCount(item.likeCount)
            comments.text = formatCount(item.commentCount)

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
            featured.visibility = if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(itemView.context)) View.VISIBLE else View.GONE

            val authorOid = item.studentOid.ifBlank { item.student?.oid.orEmpty() }
            avatar.setOnClickListener { onAvatarClick(authorOid) }
            author.setOnClickListener { onAvatarClick(authorOid) }
        }
    }

    companion object {
        private fun formatCount(count: Int): String {
            return when {
                count >= 1_000_000 -> "${decimal(count / 1_000_000.0)}m"
                count >= 10_000 -> "${decimal(count / 10_000.0)}w"
                count >= 1_000 -> "${decimal(count / 1_000.0)}k"
                else -> count.toString()
            }
        }
        private fun decimal(value: Double): String {
            val rounded = Math.round(value * 10) / 10.0
            return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
        }
    }
}
