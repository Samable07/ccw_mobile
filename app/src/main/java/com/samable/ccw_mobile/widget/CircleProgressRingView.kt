package com.samable.ccw_mobile.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.min

/**
 * 圆形进度环：以视图中心为圆心、在视图边界外扩 [ringGap] 处绘制细圆环，
 * 用于投币长按的 1.5s 进度提示。要求父容器关闭 clipChildren，否则外环会被裁掉。
 */
class CircleProgressRingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val strokeWidth = dp(2.5f)
    private val ringGap = dp(3f)
    private var progress = 0f

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = this@CircleProgressRingView.strokeWidth
        strokeCap = Paint.Cap.ROUND
        color = 0x33FFFFFF
    }

    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = this@CircleProgressRingView.strokeWidth
        strokeCap = Paint.Cap.ROUND
        color = ThemeManager.accentColor(context)
    }

    init {
        visibility = INVISIBLE
    }

    fun setProgress(value: Float) {
        val v = value.coerceIn(0f, 1f)
        if (v == progress) return
        progress = v
        invalidate()
    }

    fun reset() {
        if (progress == 0f) return
        progress = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = min(width, height) / 2f + ringGap
        val cx = width / 2f
        val cy = height / 2f
        val rect = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        if (progress > 0f) {
            // 从正上方顺时针填充
            canvas.drawArc(rect, -90f, 360f * progress, false, progressPaint)
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density
}
