package com.samable.ccw_mobile.ui.creation.dashboard

import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** 看板里数字的统一格式化：大数走「万」、整数不带小数点、占比按百分比一位小数。 */
object DashboardFormat {

    /** 卡片与气泡里的数值：12345 → 1.2万，12.0 → 12，12.34 → 12.3 */
    fun compact(value: Float): String {
        val negative = value < 0f
        val abs = abs(value)
        val text = when {
            abs >= 10_000f -> trimZero(String.format(Locale.US, "%.1f", abs / 10_000f)) + "万"
            abs == floor(abs) -> String.format(Locale.US, "%.0f", abs)
            abs >= 100f -> String.format(Locale.US, "%.0f", abs)
            else -> trimZero(String.format(Locale.US, "%.1f", abs))
        }
        return if (negative) "-$text" else text
    }

    /** 纵轴刻度：整数直接显示，小数保留一位 */
    fun axis(value: Float): String {
        return if (abs(value - value.roundToInt()) < 0.05f) {
            String.format(Locale.US, "%.0f", value)
        } else {
            trimZero(String.format(Locale.US, "%.1f", value))
        }
    }

    /** 占比：0.3512 → 35.1% */
    fun percent(value: Float): String {
        return trimZero(String.format(Locale.US, "%.1f", value * 100f)) + "%"
    }

    /**
     * 环比增减量。
     *
     * 接口里的 `growth` 是**数值差**，不是百分比：试玩次数多 1495 次就是 1495，
     * 金币多 100.2 枚就是 100.2。网页端卡片直接 `Math.abs(round(countGrowth,1))`
     * 展示、后面也不带 %，可以印证这一点。所以这里不做任何 ×100。
     *
     * 明细里的 [percent] 是另一回事（proportion 为 0~1），别混用。
     */
    fun delta(value: Float): String {
        val abs = abs(value)
        return when {
            abs >= 10_000f -> trimZero(String.format(Locale.US, "%.1f", abs / 10_000f)) + "万"
            abs >= 1_000f -> String.format(Locale.US, "%.0f", abs)
            abs == floor(abs) -> String.format(Locale.US, "%.0f", abs)
            else -> trimZero(String.format(Locale.US, "%.1f", abs))
        }
    }

    /** 去掉 "12.0" 这种多余的 .0 */
    private fun trimZero(text: String): String {
        return if (text.endsWith(".0")) text.dropLast(2) else text
    }
}
