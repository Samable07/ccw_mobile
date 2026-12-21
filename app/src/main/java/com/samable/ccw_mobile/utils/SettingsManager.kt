package com.samable.ccw_mobile.utils

import android.content.Context

/** 软件设置存取（SharedPreferences） */
object SettingsManager {

    private const val PREFS = "app_settings"
    private const val KEY_HIDE_FEATURED_ICON = "hide_featured_icon"
    private const val KEY_HIDE_USER_BADGES = "hide_user_badges"
    private const val KEY_MODECK_SIMULATION = "modeck_simulation"
    private const val KEY_MODECK_CAST = "modeck_cast"
    private const val KEY_MODECK_ORIENTATION = "modeck_orientation"
    private const val KEY_PLAY_FLOATING_BALL = "play_floating_ball"
    private const val KEY_COLOR_PALETTE = "color_palette"
    private const val KEY_DAY_LIGHT_MODE = "day_light_mode"
    private const val KEY_SHOW_PLAYTIME = "show_playtime"
    private const val KEY_HOME_SECTION_ORDER = "home_section_order"
    private const val KEY_STOCK_COLOR = "stock_color"
    /** 外观 > 回到顶部按钮（供视图监听此 key 实时刷新显隐） */
    const val KEY_BACK_TO_TOP = "back_to_top_enabled"
    /** 外观 > Pin 功能（供页面监听此 key 实时刷新显隐） */
    const val KEY_PIN = "pin_enabled"
    /** 外观 > 合并通知（供消息页监听此 key 实时刷新合并状态） */
    const val KEY_MERGE_NOTIFICATIONS = "merge_notifications"
    /** 文章 > webview 渲染正文（默认开启；关闭时回落到原生富文本渲染） */
    const val KEY_ARTICLE_WEBVIEW_RENDER = "article_webview_render"

    /** 外观 > 白天模式：follow（跟随系统，默认）/ on（开启）/ off（关闭） */
    fun dayLightMode(context: Context): String =
        prefs(context).getString(KEY_DAY_LIGHT_MODE, ThemeManager.DAY_LIGHT_FOLLOW) ?: ThemeManager.DAY_LIGHT_FOLLOW

    fun setDayLightMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_DAY_LIGHT_MODE, mode).apply()
    }

    /** 外观 > 配色：green（默认）/ blue / purple / orange */
    fun colorPalette(context: Context): String =
        prefs(context).getString(KEY_COLOR_PALETTE, ThemeManager.GREEN) ?: ThemeManager.GREEN

    fun setColorPalette(context: Context, palette: String) {
        prefs(context).edit().putString(KEY_COLOR_PALETTE, palette).apply()
    }

    /** 外观 > 隐藏精选图标：true 时作品/文章卡片不显示精选角标 */
    fun isFeaturedIconHidden(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_FEATURED_ICON, false)

    fun setFeaturedIconHidden(context: Context, hidden: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_FEATURED_ICON, hidden).apply()
    }

    /** 外观 > 隐藏用户勋章：true 时评论区与用户主页不显示用户勋章 */
    fun isUserBadgesHidden(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HIDE_USER_BADGES, false)

    fun setUserBadgesHidden(context: Context, hidden: Boolean) {
        prefs(context).edit().putBoolean(KEY_HIDE_USER_BADGES, hidden).apply()
    }

    /** 外观 > 显示游玩时长：作品详情页展示本地统计的游玩时长（默认开启） */
    fun isShowPlaytimeEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SHOW_PLAYTIME, true)

    fun setShowPlaytimeEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SHOW_PLAYTIME, enabled).apply()
    }

    /**
     * 外观 > 回到顶部按钮：关闭时所有页面都不显示回到顶部按钮（默认关闭）。
     * 显隐由 BackToTopContainer 统一接管，页面里的控制器/手动显隐逻辑不受影响。
     */
    fun isBackToTopEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BACK_TO_TOP, false)

    fun setBackToTopEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BACK_TO_TOP, enabled).apply()
    }

    /** 外观 > Pin 功能：关闭时首页不显示 Pin 小栏、详情页禁用下拉 Pin（默认开启） */
    fun isPinEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PIN, true)

    fun setPinEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PIN, enabled).apply()
    }

    /**
     * 外观 > 合并通知：开启时「作品互动」中同一作品的多条点赞/收藏合并为一条展示
     * （显示点赞者头像堆叠与「查看全部 N 条」，点击可展开），默认开启。
     */
    fun isMergeNotificationsEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MERGE_NOTIFICATIONS, true)

    fun setMergeNotificationsEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MERGE_NOTIFICATIONS, enabled).apply()
    }

    fun isMoDeckSimulationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MODECK_SIMULATION, false)

    fun setMoDeckSimulationEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MODECK_SIMULATION, enabled).apply()
    }

    /**
     * 文章 > webview 渲染内容：开启时文章详情页正文用 WebView 渲染（默认开启）；
     * 关闭时沿用原生富文本渲染。只影响正文，其它区域不变。
     */
    fun isArticleWebViewRenderEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ARTICLE_WEBVIEW_RENDER, true)

    fun setArticleWebViewRenderEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ARTICLE_WEBVIEW_RENDER, enabled).apply()
    }

    fun isPlayFloatingBallEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PLAY_FLOATING_BALL, true)

    fun setPlayFloatingBallEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PLAY_FLOATING_BALL, enabled).apply()
    }

    /** 模拟 > 投屏：开启后 MoDeck 模拟页显示投屏按钮（手机作为 MoDeck 手柄，画面投到电视） */
    fun isModeckCastEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MODECK_CAST, false)

    fun setModeckCastEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MODECK_CAST, enabled).apply()
    }

    /** 模拟 > MoDeck 默认方向：pro = 横版（MoDeck Pro，默认）/ arcade = 竖版（MoDeck Arcade） */
    const val MODECK_ORIENTATION_PRO = "pro"
    const val MODECK_ORIENTATION_ARCADE = "arcade"

    fun modeckOrientation(context: Context): String =
        prefs(context).getString(KEY_MODECK_ORIENTATION, MODECK_ORIENTATION_PRO) ?: MODECK_ORIENTATION_PRO

    fun setModeckOrientation(context: Context, value: String) {
        prefs(context).edit().putString(KEY_MODECK_ORIENTATION, value).apply()
    }

    /** 首页 > 栏目排列顺序（逗号分隔的栏目 id 列表；空表示未自定义，使用默认顺序） */
    fun homeSectionOrder(context: Context): List<String> {
        val saved = prefs(context).getString(KEY_HOME_SECTION_ORDER, null) ?: return emptyList()
        return saved.split(",").filter { it.isNotBlank() }
    }

    fun setHomeSectionOrder(context: Context, order: List<String>) {
        prefs(context).edit()
            .putString(KEY_HOME_SECTION_ORDER, order.joinToString(","))
            .apply()
    }

    /** 卡片是否应显示精选图标（开关取反） */
    fun showFeaturedIcon(context: Context): Boolean = !isFeaturedIconHidden(context)

    /**
     * 外观 > 股票涨跌外观：开启后创作中心的环比变化用「红涨绿跌」显示，
     * 与国内行情软件一致；关闭时沿用主题的青/橙配色。默认关闭。
     */
    fun isStockColorEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_STOCK_COLOR, false)

    fun setStockColorEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_STOCK_COLOR, enabled).apply()
    }

    /** 视图通过它注册 OnSharedPreferenceChangeListener，实时响应开关变化 */
    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
