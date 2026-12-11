package com.samable.ccw_mobile.utils

import android.view.View

/**
 * 下划线指示条跟随：让指示条随小数页位（0 .. tabs.size-1）连续移动。
 *
 * 位置取相邻两个 Tab 的水平中心线性插值，宽度也按两 Tab 的宽度插值，
 * 因此等宽 Tab 与 wrap_content 宽度不等的 Tab 都适用；拖动过程中传入
 * ViewPager2 的 position + positionOffset 即可实时跟手。
 *
 * 约定：indicator 在布局中未被约束到某个 Tab（left 起点为 0，或左约束为 parent），
 * 由本工具通过 translationX 定位。Tab 尚未完成布局（width == 0）时跳过本次更新。
 */
object TabIndicatorHelper {

    fun apply(tabs: List<View>, indicator: View, fraction: Float) {
        val n = tabs.size
        if (n == 0) return

        if (n == 1) {
            val only = tabs[0]
            if (only.width > 0) place(indicator, only.left.toFloat(), only.width)
            return
        }

        val f = fraction.coerceIn(0f, (n - 1).toFloat())
        val i = f.toInt().coerceAtMost(n - 2)
        val t = f - i
        val a = tabs[i]
        val b = tabs[i + 1]
        if (a.width <= 0 || b.width <= 0) return

        val aCenter = a.left + a.width / 2f
        val bCenter = b.left + b.width / 2f
        val center = aCenter + (bCenter - aCenter) * t
        val width = a.width + (b.width - a.width) * t
        place(indicator, center - width / 2f, width.toInt().coerceAtLeast(1))
    }

    /** 目标视觉左边界 x（与 tabs 同一坐标系），换算为相对 indicator 当前 left 的 translationX */
    private fun place(indicator: View, x: Float, width: Int) {
        val lp = indicator.layoutParams
        if (lp.width != width) {
            lp.width = width
            indicator.layoutParams = lp
        }
        indicator.translationX = x - indicator.left
    }
}
