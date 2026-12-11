package com.samable.ccw_mobile.ui.creation.dashboard

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemeManager

/**
 * 指标卡：数值 + 名称 + 环比徽标。
 *
 * 卡片本身是看板里「选指标」的开关——选中的那张用强调色淡底 + 描边，
 * 下面的折线图跟着换成对应指标的曲线。背景与配色在代码里画，跟随主题强调色。
 */
class MetricCardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val tvValue: TextView
    private val tvLabel: TextView
    private val tvGrowth: TextView

    private val accent = ThemeManager.accentColor(context)
    private val density = resources.displayMetrics.density

    init {
        LayoutInflater.from(context).inflate(R.layout.view_metric_card, this, true)
        tvValue = findViewById(R.id.tv_value)
        tvLabel = findViewById(R.id.tv_label)
        tvGrowth = findViewById(R.id.tv_growth)

        isClickable = true
        isFocusable = true
        // 卡片高度不再写死：内容里的汉字行高比数字高，固定高度会把增长率那行裁掉
        minimumHeight = (88 * density).toInt()
        applySelection(false)
    }

    /**
     * 选中态：常态 = 白底 + 1dp 细线边（画布纯白语言）；
     * 选中 = 强调色 12% 底 + 30% 描边，名称也换成强调色——全看板唯一的重色块。
     */
    private fun applySelection(selected: Boolean) {
        background = GradientDrawable().apply {
            cornerRadius = 12f * density
            if (selected) {
                setColor((accent and 0x00FFFFFF) or (0x1F shl 24))
                setStroke((1f * density).toInt(), (accent and 0x00FFFFFF) or (0x4D shl 24))
            } else {
                setColor(ContextCompat.getColor(context, R.color.surface))
                setStroke((1f * density).toInt(), ContextCompat.getColor(context, R.color.divider))
            }
        }
        tvLabel.setTextColor(
            if (selected) accent else ContextCompat.getColor(context, R.color.text_secondary)
        )
    }

    /**
     * 绑定一张卡。
     * @param value 指标值，null 表示接口没给（显示占位横线）
     * @param growth 环比增长率（小数），null 或不为 0 时显示徽标
     */
    fun bind(type: MetricType, value: Float?, growth: Float?, selected: Boolean) {
        tvLabel.setText(type.labelRes)
        applySelection(selected)

        if (value == null) {
            tvValue.text = "—"
            tvValue.setTextColor(ContextCompat.getColor(context, R.color.text_secondary))
        } else {
            // 时长等指标可能带小数，统一走 compact 去掉没意义的 .0
            tvValue.text = DashboardFormat.compact(value)
            tvValue.setTextColor(ContextCompat.getColor(context, R.color.text_primary))
        }

        if (growth == null || growth == 0f) {
            tvGrowth.visibility = GONE
        } else {
            tvGrowth.visibility = VISIBLE
            val up = growth > 0f
            // 接口给的是增减量（次数/枚/分钟），不是百分比，所以不带 %
            val delta = DashboardFormat.delta(growth)
            tvGrowth.text = if (up) {
                context.getString(R.string.cc_growth_up, delta)
            } else {
                context.getString(R.string.cc_growth_down, delta)
            }
            tvGrowth.setTextColor(ContextCompat.getColor(context, growthColor(up)))
        }

        contentDescription = "${context.getString(type.labelRes)} " +
            (if (value == null) "" else DashboardFormat.compact(value)) + " " +
            context.getString(type.unitRes)
    }

    /**
     * 环比颜色。
     * 默认跟随主题强调色（涨=青绿、跌=橙）；在「外观 > 股票涨跌外观」里打开开关后，
     * 改成国内行情软件的习惯——红涨绿跌。
     */
    private fun growthColor(up: Boolean): Int {
        val stock = SettingsManager.isStockColorEnabled(context)
        return when {
            stock && up -> R.color.stock_up
            stock && !up -> R.color.stock_down
            up -> R.color.accent_teal
            else -> R.color.accent_orange
        }
    }
}
