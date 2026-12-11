package com.samable.ccw_mobile.ui.widget

import android.app.Activity
import android.content.Context
import android.graphics.Point
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 把弹窗窗口也切到沉浸模式。
 *
 * 整页隐藏系统栏的页面（试玩页、自定义按键编辑页）弹出对话框时，系统栏会随着新出现的
 * 窗口重新显示；这里在弹窗自己的窗口上再藏一次，弹窗期间同样不出现状态栏与导航条。
 * 必须在 `dialog.show()` 之后调用：窗口未附着时隐藏请求不会生效。
 */
internal fun Window.hideSystemBarsInWindow(root: View) {
    WindowCompat.getInsetsController(this, root).apply {
        // 与宿主页面保持一致：手势边缘上滑只临时呼出，松手自动隐藏
        systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        hide(WindowInsetsCompat.Type.systemBars())
    }
}

/**
 * 让自绘弹窗真正铺满宿主窗口。
 *
 * Dialog 的窗口默认会给系统栏让位：只设 `MATCH_PARENT` + `FLAG_LAYOUT_NO_LIMITS` 时，
 * 某些机型/横屏下窗口高度仍只到导航条上沿（实测 1080 高的屏幕上窗口只有 953），
 * 底部面板和遮罩一起被截短，背后页面就从底部那条缝里透出来。
 * 这里在 `show()` 之后按宿主 Activity 窗口的真实像素尺寸再设一次，并把窗口钉在左上角，
 * 保证上、左、右、下四个方向都严丝合缝。重复调用无副作用。
 */
internal fun Window.fillScreenFrom(host: Context) {
    addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
    WindowCompat.setDecorFitsSystemWindows(this, false)
    // 系统栏的内边距可能已经落在了 decor 上（贴附时算过一次），不清掉的话内容仍会被顶起一条
    decorView.setPadding(0, 0, 0, 0)
    val size = hostWindowSize(host) ?: return
    // 只给尺寸不给重力时，超尺寸窗口可能被居中摆到屏幕外，这里固定贴左上
    setGravity(Gravity.TOP or Gravity.START)
    setLayout(size.x, size.y)
}

/**
 * 宿主 Activity 窗口的宽高（像素）；拿不到时返回 null（保持窗口原有尺寸）。
 *
 * 必须量 decorView 的真实尺寸，不能用 currentWindowMetrics / 屏幕尺寸：
 * 悬浮小窗、分屏等模式下后者给的是整块屏幕的大小，比宿主窗口本身高，
 * 弹窗窗口会超出宿主可见区域，底部面板就有一截落到下面看不见。
 */
private fun hostWindowSize(host: Context): Point? {
    val activity = host as? Activity ?: return null
    val decor = activity.window?.decorView ?: return null
    if (decor.width <= 0 || decor.height <= 0) return null
    return Point(decor.width, decor.height)
}
