package com.samable.ccw_mobile.ui.login

import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.ThemePlaceholder

import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.LoginAccount

/**
 * 登录页账号列表适配器：
 * 列表末尾固定两项 —— 添加账号按钮、删除账号按钮，随头像一起横向滚动。
 */
class AvatarAdapter(
    private val accounts: List<LoginAccount>,
    private val onAvatarSelected: (LoginAccount) -> Unit,
    private val onDeleteAccount: (LoginAccount) -> Unit,
    private val onAddAccount: () -> Unit,
    private val onDeleteToggle: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val TYPE_AVATAR = 0
        private const val TYPE_ADD = 1
        private const val TYPE_DELETE = 2
    }

    private var selectedPosition = -1
    private var deleteMode = false

    fun setDeleteMode(enabled: Boolean) {
        deleteMode = enabled
        notifyDataSetChanged()
    }

    fun clearSelection() {
        selectedPosition = -1
        notifyDataSetChanged()
    }

    override fun getItemCount() = accounts.size + 2

    override fun getItemViewType(position: Int): Int {
        return when {
            position < accounts.size -> TYPE_AVATAR
            position == accounts.size -> TYPE_ADD
            else -> TYPE_DELETE
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_ADD, TYPE_DELETE -> ActionButtonViewHolder(
                inflater.inflate(R.layout.item_login_action_button, parent, false),
                viewType == TYPE_DELETE
            )
            else -> AvatarViewHolder(
                inflater.inflate(R.layout.item_login_avatar, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (holder) {
            is AvatarViewHolder -> {
                val account = accounts[position]
                holder.bind(account, position == selectedPosition, deleteMode)
                holder.itemView.setOnClickListener {
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION) {
                        if (deleteMode) {
                            onDeleteAccount(accounts[pos])
                        } else {
                            selectedPosition = pos
                            notifyDataSetChanged()
                            onAvatarSelected(accounts[pos])
                        }
                    }
                }
            }
            is ActionButtonViewHolder -> {
                // 监听直接挂在 ImageButton 上（ImageButton 会拦截父布局的点击事件）
                if (holder.isDelete) {
                    holder.btnAction.setImageResource(R.drawable.ic_remove)
                    holder.btnAction.setBackgroundResource(
                        if (deleteMode) R.drawable.bg_circle_button_active else R.drawable.bg_circle_button
                    )
                    holder.btnAction.setOnClickListener { onDeleteToggle() }
                } else {
                    holder.btnAction.setImageResource(R.drawable.ic_add)
                    holder.btnAction.setBackgroundResource(R.drawable.bg_circle_button)
                    holder.btnAction.setOnClickListener { onAddAccount() }
                }
            }
        }
    }

    class AvatarViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivAvatar: ImageView = itemView.findViewById(R.id.iv_avatar)
        private val vSelected: View = itemView.findViewById(R.id.v_selected)
        private val ivDeleteBadge: ImageView = itemView.findViewById(R.id.iv_delete_badge)
        private val tvNickname: TextView = itemView.findViewById(R.id.tv_nickname)

        fun bind(account: LoginAccount, isSelected: Boolean, deleteMode: Boolean) {
            // 头像：优先真实头像，否则占位
            if (!account.avatarUrl.isNullOrEmpty()) {
                Glide.with(ivAvatar.context)
                    .load(account.avatarUrl)
                    .placeholder(ThemePlaceholder.drawable(ivAvatar.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(ivAvatar)
            } else {
                ivAvatar.setImageResource(R.drawable.ic_back)
            }

            // 选中绿圈（删除模式下不显示选中态）
            if (isSelected && !deleteMode) {
                val drawable = ShapeDrawable(OvalShape()).apply {
                    paint.color = ThemeManager.accentColor(itemView.context)
                    paint.style = Paint.Style.STROKE
                    paint.strokeWidth = 3f
                }
                vSelected.background = drawable
                vSelected.visibility = View.VISIBLE
                ivAvatar.alpha = 1.0f
            } else {
                vSelected.visibility = View.GONE
                ivAvatar.alpha = if (deleteMode) 1.0f else 0.6f
            }

            // 删除角标
            ivDeleteBadge.visibility = if (deleteMode) View.VISIBLE else View.GONE

            // 昵称（无昵称时回退显示 UID 后 6 位）
            tvNickname.text = account.nickname?.takeIf { it.isNotBlank() } ?: account.uid.takeLast(6)
        }
    }

    class ActionButtonViewHolder(itemView: View, val isDelete: Boolean) : RecyclerView.ViewHolder(itemView) {
        val btnAction: ImageButton = itemView.findViewById(R.id.btn_action)
    }
}
