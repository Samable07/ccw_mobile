package com.samable.ccw_mobile.ui.creation.dashboard

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.Shader
import android.util.AttributeSet
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

/** 折线图的一个点：横轴标签（如 10/24）+ 数值 */
data class TrendPoint(val label: String, val value: Float)

/**
 * 一根 K 线蜡烛，对应一个时间区间（默认 1 天，90 天周期下是 7 天）。
 *
 * [label] 是横轴用的区间末日（如 10/24），[rangeLabel] 是气泡里的完整区间
 * （如 10/18~10/24，单日时与 [label] 相同）。
 */
data class Candle(
    val label: String,
    val rangeLabel: String,
    val open: Float,
    val close: Float,
    val high: Float,
    val low: Float
)

/**
 * 趋势折线图：平滑曲线 + 渐变面积 + 淡色网格，纵轴按 1/2/5×10ⁿ 取整刻度。
 *
 * 点不多（最多 90 个），每次全量重绘；按住曲线可显示该点的竖线与数值气泡，
 * 松手即消失。数据为空时不画任何东西，由调用方显示占位文案。
 */
class TrendChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var points: List<TrendPoint> = emptyList()

    /** 单位文案（次/分钟/枚…），只出现在触摸气泡里 */
    private var unit: String = ""

    private var lineColor: Int = ThemeManager.accentColor(context)

    /** 触摸选中的点下标，-1 表示没有 */
    private var selectedIndex = -1

    /** sp → px；scaledDensity 字段在新 SDK 已废弃，改用官方换算 */
    private fun spToPx(sp: Float): Float = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics
    )

    private val density = resources.displayMetrics.density

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = lineColor
    }
    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.surface)
    }
    private val dotStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = lineColor
    }
    private val gridPaint = Paint().apply {
        color = ContextCompat.getColor(context, R.color.divider)
        strokeWidth = density
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = ContextCompat.getColor(context, R.color.text_secondary)
        pathEffect = android.graphics.DashPathEffect(floatArrayOf(4f * density, 4f * density), 0f)
    }
    private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = spToPx(9.5f)
        textAlign = Paint.Align.RIGHT
    }
    private val xLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        textSize = spToPx(9.5f)
        textAlign = Paint.Align.CENTER
    }
    private val tipBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.chart_tooltip_bg)
    }
    private val tipLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_on_media_secondary)
        textSize = spToPx(10.5f)
    }
    private val tipValuePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_on_media)
        textSize = spToPx(13f)
        isFakeBoldText = true
    }

    /** K 线气泡里的「较前一天」一行，颜色随涨跌动态改 */
    private val tipDeltaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.stock_up)
        textSize = spToPx(11f)
        isFakeBoldText = true
    }

    /** 整段数据全是 0 时画在图中间的提示，避免只剩一条贴底的直线像是没渲染 */
    private val hintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.text_secondary)
        alpha = 0x99
        textSize = spToPx(11f)
        textAlign = Paint.Align.CENTER
    }

    private val linePath = Path()
    private val areaPath = Path()

    /** 「外观 > 红涨绿跌 K 线图」打开时，把曲线画成 K 线 */
    private var stockMode = false

    /** K 线模式下每根蜡烛覆盖的天数：普通周期 1 天，90 天周期 7 天 */
    private var candleGroupDays = 1

    /** [points] 按 [candleGroupDays] 聚合后的蜡烛序列，仅 K 线模式使用 */
    private var candles: List<Candle> = emptyList()

    /** K 线：上涨用空心红、下跌用实心绿，和 A 股行情软件一致 */
    private val candleUpPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = ContextCompat.getColor(context, R.color.stock_up)
    }
    private val candleDownPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.stock_down)
    }

    /** 上下影线；颜色随蜡烛涨跌动态设置 */
    private val wickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        strokeCap = Paint.Cap.BUTT
        color = ContextCompat.getColor(context, R.color.stock_up)
    }

    /**
     * 切换 K 线外观。[groupDays] 是每个蜡烛覆盖的天数——
     * 90 天周期传 7，其余周期传 1。
     */
    fun setStockMode(enabled: Boolean, groupDays: Int = 1) {
        val days = groupDays.coerceAtLeast(1)
        if (stockMode == enabled && candleGroupDays == days) return
        stockMode = enabled
        candleGroupDays = days
        selectedIndex = -1
        rebuildCandles()
        invalidate()
    }

    /**
     * 把按天排列的数据聚合成蜡烛。
     *
     * 一根蜡烛覆盖多天时（90 天周期的 7 天）：区间首日 = 开盘、末日 = 收盘、
     * 区间极值 = 最高/最低。一天一根时区间首末是同一天，开盘改用前一根的收盘，
     * 否则每根都是开收相等的十字星。
     *
     * 分组从最早的一天开始按 [candleGroupDays] 切，余数自然落在最后——
     * 90 天（= 12×7 + 6）切成 12 根 7 天蜡烛 + 1 根含最近 6 天的蜡烛。
     */
    private fun rebuildCandles() {
        if (!stockMode) {
            candles = emptyList()
            return
        }
        var previousClose: Float? = null
        candles = points.chunked(candleGroupDays).map { chunk ->
            val first = chunk.first()
            val last = chunk.last()
            val open = if (chunk.size > 1) first.value else previousClose ?: first.value
            previousClose = last.value
            Candle(
                label = last.label,
                rangeLabel = if (chunk.size == 1) last.label else "${first.label}~${last.label}",
                open = open,
                close = last.value,
                high = chunk.maxOf { it.value },
                low = chunk.minOf { it.value }
            )
        }
    }

    private fun dp(v: Float) = v * density

    /**
     * 换数据并重绘。[points] 按时间升序；[unit] 用于触摸气泡里的数值后缀。
     * [color] 默认取主题强调色。
     */
    fun setData(points: List<TrendPoint>, unit: String, color: Int = ThemeManager.accentColor(context)) {
        this.points = points
        this.unit = unit
        this.lineColor = color
        linePaint.color = color
        dotStrokePaint.color = color
        selectedIndex = -1
        rebuildCandles()
        buildGradient()
        invalidate()
    }

    /** 面积渐变跟随视图宽度/颜色，尺寸变化或换色时重建 */
    private fun buildGradient() {
        val top = dp(8f)
        val bottom = (height - dp(24f)).coerceAtLeast(top + 1f)
        areaPaint.shader = LinearGradient(
            0f, top, 0f, bottom,
            intArrayOf(alpha(lineColor, 0x3D), alpha(lineColor, 0x00)),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun alpha(color: Int, value: Int) = (color and 0x00FFFFFF) or (value shl 24)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        buildGradient()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (points.isEmpty() || width <= 0) return

        val gutter = dp(40f)
        val top = dp(12f)
        val bottom = height - dp(22f)
        val left = paddingLeft + gutter
        val right = width - paddingRight - dp(6f)
        val plotW = (right - left).coerceAtLeast(dp(10f))
        val plotH = (bottom - top).coerceAtLeast(dp(10f))

        val useCandles = stockMode && candles.isNotEmpty()
        // K 线按区间最高/最低定纵轴，曲线按每日值定
        val highValue = if (useCandles) candles.maxOf { it.high } else points.maxOf { it.value }
        val lowValue = if (useCandles) candles.minOf { it.low } else points.minOf { it.value }
        val allZero = highValue <= 0f
        val scale = when {
            useCandles -> candleScale(lowValue, highValue)
            allZero -> AxisScale(0f, 1f, 0f, 1)
            else -> niceScale(highValue)
        }
        val axisMin = scale.bottom
        val axisMax = scale.top
        val range = (axisMax - axisMin).takeIf { it > 0f } ?: 1f
        fun valueY(value: Float) = bottom - plotH * ((value - axisMin) / range).coerceIn(0f, 1f)

        // 网格：段数与步长都取整（0/100/200…），不会出现 333.3、0.7 这种半截刻度
        var lastLabel = ""
        for (index in 0..scale.segments) {
            val value = axisMin + scale.step * index
            val y = valueY(value)
            if (index > 0) canvas.drawLine(left, y, right, y, gridPaint)
            val label = DashboardFormat.axis(value)
            if (label != lastLabel) {
                canvas.drawText(
                    label,
                    left - dp(8f),
                    y - (axisPaint.ascent() + axisPaint.descent()) / 2f,
                    axisPaint
                )
                lastLabel = label
            }
        }

        if (allZero && !stockMode) {
            canvas.drawText(
                context.getString(R.string.cc_chart_no_data),
                left + plotW / 2f,
                top + plotH / 2f,
                hintPaint
            )
        }

        // 横轴位置：曲线按首尾对齐，K 线按每格中心
        val count = if (useCandles) candles.size else points.size
        val slot = plotW / count
        val coords = if (useCandles) {
            candles.mapIndexed { index, candle ->
                PointF(left + slot * (index + 0.5f), valueY(candle.close))
            }
        } else {
            points.mapIndexed { index, point ->
                val x = if (count == 1) left + plotW / 2f
                else left + plotW * index / (count - 1).toFloat()
                PointF(x, valueY(point.value))
            }
        }

        if (useCandles) {
            drawCandles(canvas, coords, slot, ::valueY)
        } else {
            buildPaths(coords, bottom)
            canvas.drawPath(areaPath, areaPaint)
            canvas.drawPath(linePath, linePaint)

            // 点太多时不画圆点，避免糊成一条带子
            if (points.size <= 16) {
                coords.forEach { point ->
                    canvas.drawCircle(point.x, point.y, dp(2.6f), dotPaint)
                    canvas.drawCircle(point.x, point.y, dp(2.6f), dotStrokePaint)
                }
            }
        }

        // 横轴标签：按可容纳的个数抽稀，首尾一定显示
        val labels = if (useCandles) candles.map { it.label } else points.map { it.label }
        val maxLabels = (plotW / dp(44f)).toInt().coerceAtLeast(2)
        val stride = ceil(labels.size / maxLabels.toFloat()).toInt().coerceAtLeast(1)
        val labelY = bottom + dp(14f)
        labels.forEachIndexed { index, label ->
            val isEdge = index == 0 || index == labels.lastIndex
            if (!isEdge && index % stride != 0) return@forEachIndexed
            // 首尾标签向内收，避免贴边被裁
            val x = when {
                index == 0 -> coords[index].x + dp(6f)
                index == labels.lastIndex -> coords[index].x - dp(6f)
                else -> coords[index].x
            }
            canvas.drawText(label, x, labelY, xLabelPaint)
        }

        drawSelection(canvas, coords, plotH, top)
    }

    /**
     * 画一根根蜡烛。
     *
     * 一根蜡烛覆盖 [candleGroupDays] 天（普通周期 1 天，90 天周期 7 天）：
     * 区间首日 = 开盘、末日 = 收盘、区间极值 = 最高/最低。
     * 上涨画空心红、下跌画实心绿（A 股习惯）；影线只画在实体之外，
     * 不会穿过空心的红色实体，也就不依赖背景色。
     */
    private fun drawCandles(
        canvas: Canvas,
        coords: List<PointF>,
        slot: Float,
        valueY: (Float) -> Float
    ) {
        val bodyW = (slot * 0.62f).coerceIn(dp(3f), dp(18f))
        val half = bodyW / 2f

        candles.forEachIndexed { index, candle ->
            val up = candle.close >= candle.open
            val paint = if (up) candleUpPaint else candleDownPaint
            wickPaint.color = paint.color

            val cx = coords[index].x
            val openY = valueY(candle.open)
            val closeY = valueY(candle.close)
            val highY = valueY(candle.high)
            val lowY = valueY(candle.low)
            val bodyTop = minOf(openY, closeY)
            val bodyBottom = maxOf(openY, closeY)

            // 上影线：最高 → 实体上沿；下影线：实体下沿 → 最低
            if (bodyTop - highY > dp(0.8f)) canvas.drawLine(cx, highY, cx, bodyTop, wickPaint)
            if (lowY - bodyBottom > dp(0.8f)) canvas.drawLine(cx, bodyBottom, cx, lowY, wickPaint)

            if (bodyBottom - bodyTop < dp(1.6f)) {
                // 十字星：开收几乎相同，画一条短横线，避免变成看不见的细缝
                canvas.drawLine(cx - half, bodyTop, cx + half, bodyTop, paint)
            } else {
                canvas.drawRect(cx - half, bodyTop, cx + half, bodyBottom, paint)
            }
        }
    }

    private fun buildPaths(coords: List<PointF>, bottom: Float) {
        linePath.reset()
        areaPath.reset()
        if (coords.isEmpty()) return

        linePath.moveTo(coords.first().x, coords.first().y)
        for (i in 0 until coords.size - 1) {
            val current = coords[i]
            val next = coords[i + 1]
            // 用 42% 横向距离作为控制点，曲线在点处平滑过渡又不会过冲太多
            val handle = (next.x - current.x) * 0.42f
            linePath.cubicTo(current.x + handle, current.y, next.x - handle, next.y, next.x, next.y)
        }

        areaPath.addPath(linePath)
        areaPath.lineTo(coords.last().x, bottom)
        areaPath.lineTo(coords.first().x, bottom)
        areaPath.close()
    }

    private fun drawSelection(canvas: Canvas, coords: List<PointF>, plotH: Float, top: Float) {
        val index = selectedIndex.takeIf { it in coords.indices } ?: return
        val point = coords[index]
        canvas.drawLine(point.x, top, point.x, top + plotH, guidePaint)

        canvas.drawCircle(point.x, point.y, dp(4.2f), dotPaint)
        canvas.drawCircle(point.x, point.y, dp(4.2f), dotStrokePaint)

        val lines = if (stockMode && candles.isNotEmpty()) {
            candleTipLines(candles[index])
        } else {
            pointTipLines(points[index])
        }

        val padH = dp(10f)
        val padV = dp(7f)
        val gap = dp(3f)
        val textW = lines.maxOf { it.paint.measureText(it.text) }
        val boxW = textW + padH * 2
        var boxH = padV * 2 + gap * (lines.size - 1)
        lines.forEach { boxH += it.paint.textSize }

        var boxLeft = point.x - boxW / 2f
        boxLeft = boxLeft.coerceIn(paddingLeft.toFloat(), (width - paddingRight - boxW).coerceAtLeast(0f))
        // 优先浮在点的上方，顶部放不下就落到点下方
        var boxTop = point.y - boxH - dp(10f)
        if (boxTop < 0f) boxTop = point.y + dp(12f)
        boxTop = boxTop.coerceAtMost((height - boxH).coerceAtLeast(0f))

        canvas.drawRoundRect(boxLeft, boxTop, boxLeft + boxW, boxTop + boxH, dp(9f), dp(9f), tipBgPaint)
        var baseline = boxTop + padV
        lines.forEach { line ->
            baseline += line.paint.textSize
            canvas.drawText(line.text, boxLeft + padH, baseline, line.paint)
            baseline += gap
        }
    }

    /** 折线气泡：日期 + 数值 */
    private fun pointTipLines(point: TrendPoint): List<TipLine> = listOf(
        TipLine(point.label, tipLabelPaint),
        TipLine(DashboardFormat.compact(point.value) + unitSuffix(), tipValuePaint)
    )

    /**
     * K 线气泡：区间、收盘、区间涨跌（收-开）、最高/最低。
     * 涨跌颜色与蜡烛实体一致，所以看颜色就知道这根是红是绿。
     */
    private fun candleTipLines(candle: Candle): List<TipLine> {
        val delta = candle.close - candle.open
        tipDeltaPaint.color = ContextCompat.getColor(
            context,
            if (delta >= 0f) R.color.stock_up else R.color.stock_down
        )
        return listOf(
            TipLine(candle.rangeLabel, tipLabelPaint),
            TipLine(DashboardFormat.compact(candle.close) + unitSuffix(), tipValuePaint),
            TipLine(
                (if (delta >= 0f) "▲ " else "▼ ") + DashboardFormat.compact(abs(delta)),
                tipDeltaPaint
            ),
            TipLine(
                context.getString(
                    R.string.cc_candle_high_low,
                    DashboardFormat.compact(candle.high),
                    DashboardFormat.compact(candle.low)
                ),
                tipLabelPaint
            )
        )
    }

    private fun unitSuffix() = if (unit.isNotEmpty()) " $unit" else ""

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (points.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                selectedIndex = nearestIndex(event.x)
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val index = nearestIndex(event.x)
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

    /** 按下位置横向最近的蜡烛/点；K 线按格中心取整，曲线按首尾对齐取最近 */
    private fun nearestIndex(x: Float): Int {
        if (points.isEmpty()) return -1
        val gutter = dp(40f)
        val left = paddingLeft + gutter
        val right = width - paddingRight - dp(6f)
        val plotW = (right - left).coerceAtLeast(dp(10f))
        val candleMode = stockMode && candles.isNotEmpty()
        val count = if (candleMode) candles.size else points.size
        if (count <= 1) return 0
        if (candleMode) {
            val slot = plotW / count
            return ((x - left) / slot).toInt().coerceIn(0, count - 1)
        }
        val ratio = ((x - left) / plotW).coerceIn(0f, 1f)
        return Math.round(ratio * (count - 1))
    }

    /** 气泡里的一行文字及其画笔 */
    private class TipLine(val text: String, val paint: Paint)

    /** 纵轴刻度方案：起点、满刻度、每段步长、段数 */
    private class AxisScale(val bottom: Float, val top: Float, val step: Float, val segments: Int)

    /**
     * 折线的纵轴：从 0 起，步长取 1/2/5×10ⁿ 这类整数，
     * 段数按最大值自动收敛，保证刻度全是「50 / 100 / 150」而不是「166.7」。
     */
    private fun niceScale(maxValue: Float): AxisScale {
        var step = niceStep(maxValue / 3f)
        // 计数/时长这类指标不出现 0.5 的刻度
        if (maxValue >= 1f && step < 1f) step = 1f
        val segments = ceil(maxValue / step).toInt().coerceIn(1, 5)
        return AxisScale(0f, step * segments, step, segments)
    }

    /**
     * K 线的纵轴：不从 0 起（否则每天几百次的波动会被压成一条线），
     * 按 最小值~最大值 上下各留一点余量，再对齐到整数刻度。
     */
    private fun candleScale(minValue: Float, maxValue: Float): AxisScale {
        var lo = minValue
        var hi = maxValue
        if (hi - lo < 1f) {
            // 整段数据几乎持平，撑开 2 的窗口，让蜡烛有高度
            val mid = (hi + lo) / 2f
            lo = mid - 1f
            hi = mid + 1f
        }
        val pad = (hi - lo) * 0.12f
        val step = niceStep((hi - lo + pad * 2f) / 3f)
        val axisMin = (floor((lo - pad) / step) * step).coerceAtLeast(0f)
        val axisMax = ceil((hi + pad) / step) * step
        val segments = Math.round((axisMax - axisMin) / step).coerceIn(1, 6)
        return AxisScale(axisMin, axisMin + step * segments, step, segments)
    }

    /** 向上取整到 1/2/5 × 10ⁿ */
    private fun niceStep(value: Float): Float {
        if (value <= 0f) return 1f
        val pow = 10f.pow(floor(log10(value.toDouble())).toFloat())
        val normalized = value / pow
        val nice = when {
            normalized <= 1f -> 1f
            normalized <= 2f -> 2f
            normalized <= 5f -> 5f
            else -> 10f
        }
        return nice * pow
    }
}
