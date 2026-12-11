package com.samable.ccw_mobile.utils

import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import kotlin.math.abs

/**
 * 手势驱动的水平选项卡拖拽切换。
 *
 * 手指水平拖动超过触发斜率后进入跟手状态：回调 [Callbacks.onDragStart] 让页面准备相邻
 * 栏目（前后两页同时可见），拖动过程中通过 [Callbacks.onDrag] 实时联动两个页面的位移；
 * 松手时若位移达到切换阈值（拖过约 35% 屏宽）或沿拖动方向快速轻扫，回调
 * [Callbacks.onDragSettle](switchOver=true) 完成切换，否则回调 switchOver=false 由页面
 * 平滑回弹取消本次切换。
 *
 * 手势起点落在 HorizontalScrollView 内（昵称勋章行、使用的拓展、协作作者条等）时不触发
 * 拖拽，把横向滚动留给内容本身；起点落在文本输入框内同样不触发（拖动留给文本滚动/选择）；
 * 垂直滚动占优的手势同样不触发。
 */
class DragTabController(
    rootView: View?,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        /** 拖拽激活：direction 为 -1（向左切）/ 1（向右切）。返回 false 取消本次拖拽（如已到边缘栏目） */
        fun onDragStart(direction: Int): Boolean

        /** 跟手位移：dx 为相对按下点的累计水平位移（已按拖动方向与屏宽钳制） */
        fun onDrag(dx: Float, screenWidth: Int)

        /** 手指抬起结算：switchOver=true 完成切换，false 回弹取消 */
        fun onDragSettle(direction: Int, switchOver: Boolean)
    }

    private val root: View? = rootView
    private val touchSlop = if (rootView != null) {
        ViewConfiguration.get(rootView.context).scaledTouchSlop
    } else {
        24
    }

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastT = 0L
    /** 最近 ~120ms 的采样点，用于计算稳定的松手速度 */
    private val velocityWindow = ArrayList<Pair<Long, Float>>(16)
    private var decided = false
    private var active = false
    private var vetoed = false
    private var skipGesture = false
    private var direction = 0

    /**
     * 转发触摸事件。返回 true 表示拖拽已接管本次手势（激活后的 MOVE、以及拖拽中的 UP/CANCEL），
     * 调用方应拦截事件不再下发给子视图（并向子视图补发 ACTION_CANCEL），避免拖拽期间
     * 子视图滚动、以及松手时误触发卡片/头像的点击。
     */
    fun onTouchEvent(ev: MotionEvent, screenWidth: Int): Boolean {
        var consumed = false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                lastX = ev.x
                lastT = ev.eventTime
                velocityWindow.clear()
                velocityWindow.add(ev.eventTime to ev.x)
                decided = false
                active = false
                vetoed = false
                direction = 0
                skipGesture = isInExcludedView(ev)
            }
            MotionEvent.ACTION_MOVE -> {
                velocityWindow.add(ev.eventTime to ev.x)
                // 只保留最近 ~120ms 的采样，至少留 2 个点
                val cutoff = ev.eventTime - 120
                while (velocityWindow.size > 2 && velocityWindow.first().first < cutoff) {
                    velocityWindow.removeAt(0)
                }
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!active && !skipGesture && !decided && !vetoed) {
                    when {
                        // 垂直滚动占优：本次手势放弃，交给 ScrollView
                        abs(dy) > touchSlop && abs(dy) > abs(dx) -> vetoed = true
                        // 水平拖动占优：激活跟手拖拽
                        abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.2f -> {
                            decided = true
                            direction = if (dx > 0) 1 else -1
                            active = callbacks.onDragStart(direction)
                        }
                    }
                }
                if (active) {
                    val clamped = if (direction > 0) {
                        dx.coerceIn(0f, screenWidth.toFloat())
                    } else {
                        dx.coerceIn(-screenWidth.toFloat(), 0f)
                    }
                    callbacks.onDrag(clamped, screenWidth)
                    consumed = true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (active) {
                    val dx = if (direction > 0) {
                        (ev.x - downX).coerceIn(0f, screenWidth.toFloat())
                    } else {
                        (ev.x - downX).coerceIn(-screenWidth.toFloat(), 0f)
                    }
                    val fraction = abs(dx) / screenWidth
                    // 用最近 ~120ms 窗口的平均速度（比单事件差分稳定，快速轻扫不易漏判）
                    val oldest = velocityWindow.first()
                    val dt = (ev.eventTime - oldest.first).coerceAtLeast(1)
                    val vx = (ev.x - oldest.second) / dt * 1000f
                    val flick = (vx > FLING_VELOCITY && direction > 0) ||
                            (vx < -FLING_VELOCITY && direction < 0)
                    callbacks.onDragSettle(direction, fraction >= SETTLE_FRACTION || flick)
                    active = false
                    consumed = true
                }
                decided = false
                vetoed = false
            }
        }
        lastX = ev.x
        lastT = ev.eventTime
        return consumed
    }

    /**
     * 手势起点是否落在应排除拖拽的视图内（沿视图树向上找）：
     * HorizontalScrollView（横向滚动留给内容本身）与 EditText（拖动留给文本滚动/选择，
     * 否则输入框内斜向拖动会被误判为水平拖拽、劫持成页面切换），
     * 以及带 [NO_SWIPE_TAG] 标记的视图及其子树（如表情面板，横向滑动由面板自己消费）。
     */
    private fun isInExcludedView(ev: MotionEvent): Boolean {
        val view = root ?: return false
        val target = deepestChildAt(view, ev.rawX, ev.rawY) ?: return false
        var v: View? = target
        while (v != null) {
            if (v is HorizontalScrollView || v is EditText) return true
            if (v.tag == NO_SWIPE_TAG) return true
            v = v.parent as? View
        }
        return false
    }

    /** 命中测试：返回包含屏幕坐标 (rawX, rawY) 的最深子视图 */
    private fun deepestChildAt(view: View, rawX: Float, rawY: Float): View? {
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                val child = view.getChildAt(i)
                if (isInside(child, rawX, rawY)) {
                    return deepestChildAt(child, rawX, rawY) ?: child
                }
            }
        }
        return null
    }

    private fun isInside(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        return rawX >= loc[0] && rawX < loc[0] + view.width &&
                rawY >= loc[1] && rawY < loc[1] + view.height
    }

    companion object {
        /** 拖动超过屏宽 35% 松手即完成切换 */
        private const val SETTLE_FRACTION = 0.35f

        /** 沿拖动方向的轻扫速度阈值（px/s）：快速轻扫即使位移小也切换 */
        private const val FLING_VELOCITY = 1200f

        /** 视图 tag：标记该区域（及其子树）内的横向滑动不触发页面切换，留给视图自己处理 */
        const val NO_SWIPE_TAG = "no_tab_swipe"
    }
}
