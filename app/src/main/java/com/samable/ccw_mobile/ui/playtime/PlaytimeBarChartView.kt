package com.samable.ccw_mobile.ui.playtime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R

/** 柱状图一天的数据：横轴标签 + 当天各作品的分块（颜色，分钟数），按堆叠顺序排列 */
data class PlaytimeDayBar(
    val label: String,
    val segments: List<PlaytimeBarSegment>
) {
    val totalMinutes: Int get() = segments.sumOf { it.minutes }
}

data class PlaytimeBarSegment(
    val color: Int,
    val minutes: Int,
    val workTitle: String = "",   // 长按气泡里显示的作品名
    val durationText: String = "" // 长按气泡里显示的已格式化时长
)

/**
 * 按天堆叠柱状图：横轴为自然日，柱高表示当天总游玩时长，
 * 柱内不同颜色的分块表示各作品在当天的时长占比；无记录的日子画矮桩占位。
 * 左侧纵轴按整刻度（1/2/5×10ⁿ）标注时长刻度并画淡色网格线，柱高相对满刻度绘制。
 * 长按分块显示悬浮预览框（作品名 + 当天时长），持续按住期间显示、松开消失，
 * 按住拖动可在分块之间切换。数据量小（7 根柱），直接全量重绘即可。
 */
class PlaytimeBarChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var days: List<PlaytimeDayBar> = emptyList()

    /** 每次绘制时记录的分块几何信息，供触摸命中与气泡定位使用 */
    private data class SegmentHit(
        val rect: RectF,
        val dayLabel: String,
        val segment: PlaytimeBarSegment
    )

    private val segmentRects = mutableListOf<SegmentHit>()

    /** 当前长按选中的分块下标（segmentRects 内），-1 表示无 */
    private var selectedIndex = -1

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stubPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.surface_raised)
    }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 10f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }
    private val barClip = Path()
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ContextCompat.getColor(context, R.color.text_on_media)
    }

    // 纵轴：刻度数值（右对齐画在柱区左侧 gutter）与淡色网格线
    private val axisLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = 9f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.RIGHT
    }
    private val gridPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.divider)
    }

    // 悬浮预览框：固定深色底（夜间版略提亮）+ 媒体色文字，日/夜两种模式下文字都可读
    private val tooltipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.chart_tooltip_bg)
    }
    private val tooltipTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_on_media)
        textSize = 12f * resources.displayMetrics.scaledDensity
        isFakeBoldText = true
    }
    private val tooltipValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_on_media_secondary)
        textSize = 11f * resources.displayMetrics.scaledDensity
    }

    init {
        highlightPaint.strokeWidth = resources.displayMetrics.density * 2
        gridPaint.strokeWidth = resources.displayMetrics.density
    }

    private fun dp(v: Int) = v * resources.displayMetrics.density

    /** 整表替换并重绘；重置长按选中态 */
    fun setData(days: List<PlaytimeDayBar>) {
        this.days = days
        selectedIndex = -1
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (days.isEmpty()) return
        segmentRects.clear()

        val labelH = labelPaint.textSize + dp(6)
        val baseline = height - labelH
        // 顶部留白稍大，给纵轴顶格刻度文字留出位置
        val topPad = dp(10)
        val drawableH = (baseline - topPad).coerceAtLeast(dp(10))
        val drawW = (width - paddingLeft - paddingRight).coerceAtLeast(1)
        // 左侧纵轴 gutter，刻度数值右对齐画在这里
        val axisW = dp(38)
        val plotW = (drawW - axisW).coerceAtLeast(dp(40))
        val plotLeft = paddingLeft + (drawW - plotW)
        val slot = plotW / days.size
        // 柱宽占每格的 62%：7 天满员时约 24dp，指按命中与辨识都更从容；
        // 封顶 28dp 避免宽屏设备上柱子过宽
        val barW = (slot * 0.62f).coerceAtMost(dp(28))
        val radius = (barW / 3f).coerceIn(dp(4), dp(8))
        val maxMinutes = days.maxOf { it.totalMinutes }

        // 柱高相对满刻度绘制，与纵轴网格对得上；无数据时不画轴
        val gridMax = if (maxMinutes > 0) gridMaxOf(maxMinutes) else 0
        if (gridMax > 0) drawGrid(canvas, gridMax, plotLeft, baseline, drawableH)

        days.forEachIndexed { index, day ->
            val left = plotLeft + slot * index + (slot - barW) / 2f
            val right = left + barW

            if (maxMinutes <= 0 || day.totalMinutes <= 0) {
                // 无记录：基线上的矮圆桩
                val stubH = dp(4)
                canvas.drawRoundRect(left, baseline - stubH, right, baseline, stubH / 2, stubH / 2, stubPaint)
            } else {
                val barH = (day.totalMinutes.toFloat() / gridMax * drawableH)
                    .coerceAtLeast(dp(6))
                // 顶部圆角、底部平角：整柱裁切后逐段填充，段与段之间无缝衔接
                barClip.reset()
                barClip.addRoundRect(
                    left, baseline - barH, right, baseline,
                    floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
                    Path.Direction.CW
                )
                canvas.save()
                canvas.clipPath(barClip)
                var bottom = baseline
                for (segment in day.segments) {
                    if (segment.minutes <= 0) continue
                    val segH = segment.minutes.toFloat() / day.totalMinutes * barH
                    barPaint.color = segment.color
                    canvas.drawRect(left, bottom - segH, right, bottom, barPaint)
                    segmentRects.add(
                        SegmentHit(RectF(left, bottom - segH, right, bottom), day.label, segment)
                    )
                    bottom -= segH
                }
                canvas.restore()
            }

            canvas.drawText(day.label, plotLeft + slot * index + slot / 2f, baseline + dp(4) + labelPaint.textSize, labelPaint)
        }

        drawSelection(canvas, radius)
    }

    /** 纵轴网格与刻度：中线/顶线画线并标数值，底部基线只画线不标 0 */
    private fun drawGrid(canvas: Canvas, gridMax: Int, plotLeft: Float, baseline: Float, drawableH: Float) {
        val right = (width - paddingRight).toFloat()
        for (fraction in floatArrayOf(0.5f, 1f)) {
            val y = baseline - drawableH * fraction
            canvas.drawLine(plotLeft, y, right, y, gridPaint)
            canvas.drawText(
                axisLabelText(gridMax * fraction),
                plotLeft - dp(4),
                y - (axisLabelPaint.ascent() + axisLabelPaint.descent()) / 2f,
                axisLabelPaint
            )
        }
        canvas.drawLine(plotLeft, baseline, right, baseline, gridPaint)
    }

    /** 纵轴满刻度：≥2 小时在小时域取整刻度，否则分钟域取整刻度 */
    private fun gridMaxOf(maxMinutes: Int): Int {
        return if (maxMinutes >= 120) {
            Math.round(niceCeil(maxMinutes / 60f) * 60f)
        } else {
            Math.round(niceCeil(maxMinutes.toFloat()))
        }
    }

    /** 向上取整到 1/2/5 × 10ⁿ */
    private fun niceCeil(v: Float): Float {
        val pow = Math.pow(10.0, Math.floor(Math.log10(v.toDouble()))).toFloat()
        val norm = v / pow
        val nice = when {
            norm <= 1f -> 1f
            norm <= 2f -> 2f
            norm <= 5f -> 5f
            else -> 10f
        }
        return nice * pow
    }

    /** 刻度数值：≥1 小时用小时、否则用分钟，整数值省去小数 */
    private fun axisLabelText(minutes: Float): String {
        return if (minutes >= 60f) {
            val h = minutes / 60f
            if (h % 1f == 0f) context.getString(R.string.playtime_axis_hours_int, h.toInt())
            else context.getString(R.string.playtime_axis_hours_dec, h)
        } else if (minutes % 1f == 0f) {
            context.getString(R.string.playtime_axis_minutes, minutes.toInt())
        } else {
            context.getString(R.string.playtime_axis_minutes_dec, minutes)
        }
    }

    /** 长按选中态：白色描边高亮该分块 + 上方悬浮预览框（作品名 + 当天时长） */
    private fun drawSelection(canvas: Canvas, radius: Float) {
        val hit = segmentRects.getOrNull(selectedIndex) ?: return
        canvas.drawRoundRect(hit.rect, radius, radius, highlightPaint)

        val title = hit.segment.workTitle.ifBlank { hit.dayLabel }
        val value = hit.segment.durationText.ifBlank {
            "${hit.segment.minutes} ${context.getString(R.string.playtime_unit_minutes)}"
        }
        val textW = maxOf(tooltipTitlePaint.measureText(title), tooltipValuePaint.measureText(value))
        val padH = dp(10)
        val padV = dp(8)
        val lineGap = dp(3)
        val boxW = textW + padH * 2
        val boxH = tooltipTitlePaint.textSize + lineGap + tooltipValuePaint.textSize + padV * 2
        var boxLeft = hit.rect.centerX() - boxW / 2f
        boxLeft = boxLeft.coerceIn(
            paddingLeft.toFloat(),
            (width - paddingRight - boxW).coerceAtLeast(paddingLeft.toFloat())
        )
        // 默认悬浮在分块上方；顶部放不下时移到分块下方，再兜底压回视图内
        var boxTop = hit.rect.top - boxH - dp(6)
        if (boxTop < 0) boxTop = hit.rect.bottom + dp(6)
        boxTop = boxTop.coerceAtMost((height - boxH).coerceAtLeast(0f))

        canvas.drawRoundRect(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH, dp(10), dp(10), tooltipBgPaint)
        canvas.drawText(title, boxLeft + padH, boxTop + padV + tooltipTitlePaint.textSize, tooltipTitlePaint)
        canvas.drawText(
            value, boxLeft + padH,
            boxTop + padV + tooltipTitlePaint.textSize + lineGap + tooltipValuePaint.textSize,
            tooltipValuePaint
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                selectedIndex = hitIndexOf(event.x, event.y)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                // 按住拖动可在分块之间切换预览
                val index = hitIndexOf(event.x, event.y)
                if (index != selectedIndex) {
                    selectedIndex = index
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                selectedIndex = -1
                invalidate()
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }

    private fun hitIndexOf(x: Float, y: Float): Int {
        segmentRects.forEachIndexed { index, hit ->
            if (hit.rect.contains(x, y)) return index
        }
        return -1
    }
}
