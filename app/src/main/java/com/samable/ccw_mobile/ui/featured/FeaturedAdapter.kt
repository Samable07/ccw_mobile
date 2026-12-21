package com.samable.ccw_mobile.ui.featured

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.CoverThemeColor
import com.samable.ccw_mobile.utils.TextCopyHelper

/**
 * 墙裂推荐页大作品卡片适配器：
 * - 封面底部小字「@评论人昵称」，大字为评论第一行（超长省略）；
 * - 下方显示作品名称与作者，右侧「查看」按钮进入作品详情页；
 * - 点击卡片展开/收起，展开后在名称与作者下方显示评论人头像、昵称与评论完整内容。
 */
class FeaturedAdapter(
    private val onViewClick: (FeaturedWork) -> Unit,
    private val onCommenterClick: (String) -> Unit
) : RecyclerView.Adapter<FeaturedAdapter.ViewHolder>() {

    private var data = listOf<FeaturedWork>()
    private val expandedIds = mutableSetOf<Long>()

    fun submitData(newData: List<FeaturedWork>) {
        data = newData
        expandedIds.clear()
        notifyDataSetChanged()
    }

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        /** 当前绑定的作品 oid，用于丢弃异步取色回调里过期的结果 */
        var boundOid: String? = null

        private val card: CardView = itemView as CardView
        private val gradient: View = itemView.findViewById(R.id.gradient_view)
        private val infoArea: View = itemView.findViewById(R.id.ll_info_colored)
        val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        val noteAuthor: TextView = itemView.findViewById(R.id.tv_note_author)
        val note: TextView = itemView.findViewById(R.id.tv_note)
        val title: TextView = itemView.findViewById(R.id.tv_title)
        val author: TextView = itemView.findViewById(R.id.tv_author)
        val commentExpanded: View = itemView.findViewById(R.id.ll_comment_expanded)
        val commentAvatar: ImageView = itemView.findViewById(R.id.iv_comment_avatar)
        val commentAuthor: TextView = itemView.findViewById(R.id.tv_comment_author)
        val commentFull: TextView = itemView.findViewById(R.id.tv_comment_full)
        val viewBtn: TextView = itemView.findViewById(R.id.btn_view)

        /** 把封面主题色应用到渐变 + 标题/作者信息区 + 卡片底，文字切换为浅色保证可读 */
        fun applyScrim(context: android.content.Context, color: Int) {
            val transparent = Color.argb(0, Color.red(color), Color.green(color), Color.blue(color))
            gradient.background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(color, transparent)
            )
            infoArea.setBackgroundColor(color)
            card.setCardBackgroundColor(color)
            noteAuthor.setTextColor(ContextCompat.getColor(context, R.color.text_on_media))
            note.setTextColor(ContextCompat.getColor(context, R.color.text_on_media))
            title.setTextColor(ContextCompat.getColor(context, R.color.text_on_media))
            author.setTextColor(ContextCompat.getColor(context, R.color.text_on_media_secondary))
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_work_card_large, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = data[position]
        val context = holder.itemView.context

        val coverUrl = if (!item.creation.featuredCoverLink.isNullOrEmpty()) {
            item.creation.featuredCoverLink
        } else {
            item.creation.latestCoverLink ?: ""
        }
        Glide.with(context)
            .load(coverUrl)
            .placeholder(R.color.surface_raised)
            .into(holder.cover)

        // 封面主题色：渐变、标题/作者区、卡片底色随封面变化；异步取色期间先落兜底色避免闪白
        holder.boundOid = item.creation.oid
        holder.applyScrim(context, CoverThemeColor.fallback(context))
        CoverThemeColor.of(context, coverUrl) { color ->
            // 卡片可能已被复用绑定到别的作品，丢弃过期回调
            if (holder.boundOid == item.creation.oid) {
                holder.applyScrim(context, color)
            }
        }

        // 封面底部小字：@评论发布者昵称（点击跳评论人主页）
        holder.noteAuthor.visibility = View.VISIBLE
        holder.noteAuthor.text = "@${item.commenterName}"
        // 推荐语大字只取评论第一行，超出部分省略
        holder.note.maxLines = 1
        holder.note.text = FeaturedWorksApi.firstCommentLine(item.commentContent)
        holder.title.text = item.creation.title ?: "无标题"
        holder.author.text = item.creation.student?.name ?: "未知作者"

        // 点击卡片展开/收起：显示评论人头像 + 昵称 + 评论完整内容
        val fullComment = FeaturedWorksApi.fullCommentText(item.commentContent)
        val expanded = expandedIds.contains(item.commentId)
        val copyFullComment = View.OnLongClickListener {
            TextCopyHelper.copyComment(context, fullComment)
            true
        }
        holder.itemView.setOnLongClickListener(copyFullComment)
        holder.note.setOnLongClickListener(copyFullComment)
        holder.noteAuthor.setOnLongClickListener(copyFullComment)
        holder.commentFull.setOnLongClickListener(copyFullComment)
        if (expanded) {
            Glide.with(context)
                .load(item.commenterAvatar)
                .placeholder(R.drawable.bg_avatar_placeholder)
                .circleCrop()
                .into(holder.commentAvatar)
            holder.commentAuthor.text = item.commenterName.ifBlank { "未知用户" }
            holder.commentFull.text = FeaturedWorksApi.fullCommentText(item.commentContent)
            holder.commentExpanded.visibility = View.VISIBLE
        } else {
            holder.commentExpanded.visibility = View.GONE
        }
        holder.itemView.setOnClickListener {
            if (expandedIds.contains(item.commentId)) {
                expandedIds.remove(item.commentId)
            } else {
                expandedIds.add(item.commentId)
            }
            notifyItemChanged(position)
        }

        // 「查看」按钮进入作品详情页；点击卡片本身仅展开/收起评论
        holder.viewBtn.visibility = View.VISIBLE
        holder.viewBtn.setOnClickListener { onViewClick(item) }

        // 点击 @评论人昵称 跳转评论人主页
        holder.noteAuthor.setOnClickListener {
            if (item.commenterOid.isNotBlank()) onCommenterClick(item.commenterOid)
        }
    }

    override fun getItemCount(): Int = data.size
}
