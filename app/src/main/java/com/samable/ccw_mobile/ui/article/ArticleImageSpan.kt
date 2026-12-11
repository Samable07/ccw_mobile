package com.samable.ccw_mobile.ui.article

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import kotlin.math.min

/**
 * 正文里内联的图片。
 *
 * 和 [ArticleCardSpan] 同一套路：把 `![](url)` 这一行原地换成一张图片，
 * 行高由 [chooseHeight] 撑开，宽度取编辑区可用宽度，按原始比例缩放（超高时裁到 1.6 倍宽度）。
 * 位图由宿主异步加载后通过 [setBitmap] 塞进来；没加载完先画一块灰色占位。
 */
class ArticleImageSpan(
    val url: String,
    val widthPx: Int,
    private val gapTop: Int,
    private val gapBottom: Int,
    private val cornerRadius: Float,
    private val placeholderColor: Int
) : ReplacementSpan(), LineHeightSpan {

    private var bitmap: Bitmap? = null
    private var drawHeight = 0

    // 绘制期复用，避免每帧 new
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint()
    private val clipPath = Path()
    private val rect = RectF()

    /** 已拿到真图（宿主据此决定还要不要再加载） */
    val hasBitmap: Boolean get() = bitmap != null

    fun setBitmap(bmp: Bitmap) {
        bitmap = bmp
        val w = widthPx.coerceAtLeast(1)
        val raw = if (bmp.width > 0) w.toFloat() * bmp.height / bmp.width else w * 0.56f
        // 竖图会吃掉大半屏，限制到宽度的 1.6 倍以内
        drawHeight = min(raw.toInt(), (w * 1.6f).toInt()).coerceAtLeast(1)
    }

    private fun ensureSize() {
        if (drawHeight > 0) return
        drawHeight = (widthPx * 0.56f).toInt().coerceAtLeast(1)
    }

    private val drawWidth: Int get() = widthPx.coerceAtLeast(1)

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        ensureSize()
        fm?.let { growLine(it) }
        return drawWidth
    }

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        ensureSize()
        rect.set(x, (top + gapTop).toFloat(), x + drawWidth, (top + gapTop + drawHeight).toFloat())
        canvas.save()
        clipPath.reset()
        clipPath.addRoundRect(rect, cornerRadius, cornerRadius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        val bmp = bitmap
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, rect, bitmapPaint)
        } else {
            fillPaint.color = placeholderColor
            canvas.drawRect(rect, fillPaint)
        }
        canvas.restore()
    }

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartV: Int,
        v: Int,
        fm: Paint.FontMetricsInt
    ) {
        ensureSize()
        growLine(fm)
    }

    private fun growLine(fm: Paint.FontMetricsInt) {
        val target = drawHeight + gapTop + gapBottom
        val current = fm.descent - fm.ascent
        if (target <= current) return
        val extra = target - current
        fm.ascent -= gapTop
        fm.descent += (extra - gapTop).coerceAtLeast(0)
    }
}
