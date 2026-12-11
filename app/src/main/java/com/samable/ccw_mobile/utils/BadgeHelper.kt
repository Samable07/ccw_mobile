package com.samable.ccw_mobile.utils

import android.view.View
import android.widget.TextView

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
}
