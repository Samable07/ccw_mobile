package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat

/**
 * Glide 占位符解析：显式用视图所在 Activity 的 Context 解析，保证深/浅色跟随当前页面。
 *
 * 直接给 Glide 传资源 ID 时，Glide 内部用应用级 Context 解析，而应用内切换的夜间模式
 * （AppCompatDelegate 覆盖）只作用于 Activity 层、不更新应用级配置，导致占位符按错误的
 * 模式取色（如夜间下封面占位显示浅色）。绑定时刻用视图上下文解析可规避该问题。
 */
object ThemePlaceholder {

    fun color(context: Context, resId: Int): ColorDrawable =
        ColorDrawable(ContextCompat.getColor(context, resId))

    fun drawable(context: Context, resId: Int): Drawable? =
        ContextCompat.getDrawable(context, resId)
}
