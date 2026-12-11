package com.samable.ccw_mobile.ui.search

import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder

import android.os.Build
import com.samable.ccw_mobile.utils.SettingsManager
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

class SearchAdapter(
    private val onItemClick: (CreationSimple) -> Unit,
    private val onAvatarClick: (String) -> Unit,
    private val onMentalHelpClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private var data = listOf<CreationSimple>()
    private var showMentalHealthCard = false
    var emptyHintText: String? = null

    companion object {
        const val TYPE_MENTAL_HEALTH = 0
        const val TYPE_ITEM = 1
        const val TYPE_EMPTY = 2
    }

    fun setMentalHealthCardVisible(visible: Boolean) {
        if (showMentalHealthCard != visible) {
            showMentalHealthCard = visible
            notifyDataSetChanged()
        }
    }

    fun isMentalHealthCardPosition(position: Int): Boolean =
        showMentalHealthCard && position == 0

    fun isEmptyHintPosition(position: Int): Boolean {
        if (data.isNotEmpty() || emptyHintText == null) return false
        val expectedPos = if (showMentalHealthCard) 1 else 0
        return position == expectedPos
    }

    val hasMentalHealthCard: Boolean
        get() = showMentalHealthCard

    private fun dataPosition(position: Int): Int =
        position - (if (showMentalHealthCard) 1 else 0)

    private val nonDataItemCount: Int
        get() = (if (showMentalHealthCard) 1 else 0) +
                (if (data.isEmpty() && emptyHintText != null) 1 else 0)

    fun submitData(newData: List<CreationSimple>) {
        data = newData
        notifyDataSetChanged()
    }

    fun addData(newData: List<CreationSimple>) {
        val startPos = data.size + nonDataItemCount
        data = data + newData
        notifyItemRangeInserted(startPos, newData.size)
    }

    fun clearData() {
        data = emptyList()
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        if (isMentalHealthCardPosition(position)) return TYPE_MENTAL_HEALTH
        if (isEmptyHintPosition(position)) return TYPE_EMPTY
        return TYPE_ITEM
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return when (viewType) {
            TYPE_MENTAL_HEALTH -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.search_mental_health, parent, false)
                MentalHealthViewHolder(view, onMentalHelpClick)
            }
            TYPE_EMPTY -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_search_empty, parent, false)
                EmptyViewHolder(view)
            }
            else -> {
                val view = LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_work_card, parent, false)
                ViewHolder(view)
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is MentalHealthViewHolder -> holder.bind(true)
            is EmptyViewHolder -> holder.bind(emptyHintText ?: "")
            is ViewHolder -> {
                val item = data[dataPosition(position)]
                holder.bind(item)
                holder.itemView.setOnClickListener { onItemClick(item) }
                val authorOid = item.studentOid.ifBlank { item.student?.oid.orEmpty() }
                holder.avatar.setOnClickListener { onAvatarClick(authorOid) }
                holder.author.setOnClickListener { onAvatarClick(authorOid) }
            }
        }
    }

    override fun getItemCount(): Int = data.size + nonDataItemCount

    class MentalHealthViewHolder(
        itemView: View,
        private val onMentalHelpClick: () -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val btnHelp: View = itemView.findViewById(R.id.btn_mental_help)

        fun bind(visible: Boolean) {
            btnHelp.setOnClickListener { onMentalHelpClick() }
            itemView.visibility = if (visible) View.VISIBLE else View.GONE
        }
    }

    class EmptyViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val tvHint: TextView = itemView.findViewById(R.id.tv_empty_hint)

        fun bind(text: String) {
            tvHint.text = text
            // 计算 RecyclerView 剩余高度（减去前面 item 高度），让空提示垂直居中
            itemView.post {
                val rv = itemView.parent as? RecyclerView ?: return@post
                val rvHeight = rv.height
                if (rvHeight > 0) {
                    var aboveHeight = 0
                    for (i in 0 until bindingAdapterPosition) {
                        rv.findViewHolderForAdapterPosition(i)?.let { vh ->
                            aboveHeight += vh.itemView.height
                        }
                    }
                    val extra = rvHeight - itemView.height - aboveHeight
                    if (extra > 0) {
                        itemView.minimumHeight = extra
                    }
                }
            }
        }
    }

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
            // 绑定逻辑统一收敛在 SearchCardBinder（正文内联卡片复用同一套），这里只补搜索特有行为
            val accentHex = String.format("#%06X", 0xFFFFFF and ThemeManager.accentColor(itemView.context))
            val titleHtml = item.title
                ?.replace("</em>", "</font>")
                ?.replace("<em>", "<font color=\"$accentHex\">")
            SearchCardBinder.bindWorkCard(itemView, item, titleHtml = titleHtml)
        }
    }
}