package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextUtils
import android.text.style.ClickableSpan
import android.text.style.ReplacementSpan
import android.text.style.URLSpan
import android.net.Uri
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.gson.JsonParser
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.HtmlInfo
import com.samable.ccw_mobile.ui.article.ArticlePageParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 评论区站内链接卡片：自动识别评论内容里的
 * - https://www.ccw.site/detail/{oid}   → 作品
 * - https://learn.ccw.site/article/{oid} → 文章
 * - https://learn.ccw.site/article/{slug}/{oid} → 文章
 * - https://www.ccw.site/student/{oid}   → 用户
 * 并把链接文本替换为一张高 32dp 的通栏卡片（图标 + 类型 + 分隔线 + 名称，超长省略号截断）。
 * 点击卡片经 [SiteLinkRouter] 跳对应原生页；其它链接不做处理。
 *
 * 卡片为绘制型 [LinkCardSpan]（同 [com.samable.ccw_mobile.utils.MarkdownRenderer] 的视频卡片方案）；
 * 名称/标题/昵称按 oid 异步请求详情接口，带进程内缓存，加载完成原地重绘。
 */
object LinkCards {

    /** 卡片类型：label 为左侧类型文案（LINK 为站外/普通链接，仅用于手动构造卡片） */
    enum class Kind(val label: String) {
        CREATION("作品"),
        ARTICLE("文章"),
        USER("用户"),
        LINK("链接")
    }

    class Match(val kind: Kind, val oid: String)

    /** 识别站内卡片链接；非 http(s)/非 ccw.site/未命中规则返回 null */
    fun resolve(url: String?): Match? {
        if (url.isNullOrBlank()) return null
        val uri = try {
            Uri.parse(url)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        val segments = uri.pathSegments.orEmpty().filter { it.isNotBlank() }
        val first = segments.firstOrNull().orEmpty()
        val second = segments.getOrNull(1).orEmpty()
        val articleOid = if (first == "article" && segments.size >= 3) {
            segments.last()
        } else {
            second
        }

        return when {
            host == "www.ccw.site" && first == "detail" && second.isNotBlank() -> Match(Kind.CREATION, second)
            host == "www.ccw.site" && first == "student" && second.isNotBlank() -> Match(Kind.USER, second)
            host == "learn.ccw.site" && first == "article" && articleOid.isNotBlank() -> Match(Kind.ARTICLE, articleOid)
            else -> null
        }
    }

    // 纯文本 URL（markdown 裸链接）：吃到空白/占位符为止，再截掉句尾标点
    private val BARE_URL_REGEX = Regex("https?://[^\\s\uFFFC]+")
    private val TRAILING_PUNCT = ".,;:!?\u3001\u3002\uFF01\uFF1F\uFF09\u3011\u300B\"'"

    /** 抓取 learn.ccw.site 文章页面用的 UA（与 ArticleDetailActivity 一致） */
    private const val UA =
        "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

    /**
     * 在渲染结果上做卡片替换：markdown 链接（URLSpan，整段文本替换）与裸 URL（仅替换 URL 文本，
     * 代码块内除外）。命中区间从后往前替换，避免偏移失效。
     *
     * [cardifyStandalone] 为 true 时（文章正文），**独占一整行**的链接无论是否站内都渲染成
     * 通栏链接卡片——与文章编辑页的实时预览保持同一观感；行内混排链接仍是普通文字链接。
     * 评论场景保持默认 false，不改变既有行为。
     */
    fun apply(builder: SpannableStringBuilder, tv: TextView, cardifyStandalone: Boolean = false) {
        val hits = mutableListOf<Hit>()
        // 已被步骤 1 摘除 URLSpan 的区间：裸 URL 扫描需跳过，避免同一段文本重复替换
        val consumed = mutableListOf<Pair<Int, Int>>()

        // 1) markdown 链接：命中即摘除 URLSpan（剩下的普通链接仍走原有 replaceLinks 流程）
        for (span in builder.getSpans(0, builder.length, URLSpan::class.java).toList()) {
            val start = builder.getSpanStart(span)
            val end = builder.getSpanEnd(span)
            if (start < 0 || end <= start) continue
            val url = span.url ?: continue
            val match = resolve(url)
            val standalone = cardifyStandalone && isWholeLine(builder, start, end)
            if (match == null && !standalone) continue
            builder.removeSpan(span)
            hits.add(Hit(start, end, url, builder.substring(start, end)))
            consumed.add(start to end)
        }

        // 2) 裸 URL：跳过代码块、链接 span 覆盖范围与已消费区间
        for (m in BARE_URL_REGEX.findAll(builder)) {
            val raw = m.value
            val url = trimTrailing(raw)
            val match = resolve(url)
            val standalone = cardifyStandalone && isWholeLine(builder, m.range.first, m.range.first + url.length)
            if (match == null && !standalone) continue
            val end = m.range.first + url.length
            if (consumed.any { m.range.first < it.second && end > it.first }) continue
            // markdown 链接语法 [文本](url) 在评论等场景按原文显示，URL 不做卡片替换
            // （这类 URL 前面紧邻 "]("，与真正的裸链接区分）
            if (m.range.first >= 2 && builder.substring(m.range.first - 2, m.range.first) == "](") continue
            val codeOverlap = builder.getSpans(m.range.first, end, MarkdownRenderer.CodeBlockSpan::class.java).isNotEmpty()
            val linkOverlap = builder.getSpans(m.range.first, end, URLSpan::class.java).isNotEmpty()
            if (codeOverlap || linkOverlap) continue
            hits.add(Hit(m.range.first, end, url, null))
        }

        val widthProvider = contentWidthProvider(tv)
        for (hit in hits.sortedByDescending { it.start }) {
            val match = resolve(hit.url)
            replaceWithCard(builder, tv, hit, match, widthProvider)
        }
    }

    /**
     * 评论区专用链接处理（纯文本 URL）：
     * - 站内支持的链接（作品/文章/用户），只要被 [htmlInfo]（评论 ext.htmlInfo）收录，
     *   无论位于评论开头还是中间都替换为链接卡片，名称通过详情接口获取；
     * - 没有 ext.htmlInfo 时，[allowCards] 为 true（主评论）且链接位于评论**开头**（前面只有空白），
     *   同样替换为卡片；
     * - 其余链接 → 保留原文本，仅加链接色下划线，点击按 [SiteLinkRouter] 路由。
     */
    fun applyComment(
        builder: SpannableStringBuilder,
        tv: TextView,
        allowCards: Boolean,
        htmlInfo: Map<String, HtmlInfo>?
    ) {
        val hits = mutableListOf<Hit>()
        for (m in BARE_URL_REGEX.findAll(builder)) {
            val url = trimTrailing(m.value)
            if (url.isEmpty()) continue
            // 评论不解析 markdown 链接语法，[文本](url) 按原文显示，URL 不做链接/卡片处理
            if (m.range.first >= 2 && builder.substring(m.range.first - 2, m.range.first) == "](") continue
            val start = m.range.first
            val end = start + url.length
            if (builder.getSpans(start, end, MarkdownRenderer.CodeBlockSpan::class.java).isNotEmpty()) continue
            if (builder.getSpans(start, end, URLSpan::class.java).isNotEmpty()) continue
            hits.add(Hit(start, end, url, null))
        }
        val widthProvider = contentWidthProvider(tv)
        for (hit in hits.sortedByDescending { it.start }) {
            val match = resolve(hit.url)
            val inHtmlInfo = htmlInfo?.containsKey(hit.url) == true
            val atCommentStart = hit.start == 0 || builder.substring(0, hit.start).isBlank()
            // 卡片仅用于评论区：站内支持的链接且（被 ext.htmlInfo 收录 或 主评论开头）→ 卡片化；
            // 名称仍通过详情接口获取（文章名/作品名/用户名），不使用 htmlInfo.title
            if (match != null && (inHtmlInfo || (allowCards && atCommentStart))) {
                replaceWithCard(builder, tv, hit, match, widthProvider)
            } else {
                builder.setSpan(CommentLinkSpan(hit.url), hit.start, hit.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
    }

    private data class Hit(val start: Int, val end: Int, val url: String, val anchorText: String?)

    /** 把命中区间替换为链接卡片（前后补换行使其独占一行，避免内联溢出） */
    private fun replaceWithCard(
        builder: SpannableStringBuilder,
        tv: TextView,
        hit: Hit,
        match: Match?,
        widthProvider: () -> Int,
        initialTitle: String? = null,
        fetchRemote: Boolean = true
    ) {
        // 卡片独占一行：前后若无换行则补 \n，避免卡片跟在正文右侧溢出（ReplacementSpan 内联时不自动换行）
        val needLeadingNL = hit.start > 0 && builder[hit.start - 1] != '\n'
        val needTrailingNL = hit.end < builder.length && builder[hit.end] != '\n'
        val card = SpannableStringBuilder()
        var pos = 0
        if (needLeadingNL) { card.append('\n'); pos = 1 }
        card.append("\uFFFC")
        val kind = match?.kind ?: Kind.LINK
        val span = LinkCardSpan(
            tv.context, kind, hit.url, hit.url,
            initialTitle?.takeIf { it.isNotBlank() } ?: hit.anchorText,
            tv.paint.textSize, widthProvider
        )
        card.setSpan(span, pos, pos + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        card.setSpan(CardClickSpan(hit.url), pos, pos + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (needTrailingNL) card.append('\n')
        builder.replace(hit.start, hit.end, card)
        // 通用链接没有详情接口，标题保持链接文本/URL 本身，不发请求
        if (fetchRemote && match != null) fetchTitle(match, span, tv)
    }

    /** 评论普通链接：保留链接色 + 下划线外观，点击打开（站内路由，站外系统浏览器） */
    private class CommentLinkSpan(private val url: String) : ClickableSpan() {
        override fun onClick(widget: View) {
            SiteLinkRouter.openOrBrowser(widget.context, url)
        }
    }

    /** [start, end) 是否独占一整行（两侧都是行边界） */
    private fun isWholeLine(builder: CharSequence, start: Int, end: Int): Boolean {
        val before = start == 0 || builder[start - 1] == '\n'
        val after = end >= builder.length || builder[end] == '\n'
        return before && after
    }

    /** 截掉 URL 尾部标点；右括号仅在无对应左括号时视为正文标点 */
    private fun trimTrailing(url: String): String {
        var s = url.trimEnd { it in TRAILING_PUNCT || it == ',' || it == '，' || it == '；' || it == '：' }
        while (s.endsWith(")") && s.count { it == '(' } < s.count { it == ')' }) {
            s = s.dropLast(1)
        }
        return s
    }

    /** 优先取 Layout 实宽，布局未完成时退化为去 padding 宽 / 300dp（同 MarkdownRenderer） */
    private fun contentWidthProvider(tv: TextView): () -> Int = {
        val layoutWidth = tv.layout?.width ?: 0
        if (layoutWidth > 0) layoutWidth
        else {
            val w = tv.width - tv.paddingLeft - tv.paddingRight
            if (w > 0) w else (300 * tv.resources.displayMetrics.density).toInt()
        }
    }

    private class CardClickSpan(private val url: String) : ClickableSpan() {
        override fun onClick(widget: View) {
            SiteLinkRouter.openOrBrowser(widget.context, url)
        }
    }

    // ===================== 标题/昵称异步获取 =====================

    private val titleCache = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .build()

    /** 命中缓存立即填入；否则后台请求详情接口，完成后主线程回填并重绘 */
    private fun fetchTitle(match: Match, span: LinkCardSpan, tv: TextView) {
        // 通用链接（Kind.LINK）没有详情接口，标题保持构造时传入的链接文本
        if (match.kind == Kind.LINK) return
        val key = "${match.kind.name}:${match.oid}"
        titleCache[key]?.let {
            span.title = it
            tv.invalidate()
            return
        }
        if (!inFlight.add(key)) return
        thread {
            val name = runCatching { requestTitle(match.kind, match.oid, tv.context) }.getOrNull()
            if (name != null) titleCache[key] = name
            inFlight.remove(key)
            mainHandler.post {
                span.title = name ?: match.oid // 请求失败回退显示 oid
                tv.invalidate()
            }
        }
    }

    private fun requestTitle(kind: Kind, oid: String, context: Context): String? = when (kind) {
        Kind.CREATION -> requestCreationTitle(oid)
        // 文章链接参数可能是 oid 也可能是 slug（uuid），两者都要兜
        Kind.ARTICLE -> requestArticleTitle(oid)
        Kind.USER -> requestUserTitle(oid, context)
        Kind.LINK -> null
    }

    private fun postJson(url: String, body: String, context: Context?): Request {
        val builder = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
        context?.let { CookieManager.getToken(it) }?.let { builder.addHeader("Cookie", "token=$it") }
        return builder.build()
    }

    private fun requestCreationTitle(oid: String): String? {
        val request = postJson(
            "https://community-web.ccw.site/creation/detail",
            """{"oid": "$oid", "accessKey": ""}""", null
        )
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string() ?: return null
            val payload = JsonParser.parseString(body).asJsonObject.getAsJsonObject("body") ?: return null
            return payload.get("title")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
    }

    /**
     * 文章标题：post/search 的 oids 只认 24 位 oid；链接参数是 slug（uuid）时查不到，
     * 此时与文章详情页同策略——把参数当 slug 请求 learn 页面 HTML，从内嵌的文章对象解析标题。
     */
    private fun requestArticleTitle(param: String): String? {
        val request = postJson(
            "https://community-web.ccw.site/post/search?sortType=DESC",
            """{"oids": ["$param"]}""", null
        )
        client.newCall(request).execute().use { response ->
            if (response.isSuccessful) {
                val body = response.body?.string()
                if (body != null) {
                    val payload = runCatching {
                        JsonParser.parseString(body).asJsonObject.getAsJsonObject("body")
                    }.getOrNull()
                    // post/search 返回列表，取第一条（oids 精确查询单篇）
                    val title = payload?.getAsJsonArray("data")?.firstOrNull()
                        ?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("title")?.takeIf { it.isJsonPrimitive }?.asString
                    if (!title.isNullOrBlank()) return title
                }
            }
        }
        return fetchArticleTitleFromPage(param)
    }

    /** 把参数当 slug 抓 learn.ccw.site/article/{slug} 页面，解析文章标题；失败返回 null */
    private fun fetchArticleTitleFromPage(slug: String): String? {
        val encoded = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
        val request = Request.Builder()
            .url("https://learn.ccw.site/article/$encoded")
            .header("User-Agent", UA)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val html = response.body?.string() ?: return null
            val article = ArticlePageParser.extractArticle(html) ?: return null
            return article.get("title")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
    }

    private fun requestUserTitle(oid: String, context: Context): String? {
        val request = postJson("https://community-web.ccw.site/students/profile", """{"studentOid": "$oid"}""", context)
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body?.string() ?: return null
            val payload = JsonParser.parseString(body).asJsonObject.getAsJsonObject("body") ?: return null
            return payload.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.takeIf { it.isNotBlank() }
        }
    }

    // ===================== 卡片绘制 =====================

    /**
     * 高 32dp 的通栏圆角卡片：左侧类型图标 + 类型文案，竖向分隔线，右侧名称（超长省略号截断）。
     * 文字大小取所在评论 TextView 的实际字号（px，已含系统字体缩放），与作者昵称一致；
     * 名称加粗，同昵称字重。渲染不等网络：评论先整体显示，名称先用 oid/链接文本顶位，
     * 详情请求返回后原地重绘（尺寸固定，无需重新布局）。
     */
    class LinkCardSpan(
        context: Context,
        private val kind: Kind,
        private val oid: String,
        private val url: String,
        /** markdown 链接文本可作为名称的初始值（一般为对方粘贴的名称），裸 URL 用 oid 顶位 */
        initialTitle: String?,
        /** 所在评论 TextView 的实际字号（px），卡片文字与其保持一致 */
        baseTextSize: Float,
        private val contentWidthProvider: () -> Int
    ) : ReplacementSpan() {

        var title: String = initialTitle?.takeIf { it.isNotBlank() } ?: oid

        /** 卡片目标链接（编辑页点击跳转用） */
        val linkUrl: String get() = url

        private val density = context.resources.displayMetrics.density
        private val cardHeight = (32 * density).toInt()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.surface_raised)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.divider)
            style = Paint.Style.STROKE
            strokeWidth = density
        }
        private val separatorPaint = Paint().apply {
            color = ContextCompat.getColor(context, R.color.divider)
        }
        private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.text_secondary)
            textSize = baseTextSize
        }
        private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.text_primary)
            textSize = baseTextSize
            isFakeBoldText = true // 与作者昵称同为加粗
        }
        private val radius = 8 * density
        private val padH = 12 * density
        private val iconSize = (16 * density).toInt()
        private val iconGap = 6 * density
        private val dividerGap = 8 * density

        private val icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_file_code)?.mutate()
        private val accentColor = run {
            val value = android.util.TypedValue()
            context.theme.resolveAttribute(R.attr.accentColor, value, true)
            value.data
        }

        /** 卡片名称左侧固定区域宽度（内边距 + 图标 + 类型文案 + 分隔线） */
        private fun leadingWidth(): Float {
            var w = padH
            if (icon != null) w += iconSize + iconGap
            w += labelPaint.measureText(kind.label) + dividerGap + dividerGap
            return w
        }

        /** 卡片宽度随内容弹性变化，最大不超过行宽 */
        private fun cardWidth(maxWidth: Int): Int {
            val desired = leadingWidth() + titlePaint.measureText(title) + padH
            return desired.toInt().coerceAtMost(maxWidth).coerceAtLeast(
                leadingWidth().toInt().coerceAtMost(maxWidth)
            ).coerceAtLeast(1)
        }

        override fun getSize(
            paint: Paint, text: CharSequence, start: Int, end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            fm?.let {
                it.ascent = -cardHeight
                it.descent = (2 * density).toInt() // 行底留一点呼吸空隙
                it.top = it.ascent
                it.bottom = it.descent
            }
            return cardWidth(contentWidthProvider().coerceAtLeast(1))
        }

        override fun draw(
            canvas: Canvas, text: CharSequence, start: Int, end: Int,
            x: Float, top: Int, baseline: Int, bottom: Int, paint: Paint
        ) {
            val available = contentWidthProvider().coerceAtLeast(1)
            val width = cardWidth(available).coerceAtMost((available - x).toInt().coerceAtLeast(1))
            val rect = RectF(x, top.toFloat(), x + width, (top + cardHeight).toFloat())
            val path = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
            canvas.drawPath(path, bgPaint)
            canvas.drawPath(path, borderPaint)

            val cy = rect.centerY()
            // 类型图标 + 类型文案
            var cursor = rect.left + padH
            icon?.let {
                it.setTint(accentColor)
                it.setBounds(cursor.toInt(), (cy - iconSize / 2f).toInt(), cursor.toInt() + iconSize, (cy + iconSize / 2f).toInt())
                it.draw(canvas)
                cursor += iconSize + iconGap
            }
            val labelBaseline = cy - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(kind.label, cursor, labelBaseline, labelPaint)
            cursor += labelPaint.measureText(kind.label) + dividerGap

            // 竖向分隔线
            val dividerHalf = 8 * density
            canvas.drawLine(
                cursor, cy - dividerHalf, cursor, cy + dividerHalf, separatorPaint
            )
            cursor += dividerGap

            // 名称/标题：剩余宽度内省略号截断
            val maxTextWidth = rect.right - padH - cursor
            if (maxTextWidth > 0) {
                val ellipsized = TextUtils.ellipsize(title, titlePaint, maxTextWidth, TextUtils.TruncateAt.END)
                val titleBaseline = cy - (titlePaint.descent() + titlePaint.ascent()) / 2f
                canvas.drawText(ellipsized.toString(), cursor, titleBaseline, titlePaint)
            }
        }
    }
}
