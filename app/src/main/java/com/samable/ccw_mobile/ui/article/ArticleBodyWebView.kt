package com.samable.ccw_mobile.ui.article

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.ContextCompat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.DraftArticleRenderer
import com.samable.ccw_mobile.utils.FollowManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.ThemeManager
import java.io.ByteArrayOutputStream

/**
 * 文章正文的 WebView 渲染器（设置「文章 > webview 渲染内容」开启时使用）。
 *
 * 数据流：正文仍是详情页已抓到的 Draft.js raw JSON（**不**去请求 learn.ccw.site/article），
 * 通过 JS 桥交给 assets/article/render.html 里的解析脚本，由脚本重新解析、生成 HTML 渲染。
 *
 * 关键约束：
 * - 只渲染正文，标题/封面/互动栏/评论等仍由原生负责；
 * - WebView 自身不滚动：内容高度由 JS 回传后撑开控件，滚动交给外层 NestedScrollView；
 * - 禁止 WebView 内跳转：JS 里的点击一律回传原生，链接走 [SiteLinkRouter]（站内页或外部浏览器），
 *   shouldOverrideUrlLoading 也全部拦截，确保不会在 WebView 里打开新页面。
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
class ArticleBodyWebView(
    private val activity: Activity,
    private val webView: WebView,
    private val listener: Listener
) {

    interface Listener {
        fun onOpenImage(url: String)
        fun onOpenVideo(url: String, title: String)
        fun onOpenCard(kind: String, oid: String)
    }

    companion object {
        private const val TAG = "ArticleBodyWebView"
        private const val ASSET_URL = "file:///android_asset/article/render.html"
        private const val BRIDGE_NAME = "AndroidBridge"

        /** 正文基准字号（sp），与原生正文的 17sp 保持一致 */
        private const val BASE_TEXT_SP = 17f

        /** 卡片图标的基准尺寸（dp）：原生卡片里的 drawable 都是 16dp */
        private const val ICON_DP = 16f
    }

    private val gson = Gson()

    /** 当前要渲染的数据（JS 侧拉取），重渲染时整体替换 */
    @Volatile
    private var payloadJson: String = "{}"

    /** 页面已加载完成：此后 render 直接触发 JS 重渲染 */
    private var pageReady = false

    /** 已应用的控件高度（px），避免重复 requestLayout */
    private var appliedHeightPx = -1

    /** WebView 不可用（系统 WebView 缺失/初始化异常）时由调用方回落原生渲染 */
    var isAvailable: Boolean = false
        private set

    init {
        isAvailable = try {
            setup()
            true
        } catch (e: Exception) {
            Log.e(TAG, "WebView 初始化失败，回落到原生渲染", e)
            false
        }
    }

    private fun setup() {
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        // 滚动交给外层 NestedScrollView：内容高度已撑满，WebView 自身不需要滚动
        webView.isNestedScrollingEnabled = false

        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            loadsImagesAutomatically = true
            blockNetworkImage = false
            allowFileAccess = true
            allowContentAccess = false
            cacheMode = WebSettings.LOAD_DEFAULT
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // 正文视频卡片是「点封面原地播放」：play() 由点击回调触发，但部分 ROM 的 WebView
            // 仍会把媒体判成自动播放而拒绝，必须先放开手势限制（与内嵌/全屏播放页同款配置）。
            mediaPlaybackRequiresUserGesture = false
            textZoom = 100
            builtInZoomControls = false
            displayZoomControls = false
        }

        webView.addJavascriptInterface(Bridge(), BRIDGE_NAME)

        webView.webChromeClient = object : WebChromeClient() {
            // 页面内不弹窗、不申请权限：视频播放交给原生播放页
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean = interceptNavigation(request.url?.toString())

            @Deprecated("兼容 API 24 前的回调签名")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                interceptNavigation(url)

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageReady = true
                // 页面就绪后再推一次（首次加载时 render 可能早于 JS 环境准备好）
                evaluateRender()
            }
        }

        // WebView 内容不可滚动，把纵向手势让给外层：避免 WebView 的
        // requestDisallowInterceptTouchEvent 把正文区的上下滑"吃掉"
        webView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }

        webView.loadUrl(ASSET_URL)
    }

    /**
     * 渲染正文：[rawContent] 为文章 Draft.js raw JSON；卡片数据取 [ArticleCards] 的缓存，
     * 预取到位后调用方再调一次即可重渲染（保持阅读位置由调用方处理）。
     */
    fun render(rawContent: String?) {
        payloadJson = buildPayload(rawContent)
        if (pageReady) evaluateRender()
    }

    private fun evaluateRender() {
        try {
            webView.evaluateJavascript("window.__ccwRender && window.__ccwRender();", null)
        } catch (e: Exception) {
            Log.e(TAG, "触发 JS 渲染失败", e)
        }
    }

    /** 内容高度回传：按 CSS 像素（= dp）换算成控件高度，让 WebView 与内容等高 */
    private fun applyContentHeight(heightDp: Int) {
        if (heightDp <= 0) return
        val density = webView.resources.displayMetrics.density
        val padding = webView.paddingTop + webView.paddingBottom
        val target = (heightDp * density).toInt() + padding
        if (target == appliedHeightPx) return
        appliedHeightPx = target
        val params = webView.layoutParams ?: return
        if (params.height != target) {
            params.height = target
            webView.layoutParams = params
        }
    }

    /** 释放：销毁 WebView，避免持有 Activity 造成泄漏 */
    fun destroy() {
        try {
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "WebView 释放异常（已忽略）", e)
        }
    }

    /** 拦截 WebView 内一切导航：链接一律走原生路由（站内页 / 外部浏览器） */
    private fun interceptNavigation(url: String?): Boolean {
        if (url.isNullOrBlank() || url == "about:blank") return true
        if (url.startsWith("http://") || url.startsWith("https://")) {
            webView.post { SiteLinkRouter.openOrBrowser(activity, url) }
        }
        return true
    }

    // ===================== 数据组装 =====================

    private fun buildPayload(rawContent: String?): String {
        val root = JsonObject()
        root.addProperty("content", rawContent.orEmpty())

        val cards = JsonObject()
        DraftArticleRenderer.collectCards(rawContent).forEach { ref ->
            val info = ArticleCards.cached(ref.kind, ref.oid)
            val item = JsonObject()
            item.addProperty("type", ref.type)
            item.addProperty("label", ref.label)
            if (info != null) {
                item.addProperty("title", info.title)
                item.addProperty("cover", info.cover)
                item.addProperty("author", info.author)
                item.addProperty("avatar", info.avatar)
                item.addProperty("bio", info.bio)
                item.addProperty("views", info.views)
                item.addProperty("likes", info.likes)
                item.addProperty("comments", info.comments)
                item.addProperty("creationCount", info.creationCount)
                item.addProperty("followerCount", info.followerCount)
                item.addProperty("likeCount", info.likeCount)
            }
            // 用户卡片上的关注按钮与列表卡片保持同一套状态（已关注 / 已互粉都算已关注）
            val followStatus = FollowManager.cachedStatus(ref.oid)
            item.addProperty(
                "followed",
                followStatus == FollowManager.FOLLOWED || followStatus == FollowManager.BOTH_FOLLOWED
            )
            cards.add("${ref.kind}:${ref.oid}", item)
        }
        root.add("cards", cards)

        root.add("icons", buildIcons())

        val theme = JsonObject()
        theme.addProperty("fg", colorHex(R.color.text_primary))
        theme.addProperty("fg2", colorHex(R.color.text_secondary))
        theme.addProperty("accent", colorHexValue(ThemeManager.accentColor(activity)))
        theme.addProperty("codeBg", colorHex(R.color.surface_raised))
        theme.addProperty("surface", colorHex(R.color.surface))
        theme.addProperty("line", colorHex(R.color.divider))
        theme.addProperty("fontSize", baseFontCssPx())
        root.add("theme", theme)

        return gson.toJson(root)
    }

    private fun colorHex(colorRes: Int): String =
        colorHexValue(ContextCompat.getColor(activity, colorRes))

    /**
     * 正文卡片用的小图标：直接复用 App 里现有的 vector drawable（与原生卡片同一套），
     * 在这里栅格化成 data URI 交给 WebView，图标改动/换肤不需要再同步一份 SVG 到 HTML。
     */
    private fun buildIcons(): JsonObject {
        val accent = ThemeManager.accentColor(activity)
        val icons = JsonObject()

        fun put(name: String, resId: Int, tint: Int? = null) {
            val uri = iconDataUri(resId, tint)
            if (uri.isNotEmpty()) icons.addProperty(name, uri)
        }

        put("eye", R.drawable.ic_eye)
        put("like", R.drawable.ic_like)
        put("comment", R.drawable.ic_comment)
        // 文字链卡片：与 item_article_link_card 一致，图标用强调色着色
        put("file", R.drawable.ic_file_code, accent)
        put("link", R.drawable.ic_link, accent)
        // 视频卡片的控件图标仍用 HTML 内置 SVG，这里不再下发
        return icons
    }

    /** vector drawable → PNG → base64 data URI（2 倍超采样，13~16 CSS px 显示足够清晰） */
    private fun iconDataUri(resId: Int, tint: Int?): String {
        return try {
            val drawable = ContextCompat.getDrawable(activity, resId) ?: return ""
            if (tint != null) {
                drawable.mutate()
                drawable.setTint(tint)
            }
            val density = activity.resources.displayMetrics.density
            val px = (ICON_DP * density * 2f).toInt().coerceAtLeast(32)
            val bitmap = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, px, px)
            drawable.draw(canvas)
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            "data:image/png;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.w(TAG, "图标转 data URI 失败：$resId", e)
            ""
        }
    }

    private fun colorHexValue(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

    /** 正文字号（sp）→ CSS 像素：WebView 的 CSS px 与 dp 等值，另按系统字体缩放折算 */
    private fun baseFontCssPx(): Int {
        val dm = activity.resources.displayMetrics
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, BASE_TEXT_SP, dm)
        return (px / dm.density).toInt().coerceAtLeast(12)
    }

    // ===================== JS 桥 =====================

    private inner class Bridge {

        @JavascriptInterface
        fun getPayload(): String = payloadJson

        @JavascriptInterface
        fun onContentHeight(height: Int) {
            webView.post { applyContentHeight(height) }
        }

        @JavascriptInterface
        fun openLink(url: String?) {
            val target = url?.trim().orEmpty()
            // 只处理 http(s)：正文里偶发的相对链接/锚点不在这里跳转
            if (!target.startsWith("http://") && !target.startsWith("https://")) return
            webView.post { SiteLinkRouter.openOrBrowser(activity, target) }
        }

        @JavascriptInterface
        fun openImage(url: String?) {
            val target = url?.trim().orEmpty()
            if (target.isEmpty()) return
            webView.post { listener.onOpenImage(target) }
        }

        @JavascriptInterface
        fun openVideo(url: String?, title: String?) {
            val target = url?.trim().orEmpty()
            if (target.isEmpty()) return
            webView.post { listener.onOpenVideo(target, title.orEmpty()) }
        }

        @JavascriptInterface
        fun openCard(kind: String?, oid: String?) {
            val k = kind?.trim().orEmpty()
            val o = oid?.trim().orEmpty()
            if (k.isEmpty() || o.isEmpty()) return
            webView.post { listener.onOpenCard(k, o) }
        }
    }
}
