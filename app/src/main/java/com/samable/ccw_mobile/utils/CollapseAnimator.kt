package com.samable.ccw_mobile.utils

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView

/**
 * 通用折叠/展开动画：内容高度 0 ↔ 实际高度 互切 + 箭头旋转（展开 90°、收起 0°）。
 * 高度动画让面板占据的空间随之变化，下方内容会被同步推下/推上，不会出现
 * "面板动画、下方内容瞬移"的割裂感。
 */
object CollapseAnimator {

    /** 统一的"先快后慢"减速曲线 */
    private val interpolator = DecelerateInterpolator(1.5f)

    private val running = HashMap<View, ValueAnimator>()
    private val baseHeights = HashMap<View, Int>()

    /**
     * 切换 content 的展开/收起并旋转 arrow。
     * @param duration 动画时长（毫秒）；不传时按内容高度自适应
     * @return 切换后的展开状态（true=已展开）
     */
    fun toggle(content: View, arrow: ImageView?, duration: Long? = null): Boolean {
        val expanded = content.visibility == View.GONE
        val d = duration ?: autoDuration(content, expanded)
        if (expanded) expand(content, d) else collapse(content, d)
        arrow?.animate()
            ?.rotation(if (expanded) 90f else 0f)
            ?.setDuration(d)
            ?.setInterpolator(interpolator)
            ?.start()
        return expanded
    }

    /**
     * 按内容实际高度换算动画时长（约 2.5px/ms，折合 ~0.8dp/ms），限幅 [200, 450]ms。
     * 固定时长下超长内容会以极快的速度掠过，观感很差；短内容则保底 200ms 不显拖沓。
     */
    private fun autoDuration(content: View, expanded: Boolean): Long {
        val distance = if (expanded) measureExpandedHeight(content) else content.height
        return (distance / 2.5f).coerceIn(200f, 450f).toLong()
    }

    fun expand(content: View, duration: Long = 200L) {
        cancel(content)
        val base = baseHeight(content)
        val target = measureExpandedHeight(content)
        if (target <= 0) {
            content.visibility = View.VISIBLE
            content.layoutParams.height = base
            content.alpha = 1f
            return
        }
        val from = content.height.coerceIn(0, target)
        content.visibility = View.VISIBLE
        content.layoutParams.height = from
        content.requestLayout()
        start(content, ValueAnimator.ofInt(from, target).apply {
            this.duration = duration
            interpolator = this@CollapseAnimator.interpolator
            addListener(endListener(content) {
                restoreBase(content)
                content.alpha = 1f
            })
        })
        // 从完全收起状态展开时同步淡入
        if (from == 0) content.alpha = 0f
        content.animate().alpha(1f).setDuration(duration).setInterpolator(interpolator).start()
    }

    fun collapse(content: View, duration: Long = 200L) {
        cancel(content)
        val base = baseHeight(content)
        val from = content.height
        if (from <= 0) {
            content.layoutParams.height = base
            content.visibility = View.GONE
            content.alpha = 1f
            return
        }
        start(content, ValueAnimator.ofInt(from, 0).apply {
            this.duration = duration
            interpolator = this@CollapseAnimator.interpolator
            addListener(endListener(content) {
                restoreBase(content)
                content.visibility = View.GONE
                // 复位透明度，下次展开从淡入开始
                content.alpha = 1f
            })
        })
        // 收起时同步淡出
        content.animate().alpha(0f).setDuration(duration).setInterpolator(interpolator).start()
    }

    /** 高度交还给布局参数原值（一般为 wrap_content），内容变化时可自适应 */
    private fun restoreBase(content: View) {
        content.layoutParams.height = baseHeight(content)
        content.requestLayout()
    }

    private fun start(content: View, animator: ValueAnimator) {
        animator.addUpdateListener {
            content.layoutParams.height = it.animatedValue as Int
            content.requestLayout()
        }
        animator.addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                running.remove(content)
            }
        })
        running[content] = animator
        animator.start()
    }

    private fun cancel(content: View) {
        running.remove(content)?.cancel()
    }

    /** 收起状态下的 content 不参与布局，需按实际可用宽度手动测出展开高度 */
    private fun measureExpandedHeight(content: View): Int {
        val width = content.width.takeIf { it > 0 }
            ?: (content.parent as? View)?.let { it.width - it.paddingStart - it.paddingEnd }
            ?: 0
        if (width <= 0) return 0
        content.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        return content.measuredHeight
    }

    private fun baseHeight(content: View): Int =
        baseHeights.getOrPut(content) { content.layoutParams.height }

    private fun endListener(content: View, onEnd: () -> Unit): AnimatorListenerAdapter =
        object : AnimatorListenerAdapter() {
            private var canceled = false
            override fun onAnimationCancel(animation: Animator) { canceled = true }
            override fun onAnimationEnd(animation: Animator) {
                if (canceled) return
                onEnd()
            }
        }
}
