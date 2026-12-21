package com.samable.ccw_mobile.utils

import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.text.Html
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupWindow
import android.widget.TextView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.ApprovalTagRelation

object BadgeHelper {

    /**
     * 设置未读数徽标：
     * - count <= 0：隐藏
     * - 1 ~ 99：显示数字
     * - > 99：显示 "99+"
     */
    fun setBadge(textView: TextView, count: Int) {
        val text = formatBadge(count)
        if (text == null) {
            textView.visibility = View.GONE
        } else {
            textView.visibility = View.VISIBLE
            textView.text = text
        }
    }

    fun formatBadge(count: Int): String? {
        return when {
            count <= 0 -> null
            count > 99 -> "99+"
            else -> count.toString()
        }
    }

    private val tipHandler = Handler(Looper.getMainLooper())
    private var badgePreview: PopupWindow? = null
    private val dismissPreviewRunnable = Runnable { dismissBadgePreview() }

    /**
     * 长按勋章：弹出应用内勋章预览卡片（非系统 Toast）。
     * 数据取自 approvalTag：名称、描述、获得条件；卡片优先显示在勋章上方，空间不足时显示在下方。
     */
    fun showBadgePreview(anchor: View, relation: ApprovalTagRelation?) {
        val tag = relation?.approvalTag
        val name = tag?.name?.takeIf { it.isNotBlank() }
            ?: relation?.approvalTagName?.takeIf { it.isNotBlank() }
            ?: return
        if (!anchor.isAttachedToWindow) return
        dismissBadgePreview()

        val context = anchor.context
        val density = context.resources.displayMetrics.density
        val metrics = context.resources.displayMetrics
        val screenWidth = metrics.widthPixels
        val screenHeight = metrics.heightPixels
        val margin = (12 * density).toInt()
        val gap = (8 * density).toInt()

        val card = LayoutInflater.from(context).inflate(R.layout.popup_badge_preview, null)
        val cardWidth = minOf((300 * density).toInt(), screenWidth - margin * 2)
        card.layoutParams = ViewGroup.LayoutParams(cardWidth, ViewGroup.LayoutParams.WRAP_CONTENT)

        val iconView = card.findViewById<ImageView>(R.id.iv_badge_preview_icon)
        val nameView = card.findViewById<TextView>(R.id.tv_badge_preview_name)
        val descView = card.findViewById<TextView>(R.id.tv_badge_preview_desc)
        val prereqView = card.findViewById<TextView>(R.id.tv_badge_preview_prereq)

        nameView.text = name
        val desc = htmlToPlainText(tag?.description)
        if (desc == null) {
            descView.visibility = View.GONE
        } else {
            descView.visibility = View.VISIBLE
            descView.text = desc
        }
        val prereq = htmlToPlainText(tag?.prerequisite)
        if (prereq == null) {
            prereqView.visibility = View.GONE
        } else {
            prereqView.visibility = View.VISIBLE
            prereqView.text = prereq
        }

        val imageUrl = tag?.mediumImage?.takeIf { it.isNotBlank() }
            ?: tag?.iconLink?.takeIf { it.isNotBlank() }
            ?: relation?.approvalIconLink?.takeIf { it.isNotBlank() }
        if (imageUrl != null) {
            Glide.with(anchor)
                .load(imageUrl)
                .fitCenter()
                .into(iconView)
        }

        val popup = PopupWindow(
            card,
            cardWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            false
        ).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = 8 * density
            setOnDismissListener { if (badgePreview === this) badgePreview = null }
        }
        badgePreview = popup

        card.measure(
            View.MeasureSpec.makeMeasureSpec(cardWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val popupHeight = card.measuredHeight
        val location = IntArray(2)
        anchor.getLocationOnScreen(location)
        val maxLeft = (screenWidth - cardWidth - margin).coerceAtLeast(margin)
        val x = (location[0] + (anchor.width - cardWidth) / 2).coerceIn(margin, maxLeft)
        val topLimit = (48 * density).toInt()
        var y = location[1] - popupHeight - gap
        if (y < topLimit) {
            // 上方空间不足时改到勋章下方
            y = location[1] + anchor.height + gap
        }
        val bottomLimit = (screenHeight - popupHeight - margin).coerceAtLeast(topLimit)
        y = y.coerceIn(topLimit, bottomLimit)
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)

        tipHandler.removeCallbacks(dismissPreviewRunnable)
        tipHandler.postDelayed(dismissPreviewRunnable, 3200)
    }

    /** 关闭勋章预览卡片 */
    fun dismissBadgePreview() {
        tipHandler.removeCallbacks(dismissPreviewRunnable)
        val current = badgePreview
        badgePreview = null
        current?.dismiss()
    }

    /** 接口里的描述/条件可能带 <a> 等 HTML 标签，卡片内转为纯文本显示 */
    private fun htmlToPlainText(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val plain = if (value.contains("<")) {
            Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString()
        } else {
            value
        }
        return plain.replace('\u00A0', ' ')
            .replace(Regex("\\s+"), " ")
            .trim()
            .takeIf { it.isNotEmpty() }
    }
}
