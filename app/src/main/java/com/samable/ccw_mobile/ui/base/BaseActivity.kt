package com.samable.ccw_mobile.ui.base

import android.content.res.Configuration
import android.os.Bundle
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.samable.ccw_mobile.utils.ThemeManager

/**
 * 所有 Activity 的基类：onCreate 前按设置应用配色主题。
 *
 * 全面屏适配：targetSdk 35+ 在 Android 15+ 上强制 edge-to-edge，顶部内容会顶进状态栏。
 * 默认由基类给内容容器统一加上状态栏/挖孔的顶部避让 padding；带沉浸式封面、
 * 已自行处理 insets 的页面（悬浮返回按钮等）覆写 [insetTopByBase] 返回 false 退出。
 */
abstract class BaseActivity : AppCompatActivity() {

    /** 顶部是否由基类统一避让状态栏（沉浸式布局自行处理 insets 的页面返回 false） */
    protected open val insetTopByBase: Boolean = true

    /** 创建时的日/夜间配置，供 onResume 检测「存活但未重建」的页面 */
    private var createdNightMode: Int = Configuration.UI_MODE_NIGHT_UNDEFINED

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyDayNight(this)
        ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        createdNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
    }

    override fun onResume() {
        super.onResume()
        // 兜底：深/浅色切换时，后台存活的 Activity 可能不被重建（setDefaultNightMode
        // 只重建已启动的页面），返回前台后资源配置已是新模式而视图仍是旧模式，出现深浅
        // 混色（如文章页列表部分卡片为浅色）。夜间态与创建时不一致则整体重建重新取色。
        val currentNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (currentNightMode != createdNightMode) {
            recreate()
        }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (!insetTopByBase) return
        val content = findViewById<ViewGroup>(android.R.id.content)
        ViewCompat.setOnApplyWindowInsetsListener(content) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, 0)
            insets
        }
    }
}
