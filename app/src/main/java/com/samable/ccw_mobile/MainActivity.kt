package com.samable.ccw_mobile

import android.content.Intent
import android.os.Bundle
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.ThemeManager
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.samable.ccw_mobile.ui.article.ArticleFragment
import com.samable.ccw_mobile.ui.feed.FeedFragment
import com.samable.ccw_mobile.ui.home.HomeFragment
import com.samable.ccw_mobile.ui.profile.ProfileFragment
import com.samable.ccw_mobile.utils.CheckInPromptHelper
import com.samable.ccw_mobile.utils.EmojiManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.UpdateManager
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * 主页栏目 Fragment 实现此接口：重复点击（含双击）当前底部导航项时，
 * 由 MainActivity 统一触发该栏目回到顶部。
 */
interface ScrollToTopFragment {
    fun scrollToTop()
}

class MainActivity : BaseActivity() {

    companion object {
        /** 通过 Intent 指定进入时选中的栏目（配合 SiteLinkRouter 的站内跳转） */
        const val EXTRA_TAB = "extra_tab"

        const val TAB_HOME = 0
        const val TAB_ARTICLE = 1
        const val TAB_FEED = 2
        const val TAB_PROFILE = 3
    }

    private lateinit var bottomNav: BottomNavigationView
    private lateinit var viewPager: ViewPager2

    /** 上次触发回顶的时刻，用于合并双击 / selected+reselected 的重复回调 */
    private var lastScrollToTopAt = 0L

    /** 栏目容器适配器：底部栏目只通过底部导航点击切换（已禁用手势滑动），各页面全部保活 */
    private class TabAdapter(activity: FragmentActivity) : FragmentStateAdapter(activity) {
        override fun getItemCount() = 4
        override fun createFragment(position: Int): Fragment =
            when (position) {
                1 -> ArticleFragment()
                2 -> FeedFragment()
                3 -> ProfileFragment()
                else -> HomeFragment()
            }
    }

    override fun onCreate(savedInstanceState: Bundle?) {

        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        // 站内表情数据预加载（先读本地缓存、后台刷新网络），让消息/评论里的 (分类_表情) 能及时渲染
        EmojiManager.preload(applicationContext)

        // 每日自动签到：已登录用户每天第一次进入软件时弹出签到提示（旋转重建等不重复触发）
        if (savedInstanceState == null) {
            CheckInPromptHelper.maybeShowPrompt(this)
        }

        bottomNav = findViewById(R.id.bottom_navigation)
        viewPager = findViewById(R.id.nav_host_fragment)

        // 在系统手势导航模式下，为底部导航容器叠加手势条高度，避免圆角卡片被拉长或贴边
        val navContainer = findViewById<com.samable.ccw_mobile.widget.BlurBottomNavContainer>(R.id.bottom_nav_container)
        ViewCompat.setOnApplyWindowInsetsListener(navContainer) { view, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val params = view.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            params.bottomMargin = (12 * resources.displayMetrics.density).toInt() + systemBars.bottom
            view.layoutParams = params
            insets
        }

        // BottomNavigationView 内部会把手势条高度无条件叠加进自身 paddingBottom，
        // 与上面容器外边距的抬升叠加后，卡片底部会空出一截；这里替换掉库内置监听，
        // 让导航栏高度只由内容决定，手势条避让统一交给容器的 bottomMargin
        ViewCompat.setOnApplyWindowInsetsListener(bottomNav) { _, insets -> insets }

        // 未选中：灰色（语义色，日/夜间自动切换）
        val unselected = ContextCompat.getColor(this, R.color.nav_item_unselected)

        // 设置选中图标颜色为绿色
        bottomNav.itemIconTintList = null // 取消默认的着色，使用自定义 selector
        // 或者直接设置选中状态的颜色
        bottomNav.itemIconTintList = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(
                ThemeManager.accentColor(this), // 选中：跟随配色
                unselected
            )
        )

        // 同样设置文字颜色
        bottomNav.itemTextColor = android.content.res.ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf(-android.R.attr.state_checked)
            ),
            intArrayOf(
                ThemeManager.accentColor(this), // 选中：跟随配色
                unselected
            )
        )

        viewPager.adapter = TabAdapter(this)
        // 禁用左右滑动切换栏目：ViewPager2 仅承载页面保活与切换动画，切换只由底部导航点击驱动
        viewPager.isUserInputEnabled = false
        // 四个栏目全部保活，来回切换不丢浏览进度
        viewPager.offscreenPageLimit = 3

        if (savedInstanceState == null) {
            bottomNav.selectedItemId = R.id.navigation_home
        }

        // 底部导航点击 → 切页（唯一切页入口）
        bottomNav.setOnItemSelectedListener { item ->
            val target = when (item.itemId) {
                R.id.navigation_home -> TAB_HOME
                R.id.navigation_article -> TAB_ARTICLE
                R.id.navigation_feed -> TAB_FEED
                R.id.navigation_profile -> TAB_PROFILE
                else -> return@setOnItemSelectedListener false
            }
            if (viewPager.currentItem != target) {
                viewPager.setCurrentItem(target, true)
            } else {
                // 已处于该栏目时仍点击：部分 Material 版本会回调 selected，一并兜住回顶
                scrollCurrentTabToTop()
            }
            true
        }
        // 重复点击当前项（含快速双击）走 reselected：把该栏目滚回顶部
        bottomNav.setOnItemReselectedListener { scrollCurrentTabToTop() }

        // 站内链接跳转：按 Intent 携带的栏目定位
        handleTabIntent(intent)

        // 启动静默检查更新：24 小时最多联网一次，仅发现新版本时弹窗，失败不打扰
        if (savedInstanceState == null) {
            lifecycleScope.launch {
                val info = try {
                    UpdateManager.autoCheckForUpdate(this@MainActivity)
                } catch (_: Exception) {
                    null
                }
                if (info != null && !isFinishing) {
                    UpdateManager.showUpdateDialog(this@MainActivity, info)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回到主界面时读剪贴板：正文中含站内支持链接就直接跳对应原生页（同一段内容只跳一次）
        SiteLinkRouter.handleClipboard(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTabIntent(intent)
    }

    /**
     * 当前栏目回到顶部。ViewPager2 的 FragmentStateAdapter 以 "f"+position 作为 fragment tag；
     * 另用 RESUMED 兜底（ViewPager2 只把当前页推到 RESUMED），防止 tag 规则变动后静默失效。
     */
    private fun scrollCurrentTabToTop() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastScrollToTopAt < 250L) return // 双击 / 双回调合并为一次
        lastScrollToTopAt = now

        val byTag = supportFragmentManager.findFragmentByTag("f${viewPager.currentItem}")
            as? ScrollToTopFragment
        val target = byTag ?: supportFragmentManager.fragments
            .firstOrNull { it is ScrollToTopFragment && it.isResumed } as? ScrollToTopFragment
        target?.scrollToTop()
    }

    /** 跳转到指定栏目（同步底部导航选中态） */
    fun selectTab(index: Int) {
        val target = index.coerceIn(TAB_HOME, TAB_PROFILE)
        bottomNav.selectedItemId = menuIdFor(target)
        if (viewPager.currentItem != target) {
            viewPager.setCurrentItem(target, true)
        }
    }

    private fun handleTabIntent(intent: Intent?) {
        val extra = intent?.getIntExtra(EXTRA_TAB, -1) ?: -1
        if (extra in TAB_HOME..TAB_PROFILE) selectTab(extra)
    }

    private fun menuIdFor(index: Int): Int = when (index) {
        TAB_ARTICLE -> R.id.navigation_article
        TAB_FEED -> R.id.navigation_feed
        TAB_PROFILE -> R.id.navigation_profile
        else -> R.id.navigation_home
    }
}
