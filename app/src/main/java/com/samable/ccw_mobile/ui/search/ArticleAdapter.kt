package com.samable.ccw_mobile.ui.search

import android.os.Build
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.cardview.widget.CardView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.Article
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder

class ArticleAdapter(
    private val onItemClick: (String) -> Unit,
    private val onAvatarClick: (String) -> Unit,
    private val onMentalHelpClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var data = listOf<Article>()
    private var showMentalHealthCard = false
    var emptyHintText: String? = null

    companion object {
        private const val TYPE_MENTAL_HEALTH = 0
        private const val TYPE_ITEM = 1
        private const val TYPE_EMPTY = 2
    }

    val hasMentalHealthCard: Boolean
        get() = showMentalHealthCard

    fun setMentalHealthCardVisible(visible: Boolean) {
        if (showMentalHealthCard != visible) {
            showMentalHealthCard = visible
            notifyDataSetChanged()
        }
    }

    private fun dataPosition(position: Int): Int =
        position - nonDataItemCount

    private val nonDataItemCount: Int
        get() = (if (showMentalHealthCard) 1 else 0) +
                (if (data.isEmpty() && emptyHintText != null) 1 else 0)

    fun submitData(newData: List<Article>) {
        data = newData
        notifyDataSetChanged()
    }

    fun addData(newData: List<Article>) {
        val startPos = data.size + nonDataItemCount
        data = data + newData
        notifyItemRangeInserted(startPos, newData.size)
    }

    fun clearData() {
        data = emptyList()
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        if (showMentalHealthCard && position == 0) return TYPE_MENTAL_HEALTH
        if (data.isEmpty() && emptyHintText != null) {
            val emptyPos = if (showMentalHealthCard) 1 else 0
            if (position == emptyPos) return TYPE_EMPTY
        }
        return TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_MENTAL_HEALTH -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.search_mental_health, parent, false)
                SearchAdapter.MentalHealthViewHolder(view, onMentalHelpClick)
            }
            TYPE_EMPTY -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_search_empty, parent, false)
                SearchAdapter.EmptyViewHolder(view)
            }
            else -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_article_card, parent, false)
                ViewHolder(view)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is SearchAdapter.MentalHealthViewHolder -> holder.bind(true)
            is SearchAdapter.EmptyViewHolder -> holder.bind(emptyHintText ?: "")
            is ViewHolder -> {
                val item = data[dataPosition(position)]
                holder.bind(item)
                holder.itemView.setOnClickListener { onItemClick(item.oid) }
                val authorOid = item.authorOid.ifBlank { item.author?.oid.orEmpty() }
                holder.avatar.setOnClickListener { onAvatarClick(authorOid) }
                holder.author.setOnClickListener { onAvatarClick(authorOid) }
            }
        }
    }

    override fun getItemCount(): Int = data.size + nonDataItemCount

    class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val coverWrapper: CardView = itemView.findViewById(R.id.cv_cover_wrapper)
        private val cover: ImageView = itemView.findViewById(R.id.iv_cover)
        private val tag: TextView = itemView.findViewById(R.id.tv_tag)
        private val rankDiamond: ImageView = itemView.findViewById(R.id.iv_rank_diamond)
        private val title: TextView = itemView.findViewById(R.id.tv_title)
        private val content: TextView = itemView.findViewById(R.id.tv_content)
        private val views: TextView = itemView.findViewById(R.id.tv_views)
        private val likes: TextView = itemView.findViewById(R.id.tv_likes)
        private val comments: TextView = itemView.findViewById(R.id.tv_comments)
        val avatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        val author: TextView = itemView.findViewById(R.id.tv_author)

        fun bind(item: Article) {
            val coverUrl = item.featureImage?.url
            if (coverUrl.isNullOrEmpty()) {
                coverWrapper.visibility = View.GONE
            } else {
                coverWrapper.visibility = View.VISIBLE
                Glide.with(itemView.context)
                    .load(coverUrl)
                    .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                    .into(cover)
            }

            tag.text = item.tags?.firstOrNull() ?: "文章"
            rankDiamond.visibility = if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(itemView.context)) View.VISIBLE else View.GONE

            val accentHex = String.format("#%06X", 0xFFFFFF and ThemeManager.accentColor(itemView.context))
            val titleText = item.title ?: "无标题"
            title.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(
                    titleText.replace("</em>", "</font>")
                        .replace("<em>", "<font color=\"$accentHex\">"),
                    Html.FROM_HTML_MODE_LEGACY
                )
            } else {
                Html.fromHtml(
                    titleText.replace("</em>", "</font>")
                        .replace("<em>", "<font color=\"$accentHex\">")
                )
            }

            // post/page 等接口的 content 可能为 null，回退 excerpt，再为空则隐藏摘要行
            val rawContent = (item.content ?: item.excerpt ?: "")
                .replace("<em>", "")
                .replace("</em>", "")
            if (rawContent.isBlank()) {
                content.visibility = View.GONE
            } else {
                content.visibility = View.VISIBLE
                val contentText = rawContent.take(80) + if (rawContent.length > 80) "..." else ""
                content.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    Html.fromHtml(contentText, Html.FROM_HTML_MODE_LEGACY)
                } else {
                    @Suppress("DEPRECATION")
                    Html.fromHtml(contentText)
                }
            }

            views.text = formatCount(item.viewCount)
            likes.text = formatCount(item.likeCount)
            comments.text = formatCount(item.commentCount)

            val authorInfo = item.author
            if (authorInfo != null) {
                author.text = authorInfo.name ?: "未知作者"
                Glide.with(itemView.context)
                    .load(authorInfo.avatar)
                    .placeholder(ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(avatar)
            } else {
                author.text = "未知作者"
                avatar.setImageResource(R.drawable.bg_avatar_placeholder)
            }
        }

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