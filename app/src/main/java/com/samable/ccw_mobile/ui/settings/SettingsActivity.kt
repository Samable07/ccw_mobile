package com.samable.ccw_mobile.ui.settings

import android.content.Intent
import android.os.Bundle
import android.widget.CompoundButton
import android.widget.TextView
import android.widget.Toast
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.core.os.LocaleListCompat
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.MainActivity
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivitySettingsBinding
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemeManager
import java.io.File
import kotlin.concurrent.thread

/**
 * 软件设置页
 * 外观 > 隐藏精选图标：开启后作品/文章卡片不再显示精选角标
 * 外观 > 回到顶部按钮：默认关闭，显隐由各页面的 BackToTopContainer 实时响应
 * 其它 > 清除缓存：清理图片磁盘缓存与应用缓存目录
 */
class SettingsActivity : BaseActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private lateinit var tvCacheSize: TextView
    private var clearing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        val switch = findViewById<SwitchCompat>(R.id.switch_hide_featured_icon)
        switch.isChecked = SettingsManager.isFeaturedIconHidden(this)
        switch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setFeaturedIconHidden(this, checked)
        }
        // 整行可点，切换开关
        binding.rowHideFeaturedIcon.setOnClickListener { switch.toggle() }

        // 外观 > 隐藏用户勋章
        val badgesSwitch = findViewById<SwitchCompat>(R.id.switch_hide_user_badges)
        badgesSwitch.isChecked = SettingsManager.isUserBadgesHidden(this)
        badgesSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setUserBadgesHidden(this, checked)
        }
        binding.rowHideUserBadges.setOnClickListener { badgesSwitch.toggle() }

        // 外观 > 显示游玩时长：作品详情页展示本地统计的游玩时长（默认开启）
        val playtimeSwitch = findViewById<SwitchCompat>(R.id.switch_show_playtime)
        playtimeSwitch.isChecked = SettingsManager.isShowPlaytimeEnabled(this)
        playtimeSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setShowPlaytimeEnabled(this, checked)
        }
        binding.rowShowPlaytime.setOnClickListener { playtimeSwitch.toggle() }

        // 外观 > 回到顶部按钮：默认关闭；开关变化由各页面的 BackToTopContainer 监听即时生效
        val backToTopSwitch = findViewById<SwitchCompat>(R.id.switch_back_to_top)
        backToTopSwitch.isChecked = SettingsManager.isBackToTopEnabled(this)
        backToTopSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setBackToTopEnabled(this, checked)
        }
        binding.rowBackToTop.setOnClickListener { backToTopSwitch.toggle() }

        // 外观 > Pin 功能：默认开启；关闭后首页不显示 Pin 小栏、详情页禁用下拉 Pin
        val pinSwitch = findViewById<SwitchCompat>(R.id.switch_pin)
        pinSwitch.isChecked = SettingsManager.isPinEnabled(this)
        pinSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setPinEnabled(this, checked)
        }
        binding.rowPin.setOnClickListener { pinSwitch.toggle() }

        // 外观 > 股票涨跌外观：创作中心的环比变化按红涨绿跌显示
        val stockSwitch = findViewById<SwitchCompat>(R.id.switch_stock_color)
        stockSwitch.isChecked = SettingsManager.isStockColorEnabled(this)
        stockSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setStockColorEnabled(this, checked)
        }
        binding.rowStockColor.setOnClickListener { stockSwitch.toggle() }

        // 外观 > 合并通知：作品互动中同一作品的点赞/收藏合并为一条（默认开启）；
        // 消息页 onResume 重读此设置，返回消息页即生效
        val mergeSwitch = findViewById<SwitchCompat>(R.id.switch_merge_notifications)
        mergeSwitch.isChecked = SettingsManager.isMergeNotificationsEnabled(this)
        mergeSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setMergeNotificationsEnabled(this, checked)
        }
        binding.rowMergeNotifications.setOnClickListener { mergeSwitch.toggle() }

        // 作品 > MoDeck 模拟：试玩页显示游戏机按键布局
        val modeckSwitch = findViewById<SwitchCompat>(R.id.switch_modeck_simulation)
        modeckSwitch.isChecked = SettingsManager.isMoDeckSimulationEnabled(this)
        modeckSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setMoDeckSimulationEnabled(this, checked)
        }
        binding.rowModeckSimulation.setOnClickListener { modeckSwitch.toggle() }

        val floatingBallSwitch = findViewById<SwitchCompat>(R.id.switch_play_floating_ball)
        floatingBallSwitch.isChecked = SettingsManager.isPlayFloatingBallEnabled(this)
        floatingBallSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setPlayFloatingBallEnabled(this, checked)
        }
        binding.rowPlayFloatingBall.setOnClickListener { floatingBallSwitch.toggle() }

        // 模拟 > MoDeck 默认方向：Pro（横版）/ Arcade（竖版），试玩页内仍可旋转切换
        updateModeckOrientationValue()
        binding.rowModeckOrientation.setOnClickListener { showModeckOrientationDialog() }

        // 模拟 > 自定义按键：进入自定义按键页（按作品设置按键布局与键位映射）
        binding.rowCustomKeys.setOnClickListener {
            startActivity(Intent(this, com.samable.ccw_mobile.ui.customkeys.CustomKeysActivity::class.java))
        }

        // 模拟 > 投屏：开启后 MoDeck 模拟页显示投屏按钮（功能后续接入）
        val castSwitch = findViewById<SwitchCompat>(R.id.switch_modeck_cast)
        castSwitch.isChecked = SettingsManager.isModeckCastEnabled(this)
        castSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setModeckCastEnabled(this, checked)
        }
        binding.rowModeckCast.setOnClickListener { castSwitch.toggle() }

        // 清除缓存：显示当前大小，点击后清理
        tvCacheSize = findViewById(R.id.tv_cache_size)
        refreshCacheSize()
        binding.rowClearCache.setOnClickListener { clearCache() }

        // 其它 > 友情链接：Gandi手机版（站内链接走原生页，站外走浏览器）
        binding.rowFriendLink.setOnClickListener {
            com.samable.ccw_mobile.utils.SiteLinkRouter.openOrBrowser(
                this,
                "https://learn.ccw.site/article/edabcb3d-7d1b-4db3-aba8-84d5ba9d264d"
            )
        }

        // 其它 > 特别鸣谢：点击展开/收起鸣谢名单
        setupSpecialThanks()

        // 文章 > webview 渲染内容：文章详情页正文改用 WebView 渲染（默认开启）
        val articleWebViewSwitch = findViewById<SwitchCompat>(R.id.switch_article_webview)
        articleWebViewSwitch.isChecked = SettingsManager.isArticleWebViewRenderEnabled(this)
        articleWebViewSwitch.setOnCheckedChangeListener { _: CompoundButton, checked ->
            SettingsManager.setArticleWebViewRenderEnabled(this, checked)
        }
        binding.rowArticleWebview.setOnClickListener { articleWebViewSwitch.toggle() }

        // 语言：跟随系统 / 简体中文 / English
        updateLanguageValue()
        binding.rowLanguage.setOnClickListener { showLanguageDialog() }

        // 配色：绿色（默认）/ 蓝 / 紫 / 橙
        applyAccentTints()
        updatePaletteValue()
        binding.rowColorPalette.setOnClickListener { showPaletteDialog() }

        // 白天模式：跟随系统（默认）/ 开启 / 关闭
        updateDayLightValue()
        binding.rowDayLight.setOnClickListener { showDayLightDialog() }
    }

    // ===================== 特别鸣谢 =====================

    /** 鸣谢名单：value 为用户 oid（跳其个人主页）或网站链接（浏览器打开） */
    private val specialThanks = listOf(
        "酷可mc" to "610b508176415b2f27e0f851",
        "白猫" to "6173f57f48cf8f4796fc860e",
        "https://tablericons.com/" to "https://tablericons.com/"
    )

    private fun setupSpecialThanks() {
        val listContainer = binding.llSpecialThanksList
        val arrow = binding.ivArrowSpecialThanks
        binding.rowSpecialThanks.setOnClickListener {
            // 展开朝下，与个人主页折叠模块一致；高度动画切换 + 箭头旋转
            com.samable.ccw_mobile.utils.CollapseAnimator.toggle(listContainer, arrow)
        }
        listContainer.removeAllViews()
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        specialThanks.forEach { (label, target) ->
            val entry = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                paint.isUnderlineText = true
                // 与行图标/文字对齐：左缩进 = 行 padding 14dp + 图标 26dp + 间距 12dp
                setPadding(dp(52), dp(10), dp(14), dp(10))
                setOnClickListener {
                    if (target.startsWith("http")) {
                        com.samable.ccw_mobile.utils.SiteLinkRouter.openOrBrowser(context, target)
                    } else {
                        startActivity(
                            Intent(context, com.samable.ccw_mobile.ui.homepage.HomepageActivity::class.java)
                                .putExtra(
                                    com.samable.ccw_mobile.ui.homepage.HomepageActivity.KEY_STUDENT_OID,
                                    target
                                )
                        )
                    }
                }
            }
            listContainer.addView(entry)
        }
    }

    // ===================== MoDeck 默认方向 =====================

    /** MoDeck 默认方向选项：value 为 SettingsManager.modeckOrientation 的存储值 */
    private val modeckOrientationOptions = listOf(
        SettingsManager.MODECK_ORIENTATION_PRO to R.string.modeck_orientation_pro,
        SettingsManager.MODECK_ORIENTATION_ARCADE to R.string.modeck_orientation_arcade
    )

    private fun updateModeckOrientationValue() {
        val mode = SettingsManager.modeckOrientation(this)
        findViewById<TextView>(R.id.tv_modeck_orientation_value).text =
            getString(modeckOrientationOptions.firstOrNull { it.first == mode }?.second
                ?: R.string.modeck_orientation_pro)
    }

    private fun showModeckOrientationDialog() {
        val mode = SettingsManager.modeckOrientation(this)
        val checked = modeckOrientationOptions.indexOfFirst { it.first == mode }.coerceAtLeast(0)
        val labels = modeckOrientationOptions.map { getString(it.second) }
        showChoiceDialog(R.string.settings_modeck_orientation, labels, checked) { which ->
            val newValue = modeckOrientationOptions[which].first
            if (newValue != mode) {
                SettingsManager.setModeckOrientation(this, newValue)
                updateModeckOrientationValue()
            }
        }
    }

    // ===================== 白天模式 =====================

    /** 白天模式选项：value 为 SettingsManager.dayLightMode 的存储值 */
    private val dayLightOptions = listOf(
        ThemeManager.DAY_LIGHT_FOLLOW to R.string.day_light_follow_system,
        ThemeManager.DAY_LIGHT_ON to R.string.day_light_on,
        ThemeManager.DAY_LIGHT_OFF to R.string.day_light_off
    )

    private fun updateDayLightValue() {
        val mode = SettingsManager.dayLightMode(this)
        findViewById<TextView>(R.id.tv_day_light_value).text =
            getString(dayLightOptions.firstOrNull { it.first == mode }?.second ?: R.string.day_light_follow_system)
    }

    private fun showDayLightDialog() {
        val mode = SettingsManager.dayLightMode(this)
        val checked = dayLightOptions.indexOfFirst { it.first == mode }.coerceAtLeast(0)
        val labels = dayLightOptions.map { getString(it.second) }
        showChoiceDialog(R.string.settings_day_light, labels, checked) { which ->
            val newMode = dayLightOptions[which].first
            if (newMode != mode) {
                SettingsManager.setDayLightMode(this, newMode)
                // 与配色切换一致：重建任务栈。仅靠 setDefaultNightMode 时，后台存活的页面
                // （如主界面）可能不被重建，返回前台后资源配置已更新而视图仍是旧模式，
                // 代码重新着色的部分（如文章页 Tab 文字）会用新模式颜色解析，出现深浅混色。
                ThemeManager.applyDayNight(this)
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_CLEAR_TASK
                                or Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                startActivity(intent)
                finishAffinity()
            }
        }
    }

    // ===================== 配色 =====================

    private fun paletteNameRes(palette: String): Int = when (palette) {
        ThemeManager.BLUE -> R.string.color_blue
        ThemeManager.PURPLE -> R.string.color_purple
        ThemeManager.ORANGE -> R.string.color_orange
        else -> R.string.color_green
    }

    private fun updatePaletteValue() {
        findViewById<TextView>(R.id.tv_color_palette_value).text =
            getString(paletteNameRes(SettingsManager.colorPalette(this)))
    }

    private fun showPaletteDialog() {
        val palettes = ThemeManager.palettes
        val labels = palettes.map { getString(paletteNameRes(it)) }
        val checked = palettes.indexOf(SettingsManager.colorPalette(this)).coerceAtLeast(0)
        showChoiceDialog(R.string.settings_color_palette, labels, checked) { which ->
            val palette = palettes[which]
            if (palette != SettingsManager.colorPalette(this)) {
                SettingsManager.setColorPalette(this, palette)
                // 重建任务栈：所有页面（含已存在的 Activity）都按新配色重新创建
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_CLEAR_TASK
                                or Intent.FLAG_ACTIVITY_NEW_TASK
                    )
                }
                startActivity(intent)
                finishAffinity()
            }
        }
    }

    /**
     * 单选底部弹窗：自底部滑入、选项纵向排列、选中项带强调色对勾，
     * 实现见 ui/widget/BottomSheetChooser（不用 AlertDialog/MaterialAlertDialog，
     * 它们随系统浅色模式出白底白字，且首次弹出较卡）。
     */
    private fun showChoiceDialog(
        titleRes: Int,
        labels: List<String>,
        checkedIndex: Int,
        onPick: (Int) -> Unit
    ) {
        com.samable.ccw_mobile.ui.widget.BottomSheetChooser.show(
            this, getString(titleRes), labels, checkedIndex, onPick = onPick
        )
    }

    /** 开关的选中色跟随当前配色；off 状态颜色取自日/夜间语义色 */
    private fun applyAccentTints() {
        val accent = ThemeManager.accentColor(this)
        val thumbOff = ContextCompat.getColor(this, R.color.text_secondary)
        val trackOff = ContextCompat.getColor(this, R.color.switch_track_off)
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf(-android.R.attr.state_checked)
        )
        listOf<SwitchCompat>(
            findViewById(R.id.switch_hide_featured_icon),
            findViewById(R.id.switch_hide_user_badges),
            findViewById(R.id.switch_show_playtime),
            findViewById(R.id.switch_back_to_top),
            findViewById(R.id.switch_pin),
            findViewById(R.id.switch_stock_color),
            findViewById(R.id.switch_merge_notifications),
            findViewById(R.id.switch_modeck_simulation),
            findViewById(R.id.switch_play_floating_ball),
            findViewById(R.id.switch_modeck_cast),
            findViewById(R.id.switch_article_webview)
        ).forEach {
            it.thumbTintList = android.content.res.ColorStateList(states, intArrayOf(accent, thumbOff))
            it.trackTintList = android.content.res.ColorStateList(
                states,
                intArrayOf(
                    (accent and 0x00FFFFFF) or 0x59000000, // on：35% 配色
                    trackOff
                )
            )
        }
    }

    /** 语言选项：tag 为空表示跟随系统 */
    private val languageTags = listOf("" to R.string.language_follow_system, "zh" to R.string.language_zh, "en" to R.string.language_en)

    private fun updateLanguageValue() {
        val locales = AppCompatDelegate.getApplicationLocales()
        val tag = locales.toLanguageTags()
        tvLanguageValue = findViewById(R.id.tv_language_value)
        tvLanguageValue.text = when {
            tag.isBlank() -> getString(R.string.language_follow_system)
            tag.startsWith("zh") -> getString(R.string.language_zh)
            else -> getString(R.string.language_en)
        }
    }

    private lateinit var tvLanguageValue: TextView

    private fun showLanguageDialog() {
        val current = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        val checked = when {
            current.isBlank() -> 0
            current.startsWith("zh") -> 1
            else -> 2
        }
        val labels = languageTags.map { getString(it.second) }
        showChoiceDialog(R.string.settings_language, labels, checked) { which ->
            val tag = languageTags[which].first
            val newLocales = if (tag.isBlank()) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(tag)
            if (newLocales != AppCompatDelegate.getApplicationLocales()) {
                // 设置后所有 AppCompat Activity 自动重建，选项由系统持久化
                AppCompatDelegate.setApplicationLocales(newLocales)
            }
        }
    }

    /** 缓存目录：应用 cacheDir + Glide 磁盘缓存 */
    private fun cacheDirs(): List<File> = listOfNotNull(
        cacheDir,
        Glide.getPhotoCacheDir(this)
    ).distinct()

    private fun refreshCacheSize() {
        tvCacheSize.text = getString(R.string.settings_calculating)
        thread {
            val total = cacheDirs().sumOf { dirSize(it) }
            runOnUiThread { tvCacheSize.text = formatSize(total) }
        }
    }

    private fun clearCache() {
        if (clearing) return
        clearing = true
        // Glide 内存缓存需在主线程清理
        Glide.get(this).clearMemory()
        thread {
            cacheDirs().forEach { dir ->
                dir.listFiles()?.forEach { it.deleteRecursively() }
            }
            // 磁盘缓存清理要求在后台线程调用
            Glide.get(this).clearDiskCache()
            runOnUiThread {
                clearing = false
                Toast.makeText(this, R.string.settings_cache_cleared, Toast.LENGTH_SHORT).show()
                tvCacheSize.text = formatSize(0)
            }
        }
    }

    private fun dirSize(dir: File): Long = dir.walkBottomUp()
        .filter { it.isFile }
        .sumOf { it.length() }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_048_576 -> "%.1fMB".format(bytes / 1_048_576.0)
        bytes >= 1024 -> "${bytes / 1024}KB"
        else -> "${bytes}B"
    }
}
