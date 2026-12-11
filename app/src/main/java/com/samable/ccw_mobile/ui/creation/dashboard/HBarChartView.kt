package com.samable.ccw_mobile.ui.creation.dashboard

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.max

/**
 * 横向条形图：每行「区间名 + 圆角条 + 人数」，条长按本组最大值归一。
 * 每次换数据从 0 生长到目标长度（500ms 减速），让切换作品/周期时有反馈。
 */
class HBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var buckets: List<DistributionBucket> = emptyList()
    private var unit: String = ""

    private var growth = 1f
    private var animator: ValueAnimator? = null

    /** sp → px；scaledDensity 字段在新 SDK 已废弃，改用官方换算 */
    private fun spToPx(sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics
    )

    private val density = resources.displayMetrics.density
    private val accent = ThemeManager.accentColor(context)

    private val rowHeight = 30f * density
    private val barHeight = 9f * density
    private val verticalPadding = 4f * density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_raised)
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = spToPx(11.5f)
    }
    private val valuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_primary)
        textSize = spToPx(11.5f)
        textAlign = Paint.Align.RIGHT
        isFakeBoldText = true
    }

    private val rect = RectF()

    /** 换数据并播放生长动画；[unit] 只是给读屏与气泡用，这里不显示 */
    fun setData(buckets: List<DistributionBucket>, unit: String) {
        this.buckets = buckets
        this.unit = unit
        animator?.cancel()
        if (buckets.isEmpty()) {
            growth = 1f
            invalidate()
            return
        }
        growth = 0f
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500L
            interpolator = DecelerateInterpolator(1.4f)
            addUpdateListener {
                growth = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = resolveSize(suggestedMinimumWidth, widthMeasureSpec)
        val desired = (rowHeight * buckets.size + verticalPadding * 2).toInt()
        val height = resolveSize(max(desired, suggestedMinimumHeight), heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (buckets.isEmpty()) return

        val maxValue = buckets.maxOf { it.value }.coerceAtLeast(1f)
        // 区间名宽度取最长者，但不超过总宽 40%，超出部分省略号截断
        val labelLimit = width * 0.4f
        val labelWidth = buckets.maxOf { labelPaint.measureText(it.category) }.coerceAtMost(labelLimit)
        val barLeft = paddingLeft + labelWidth + 10f * density
        val valueWidth = buckets.maxOf { valuePaint.measureText(formatValue(it.value)) }
        val rightEdge = (width - paddingRight).toFloat()
        val barRight = (rightEdge - valueWidth - 10f * density).coerceAtLeast(barLeft + 8f * density)
        val barWidth = barRight - barLeft
        val radius = barHeight / 2f

        buckets.forEachIndexed { index, bucket ->
            val top = verticalPadding + rowHeight * index
            val centerY = top + rowHeight / 2f
            val textY = centerY - (labelPaint.ascent() + labelPaint.descent()) / 2f

            canvas.drawText(ellipsize(bucket.category, labelWidth), paddingLeft.toFloat(), textY, labelPaint)

            rect.set(barLeft, centerY - barHeight / 2f, barRight, centerY + barHeight / 2f)
            canvas.drawRoundRect(rect, radius, radius, trackPaint)

            val fillW = barWidth * (bucket.value / maxValue) * growth
            if (fillW > 0.5f) {
                rect.set(barLeft, centerY - barHeight / 2f, barLeft + fillW.coerceAtLeast(barHeight), centerY + barHeight / 2f)
                canvas.drawRoundRect(rect, radius, radius, barPaint)
            }

            canvas.drawText(
                formatValue(bucket.value),
                (width - paddingRight).toFloat(),
                textY,
                valuePaint
            )
        }
    }

    private fun formatValue(value: Float): String {
        return if (value == value.toLong().toFloat()) value.toLong().toString()
        else DashboardFormat.compact(value)
    }

    /** 超宽的名字按字符截断加省略号（区间名都很短，逐字裁剪足够） */
    private fun ellipsize(text: String, maxWidth: Float): String {
        if (labelPaint.measureText(text) <= maxWidth) return text
        val ellipsis = "…"
        var end = text.length
        while (end > 0 && labelPaint.measureText(text.substring(0, end) + ellipsis) > maxWidth) {
            end--
        }
        return text.substring(0, end) + ellipsis
    }
}
