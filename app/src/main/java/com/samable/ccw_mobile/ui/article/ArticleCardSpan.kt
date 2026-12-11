package com.samable.ccw_mobile.ui.article

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.text.Spanned
import android.text.style.LineHeightSpan
import android.text.style.ReplacementSpan
import android.view.View
import android.view.ViewGroup

/**
 * 正文里内联的作品/用户卡片。
 *
 * EditText 不能内联真正的 View，所以这里用 [ReplacementSpan] 把卡片那一行文本**整行替换**成
 * 一张卡片：宽度由 [getSize] 返回，高度靠 [chooseHeight] 把行高撑到卡片高度（否则卡片会被裁切），
 * 绘制时把卡片 View 直接 `draw` 到 Canvas 上。
 *
 * 卡片 View 不在视图树上，因此：
 * - 点击由宿主处理：编辑页按坐标反查 span，详情页给占位字符挂 ClickableSpan；
 * - 封面/头像异步加载完成后由宿主 `invalidate()` 触发重绘。
 */
class ArticleCardSpan(
    val ref: ArticleCards.Ref,
    private val cardView: View,
    /** 当前卡片宽度（px），宽度变化时需要重建 */
    val widthPx: Int,
    private val gapTop: Int,
    private val gapBottom: Int,
    /**
     * 宽度提供器：详情页正文宽度在渲染时可能还没量好，这里按「当前时刻」的宽度取，
     * 布局变化（换行/旋转）后自动重测，不必重建 span。为空则固定用 [widthPx]。
     */
    private val widthProvider: (() -> Int)? = null,
    /**
     * 卡片宽度占正文宽度的比例：普通作品卡片 < 1（缩窄、水平居中，不占满整行），
     * 大卡片 / 用户卡片传 1（占满）。
     */
    private val widthFraction: Float = 1f
) : ReplacementSpan(), LineHeightSpan {

    /** 已测量过的宽度，避免每次输入都重新 measure/layout */
    private var measuredForWidth = -1

    private fun currentWidth(): Int =
        widthProvider?.invoke()?.takeIf { it > 0 } ?: widthPx

    /** 卡片实际绘制宽度：按 [widthFraction] 从正文宽度缩窄，不小于 1px */
    private fun displayWidth(): Int =
        if (widthFraction >= 1f) currentWidth()
        else (currentWidth() * widthFraction).toInt().coerceIn(1, currentWidth())

    /** 卡片缩窄时在整行里的水平居中偏移 */
    private fun centerOffset(): Int =
        ((currentWidth() - displayWidth()) / 2).coerceAtLeast(0)

    val cardHeight: Int
        get() {
            ensureMeasured()
            return cardView.measuredHeight
        }

    private fun ensureMeasured() {
        val width = displayWidth().coerceAtLeast(1)
        if (measuredForWidth == width && cardView.measuredHeight > 0) return
        val wSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY)
        val hSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        cardView.measure(wSpec, hSpec)
        cardView.layout(0, 0, cardView.measuredWidth, cardView.measuredHeight)
        measuredForWidth = width
    }

    /** 卡片内容变了（比如换了作品）时强制重测 */
    fun requestRelayout() {
        measuredForWidth = -1
        cardView.requestLayout()
        ensureMeasured()
    }

    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?
    ): Int {
        ensureMeasured()
        fm?.let { growLine(it) }
        // 行盒固定占满正文宽度：点击检测按字符 offset 落在这一行的占位字符上，
        // 卡片缩窄居中后如果行盒也跟着缩窄，右侧溢出部分就点不到（表现为直接聚焦光标）
        return currentWidth().coerceAtLeast(1)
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
        ensureMeasured()
        canvas.save()
        // 卡片缩窄（普通作品卡片）时水平居中在整行里
        canvas.translate(x + centerOffset(), (top + gapTop).toFloat())
        // 卡片 View 不在视图树上：
        // 1) CardView 的 elevation 阴影由父 ViewGroup 绘制，手动 draw 带不出来，需按内置布局的
        //    cardElevation 补一层淡影，观感才与列表卡片一致；
        // 2) 圆角裁切靠 outline，手动 draw 时失效，封面会以直角溢出卡片圆角。
        // 注意 span 拿到的是外层 wrapper，真正的 CardView 是带 margin 的子视图——
        // 必须按 CardView 自身在 wrapper 内的位置和圆角裁，裁外层矩形圆弧罩不到封面角。
        findCardView(cardView)?.let { card ->
            drawCardShadow(canvas, card)
            if (card.radius > 0f && card.width > 0) {
                clipPath.reset()
                clipPath.addRoundRect(
                    card.left.toFloat(), card.top.toFloat(),
                    card.right.toFloat(), card.bottom.toFloat(),
                    card.radius, card.radius, android.graphics.Path.Direction.CW
                )
                canvas.clipPath(clipPath)
            }
        }
        cardView.draw(canvas)
        canvas.restore()
    }

    private val clipPath = android.graphics.Path()
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 按内置卡片的 cardElevation 补一层极淡底影（离屏绘制拿不到系统投影） */
    private fun drawCardShadow(canvas: Canvas, card: androidx.cardview.widget.CardView) {
        val e = card.cardElevation
        if (e <= 0f || card.width <= 0 || card.height <= 0) return
        val radius = card.radius
        shadowPaint.color = Color.argb(14, 0, 0, 0)
        canvas.drawRoundRect(
            card.left - e / 3f, card.top + e / 2f,
            card.right + e / 3f, card.bottom + e,
            radius + e / 3f, radius + e / 3f, shadowPaint
        )
    }

    /** 递归找布局里的 CardView（work/user 卡片模板的根都是 CardView） */
    private fun findCardView(view: View): androidx.cardview.widget.CardView? {
        if (view is androidx.cardview.widget.CardView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                findCardView(view.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    override fun chooseHeight(
        text: CharSequence,
        start: Int,
        end: Int,
        spanstartV: Int,
        v: Int,
        fm: Paint.FontMetricsInt
    ) {
        ensureMeasured()
        // StaticLayout 对整个「段落」只收集一次 LineHeightSpan，然后把它应用到该段每一行
        // （getSpans 连恰好搭在段边界上的 span 也会算进来）。卡片占位与后续正文常在同一段里，
        // 不加守卫会把整段每行都撑到卡片高度——正文一行文字底下拖出一张卡片的空白。
        // 只在占位字符真正落进 [start, end) 的那一行撑高。
        val spanStart = (text as? Spanned)?.getSpanStart(this) ?: -1
        if (spanStart < start || spanStart >= end) return
        growLine(fm)
    }

    /** 把行高撑到「卡片高度 + 上下留白」，卡片从行顶下方 gapTop 开始画 */
    private fun growLine(fm: Paint.FontMetricsInt) {
        val target = cardView.measuredHeight + gapTop + gapBottom
        val current = fm.descent - fm.ascent
        if (target <= current) return
        val extra = target - current
        fm.ascent -= gapTop
        fm.descent += (extra - gapTop).coerceAtLeast(0)
    }
}
