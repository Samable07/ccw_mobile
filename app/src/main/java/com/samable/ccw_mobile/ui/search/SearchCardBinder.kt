package com.samable.ccw_mobile.ui.search

import android.graphics.drawable.Drawable
import android.os.Build
import android.text.Html
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.UserSimple
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemePlaceholder

/** (imageView, url, placeholder, 是否圆切) */
typealias SearchCardImageLoader = (ImageView, String?, Drawable?, Boolean) -> Unit

/**
 * 搜索页作品卡片 / 用户卡片（item_work_card / item_user_card）的统一绑定。
 *
 * 文章正文里的内联卡片（ArticleCards，由 span 离屏绘制）复用同一套绑定，
 * 保证两处观感完全一致；绑定数据分别为 [CreationSimple] / [UserSimple]。
 *
 * 图片加载器 [SearchCardImageLoader] 可插拔：
 * - 列表卡片挂在视图树上，用默认的 Glide.into 即可；
 * - 离屏卡片从不 attach，ViewTarget 的请求永远不开始，必须传自定义加载器
 *   （见 ArticleCards.loadImage）。
 */
object SearchCardBinder {

    /** 默认加载器：普通 Glide.into（仅适用于挂在视图树上的卡片） */
    val defaultLoader: SearchCardImageLoader = { view, url, placeholder, circle ->
        val builder = Glide.with(view).load(url.orEmpty())
        placeholder?.let { builder.placeholder(it) }
        if (circle) builder.circleCrop()
        builder.into(view)
    }

    /**
     * 作品卡片。
     * @param titleHtml 高亮标题（搜索结果带 <font> 标记）；为空时按普通文本显示 item.title
     * @param showFeatured 是否显示精选角标（列表与正文卡片都按内置规则显示）
     */
    fun bindWorkCard(
        view: View,
        item: CreationSimple,
        titleHtml: String? = null,
        showFeatured: Boolean = true,
        load: SearchCardImageLoader = defaultLoader
    ) {
        val coverUrl = item.featuredCoverLink
            ?: item.latestCoverLink
            ?: item.releaseCoverLink.orEmpty()
        load(view.findViewById(R.id.iv_cover), coverUrl, ThemePlaceholder.color(view.context, R.color.divider), false)

        view.findViewById<TextView>(R.id.tv_title).text = displayText(titleHtml, item.title, "无标题")

        applyStatIcon(view.findViewById(R.id.tv_views), R.drawable.ic_eye, formatCount(item.viewCount))
        applyStatIcon(view.findViewById(R.id.tv_likes), R.drawable.ic_like, formatCount(item.likeCount))
        applyStatIcon(view.findViewById(R.id.tv_comments), R.drawable.ic_comment, formatCount(item.commentCount))

        val student = item.student
        view.findViewById<TextView>(R.id.tv_author).text = student?.name?.takeIf { it.isNotBlank() } ?: "未知作者"
        load(
            view.findViewById(R.id.iv_avatar),
            student?.avatar,
            ThemePlaceholder.drawable(view.context, R.drawable.bg_avatar_placeholder),
            true
        )

        view.findViewById<ImageView>(R.id.iv_featured).visibility =
            if (showFeatured && item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(view.context)) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    /**
     * 大作品卡片（item_work_card_large，动态/精选页同款：16:9 大封面 + 标题 + 作者）。
     * 文章正文里的「舞台 / 教程示例」类型卡片复用这套绑定（见 ArticleCards.isLargeType）。
     * 该布局没有统计数字与头像区，只绑封面 / 标题 / 作者 / 精选角标。
     */
    fun bindLargeWorkCard(
        view: View,
        item: CreationSimple,
        showFeatured: Boolean = true,
        load: SearchCardImageLoader = defaultLoader
    ) {
        val coverUrl = item.featuredCoverLink
            ?: item.latestCoverLink
            ?: item.releaseCoverLink.orEmpty()
        load(view.findViewById(R.id.iv_cover), coverUrl, ThemePlaceholder.color(view.context, R.color.divider), false)

        view.findViewById<TextView>(R.id.tv_title).text = item.title?.takeIf { it.isNotBlank() } ?: "无标题"
        view.findViewById<TextView>(R.id.tv_author).text = item.student?.name?.takeIf { it.isNotBlank() } ?: "未知作者"

        view.findViewById<ImageView>(R.id.iv_featured).visibility =
            if (showFeatured && item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(view.context)) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    /**
     * 浏览量 / 点赞 / 评论的图标 + 数字，一次设置到位。
     *
     * 必须用 absolute 的 `setCompoundDrawables(left, ...)`，不能用 relative 的 start/end 版本：
     * 正文卡片是离屏 inflate、从不 attach 到窗口的 View，`onRtlPropertiesChanged` 不会触发，
     * `TextView.Drawables.resolveWithLayoutDirection()` 也就不会把 `mDrawableStart` 填进
     * `mShowing[]`，而 `TextView.onDraw` 只画 `mShowing[]` —— 所以布局里的
     * `app:drawableStartCompat` 和 relative 版 API 挂的图标在正文里都不会被绘制（数字是普通
     * 文本，照常显示）。absolute left 直接进 `mShowing[LEFT]`，与 `FollowManager` 给关注按钮
     * 挂图标（那个图标在离屏卡片上一直正常）走的是同一条路。
     *
     * 列表与正文共用这一份绑定，两处观感一致。
     */
    private fun applyStatIcon(tv: TextView, iconRes: Int, count: String) {
        tv.text = count
        val icon = AppCompatResources.getDrawable(tv.context, iconRes)?.mutate() ?: return
        icon.setBounds(0, 0, icon.intrinsicWidth, icon.intrinsicHeight)
        tv.setCompoundDrawables(icon, null, null, null)
    }

    /** 用户卡片。nameHtml 为高亮昵称（搜索结果带 <font> 标记）；为空时按普通文本显示 item.name */
    fun bindUserCard(
        view: View,
        item: UserSimple,
        nameHtml: String? = null,
        load: SearchCardImageLoader = defaultLoader
    ) {
        load(
            view.findViewById(R.id.iv_avatar),
            item.avatar,
            ThemePlaceholder.drawable(view.context, R.drawable.bg_avatar_placeholder),
            true
        )
        val frame = view.findViewById<ImageView>(R.id.iv_avatar_frame)
        if (!item.virtualValue.isNullOrEmpty()) {
            frame.visibility = View.VISIBLE
            load(frame, item.virtualValue, null, false)
        } else {
            frame.visibility = View.GONE
        }

        view.findViewById<TextView>(R.id.tv_name).text = displayText(nameHtml, item.name, "未知用户")
        view.findViewById<TextView>(R.id.tv_bio).text =
            item.bio?.takeIf { it.isNotEmpty() } ?: "Ta 最近很忙，还来不及写签名"
        view.findViewById<TextView>(R.id.tv_creation_count).text = "作品 ${item.creationCount}"
        view.findViewById<TextView>(R.id.tv_follower_count).text = "粉丝 ${item.followerCount}"
        view.findViewById<TextView>(R.id.tv_like_count).text = "获赞 ${item.likeCount}"
    }

    /** 高亮 HTML 优先；否则用原文（带兜底文案） */
    private fun displayText(html: String?, plain: String?, fallback: String): CharSequence {
        if (html != null) {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                Html.fromHtml(html)
            }
        }
        return plain?.takeIf { it.isNotBlank() } ?: fallback
    }

    private fun formatCount(count: Int): String = when {
        count >= 1_000_000 -> "${trimZero(count / 100000.0 / 10.0)}m"
        count >= 10_000 -> "${trimZero(count / 1000.0 / 10.0)}w"
        count >= 1_000 -> "${trimZero(count / 100.0 / 10.0)}k"
        else -> count.toString()
    }

    private fun trimZero(value: Double) = String.format("%.1f", value).replace(".0", "")
}
