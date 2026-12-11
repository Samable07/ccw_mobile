package com.samable.ccw_mobile.widget

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R

/**
 * 半透明高斯模糊容器：在自己内容的下层铺一张"背后内容"的模糊图。
 *
 * 原理：根视图每次重绘前，把本容器覆盖区域的内容背板采集到一张小位图（约 1/8），
 * 在小位图上做两趟盒模糊近似高斯模糊，放大铺到下层。采样位图只有几十像素高，
 * 采样与模糊开销可忽略；无需第三方库，兼容所有 API 版本。
 * 卡片形状/圆角/底色由子 View 自己的背景 drawable 提供（半透明版），
 * 本容器只负责模糊图（圆角裁剪只作用于模糊图，不影响子 View 的形状与投影）。
 *
 * 模糊区域：裁剪到第一个可见子 View 的边界（24dp 圆角）。导航栏的子 View 铺满
 * 容器，效果即整张卡片；回到顶部按钮等"容器大于按钮"的场景，模糊自动跟随
 * 按钮的实际位置（按钮被外层控制器动态改边距时模糊同步移动）。
 *
 * 关键点：采集重绘根视图时，所有模糊容器在"采集画布"上跳过自身绘制
 * （[captureCanvas] 画布身份标记），否则采到的是自己上一帧的模糊输出，
 * 内容背板进不了模糊源，几帧后收敛成纯色图。
 */
class BlurBottomNavContainer @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    companion object {
        /** 采样缩小倍数：越小越模糊且开销越低 */
        private const val DOWNSCALE = 1f / 8f

        /** 盒模糊半径（采样位图像素）：8 倍缩小下约合 20dp 级别的模糊直径 */
        private const val BOX_RADIUS = 3

        /** 盒模糊趟数：一趟 = 横向 + 纵向，两趟接近高斯观感 */
        private const val BLUR_PASSES = 2

        /** 圆角半径 dp，与导航卡片 bg_bottom_nav / 回到顶部按钮 bg_back_to_top 一致 */
        private const val CORNER_RADIUS_DP = 24f

        /**
         * 正在采集的画布：采集重绘根视图时，所有模糊容器在该画布上跳过自身绘制
         * （BlurView 同款画布身份标记；单线程内同步置空，无状态可失衡）
         */
        private var captureCanvas: Canvas? = null
    }

    private var blurBitmap: Bitmap? = null
    private val sampleCanvas = Canvas()
    private val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fallbackPaint = Paint()
    private val dstRect = RectF()
    private val clipPath = Path()
    private val selfLocation = IntArray(2)
    private val rootLocation = IntArray(2)

    init {
        // 整个容器（含子 View）按 24dp 圆角裁剪：保证任何主题/内容下导航卡片四角都是圆角，
        // 不会被子 View 的背景或内容画出方角
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(
                    0, 0, view.width, view.height,
                    CORNER_RADIUS_DP * view.resources.displayMetrics.density
                )
            }
        }
        clipToOutline = true
    }

    /** 容器自己更新模糊图触发的重绘不再采集，否则采集→重绘→采集会无限循环 */
    private var selfInvalidated = false

    private val preDrawListener = ViewTreeObserver.OnPreDrawListener {
        if (selfInvalidated) {
            selfInvalidated = false
        } else {
            captureAndBlur()
        }
        true
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        rootView.viewTreeObserver.addOnPreDrawListener(preDrawListener)
    }

    override fun onDetachedFromWindow() {
        rootView.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 尺寸变化后重建采样位图
        blurBitmap = null
    }

    /** 把根视图中本容器覆盖区域的内容背板采集到小位图，盒模糊后触发重绘 */
    private fun captureAndBlur() {
        if (width <= 0 || height <= 0) return
        // 自身不在屏幕可见区域内（GONE 链 / ViewPager 离屏页）或没有可见子 View 时不采集
        if (!isShown || firstVisibleChild() == null) return
        val w = (width * DOWNSCALE).toInt().coerceAtLeast(1)
        val h = (height * DOWNSCALE).toInt().coerceAtLeast(1)
        var bmp = blurBitmap
        if (bmp == null || bmp.width != w || bmp.height != h || bmp.isRecycled) {
            if (bmp != null) bmp.recycle()
            bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            blurBitmap = bmp
            sampleCanvas.setBitmap(bmp)
        }

        // 本容器在根视图坐标系中的位置（根视图=DecorView，位于窗口原点）
        getLocationInWindow(selfLocation)
        rootView.getLocationInWindow(rootLocation)
        val left = selfLocation[0] - rootLocation[0]
        val top = selfLocation[1] - rootLocation[1]

        val canvas = sampleCanvas
        canvas.save()
        try {
            canvas.scale(DOWNSCALE, DOWNSCALE)
            canvas.translate(-left.toFloat(), -top.toFloat())
            bmp.eraseColor(Color.TRANSPARENT)
            captureCanvas = canvas
            rootView.draw(canvas)
        } finally {
            captureCanvas = null
            canvas.restore()
        }

        blurBitmap(bmp)

        selfInvalidated = true
        invalidate()
    }

    /** 小位图盒模糊：一趟 = 横向 + 纵向滑动窗口平均，多趟近似高斯 */
    private fun blurBitmap(bitmap: Bitmap) {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        bitmap.getPixels(a, 0, w, 0, 0, w, h)
        repeat(BLUR_PASSES) {
            boxBlur(a, b, w, h)
        }
        bitmap.setPixels(a, 0, w, 0, 0, w, h)
    }

    /** 一趟盒模糊：横向 src→dst，纵向 dst→src（原地写回 src） */
    private fun boxBlur(src: IntArray, dst: IntArray, w: Int, h: Int) {
        val window = BOX_RADIUS * 2 + 1
        for (y in 0 until h) {
            val row = y * w
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (i in -BOX_RADIUS..BOX_RADIUS) {
                val p = src[row + i.coerceIn(0, w - 1)]
                sa += p ushr 24; sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (x in 0 until w) {
                dst[row + x] = (sa / window shl 24) or (sr / window shl 16) or (sg / window shl 8) or (sb / window)
                val po = src[row + (x - BOX_RADIUS).coerceAtLeast(0)]
                val pi = src[row + (x + BOX_RADIUS + 1).coerceAtMost(w - 1)]
                sa += (pi ushr 24) - (po ushr 24)
                sr += ((pi shr 16) and 0xFF) - ((po shr 16) and 0xFF)
                sg += ((pi shr 8) and 0xFF) - ((po shr 8) and 0xFF)
                sb += (pi and 0xFF) - (po and 0xFF)
            }
        }
        for (x in 0 until w) {
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (i in -BOX_RADIUS..BOX_RADIUS) {
                val p = dst[i.coerceIn(0, h - 1) * w + x]
                sa += p ushr 24; sr += (p shr 16) and 0xFF; sg += (p shr 8) and 0xFF; sb += p and 0xFF
            }
            for (y in 0 until h) {
                src[y * w + x] = (sa / window shl 24) or (sr / window shl 16) or (sg / window shl 8) or (sb / window)
                val po = dst[(y - BOX_RADIUS).coerceAtLeast(0) * w + x]
                val pi = dst[(y + BOX_RADIUS + 1).coerceAtMost(h - 1) * w + x]
                sa += (pi ushr 24) - (po ushr 24)
                sr += ((pi shr 16) and 0xFF) - ((po shr 16) and 0xFF)
                sg += ((pi shr 8) and 0xFF) - ((po shr 8) and 0xFF)
                sb += (pi and 0xFF) - (po and 0xFF)
            }
        }
    }

    /**
     * 只在内容下层铺模糊图：模糊图裁剪到第一个可见子 View 的边界（24dp 圆角）。
     * 卡片形状、底色由子 View 自己的半透明背景 drawable 提供。
     */
    override fun dispatchDraw(canvas: Canvas) {
        // 采集画布上所有模糊容器（含子 View）都整体跳过，保证采到的是背后的内容背板
        if (canvas === captureCanvas) return
        // 没有可见子 View（如回到顶部按钮隐藏）时不画模糊卡片
        val child = firstVisibleChild() ?: return
        drawBlurBackground(canvas, child)
        super.dispatchDraw(canvas)
    }

    private fun firstVisibleChild(): View? {
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == View.VISIBLE) return child
        }
        return null
    }

    private fun drawBlurBackground(canvas: Canvas, child: View) {
        val bmp = blurBitmap
        // 模糊区域跟随子 View 实际位置：子 View 被外部改边距/位移时模糊同步移动
        dstRect.set(child.left.toFloat(), child.top.toFloat(), child.right.toFloat(), child.bottom.toFloat())
        canvas.save()
        val radius = CORNER_RADIUS_DP * resources.displayMetrics.density
        clipPath.reset()
        clipPath.addRoundRect(dstRect, radius, radius, Path.Direction.CW)
        canvas.clipPath(clipPath)
        if (bmp == null || bmp.isRecycled) {
            // 首次采样完成前的兜底：不透明原底色，观感与原版一致
            fallbackPaint.color = ContextCompat.getColor(context, R.color.surface_nav)
            canvas.drawRect(dstRect, fallbackPaint)
        } else {
            canvas.drawBitmap(bmp, null, dstRect, drawPaint)
        }
        canvas.restore()
    }
}
