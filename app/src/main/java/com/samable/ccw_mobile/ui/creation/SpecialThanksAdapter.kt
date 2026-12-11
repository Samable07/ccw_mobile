package com.samable.ccw_mobile.ui.creation

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.UserSimple
import com.samable.ccw_mobile.utils.ThemePlaceholder

/**
 * 特别鸣谢列表适配器：复用 item_user_card
 * 每条 = 一位鸣谢对象 + 鸣谢理由（写入 tv_bio）；隐藏关注按钮与统计行，点击进作者主页
 */
class SpecialThanksAdapter(
    private val onItemClick: (String) -> Unit
) : RecyclerView.Adapter<SpecialThanksAdapter.ViewHolder>() {

    private val data = mutableListOf<UserSimple>()

    fun submitData(newData: List<UserSimple>) {
        data.clear()
        data.addAll(newData)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_user_card, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(data[position])
    }

    override fun getItemCount(): Int = data.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val avatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        private val avatarFrame: ImageView = itemView.findViewById(R.id.iv_avatar_frame)
        private val name: TextView = itemView.findViewById(R.id.tv_name)
        private val bio: TextView = itemView.findViewById(R.id.tv_bio)
        private val stats: View = itemView.findViewById(R.id.ll_stats)
        private val btnFollow: Button = itemView.findViewById(R.id.btn_follow)

        fun bind(item: UserSimple) {
            Glide.with(itemView.context)
                .load(item.avatar)
                .placeholder(ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(avatar)

            if (!item.virtualValue.isNullOrEmpty()) {
                avatarFrame.visibility = View.VISIBLE
                Glide.with(itemView.context)
                    .load(item.virtualValue)
                    .into(avatarFrame)
            } else {
                avatarFrame.visibility = View.GONE
            }

            name.text = item.name.takeIf { it.isNotBlank() } ?: "未知作者"
            bio.text = item.bio?.takeIf { it.isNotBlank() } ?: "暂无简介"
            bio.maxLines = 2

            // 隐藏关注按钮与统计行（特别鸣谢仅展示作者信息）
            btnFollow.visibility = View.GONE
            stats.visibility = View.GONE

            // 点击进入作者主页
            val oid = item.oid
            itemView.setOnClickListener { onItemClick(oid) }
            avatar.setOnClickListener { onItemClick(oid) }
            name.setOnClickListener { onItemClick(oid) }
        }
    }
}