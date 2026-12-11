package com.samable.ccw_mobile.utils

import android.app.Activity
import android.content.Context
import android.util.TypedValue
import androidx.appcompat.app.AppCompatDelegate
import com.samable.ccw_mobile.R

/**
 * 配色主题：
 * - 白天/夜间：由 AppCompatDelegate.setDefaultNightMode 全局切换，界面颜色取自
 *   values/colors.xml（白天默认值）与 values-night/colors.xml（夜间值）两套语义色；
 * - 强调色：深浅色下同名 accent_* 颜色各自成对定义，仅通过 accentColor 主题属性切换。
 * 各 Activity 在 onCreate 前通过 BaseActivity 调用 applyTheme / applyDayNight。
 */
object ThemeManager {

    const val GREEN = "green"
    const val BLUE = "blue"
    const val PURPLE = "purple"
    const val ORANGE = "orange"

    /** 白天模式选项值（外观 > 白天模式） */
    const val DAY_LIGHT_FOLLOW = "follow"
    const val DAY_LIGHT_ON = "on"
    const val DAY_LIGHT_OFF = "off"

    val palettes = listOf(GREEN, BLUE, PURPLE, ORANGE)

    fun paletteRes(palette: String): Int = when (palette) {
        BLUE -> R.style.Theme_Ccw_mobile_AccentBlue
        PURPLE -> R.style.Theme_Ccw_mobile_AccentPurple
        ORANGE -> R.style.Theme_Ccw_mobile_AccentOrange
        else -> R.style.Theme_Ccw_mobile_AccentGreen
    }

    /** 在 Activity setContentView 之前设置主题 */
    fun applyTheme(activity: Activity) {
        activity.setTheme(paletteRes(SettingsManager.colorPalette(activity)))
    }

    /**
     * 按设置应用白天/夜间模式。重复调用同值无副作用；
     * 模式变化时 AppCompat 会自动重建所有存活页面，无需手动重建任务栈。
     */
    fun applyDayNight(context: Context) {
        AppCompatDelegate.setDefaultNightMode(
            when (SettingsManager.dayLightMode(context)) {
                DAY_LIGHT_ON -> AppCompatDelegate.MODE_NIGHT_NO       // 白天模式：开启（始终浅色）
                DAY_LIGHT_OFF -> AppCompatDelegate.MODE_NIGHT_YES     // 白天模式：关闭（始终深色）
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM    // 跟随系统（默认）
            }
        )
    }

    /** 当前强调色（从主题属性解析） */
    fun accentColor(context: Context): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(R.attr.accentColor, tv, true)
        return tv.data
    }
}
