package com.samable.ccw_mobile.utils

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.widget.BottomSheetChooser

/**
 * 右上角三个点「更多」菜单：底部弹窗提供「复制链接 / 分享」两个动作。
 * 各页面传入自己的站内分享链接（见 SiteLinkRouter 的 URL 规则）。
 */
object ShareHelper {

    /**
     * 弹出链接分享菜单。
     * @param title 弹窗标题，用内容标题（文章标题/用户昵称），null 时显示「分享」
     * @param url 站内分享链接，如 https://learn.ccw.site/article/{slug}
     * @param extraActions 追加在「复制链接 / 分享」之后的页面自定义选项（如个人主页的「保存背景图」）
     */
    fun showLinkActions(
        activity: Activity,
        title: CharSequence?,
        url: String,
        extraActions: List<Pair<CharSequence, () -> Unit>> = emptyList()
    ) {
        BottomSheetChooser.show(
            activity,
            title ?: activity.getString(R.string.share),
            listOf(
                activity.getString(R.string.menu_copy_link),
                activity.getString(R.string.menu_share)
            ) + extraActions.map { it.first }
        ) { which ->
            when (which) {
                0 -> {
                    val clipboard =
                        activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("link", url))
                    Toast.makeText(activity, R.string.link_copied, Toast.LENGTH_SHORT).show()
                }
                1 -> activity.startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, url)
                        },
                        null
                    )
                )
                else -> extraActions.getOrNull(which - 2)?.second?.invoke()
            }
        }
    }
}
