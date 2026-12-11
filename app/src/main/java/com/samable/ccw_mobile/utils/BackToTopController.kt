package com.samable.ccw_mobile.utils

import android.content.Context
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import androidx.core.widget.NestedScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R

/** Reusable back-to-top affordance for vertically scrolling content. */
class BackToTopController(
    private val scrollView: View,
    private val button: View,
    private val onScroll: ((scrollY: Int, oldScrollY: Int) -> Unit)? = null, // 页面自身的滚动逻辑（如加载更多），统一挂在同一个监听器上避免被覆盖
    private val marginPx: Int = (button.context.resources.displayMetrics.density * 8).toInt() // 默认8dp
) {
    private var shown = false
    /** 上一次重算边距的时刻，用于滚动节流 */
    private var lastMarginSyncAt = 0L
    private val scrollListener = View.OnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
        onScroll?.invoke(scrollY, oldScrollY)
        update(scrollY)
    }
    private val recyclerListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            update(recyclerView.computeVerticalScrollOffset())
        }
    }

    init {
        button.setOnClickListener {
            when (val view = scrollView) {
                is RecyclerView -> view.smoothScrollToPosition(0)
                is ScrollView -> view.smoothScrollTo(0, 0)
                is NestedScrollView -> view.smoothScrollTo(0, 0)
                else -> view.scrollTo(0, 0)
            }
        }
        button.visibility = View.GONE
        // 图标颜色跟随当前配色（vector 无法引用主题属性，这里手动着色）
        (button as? android.widget.ImageView)?.imageTintList =
            android.content.res.ColorStateList.valueOf(accentColor(button.context))
        ViewCompat.setOnApplyWindowInsetsListener(button) { _, insets ->
            // 底部导航自身会被 insets 顶起，这里只标记需要重算，实际边距由 update() 按最新布局解析
            updateMargins(resolveBottomMargin(), marginPx)
            insets
        }
        ViewCompat.requestApplyInsets(button)
        button.post { updateMargins(resolveBottomMargin(), marginPx) }
        scrollView.post { update(currentScrollOffset()) }
        when (scrollView) {
            is RecyclerView -> scrollView.addOnScrollListener(recyclerListener)
            else -> scrollView.setOnScrollChangeListener(scrollListener)
        }
    }

    /** Places the button above MainActivity's floating bottom navigation when present. */
    private fun resolveBottomMargin(): Int {
        val defaultMargin = marginPx
        val activity = button.context as? android.app.Activity ?: return defaultMargin
        val bottomNavigation = activity.findViewById<View>(R.id.bottom_navigation)
            ?.takeIf { it.visibility == View.VISIBLE && it.height > 0 }
            ?: return defaultMargin

        val buttonParent = button.parent as? View ?: return defaultMargin
        val navigationLocation = IntArray(2)
        val parentLocation = IntArray(2)
        bottomNavigation.getLocationOnScreen(navigationLocation)
        buttonParent.getLocationOnScreen(parentLocation)
        val parentBottom = parentLocation[1] + buttonParent.height
        return (parentBottom - navigationLocation[1] + marginPx).coerceAtLeast(defaultMargin)
    }

    private fun currentScrollOffset(): Int = when (val view = scrollView) {
        is RecyclerView -> view.computeVerticalScrollOffset()
        else -> view.scrollY
    }

    /** 按当前滚动位置刷新显隐：多个 Tab 共用一个按钮时，由页面在切换 Tab 后调用，避免按钮残留 */
    fun refresh() {
        update(currentScrollOffset())
    }

    /** 解绑：移除滚动监听与点击回调。多个内容区共用同一个按钮时，切换目标前先解绑旧的 */
    fun detach() {
        when (val view = scrollView) {
            is RecyclerView -> view.removeOnScrollListener(recyclerListener)
            else -> view.setOnScrollChangeListener(null as View.OnScrollChangeListener?)
        }
        button.setOnClickListener(null)
        button.visibility = View.GONE
    }

    /** Show the affordance as soon as the content has moved, even when the page is
     * shorter than one viewport (for example after switching between tabs). */
    private fun update(offset: Int) {
        // 边距重算（findViewById + 测量 + requestLayout）节流到 300ms：
        // 每个滚动回调都做一遍会让长列表掉帧（动态页快速滑动时尤其明显）
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastMarginSyncAt >= MARGIN_SYNC_INTERVAL) {
            lastMarginSyncAt = now
            updateMargins(resolveBottomMargin(), marginPx)
        }
        val shouldShow = scrollView.height > 0 && offset > 0
        if (shouldShow == shown) return
        shown = shouldShow
        updateMargins(resolveBottomMargin(), marginPx)
        if (shouldShow) {
            button.animate().cancel()
            button.bringToFront()
            button.alpha = 0f
            button.scaleX = .8f
            button.scaleY = .8f
            button.visibility = View.VISIBLE
            button.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(180).start()
        } else if (button.visibility == View.VISIBLE) {
            button.animate().alpha(0f).scaleX(.8f).scaleY(.8f).setDuration(150)
                .withEndAction { if (!shown) button.visibility = View.GONE }.start()
        }
    }

    private fun updateMargins(bottom: Int, right: Int) {
        val params = button.layoutParams ?: return
        when (params) {
            is ViewGroup.MarginLayoutParams -> {
                var changed = false
                if (params.bottomMargin != bottom) {
                    params.bottomMargin = bottom
                    changed = true
                }
                if (params.rightMargin != right) {
                    params.rightMargin = right
                    changed = true
                }
                if (changed) {
                    button.layoutParams = params
                }
            }
        }
    }

    private fun accentColor(context: Context): Int {
        val tv = TypedValue()
        context.theme.resolveAttribute(R.attr.accentColor, tv, true)
        return tv.data
    }

    companion object {
        /** 滚动过程中重算边距的最小间隔（毫秒） */
        private const val MARGIN_SYNC_INTERVAL = 300L

        fun attach(scrollView: View, button: View): BackToTopController =
            BackToTopController(scrollView, button)

        fun attach(
            scrollView: View,
            button: View,
            onScroll: (scrollY: Int, oldScrollY: Int) -> Unit
        ): BackToTopController = BackToTopController(scrollView, button, onScroll)
    }
}