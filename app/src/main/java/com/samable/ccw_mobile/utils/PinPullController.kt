package com.samable.ccw_mobile.utils

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.abs

/**
 * 下拉 Pin 手势识别（作品详情页）。
 *
 * 仅当页面已经滚到最顶部（[Callbacks.canPull] 返回 true）时，从按下点开始向下拖动
 * 才会被接管：拖动过程中回调 [Callbacks.onPull] 实时上报下拉距离与进度，松手时
 * 回调 [Callbacks.onRelease]，由页面决定「Pin / 取消 Pin」并收起指示器。
 *
 * 手势判定与 DragTabController 一致：垂直位移占优才激活，水平拖动（切换栏目）
 * 与向上滑动（正常滚动）都不拦截。
 */
class PinPullController(
    rootView: View?,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        /** 当前是否允许下拉（页面在顶部） */
        fun canPull(): Boolean

        /** 下拉中：distance 为超过触摸斜率后的下拉距离（px），fraction = distance / 触发阈值 */
        fun onPull(distance: Float, fraction: Float)

        /** 松手：triggered 表示下拉距离已达到阈值 */
        fun onRelease(triggered: Boolean)
    }

    private val density: Float = rootView?.resources?.displayMetrics?.density ?: 1f
    private val touchSlop: Int = if (rootView != null) {
        ViewConfiguration.get(rootView.context).scaledTouchSlop
    } else {
        24
    }

    /** 触发 Pin 所需的下拉距离 */
    val thresholdPx: Float = THRESHOLD_DP * density

    private var downX = 0f
    private var downY = 0f
    private var active = false
    private var vetoed = false
    private var distance = 0f

    /**
     * 转发触摸事件。返回 true 表示本次手势已被下拉 Pin 接管，调用方应拦截后续事件
     * （并向子视图补发 ACTION_CANCEL），避免松手误触卡片点击。
     */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        var consumed = false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                active = false
                vetoed = false
                distance = 0f
            }

            MotionEvent.ACTION_MOVE -> {
                if (!active && !vetoed) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    when {
                        // 向下拖动占优且页面在顶部：接管本次手势
                        dy > touchSlop && dy > abs(dx) * 1.5f && callbacks.canPull() -> {
                            active = true
                        }
                        // 其余方向（向上滚动 / 横向切页）不拦截
                        dy > touchSlop || dy < -touchSlop || abs(dx) > touchSlop -> vetoed = true
                    }
                }
                if (active) {
                    distance = (ev.y - downY - touchSlop).coerceAtLeast(0f)
                    callbacks.onPull(distance, distance / thresholdPx)
                    consumed = true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (active) {
                    callbacks.onRelease(distance >= thresholdPx)
                    consumed = true
                }
                active = false
                vetoed = false
                distance = 0f
            }
        }
        return consumed
    }

    companion object {
        /** 下拉超过该距离（dp）即触发 Pin / 取消 Pin */
        private const val THRESHOLD_DP = 96f
    }
}
