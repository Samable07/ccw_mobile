package com.samable.ccw_mobile.utils

import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout

/**
 * 回到顶部按钮的外层容器。
 *
 * 为什么需要这层壳：include 标签一旦声明 layout_width/height，被 include 布局根视图的
 * layout_* 属性会被整体替换，margin 写在根上会丢失导致按钮贴边；margin 因此写在
 * 内部按钮上，由本壳承载外部传入的 gravity/constraint 等布局参数。
 *
 * 注意：需要位移（如抬到评论输入栏上方）时必须位移本壳而不是内部按钮——
 * 触摸命中测试按"视图自身 bounds + translation"逐级判断，只位移按钮的话，
 * 按钮浮出本壳后父级不会把触摸派发进本壳，按钮将可见但不可点。
 *
 * 本壳同时是「外观 > 回到顶部按钮」开关的总闸门：所有页面都 include 同一份
 * view_back_to_top.xml，无论按钮显隐由 BackToTopController 还是页面手动控制，
 * 关闭开关时整壳 INVISIBLE 即可覆盖全部场景。
 * 用 INVISIBLE 而不是 GONE：本壳仍参与布局，控制器按屏幕位置计算避让边距时
 * 不会读到 0 坐标；同时内部按钮的状态照常随滚动更新，重新开启时无需先滚动一次。
 */
class BackToTopContainer(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    private val prefs = SettingsManager.prefs(context)

    /** 设置页与列表页可能同时存活，开关变化后即时刷新，无需返回页面重建 */
    private val prefsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == SettingsManager.KEY_BACK_TO_TOP) applyBackToTopSetting()
        }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // 保险起见关闭父级裁剪：本壳位移后内容仍可能越出父级按旧边界计算的裁剪区域
        (parent as? ViewGroup)?.clipChildren = false
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        applyBackToTopSetting()
    }

    override fun onDetachedFromWindow() {
        prefs.unregisterOnSharedPreferenceChangeListener(prefsListener)
        super.onDetachedFromWindow()
    }

    private fun applyBackToTopSetting() {
        visibility = if (SettingsManager.isBackToTopEnabled(context)) View.VISIBLE else View.INVISIBLE
    }
}
