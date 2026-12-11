package com.samable.ccw_mobile.ui.feed

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.KcPost
import com.samable.ccw_mobile.utils.KukeChatApi
import com.samable.ccw_mobile.utils.ThemePlaceholder
import kotlin.concurrent.thread

/**
 * 转发面板（底部弹层）：上方预览要转的那条动态，下方写评论，留空就是直接转发。
 * 提交走 [KukeChatApi.repost]（POST /posts + repost_of_id），成功后关闭并回调 [onReposted]。
 */
class KukeChatRepostSheet(
    private val context: Context,
    private val post: KcPost,
    private val onReposted: () -> Unit
) {
    private val dialog = BottomSheetDialog(context)

    /** 转发的目标：点的是转发帖就转它引用的原文，和脚本保持一致 */
    private val targetId: Long = post.repostOfId?.takeIf { it > 0 } ?: post.id
    private var visibility = "public"

    fun show() {
        val root = LayoutInflater.from(context).inflate(R.layout.sheet_kc_repost, null)
        bindPreview(root)

        val input = root.findViewById<EditText>(R.id.et_kc_repost_input)
        val send = root.findViewById<TextView>(R.id.btn_kc_repost_send)
        send.setOnClickListener { submit(input, send) }

        val publicBtn = root.findViewById<TextView>(R.id.btn_kc_repost_public)
        val friendsBtn = root.findViewById<TextView>(R.id.btn_kc_repost_friends)
        publicBtn.setOnClickListener { applyVisibility("public", publicBtn, friendsBtn) }
        friendsBtn.setOnClickListener { applyVisibility("friends", publicBtn, friendsBtn) }
        applyVisibility(visibility, publicBtn, friendsBtn)

        dialog.setContentView(root)
        // 弹层外层默认铺了一层方形底色，会盖住内容层的顶部圆角
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        // 输入框在弹层里：键盘弹起时整块往上让，预览卡不被挡
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.show()
    }

    private fun bindPreview(root: View) {
        val author = post.author
        Glide.with(context)
            .load(author?.displayAvatar)
            .placeholder(ThemePlaceholder.drawable(context, R.drawable.bg_avatar_placeholder))
            .circleCrop()
            .into(root.findViewById(R.id.iv_kc_repost_preview_avatar))

        root.findViewById<TextView>(R.id.tv_kc_repost_preview_name).text =
            author?.displayName ?: "KukeChat 用户"

        val handleText = author?.ccwName?.trim()?.takeIf { it.isNotEmpty() }
            ?: author?.username?.trim()?.takeIf { it.isNotEmpty() }
        root.findViewById<TextView>(R.id.tv_kc_repost_preview_handle).apply {
            text = handleText?.let { "@$it" }.orEmpty()
            visibility = if (handleText == null) View.GONE else View.VISIBLE
        }

        root.findViewById<TextView>(R.id.tv_kc_repost_preview_time).text =
            relativeTime(KukeChatApi.parseTime(post.createdAt))

        val content = root.findViewById<TextView>(R.id.tv_kc_repost_preview_content)
        val text = post.content?.trim().orEmpty()
        content.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        content.text = text

        val imageRow = root.findViewById<LinearLayout>(R.id.ll_kc_repost_preview_images)
        val urls = post.imageUrls.orEmpty().take(3)
        imageRow.visibility = if (urls.isEmpty()) View.GONE else View.VISIBLE
        val size = dp(56)
        urls.forEachIndexed { index, url ->
            val thumb = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundResource(R.drawable.bg_feed_quote)
                clipToOutline = true
                contentDescription = null
            }
            Glide.with(context)
                .load(url)
                .placeholder(ThemePlaceholder.color(context, R.color.feed_media))
                .into(thumb)
            val lp = LinearLayout.LayoutParams(size, size)
            lp.marginEnd = if (index == urls.lastIndex) 0 else dp(6)
            imageRow.addView(thumb, lp)
        }
    }

    /** 公开 / 仅好友：选中为实心反色胶囊，未选中细描边 */
    private fun applyVisibility(value: String, publicBtn: TextView, friendsBtn: TextView) {
        visibility = value
        listOf(publicBtn to "public", friendsBtn to "friends").forEach { (btn, item) ->
            val on = item == value
            btn.setBackgroundResource(
                if (on) R.drawable.bg_feed_pill else R.drawable.bg_feed_pill_outline
            )
            btn.setTextColor(
                ContextCompat.getColor(
                    context,
                    if (on) R.color.text_on_feed_pill else R.color.feed_text_muted
                )
            )
            btn.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            btn.isSelected = on
        }
    }

    private fun submit(input: EditText, send: TextView) {
        if (!send.isEnabled) return
        val body = input.text?.toString()?.trim().orEmpty()
        val idleText = send.text
        send.isEnabled = false
        send.alpha = 0.6f
        send.text = "转发中…"

        thread {
            val result = runCatching { KukeChatApi.repost(context, targetId, body, visibility) }
            android.os.Handler(context.mainLooper).post {
                send.isEnabled = true
                send.alpha = 1f
                send.text = idleText
                if (result.getOrNull() != null) {
                    dialog.dismiss()
                    val done = when {
                        visibility == "friends" -> "已转发给好友"
                        body.isEmpty() -> "已转发"
                        else -> "已引用转发"
                    }
                    Toast.makeText(context, done, Toast.LENGTH_SHORT).show()
                    onReposted()
                } else {
                    Toast.makeText(
                        context,
                        result.exceptionOrNull()?.message ?: "转发失败，请稍后再试",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun dp(value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun relativeTime(timestamp: Long): String {
        if (timestamp <= 0) return ""
        val diff = System.currentTimeMillis() - timestamp
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        return when {
            diff < minute -> "刚刚"
            diff < hour -> "${diff / minute}分钟前"
            diff < day -> "${diff / hour}小时前"
            diff < 7 * day -> "${diff / day}天前"
            else -> {
                val cal = java.util.Calendar.getInstance().apply { timeInMillis = timestamp }
                val monthDay = "${cal.get(java.util.Calendar.MONTH) + 1}月${cal.get(java.util.Calendar.DAY_OF_MONTH)}日"
                if (cal.get(java.util.Calendar.YEAR) == java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)) monthDay
                else "${cal.get(java.util.Calendar.YEAR)}年$monthDay"
            }
        }
    }
}
