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
import com.samable.ccw_mobile.utils.FollowManager
import com.samable.ccw_mobile.utils.ThemeManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/**
 * 文章编辑页正文的 WebView 编辑器（设置「文章 > webview 渲染内容」开启时启用）。
 *
 * 设计要点：
 * - **渲染同源**：正文 HTML 由 assets/article/editor.html 生成，样式表与详情页正文共用
 *   article.css，所以编辑时看到的效果就是详情页正文的效果（标题层级、引用、列表、
 *   图片、作品/用户卡片一套 CSS）。
 * - **数据同源**：正文的唯一样仍是编辑页的 Markdown 文本（[ArticleEditActivity]
 *   里的 etContent）。WebView 只负责显示与输入：输入时把 DOM 序列化回 Markdown 交给原生，
 *   原生再写回 etContent，自动保存 / 字数统计 / 发布校验全部沿用原有逻辑。
 * - WebView 自身不滚动：内容高度由 JS 回传后撑开控件，滚动交给外层 ScrollView；
 *   光标位置也回传原生，由外层把光标滚进可视区。
 */
@SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
class ArticleEditorWebView(
    private val activity: Activity,
    private val webView: WebView,
    private val listener: Listener
) {

    interface Listener {
        /** WebView 里改动了正文：返回序列化后的 Markdown */
        fun onEditorContentChanged(markdown: String)

        /** 光标所在样式（标题级别 / 粗斜下划线 / 列表 / 引用 / 可撤销重做） */
        fun onEditorStateChanged(state: JSONObject)

        /** 光标纵向位置（CSS px，= dp），供外层把光标滚进可视区 */
        fun onEditorCaret(topDp: Int, bottomDp: Int)

        /** 点了正文里的作品 / 用户卡片占位行 */
        fun onEditorTapCard(line: String)

        /** 点了正文里的图片块（传入 `![](url)` 行） */
        fun onEditorTapImage(line: String)

        /** 点了正文里的独立链接行（传入链接在 Markdown 里的字符偏移） */
        fun onEditorTapLink(offset: Int)

        /** 页面就绪（此时可以安全下发内容） */
        fun onEditorReady()
    }

    companion object {
        private const val TAG = "ArticleEditorWebView"
        private const val ASSET_URL = "file:///android_asset/article/editor.html"
        private const val BRIDGE_NAME = "AndroidEditorBridge"

        /** 正文字号（sp），与原生正文 / 详情页 WebView 一致 */
        private const val BASE_TEXT_SP = 17f

        /** 卡片图标基准尺寸（dp） */
        private const val ICON_DP = 16f
    }

    private val gson = Gson()

    /** 卡片展示数据来源（编辑页自己的 cardCache，拿不到再退回全局缓存） */
    var cardInfoProvider: ((kind: String, oid: String) -> ArticleCards.Info?)? = null

    @Volatile
    private var payloadJson: String = "{}"

    private var pageReady = false
    private var appliedHeightPx = -1

    /** WebView 可用性：初始化失败时调用方回落原生编辑器 */
    var isAvailable: Boolean = false
        private set

    init {
        isAvailable = try {
            setup()
            true
        } catch (e: Exception) {
            Log.e(TAG, "WebView 编辑器初始化失败，回落到原生编辑器", e)
            false
        }
    }

    private fun setup() {
        webView.setBackgroundColor(Color.TRANSPARENT)
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.overScrollMode = View.OVER_SCROLL_NEVER
        webView.isNestedScrollingEnabled = false
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true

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
            textZoom = 100
            builtInZoomControls = false
            displayZoomControls = false
            // 编辑态：禁用系统手势缩放，避免双击放大干扰光标定位
            setSupportZoom(false)
        }

        webView.addJavascriptInterface(Bridge(), BRIDGE_NAME)

        webView.webChromeClient = object : WebChromeClient() {
            // 正文里不弹窗、不申请权限
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView,
                request: WebResourceRequest
            ): Boolean = true

            @Deprecated("兼容 API 24 前的回调签名")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean = true

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageReady = true
                // 页面就绪后再推一次当前内容（首次 setMarkdown 可能早于 JS 环境准备好）
                evaluate("window.__ccwEditor && window.__ccwEditor.reloadWithFocus(" +
                    "${jsString(currentMarkdown)}, null, null);")
            }
        }

        // 内容高度已撑满、WebView 不滚动：纵向手势让给外层 ScrollView
        webView.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE ->
                    v.parent?.requestDisallowInterceptTouchEvent(false)
            }
            false
        }

        webView.loadUrl(ASSET_URL)
    }

    /** 最近一次下发的 Markdown（页面就绪后重放用） */
    @Volatile
    private var currentMarkdown: String = ""

    /**
     * 把 Markdown 全量渲染到 WebView 里。
     * [focusLine]：渲染后把光标放到该占位行（`[[card:...]]` / `![](url)`）之后；
     * [focusText]：找不到占位行时按文本定位光标。
     */
    fun render(markdown: String, focusLine: String? = null, focusText: String? = null) {
        currentMarkdown = markdown
        payloadJson = buildPayload(markdown)
        if (!pageReady) return
        val line = focusLine?.let { jsString(it) } ?: "null"
        val text = focusText?.let { jsString(it) } ?: "null"
        evaluate("window.__ccwEditor && window.__ccwEditor.setContent(${jsString(markdown)}, $line, $text);")
    }

    /** 卡片数据补全后重渲染（滚动位置由调用方保持） */
    fun refreshPayload(markdown: String) {
        currentMarkdown = markdown
        payloadJson = buildPayload(markdown)
        if (!pageReady) return
        evaluate("window.__ccwEditor && window.__ccwEditor.refreshPayload();")
    }

    /** 工具栏命令：bold / italic / underline / h1..h6 / p / ul / ol / quote / undo / redo */
    fun command(name: String) {
        if (!pageReady) return
        // 点工具栏会让 WebView 失焦：先拿回输入焦点，execCommand 才会落在编辑区
        webView.requestFocus()
        evaluate("window.__ccwEditor && window.__ccwEditor.cmd(${jsString(name)});")
    }

    fun focus() {
        if (!pageReady) return
        evaluate("window.__ccwEditor && window.__ccwEditor.focus();")
    }

    private fun evaluate(script: String) {
        try {
            webView.evaluateJavascript(script, null)
        } catch (e: Exception) {
            Log.e(TAG, "执行 JS 失败：$script", e)
        }
    }

    /** 内容高度回传：CSS px（= dp）换算成控件高度，让 WebView 与内容等高 */
    private fun applyContentHeight(heightDp: Int) {
        if (heightDp <= 0) return
        val density = webView.resources.displayMetrics.density
        val padding = webView.paddingTop + webView.paddingBottom
        val minH = (MIN_HEIGHT_DP * density).toInt()
        val target = ((heightDp * density).toInt() + padding).coerceAtLeast(minH)
        if (target == appliedHeightPx) return
        appliedHeightPx = target
        val params = webView.layoutParams ?: return
        if (params.height != target) {
            params.height = target
            webView.layoutParams = params
        }
    }

    fun destroy() {
        try {
            webView.removeJavascriptInterface(BRIDGE_NAME)
            webView.stopLoading()
            webView.loadUrl("about:blank")
            webView.destroy()
        } catch (e: Exception) {
            Log.w(TAG, "WebView 编辑器释放异常（已忽略）", e)
        }
    }

    // ===================== 数据组装 =====================

    private fun buildPayload(markdown: String): String {
        val root = JsonObject()
        root.addProperty("content", markdown)

        // 卡片：以 markdown 里出现的占位行为准，数据优先取编辑页缓存
        val cards = JsonObject()
        markdown.split("\n").forEach { line ->
            val ref = ArticleCards.parsePlaceholder(line) ?: return@forEach
            val info = cardInfoProvider?.invoke(ref.kind, ref.oid) ?: ArticleCards.cached(ref.kind, ref.oid)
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
            val status = FollowManager.cachedStatus(ref.oid)
            item.addProperty(
                "followed",
                status == FollowManager.FOLLOWED || status == FollowManager.BOTH_FOLLOWED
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

    private fun colorHexValue(color: Int): String = String.format("#%06X", 0xFFFFFF and color)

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
        put("file", R.drawable.ic_file_code, accent)
        put("link", R.drawable.ic_link, accent)
        return icons
    }

    /** vector drawable → PNG → base64 data URI（2 倍超采样） */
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

    private fun baseFontCssPx(): Int {
        val dm = activity.resources.displayMetrics
        val px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, BASE_TEXT_SP, dm)
        return (px / dm.density).toInt().coerceAtLeast(12)
    }

    private fun jsString(value: String): String = gson.toJson(value)

    // ===================== JS 桥 =====================

    private inner class Bridge {

        @JavascriptInterface
        fun getPayload(): String = payloadJson

        @JavascriptInterface
        fun onContentHeight(height: Int) {
            webView.post { applyContentHeight(height) }
        }

        @JavascriptInterface
        fun onCaret(top: Int, bottom: Int) {
            webView.post { listener.onEditorCaret(top, bottom) }
        }

        @JavascriptInterface
        fun onContentChanged(markdown: String?) {
            val md = markdown.orEmpty()
            webView.post { listener.onEditorContentChanged(md) }
        }

        @JavascriptInterface
        fun onEditorState(state: String?) {
            val json = state?.trim().orEmpty()
            if (json.isEmpty()) return
            val parsed = runCatching { JSONObject(json) }.getOrNull() ?: return
            webView.post { listener.onEditorStateChanged(parsed) }
        }

        @JavascriptInterface
        fun onTapCard(line: String?) {
            val target = line?.trim().orEmpty()
            if (target.isEmpty()) return
            webView.post { listener.onEditorTapCard(target) }
        }

        @JavascriptInterface
        fun onTapImage(line: String?) {
            val target = line?.trim().orEmpty()
            if (target.isEmpty()) return
            webView.post { listener.onEditorTapImage(target) }
        }

        @JavascriptInterface
        fun onTapLink(url: String?, offset: Int) {
            if (offset < 0) return
            webView.post { listener.onEditorTapLink(offset) }
        }

        @JavascriptInterface
        fun onEditorReady() {
            webView.post { listener.onEditorReady() }
        }
    }
}

/** 编辑区最小高度（dp）：空文档时也要有足够的点按区域 */
private const val MIN_HEIGHT_DP = 300f
