package com.samable.ccw_mobile.utils

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Html
import android.text.Layout
import android.text.Spannable
import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.Selection
import android.text.StaticLayout
import android.text.TextUtils
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.util.Log
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ImageSpan
import android.text.style.LeadingMarginSpan
import android.text.style.LineBackgroundSpan
import android.text.style.LineHeightSpan
import android.text.style.QuoteSpan
import android.text.style.ReplacementSpan
import android.text.style.RelativeSizeSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.withClip
import com.google.gson.JsonParser
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.DownsampleStrategy
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.HtmlInfo
import com.samable.ccw_mobile.ui.article.ArticleCardSpan
import com.samable.ccw_mobile.ui.article.ArticleCards
import java.lang.ref.WeakReference
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object MarkdownRenderer {
    fun render(
        markdown: String,
        targetTv: TextView,
        onImageClick: ((String) -> Unit)? = null,
        onLinkClick: ((String) -> Unit)? = null,
        linkCards: Boolean = false,
        linkFilter: ((String) -> Boolean)? = null
    ): Spanned =
        renderHtml(markdownToHtml(markdown), targetTv, onImageClick = onImageClick, onLinkClick = onLinkClick, linkCards = linkCards, linkFilter = linkFilter)

    /**
     * 评论区/留言板专用渲染：**只有 markdown 图片语法** `![alt](url)` 会被渲染成图片，
     * 其余标记（`*`、`_`、`` ` ``、`#`、`>`、`[文本](链接)` 等）一律按原文显示。
     *
     * 原因：站内表情写作「(分类名_表情名)」，两个下划线会被通用 markdown 的 `_斜体_`
     * 规则吃掉。评论场景不走完整 markdown 转换，从根上避免这类误渲染。
     * 换行保留；纯文本中的 URL 仍可被 [LinkCards] 识别为站内卡片。
     */
    fun renderComment(
        markdown: String,
        targetTv: TextView,
        onImageClick: ((String) -> Unit)? = null,
        linkCards: Boolean = false,
        htmlInfo: Map<String, HtmlInfo>? = null
    ): Spanned = renderHtml(
        commentMarkdownToHtml(markdown),
        targetTv,
        clickable = false,
        onImageClick = onImageClick,
        linkCards = linkCards,
        commentLinks = true,
        htmlInfo = htmlInfo
    )

    /** markdown 图片：`![alt](url)`（url 不含空白与括号，与 [markdownToHtml] 一致） */
    private val MD_IMAGE_REGEX = Regex("!\\[([^\\[\\]]*)]\\(([^()\\s]+)\\)")

    /**
     * 评论用的极简转换：只摘出图片语法生成 `<img>`，其余原始文本做 HTML 转义后原样输出，
     * 换行转 `<br/>`。转义后 `*`、`_`、`<`、`&` 等都不会被 HTML 解析成格式。
     */
    private fun commentMarkdownToHtml(text: String): String {
        val sb = StringBuilder()
        var last = 0
        for (m in MD_IMAGE_REGEX.findAll(text)) {
            sb.append(escapeCommentText(text.substring(last, m.range.first)))
            sb.append("<img src=\"").append(escapeCommentAttr(m.groupValues[2]))
                .append("\" alt=\"").append(escapeCommentAttr(m.groupValues[1])).append("\"/>")
            last = m.range.last + 1
        }
        sb.append(escapeCommentText(text.substring(last)))
        return sb.toString()
    }

    /** 正文文本转义（并保留换行） */
    private fun escapeCommentText(text: String): String = text
        .replace("\r\n", "\n")
        .replace("\r", "\n")
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("\n", "<br/>")

    /** 属性值转义（img 的 src / alt） */
    private fun escapeCommentAttr(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("\r", "")
        .replace("\n", "")

    /**
     * @param clickable 是否保留链接可点击（传 onLinkClick 时自动视为 true）
     * @param onImageClick 图片点击回调（为 null 时图片不可点）
     * @param onLinkClick 链接点击回调：传入后由调用方接管链接行为（如站内跳转/站外浏览器），
     *                    为 null 时保持 Html 默认的 URLSpan（由系统打开浏览器）
     * @param onVideoClick 视频卡片点击回调（正文里的 ccwvideo 标签，如站内 mp4 / B 站播放器页），
     *                     参数为视频 URL、卡片标题文案与「卡片绘制区域提供器」（正文 TextView 坐标）：
     *                     提供器每次取值为卡片当前绘制区域，正文重排后跟随；卡片 span 被重渲染
     *                     替换后返回 null，供原地内嵌播放的浮层定位与自动关闭
     * @param onCardClick 作品/用户卡片点击回调（参数为 kind: "w"/"u" 与 oid）；
     *                    传入后卡片整块可点击跳转（详情页用；编辑器卡片另走坐标反查进入编辑）
     * @param linkCards 是否把站内卡片链接（作品/文章/用户）渲染为通栏卡片（见 [LinkCards]）
     * @param commentLinks 评论区模式：纯文本 URL 统一交给 [LinkCards.applyComment]——仅当 [linkCards]
     *                    为 true（主评论）且命中站内规则时成卡片，其余显示为可点击下划线链接
     * @param standaloneLinkCards 是否把**独占一整行**的链接（任意网址）也渲染成通栏链接卡片，
     *                            与文章编辑页的实时预览保持一致；仅文章正文传 true，评论保持 false
     * @param linkFilter 链接白名单：仅在返回 true 时保留可点击链接，返回 false 的链接退化为纯文本
     *                   （不传则所有链接都按 onLinkClick 处理）
     */
    fun renderHtml(
        html: String,
        targetTv: TextView,
        clickable: Boolean = false,
        onImageClick: ((String) -> Unit)? = null,
        onLinkClick: ((String) -> Unit)? = null,
        onVideoClick: ((String, String, () -> RectF?) -> Unit)? = null,
        onCardClick: ((kind: String, oid: String) -> Unit)? = null,
        linkCards: Boolean = false,
        commentLinks: Boolean = false,
        standaloneLinkCards: Boolean = false,
        htmlInfo: Map<String, HtmlInfo>? = null,
        linkFilter: ((String) -> Boolean)? = null
    ): Spanned {
        val effectiveClickable = clickable || onLinkClick != null
        // 表情数据可能尚未就绪（首次安装）：渲染路径顺手触发预加载，后续渲染即可命中
        EmojiManager.preload(targetTv.context)
        // 代码块：fromHtml 对带 ParagraphStyle 的自定义 span 有段落边界校验，
        // 直接走 TagHandler 会崩溃，所以先把代码块拆出来单独渲染再拼接
        val styled = html
            .replace(Regex("<\\s*pre\\s*>", RegexOption.IGNORE_CASE), "<$CODE_TAG>")
            .replace(Regex("<\\s*/\\s*pre\\s*>", RegexOption.IGNORE_CASE), "</$CODE_TAG>")
        val cleaned = cleanDangerousTags(styled)

        val builder = SpannableStringBuilder()
        val matcher = CODE_BLOCK_REGEX.matcher(cleaned)
        var last = 0
        while (matcher.find()) {
            builder.append(renderPlainHtml(cleaned.substring(last, matcher.start()), targetTv, effectiveClickable, onImageClick, onVideoClick))
            // 代码块与前后段落的间距统一在这里控制：先清掉前面片段多余的换行，
            // 再补一个空行（\n\n），保证上下间距和普通段落之间一致
            while (builder.isNotEmpty() && builder[builder.length - 1] == '\n') builder.delete(builder.length - 1, builder.length)
            builder.append("\n\n")
            builder.append(renderCodeBlock(matcher.group(1) ?: "", targetTv))
            builder.append("\n\n")
            last = matcher.end()
        }
        builder.append(renderPlainHtml(cleaned.substring(last), targetTv, effectiveClickable, onImageClick, onVideoClick))
        // 站内表情：在渲染结果上直接检测「(分类名_表情名)」，命中表情库即替换原文本为行内表情图片
        applyEmojis(builder, targetTv)
        // 站内卡片链接：先于 replaceLinks 摘掉命中规则的 URLSpan，替换为通栏卡片；
        // standaloneLinkCards 时独占一行的普通链接也卡片化（与编辑页实时预览一致）
        if (commentLinks) {
            // 评论区：ext.htmlInfo 收录的链接渲染为卡片；无 ext 时主评论开头的站内链接也成卡片，
            // 其余显示为下划线可点击链接
            LinkCards.applyComment(builder, targetTv, allowCards = linkCards, htmlInfo = htmlInfo)
        } else if (linkCards || standaloneLinkCards) {
            LinkCards.apply(builder, targetTv, cardifyStandalone = standaloneLinkCards)
        }
        if (onLinkClick != null) replaceLinks(builder, onLinkClick, linkFilter)
        // 裸 URL（既非 <a> 也非 markdown 链接）：仅当提供了白名单时，把命中的站内链接变为可点击链接，
        // 其余裸 URL 原样保留为纯文本
        if (onLinkClick != null && linkFilter != null) {
            linkifyBareUrls(builder, onLinkClick, linkFilter)
        }
        // 包含代码块时也要挂自定义 MovementMethod（复制按钮需要接管触摸）
        val hasCodeBlock = builder.getSpans(0, builder.length, CodeBlockSpan::class.java).isNotEmpty()
        if (onImageClick != null || onLinkClick != null || onVideoClick != null || hasCodeBlock || linkCards || commentLinks || standaloneLinkCards) {
            targetTv.movementMethod = TapMovementMethod(onImageClick)
        }
        // 正文表情：长按浮出「分类名_表情名」气泡（触摸监听整体接管，避免抬手时又触发条目点击）
        if (builder.getSpans(0, builder.length, EmojiImageSpan::class.java).isNotEmpty()) {
            targetTv.setOnTouchListener(EmojiNameTouchListener())
        }
        return builder
    }

    /**
     * 把 Html 生成的 URLSpan 换成自定义 ClickableSpan，回调交给调用方处理。
     * [filter] 非空时，未通过白名单校验的链接直接摘除 URLSpan，退化为无样式的纯文本。
     */
    private fun replaceLinks(
        builder: SpannableStringBuilder,
        onClick: (String) -> Unit,
        filter: ((String) -> Boolean)? = null
    ) {
        val spans = builder.getSpans(0, builder.length, URLSpan::class.java)
        for (span in spans) {
            val start = builder.getSpanStart(span)
            val end = builder.getSpanEnd(span)
            val flags = builder.getSpanFlags(span)
            val url = span.url
            builder.removeSpan(span)
            if (filter != null && !filter(url)) continue
            if (start >= 0 && end > start) {
                builder.setSpan(LinkClickSpan(url, onClick), start, end, flags)
            }
        }
    }

    /** 裸 URL 匹配：吃到空白/占位符为止 */
    private val BARE_URL_REGEX = Regex("https?://[^\\s\uFFFC]+")

    /** 裸 URL 尾部常见标点（中文标点一并处理） */
    private const val BARE_URL_TRAILING = ".,;:!?\u3001\u3002\uFF01\uFF1F\uFF09\u3011\u300B\"'\uFF0C\uFF1B\uFF1A\uFF08"

    /**
     * 把正文里命中白名单的裸 URL 变为可点击链接；未命中、代码块内或已被链接 span 覆盖的区间跳过。
     * 仅在调用方提供 [filter] 时使用，保证不影响其它页面「裸 URL 保持纯文本」的既有行为。
     */
    private fun linkifyBareUrls(
        builder: SpannableStringBuilder,
        onClick: (String) -> Unit,
        filter: (String) -> Boolean
    ) {
        val hits = mutableListOf<Triple<Int, Int, String>>()
        for (m in BARE_URL_REGEX.findAll(builder)) {
            var url = m.value.trimEnd { it in BARE_URL_TRAILING }
            // 右括号仅在无对应左括号时视为正文标点
            while (url.endsWith(")") && url.count { it == '(' } < url.count { it == ')' }) {
                url = url.dropLast(1)
            }
            if (url.isEmpty() || !filter(url)) continue
            val start = m.range.first
            val end = start + url.length
            if (builder.getSpans(start, end, CodeBlockSpan::class.java).isNotEmpty()) continue
            if (builder.getSpans(start, end, ClickableSpan::class.java).isNotEmpty()) continue
            if (builder.getSpans(start, end, URLSpan::class.java).isNotEmpty()) continue
            hits.add(Triple(start, end, url))
        }
        for ((start, end, url) in hits) {
            builder.setSpan(LinkClickSpan(url, onClick), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    /**
     * 正文里的「视频卡片 / 作品·用户卡片」标签。两组互斥：
     * - 组 1/2：ccwvideo 的 src / data-title
     * - 组 3：ccwcard 的属性串（kind / oid / label）
     */
    private val MEDIA_TAG_REGEX = Regex(
        "<ccwvideo\\s+src=\"([^\"]*)\"(?:\\s+data-title=\"([^\"]*)\")?\\s*/?>\\s*(?:</ccwvideo>)?" +
            "|<ccwcard\\s+([^>]*?)\\s*/?>\\s*(?:</ccwcard>)?",
        RegexOption.IGNORE_CASE
    )

    /** 渲染非代码块部分：摘出视频 / 卡片标签后逐段走原 fromHtml 逻辑 */
    private fun renderPlainHtml(
        html: String,
        targetTv: TextView,
        clickable: Boolean,
        onImageClick: ((String) -> Unit)?,
        onVideoClick: ((String, String, () -> RectF?) -> Unit)?,
        onCardClick: ((kind: String, oid: String) -> Unit)? = null
    ): Spanned {
        val matcher = MEDIA_TAG_REGEX.toPattern().matcher(html)
        if (!matcher.find()) return renderPlainSegment(html, targetTv, clickable, onImageClick)

        val builder = SpannableStringBuilder()
        var last = 0
        do {
            builder.append(renderPlainSegment(html.substring(last, matcher.start()), targetTv, clickable, onImageClick))
            val cardAttrs = matcher.group(3)
            builder.append(
                if (cardAttrs != null) {
                    renderCardBlock(cardAttrs, targetTv, onCardClick)
                } else {
                    renderVideoBlock(matcher.group(1), matcher.group(2), targetTv, onVideoClick)
                }
            )
            last = matcher.end()
        } while (matcher.find())
        builder.append(renderPlainSegment(html.substring(last), targetTv, clickable, onImageClick))
        return builder
    }

    /**
     * 作品卡片 / 用户卡片：占位字符 + [ArticleCardSpan]（直接复用列表里的
     * `item_work_card` / `item_work_card_large` / `item_user_card` 模板绘制，和编辑器、列表保持
     * 同一套样式）。作品卡片的 type 属性（网页端 projectType）决定用普通卡还是大卡：
     * 舞台 / 教程示例 → 大卡片，最小 / 卡片 → 普通卡片（见 [ArticleCards.isLargeType]）。
     * 卡片数据由调用方在渲染前预取（见 `ArticleCards.prefetch`），拿不到时先用 label 顶一下。
     */
    private fun renderCardBlock(attrs: String?, tv: TextView, onCardClick: ((kind: String, oid: String) -> Unit)?): Spanned {
        val values = parseTagAttributes(attrs.orEmpty())
        val kind = values["kind"].orEmpty()
        val oid = values["oid"].orEmpty()
        if ((kind != "w" && kind != "u") || oid.isEmpty()) return SpannableString("")
        val label = values["label"].orEmpty()
        val type = ArticleCards.normalizeType(kind, values["type"].orEmpty())

        val info = ArticleCards.cached(kind, oid) ?: ArticleCards.Info(kind, oid, title = label)
        if (info.title.isBlank()) info.title = label
        val cardView = ArticleCards.createInlineCard(tv.context, info, type) {
            // 封面/头像异步就绪：卡片不在视图树上，手动重绘
            tv.post { tv.invalidate() }
        }
        val (gapTop, gapBottom) = ArticleCards.cardGaps(tv.context)
        val block = SpannableStringBuilder("\uFFFC")
        block.setSpan(
            ArticleCardSpan(
                ArticleCards.Ref(kind, oid, label, type),
                cardView,
                contentWidthProvider(tv)(),
                gapTop,
                gapBottom,
                contentWidthProvider(tv),
                // 普通作品卡片缩窄；大卡片 / 用户卡片占满整行（普通卡片含最小类型，统一同一套样式）
                if (kind == "w" && !ArticleCards.isLargeType(type)) {
                    ArticleCards.NORMAL_CARD_WIDTH_FRACTION
                } else 1f
            ),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        // 详情页：卡片整行可点击跳转（作品 → 作品详情，用户 → 用户主页）。
        // 卡片行只有这一个占位字符，点击命中的 offset 必然落在它上面。
        if (onCardClick != null) {
            val click = onCardClick
            block.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) = click(kind, oid)
                override fun updateDrawState(ds: TextPaint) {}
            }, 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return block
    }

    /** 解析标签属性串：`kind="w" oid="…" label="…"` */
    private fun parseTagAttributes(attrs: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (match in TAG_ATTR_REGEX.findAll(attrs)) {
            result[match.groupValues[1].lowercase(Locale.ROOT)] = unescapeHtmlAttr(match.groupValues[2])
        }
        return result
    }

    private val TAG_ATTR_REGEX = Regex("([a-zA-Z_][\\w-]*)\\s*=\\s*\"([^\"]*)\"")

    /** <img> 标签匹配（属性串交给 [parseTagAttributes] 解析） */
    private val IMG_TAG_REGEX = Regex("<img\\b([^>]*)>", RegexOption.IGNORE_CASE)

    /**
     * 扫描 HTML 片段里的 <img> 标签，收集 data-image-type（DraftArticleRenderer 从图片实体带出的
     * CCW 编辑器尺寸：LINK 最小 / BRIEF 缩略图 / NORMAL 小尺寸 / FULLSCREEN 大尺寸），
     * 建立 URL → 类型映射。无该属性的 <img>（markdown 图片、评论图片等）不进入映射，保持原渲染规则。
     */
    private fun collectImageTypes(html: String): Map<String, String> {
        if (!html.contains("data-image-type", ignoreCase = true)) return emptyMap()
        val result = HashMap<String, String>()
        for (match in IMG_TAG_REGEX.findAll(html)) {
            val attrs = parseTagAttributes(match.groupValues[1])
            val src = attrs["src"] ?: continue
            val type = attrs["data-image-type"]?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: continue
            result[src] = type
        }
        return result
    }

    /** 渲染一段不含视频标签的普通 HTML（原 fromHtml 逻辑） */
    private fun renderPlainSegment(
        html: String,
        targetTv: TextView,
        clickable: Boolean,
        onImageClick: ((String) -> Unit)?
    ): Spanned {
        if (html.isBlank()) return SpannableString("")
        val imageGetter = createImageGetter(targetTv, collectImageTypes(html))
        val spanned = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY, imageGetter, null)
        } else @Suppress("DEPRECATION") Html.fromHtml(html, imageGetter, null)
        return forceContentColors(if (clickable) spanned else stripLinks(spanned), targetTv.context)
    }

    /** 视频卡片：占位字符 + 绘制型 [VideoCardSpan]（onVideoClick 非空时叠一层可点击 span，回调带上标题与卡片区域提供器） */
    private fun renderVideoBlock(
        srcEscaped: String?,
        titleEscaped: String?,
        tv: TextView,
        onVideoClick: ((String, String, () -> RectF?) -> Unit)?
    ): Spanned {
        val url = unescapeHtmlAttr(srcEscaped.orEmpty())
        if (!url.startsWith("http://") && !url.startsWith("https://")) return SpannableString("")
        val title = unescapeHtmlAttr(titleEscaped.orEmpty())

        val block = SpannableStringBuilder("\uFFFC")
        block.setSpan(
            VideoCardSpan(tv.context, url, title, tv.paint.textSize, contentWidthProvider(tv), tv),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        if (onVideoClick != null) {
            block.setSpan(VideoClickSpan(url, title, onVideoClick), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return block
    }

    /** 还原 escapeAttribute 的转义（&amp; 必须最后替换） */
    private fun unescapeHtmlAttr(value: String): String = value
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")

    // ===================== 视频封面帧（直链视频的首帧海报） =====================

    /** 直链媒体：可抽帧做封面；其余（B 站播放器页等）保持纯黑舞台 */
    private val DIRECT_MEDIA = Regex(
        "https?://[^?#]+\\.(mp4|m3u8|webm|mov|mkv|avi)([?#].*)?$",
        RegexOption.IGNORE_CASE
    )

    private val videoPosterCache = object : LruCache<String, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val videoPosterWaiters = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val posterHandler = Handler(Looper.getMainLooper())

    /** 是否已有缓存的封面帧（只查缓存，不触发抽取） */
    fun cachedVideoPoster(url: String): Bitmap? = videoPosterCache.get(url)

    /** 写入封面帧缓存（内嵌播放起播时从 TextureView 抓真实画面回填，卡片下一次绘制即生效） */
    fun cacheVideoPoster(url: String, bitmap: Bitmap) {
        videoPosterCache.put(url, bitmap)
    }

    /** 单次抽帧：给定数据源打开方式，优先取 1s 处的帧（很多视频首帧是黑场），取不到再退回首帧 */
    private inline fun extractVideoFrame(setUp: (MediaMetadataRetriever) -> Unit): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            setUp(retriever)
            retriever.getFrameAtTime(1_000_000) ?: retriever.getFrameAtTime()
        } catch (t: Throwable) {
            Log.w("VideoPoster", "frame extract error: ${t.message}")
            null
        } finally {
            try { retriever.release() } catch (_: Throwable) {}
        }
    }

    /**
     * 取视频封面帧（参考稿卡片的封面海报位）：直链视频用 [MediaMetadataRetriever] 抽帧，
     * 结果按 URL 缓存；命中缓存同步返回，否则后台线程抽取后主线程回调 [onReady]。
     * (Context, Uri) 与字符串路径两种打开方式互为兜底；失败不缓存，后续卡片/浮层可重试，
     * 且内嵌播放起播时会从 TextureView 抓真实画面回填（HLS 等无法抽帧的流也有封面）。
     */
    fun videoPoster(context: Context, url: String, onReady: (Bitmap?) -> Unit): Bitmap? {
        videoPosterCache.get(url)?.let { return it }
        val firstWaiter: Boolean
        synchronized(videoPosterWaiters) {
            val queue = videoPosterWaiters[url]
            firstWaiter = queue == null
            if (queue == null) videoPosterWaiters[url] = mutableListOf(onReady) else queue.add(onReady)
        }
        if (firstWaiter) {
            thread {
                var bitmap = extractVideoFrame { r -> r.setDataSource(context.applicationContext, Uri.parse(url)) }
                if (bitmap == null) {
                    bitmap = extractVideoFrame { r -> r.setDataSource(url) }
                }
                bitmap?.let { frame ->
                    if (frame.width > 720) {
                        val scaled = Bitmap.createScaledBitmap(
                            frame, 720,
                            (720f * frame.height / frame.width).toInt().coerceAtLeast(1), true
                        )
                        if (scaled != frame) {
                            frame.recycle()
                            bitmap = scaled
                        }
                    }
                }
                if (bitmap != null) {
                    videoPosterCache.put(url, bitmap)
                } else {
                    Log.w("VideoPoster", "no frame extracted: $url")
                }
                val waiters = synchronized(videoPosterWaiters) { videoPosterWaiters.remove(url) }
                posterHandler.post { waiters?.forEach { it(bitmap) } }
            }
        }
        return null
    }

    /** 内容宽度提供器：优先取 Layout 实宽，布局未完成时退化为去 padding 宽 / 300dp */
    private fun contentWidthProvider(tv: TextView): () -> Int = {
        val layoutWidth = tv.layout?.width ?: 0
        if (layoutWidth > 0) layoutWidth
        else {
            val w = tv.width - tv.paddingLeft - tv.paddingRight
            if (w > 0) w else (300 * tv.resources.displayMetrics.density).toInt()
        }
    }

    // ===================== 表格 =====================

    private class TableCellData(val text: Spanned, val align: Layout.Alignment)

    /**
     * 表格：解析 ccwtable 负载（URL 编码的 JSON 网格：{rows:[[html]], aligns:[[align]]}），
     * 渲染为自绘表格 span（表头底色 + 网格线，列宽按各列最长文本加权分配）。
     */
    private fun renderTableBlock(encoded: String?, tv: TextView): Spanned {
        val json = encoded?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }.orEmpty()
        val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull()
        val rows = root?.get("rows")?.takeIf { it.isJsonArray }?.asJsonArray
        if (rows == null || rows.size() == 0) return SpannableString("")
        val aligns = root?.get("aligns")?.takeIf { it.isJsonArray }?.asJsonArray

        val grid = ArrayList<List<TableCellData>>()
        for (r in 0 until rows.size()) {
            val rowArr = rows.get(r).takeIf { it.isJsonArray }?.asJsonArray ?: continue
            val line = ArrayList<TableCellData>()
            for (c in 0 until rowArr.size()) {
                val cellHtml = rowArr.get(c).takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                val align = aligns?.get(r)?.takeIf { it.isJsonArray }?.asJsonArray
                    ?.get(c)?.takeIf { it.isJsonPrimitive }?.asString
                val alignment = when (align?.lowercase(Locale.ROOT)) {
                    "center" -> Layout.Alignment.ALIGN_CENTER
                    "right" -> Layout.Alignment.ALIGN_OPPOSITE
                    else -> Layout.Alignment.ALIGN_NORMAL
                }
                line.add(TableCellData(fromHtmlCompat(cellHtml), alignment))
            }
            grid.add(line)
        }
        if (grid.isEmpty()) return SpannableString("")

        val block = SpannableStringBuilder("\uFFFC")
        block.setSpan(
            TableSpan(tv.context, grid, contentWidthProvider(tv), tv.paint.textSize),
            0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return block
    }

    private fun fromHtmlCompat(html: String): Spanned =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY)
        } else {
            @Suppress("DEPRECATION")
            Html.fromHtml(html)
        }

    /**
     * 渲染代码块：顶部头栏（右侧「复制图标 + 文字」按钮）+ 代码区 + 底部留白。
     * 头栏用一个占位行承载；左右内边距由 [CodePaddingSpan] 提供，底部留白由占位空行的
     * [SpacerSpan] 提供；背景、边框、分隔线、按钮均由 [CodeBlockSpan] 绘制。
     */
    private fun renderCodeBlock(codeHtml: String, targetTv: TextView): Spanned {
        val context = targetTv.context
        val density = context.resources.displayMetrics.density
        val code = Html.fromHtml(codeHtml).toString().trim('\n')

        val block = SpannableStringBuilder()
        // 头栏占位行（承载按钮，行高由 CodeBlockSpan 撑开）
        val headerStart = block.length
        block.append(" ")
        block.append("\n")
        // 代码区
        val codeStart = block.length
        block.append(code)
        val codeEnd = block.length
        block.append("\n")
        // 底部留白占位行
        val spacerStart = block.length
        block.append(" ")
        val spacerEnd = block.length

        val flags = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        // 代码文字样式（仅代码区；头栏/留白行不套等宽与字号，避免影响行高）
        if (codeEnd > codeStart) {
            block.setSpan(TypefaceSpan("monospace"), codeStart, codeEnd, flags)
            block.setSpan(RelativeSizeSpan(0.88f), codeStart, codeEnd, flags)
        }
        // 左右内边距：头栏、代码、留白行一致
        block.setSpan(CodePaddingSpan((14 * density).toInt()), headerStart, spacerEnd, flags)
        // 底部留白
        block.setSpan(SpacerSpan((12 * density).toInt()), spacerStart, spacerEnd, flags)
        block.setSpan(
            CodeBlockSpan(
                context = context,
                code = code,
                headerHeight = (38 * density).toInt(),
                headerGap = (8 * density).toInt(),
                bgColor = ContextCompat.getColor(context, R.color.md_code_bg),
                borderColor = ContextCompat.getColor(context, R.color.divider),
                separatorColor = ContextCompat.getColor(context, R.color.overlay_stroke),
                contentColor = ContextCompat.getColor(context, R.color.text_secondary),
                labelCopy = context.getString(R.string.code_copy),
                labelCopied = context.getString(R.string.code_copied),
                contentWidthProvider = {
                    // 优先取 TextView 当前 Layout 的实际宽度（= 内容区宽度），更精确
                    val lw = targetTv.layout?.width ?: 0
                    if (lw > 0) lw else {
                        val w = targetTv.width - targetTv.compoundPaddingLeft - targetTv.compoundPaddingRight
                        if (w > 0) w else 0
                    }
                }
            ),
            headerStart,
            spacerEnd,
            flags
        )
        return block
    }

    /**
     * 已有的 HTML 标签（`<img src="…">`、`<a href="…">`、`<h1>` 等），markdown 转换前先整段摘出、
     * 转换完再原样还原，避免下面的 markdown 规则改写标签内部。
     */
    private val HTML_TAG_REGEX = Regex("<[a-zA-Z/!][^<>]*>")

    fun markdownToHtml(text: String): String {
        // 站内表情写作「(分类名_表情名)」，其中的下划线会被下面的 `_斜体_` 规则误吃：
        // 一段文本里出现两个及以上表情时，两个表情的下划线会两两配对成斜体，
        // 表情原文被拆散，applyEmojis 就再也匹配不到，表情只能显示成残缺的括号文本。
        // 因此先把表情 token 换成占位符，转换完成后再原样还原。
        val emojiTokens = mutableListOf<String>()
        var html = protectEmojiTokens(text, emojiTokens)
        val urls = mutableListOf<String>()
        html = html.replace(Regex("!\\[([^\\[\\]]*)]\\(([^()\\s]+)\\)")) { m -> urls.add(m.groupValues[2]); "<img src=\"\\u0000IMG${urls.lastIndex}\\u0000\" alt=\"${m.groupValues[1]}\"/>" }
        html = html.replace(Regex("\\[([^\\[\\]]+)]\\(([^()\\s]+)\\)")) { m -> urls.add(m.groupValues[2]); "<a href=\"\\u0000IMG${urls.lastIndex}\\u0000\">${m.groupValues[1]}</a>" }
        // 已有 HTML 标签整段摘出（占位符），不许下面的 markdown 规则改写标签内部：
        // 1) URL 里成对的 `_`（典型：m.ccw.site/user_projects_assets/…）会被 `_斜体_` 规则塞进 <i>，
        //    src 变成非法地址 → 图片加载失败，作品简介 / 操作说明里的图整张显示不出来；
        // 2) 标签内部的换行会被 `\n → <br/>` 规则劈开，标签直接失效。
        val tags = mutableListOf<String>()
        html = HTML_TAG_REGEX.replace(html) { m ->
            tags.add(m.value)
            "\u0002T${tags.lastIndex}\u0002"
        }
        html = html.replace(Regex("```([\\s\\S]*?)```")) { "<pre>${it.groupValues[1].trim()}</pre>" }
        html = html.replace(Regex("(?m)^(#{1,6})\\s+(.+)$")) { "<h${it.groupValues[1].length}>${it.groupValues[2]}</h${it.groupValues[1].length}>" }
        html = html.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>").replace(Regex("__(.+?)__"), "<b>$1</b>")
        html = html.replace(Regex("(?<!\\*)\\*([^*\\n]+)\\*(?!\\*)"), "<i>$1</i>").replace(Regex("(?<!_)_([^_\\n]+)_(?!_)"), "<i>$1</i>")
        html = html.replace(Regex("`([^`\\n]+)`"), "<code>$1</code>").replace(Regex("(?m)^>\\s?(.+)$")) { "<div class=\"quote\">${it.groupValues[1]}</div>" }
        html = html.replace(Regex("(?m)^[-*+]\\s+(.+)$"), "• $1").replace("\n", "<br/>")
        // 先还原标签、再还原 URL：标签的 src/href 里放的就是 URL 占位符
        tags.forEachIndexed { i, tag -> html = html.replace("\u0002T$i\u0002", tag) }
        urls.forEachIndexed { i, url -> html = html.replace("\\u0000IMG$i\\u0000", url) }
        return restoreEmojiTokens(html, emojiTokens)
    }

    /** 表情占位符：私有区字符 + 序号，markdown 规则不会改写它 */
    private const val EMOJI_MASK_CHAR = '\u0001'
    private val EMOJI_MASK_REGEX = Regex("\u0001(\\d+)\u0001")

    /** 把「(分类名_表情名)」换成占位符（仅保护含下划线的括号文本，其余原样返回） */
    private fun protectEmojiTokens(text: String, tokens: MutableList<String>): String {
        if (!text.contains('_')) return text
        return EMOJI_REGEX.replace(text) { m ->
            tokens.add(m.value)
            "$EMOJI_MASK_CHAR${tokens.lastIndex}$EMOJI_MASK_CHAR"
        }
    }

    /** 还原占位符为表情原文，交由 [applyEmojis] 在渲染结果上替换为表情图片 */
    private fun restoreEmojiTokens(html: String, tokens: List<String>): String {
        if (tokens.isEmpty()) return html
        return EMOJI_MASK_REGEX.replace(html) { m ->
            tokens.getOrNull(m.groupValues[1].toIntOrNull() ?: -1) ?: m.value
        }
    }

    /** 表情文本「(分类名_表情名)」：首个下划线前是分类名，是否真表情由表情库命中决定 */
    private val EMOJI_REGEX = Regex("\\(([^()_]{1,60})_([^()]{1,80})\\)")

    /**
     * 把正文中命中表情库的「(分类名_表情名)」原文本替换为行内表情图片（从后往前替换避免偏移失效）；
     * 未命中表情库的括号文本原样保留。
     */
    private fun applyEmojis(builder: SpannableStringBuilder, tv: TextView) {
        val hits = mutableListOf<Pair<IntRange, SpannableString>>()
        for (m in EMOJI_REGEX.findAll(builder)) {
            // 表情原文即「分类名_表情名」，原样带进 span，供长按查看名称
            val key = "${m.groupValues[1]}_${m.groupValues[2]}"
            val url = EmojiManager.lookup(key) ?: continue
            val placeholder = SpannableString(" ")
            placeholder.setSpan(newEmojiImageSpan(tv, url, key), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            hits.add(m.range to placeholder)
        }
        for ((range, placeholder) in hits.asReversed()) {
            builder.replace(range.first, range.last + 1, placeholder)
        }
    }

    /** 表情图 span：除了绘制图片，还携带「分类名_表情名」，长按时用它显示名称 */
    private class EmojiImageSpan(drawable: Drawable, val emojiKey: String) :
        ImageSpan(drawable, ImageSpan.ALIGN_BOTTOM)

    /** 行内表情：Glide 异步取图，加载完成按 2 倍行高等比设定尺寸并刷新文本 */
    private fun newEmojiImageSpan(tv: TextView, url: String, key: String): ImageSpan {
        val fm = tv.paint.fontMetrics
        val lineHeight = (fm.descent - fm.ascent).coerceAtLeast(1f)
        val size = (lineHeight * 2f).toInt().coerceAtLeast(1)
        val drawable = object : Drawable() {
            var bitmap: Bitmap? = null
            override fun draw(c: Canvas) {
                bitmap?.let { c.drawBitmap(it, null, bounds, null) }
            }
            override fun setAlpha(a: Int) {}
            override fun setColorFilter(f: ColorFilter?) {}
            @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
        drawable.setBounds(0, 0, size, size)
        Glide.with(tv.context)
            .asBitmap()
            .load(url)
            // 表情显示尺寸很小，解码也按小尺寸封顶，避免原图解码拖慢加载与绘制
            .downsample(DownsampleStrategy.CENTER_INSIDE)
            .override(size, size)
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(r: Bitmap, t: Transition<in Bitmap>?) {
                    val w = if (r.height > 0) (r.width.toFloat() / r.height * size).toInt() else size
                    drawable.bitmap = r
                    drawable.setBounds(0, 0, w.coerceAtLeast(1), size)
                    scheduleSpanRelayout(tv)
                }
                override fun onLoadCleared(p: Drawable?) {}
            })
        return EmojiImageSpan(drawable, key)
    }

    /**
     * 富文本里图片/表情异步加载完成后需要重排 TextView 使新尺寸生效。
     *
     * 关键：ImageSpan 排版时读的是 drawable 当前的 bounds，初始只有 1×1；图片解码完成后
     * 必须让 TextView **重建 Layout**，否则旧 Layout 里图片仍按 1px 宽参与排版——后面的文字
     * 紧贴图片左边继续排，而图片按真实尺寸从行底向上画，会把上面的文字整片盖住
     * （消息页「图片压住文字 + 文字从图中间穿过去」就是这么来的）。
     *
     * 两个必须注意的点：
     * 1. 立刻重建，不要只 post 延后：列表项在首次 measure 之前图片就可能从内存缓存回调完成，
     *    延后的那次重建此时毫无作用，图片就永远按 1px 参与排版了。
     * 2. 重建的文本必须是**新实例**：传 `tv.text` 原实例会被 checkForRelayout 判定成
     *    「高度没变」只 invalidate，Layout 不会重建。
     * 同一帧内多张图连续回调时用一个标记合并，避免长文（多图）反复全量重排。
     */
    private fun scheduleSpanRelayout(tv: TextView) {
        // 立刻重建一次：图片回调一定在主线程、且不在 measure/layout 期间，此刻重建最可靠。
        // （旧实现只 post 一次，列表项首次排版前图片就从内存缓存回来时，那次 post 等于白做，
        //   于是图片永远按 1px 宽参与排版 → 文字被图片压住。）
        if (tv.getTag(R.id.tag_span_relayout_pending) != true) {
            tv.setTag(R.id.tag_span_relayout_pending, true)
            rebuildTextLayout(tv)
        }
        // 同一帧内还会有别的图片回调进来（上面的标记会把它们合并掉），
        // 解锁时再补排一次，把这些晚到的尺寸一并算进去。
        tv.post {
            tv.setTag(R.id.tag_span_relayout_pending, false)
            rebuildTextLayout(tv)
        }
    }

    /**
     * 用**新的** Spannable 实例重设文本，强制 TextView 丢掉按旧图片尺寸排好的 Layout。
     * 传同一个实例会被 checkForRelayout 判定为「高度没变」而只 invalidate，图片尺寸永远不生效。
     */
    private fun rebuildTextLayout(tv: TextView) {
        val text = tv.text
        if (text.isNullOrEmpty()) return
        tv.setText(SpannableString(text), TextView.BufferType.SPANNABLE)
        tv.requestLayout()
        tv.invalidate()
    }

    private fun cleanDangerousTags(html: String) = html
        .replace(Regex("<\\s*(script|style)\\b[^>]*>[\\s\\S]*?<\\s*/\\s*(script|style)\\s*>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("<\\s*/?(iframe|object|embed|form|input|button|meta|link|base|applet|svg)\\b[^>]*>", RegexOption.IGNORE_CASE), "")

    private fun stripLinks(spanned: Spanned): Spanned {
        val s = SpannableString(spanned)
        s.getSpans(0, s.length, URLSpan::class.java).forEach(s::removeSpan)
        s.getSpans(0, s.length, ClickableSpan::class.java).forEach(s::removeSpan)
        return s
    }

    /** 正文颜色按日/夜间取语义色（原来在深色主题下强制白色） */
    private fun forceContentColors(spanned: Spanned, context: Context): Spanned {
        val s = SpannableString(spanned)
        val contentColor = ContextCompat.getColor(context, R.color.text_primary)
        val secondaryColor = ContextCompat.getColor(context, R.color.text_secondary)
        val quoteBar = ContextCompat.getColor(context, R.color.md_quote_bar)
        // 先归一正文色，再叠加引用的次级色，避免引用色被正文色覆盖
        s.getSpans(0, s.length, ForegroundColorSpan::class.java).forEach { span ->
            val a=s.getSpanStart(span); val b=s.getSpanEnd(span); s.removeSpan(span)
            // 编辑器色板颜色原样保留（夜间过暗自动提亮），其余归一为主题正文色
            val color = adjustPaletteColor(span.foregroundColor, context) ?: contentColor
            s.setSpan(ForegroundColorSpan(color),a,b,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        s.getSpans(0, s.length, QuoteSpan::class.java).forEach { q ->
            val a=s.getSpanStart(q); val b=s.getSpanEnd(q); val f=s.getSpanFlags(q); s.removeSpan(q); s.setSpan(CustomQuoteSpan(quoteBar),a,b,f)
            // 引用文字用次级色 + 细线，与编辑页 QuoteBarSpan 同款（覆盖上面已归一的正文色）
            s.getSpans(a, b, ForegroundColorSpan::class.java).forEach(s::removeSpan)
            s.setSpan(ForegroundColorSpan(secondaryColor), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // 标题阶梯重映射：Html.fromHtml 的 h1~h6 是 1.5/1.4/1.3/1.2/1.1/1.0，
        // 统一到编辑页 ArticleRichText.HEADING_SCALE（正文 17sp → 22/20/18/17/16/15sp），
        // 保证「编辑时看到的 = 发布后看到的」
        s.getSpans(0, s.length, RelativeSizeSpan::class.java).forEach { span ->
            val factor = span.getSizeChange()
            val mapped = when (factor) {
                1.5f -> 1.294f
                1.4f -> 1.176f
                1.3f -> 1.059f
                1.2f -> 1.00f
                1.1f -> 0.941f
                1.0f -> 0.882f
                else -> null
            } ?: return@forEach
            val a = s.getSpanStart(span); val b = s.getSpanEnd(span); val f = s.getSpanFlags(span)
            s.removeSpan(span)
            s.setSpan(RelativeSizeSpan(mapped), a, b, f)
        }
        return s
    }

    /** 编辑器色板色值集合（来自 DraftArticleRenderer.COLOR_STYLES） */
    private val paletteColors: Set<Int> by lazy {
        DraftArticleRenderer.COLOR_STYLES.values.map { Color.parseColor(it) }.toSet()
    }

    /**
     * 色板颜色处理：非色板色返回 null（由调用方归一为正文色）。
     *
     * - 白天模式：白底上近似白色/极浅的色板色（grey1 #FFFFFF、grey2、blue1 等）文字几乎不可见，
     *   一律返回 null，由调用方归一为正文色（白天为深色），即「指定白色的标签在白天显示为黑色」。
     *   典型场景：消息页-系统通知里服务端下发的 `<font color="#FFFFFF">` 文案。
     * - 夜间模式：过暗的色板色做明度反转（如 grey5 黑 → 白），保证深色背景可读。
     */
    private fun adjustPaletteColor(color: Int, context: Context): Int? {
        if (!paletteColors.contains(color)) return null
        val dark = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        if (!dark) {
            // 明度 ≥ 0.9 且饱和度 ≤ 0.12（白、浅灰、极浅蓝）落在白色卡片上不可读 → 归一为正文色
            return if (hsv[2] >= 0.9f && hsv[1] <= 0.12f) null else color
        }
        if (hsv[2] >= 0.4f) return color
        hsv[2] = 1f - hsv[2]
        return Color.HSVToColor(hsv)
    }

    /** 自定义代码块标签名（由 <pre> 替换而来） */
    private const val CODE_TAG = "ccwcode"

    private val CODE_BLOCK_REGEX = Regex("<$CODE_TAG>([\\s\\S]*?)</$CODE_TAG>", RegexOption.IGNORE_CASE).toPattern()

    /** 代码块左右内边距：整块左缩进 [pad]，使文字与左边框之间留出空隙 */
    private class CodePaddingSpan(private val pad: Int) : LeadingMarginSpan {
        override fun getLeadingMargin(first: Boolean) = pad

        override fun drawLeadingMargin(
            c: Canvas, p: Paint, x: Int, dir: Int,
            top: Int, baseline: Int, bottom: Int,
            text: CharSequence, start: Int, end: Int, first: Boolean, layout: Layout
        ) = Unit
    }

    /** 占位行高度：撑出一段固定高度的留白（如代码块底部内边距） */
    private class SpacerSpan(private val height: Int) : LineHeightSpan {
        override fun chooseHeight(
            text: CharSequence, start: Int, end: Int,
            spanstart: Int, spanend: Int, fm: Paint.FontMetricsInt
        ) {
            if (start != spanstart) return
            fm.ascent = -height
            fm.descent = 0
            fm.top = fm.ascent
            fm.bottom = fm.descent
        }
    }

    /**
     * 代码块整体样式 span。
     *
     * - [LineBackgroundSpan]：逐行绘制代码框背景（整块铺满内容宽度，首行上圆角、末行下圆角）；
     *   首行绘制头栏分隔线与右对齐的「复制图标 + 文字」按钮（无边框）；末行绘制整块边框。
     * - [LineHeightSpan]：把首行（头栏行）撑到 [headerHeight]，并留出 [headerGap] 的间距。
     *
     * 背景色在日/夜间由 [bgColor] 决定；边框/文字颜色取语义色，两种模式下都可读。
     */
    // internal：LinkCards 需用其类型判断文本区间是否落在代码块内
    internal class CodeBlockSpan(
        context: Context,
        val code: String,
        private val headerHeight: Int,
        private val headerGap: Int,
        bgColor: Int,
        private val borderColor: Int,
        private val separatorColor: Int,
        private val contentColor: Int,
        private val labelCopy: String,
        private val labelCopied: String,
        private val contentWidthProvider: () -> Int
    ) : LineBackgroundSpan, LineHeightSpan {

        private val density = context.resources.displayMetrics.density
        private val bgPaint = Paint().apply { color = bgColor }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = borderColor
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }
        private val separatorPaint = Paint().apply { color = separatorColor }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = contentColor
            textSize = 12 * density
        }
        private val radius = 8 * density
        private val iconSize = (16 * density).toInt()
        private val iconGap = (5 * density).toInt()
        private val rightPad = (16 * density).toInt()

        private val icon: Drawable? = ContextCompat.getDrawable(context, R.drawable.ic_copy)?.mutate()

        /** 复制按钮命中区域（layout 坐标），绘制时更新；供 [TapMovementMethod] 判断点击 */
        var buttonRect: RectF? = null
            private set

        /** 代码框顶部（首行 top），末行绘制整块边框时使用 */
        private var blockTop = Float.NaN

        /** 「已复制」反馈的截止时刻 */
        private var copiedUntil = 0L

        fun markCopied() {
            copiedUntil = SystemClock.uptimeMillis() + 1500
        }

        override fun chooseHeight(
            text: CharSequence, start: Int, end: Int,
            spanstart: Int, spanend: Int, fm: Paint.FontMetricsInt
        ) {
            // 只撑高头栏所在的首行：行高 = headerHeight + headerGap（后者为头栏与代码的间距）
            if (start != spanstart) return
            fm.ascent = -headerHeight
            fm.descent = headerGap
            fm.top = fm.ascent
            fm.bottom = fm.descent
        }

        override fun drawBackground(
            c: Canvas, p: Paint, left: Int, right: Int,
            top: Int, baseline: Int, bottom: Int,
            text: CharSequence, start: Int, end: Int, lnum: Int
        ) {
            val spanned = text as? Spanned ?: return
            val isFirst = start <= spanned.getSpanStart(this)
            val isLast = end >= spanned.getSpanEnd(this)

            // 背景整块铺满内容宽度（不是逐行贴文字），首/末行圆角
            val fullWidth = contentWidthProvider()
            val x0 = 0f
            val x1 = if (fullWidth > 0) fullWidth.toFloat() else right.toFloat()
            if (isFirst) blockTop = top.toFloat()

            val path = Path()
            path.addRoundRect(
                RectF(x0, top.toFloat(), x1, bottom.toFloat()),
                floatArrayOf(
                    if (isFirst) radius else 0f, if (isFirst) radius else 0f,
                    if (isFirst) radius else 0f, if (isFirst) radius else 0f,
                    if (isLast) radius else 0f, if (isLast) radius else 0f,
                    if (isLast) radius else 0f, if (isLast) radius else 0f
                ),
                Path.Direction.CW
            )
            c.drawPath(path, bgPaint)

            if (isFirst) drawHeader(c, x0, x1, top.toFloat())
            if (isLast && !blockTop.isNaN()) drawBorder(c, x0, x1, blockTop, bottom.toFloat())
        }

        /** 头栏：底部分隔线 + 右侧复制按钮（图标 + 文字，无边框） */
        private fun drawHeader(c: Canvas, x0: Float, x1: Float, top: Float) {
            val rowBottom = top + headerHeight
            c.drawRect(x0, rowBottom - 1f * density, x1, rowBottom, separatorPaint)

            val label = if (SystemClock.uptimeMillis() < copiedUntil) labelCopied else labelCopy
            val labelWidth = labelPaint.measureText(label)
            val btnRight = x1 - rightPad
            val btnLeft = btnRight - (iconSize + iconGap + labelWidth)
            val centerY = top + headerHeight / 2f - 4 * density

            icon?.let {
                val iconTop = (centerY - iconSize / 2f).toInt()
                it.setTint(contentColor)
                it.setBounds(btnLeft.toInt(), iconTop, btnLeft.toInt() + iconSize, iconTop + iconSize)
                it.draw(c)
            }

            val baseline = centerY - (labelPaint.descent() + labelPaint.ascent()) / 2f
            c.drawText(label, btnLeft + iconSize + iconGap, baseline, labelPaint)

            // 命中区域左右各外扩 8dp，点按更宽松
            val pad = 8 * density
            buttonRect = RectF(btnLeft - pad, top, btnRight + pad, rowBottom)
        }

        /** 整块边框：首行 top → 末行 bottom，圆角与背景一致 */
        private fun drawBorder(c: Canvas, x0: Float, x1: Float, top: Float, bottom: Float) {
            val inset = borderPaint.strokeWidth / 2f
            val rect = RectF(x0 + inset, top + inset, x1 - inset, bottom - inset)
            c.drawRoundRect(rect, radius, radius, borderPaint)
        }
    }

    /**
     * 引用条：2dp 细线 + 12dp 缩进（与编辑页 QuoteBarSpan、摘要竖线同一根线）。
     */
    private class CustomQuoteSpan(private val color: Int) : LeadingMarginSpan {
        private val d=android.content.res.Resources.getSystem().displayMetrics.density
        override fun getLeadingMargin(first:Boolean)=((2+12)*d).toInt()
        override fun drawLeadingMargin(c:Canvas,p:Paint,x:Int,dir:Int,top:Int,baseline:Int,bottom:Int,text:CharSequence,start:Int,end:Int,first:Boolean,layout:Layout) { val old=p.color; p.color=color; c.drawRoundRect(x.toFloat(),top.toFloat(),x+dir*2*d,bottom.toFloat(),1*d,1*d,p); p.color=old }
    }

    /**
     * 正文视频卡片：占位一个字符，按内容宽度自绘，观感对齐 Web 端内嵌视频卡片（参考稿）：
     * 上部 16:9 纯黑「媒体舞台」（直链视频异步抽首帧做封面海报 + 底部压暗渐变，中央磨砂白圆播放按钮），
     * 下部信息底栏（▶ 类型角标 + 标题）。B 站等非直链无封面可抽，保持纯黑舞台。
     * 底栏用 surface/text_primary 跟随明暗主题。
     * 点击行为由叠加的 [VideoClickSpan]（LinkMovementMethod 分发）交给调用方，回调带上绘制区域供原地内嵌播放。
     */
    private class VideoCardSpan(
        context: Context,
        val url: String,
        title: String,
        /** 所在正文 TextView 的实际字号（px，已含系统字体缩放），角标/标题文字与其保持一致 */
        baseTextSize: Float,
        private val contentWidthProvider: () -> Int,
        tv: TextView
    ) : ReplacementSpan() {

        private val density = context.resources.displayMetrics.density
        private val appContext: Context = context.applicationContext
        private val tvRef = WeakReference(tv)

        /** 最近一次绘制的卡片区域（正文 TextView 坐标，点击原地播放时定位用） */
        var lastRect: RectF? = null
            private set

        /** ▶ 角标文案：B 站播放器页 → B站视频，其余 → 视频 */
        private val badgeText: String

        /** 底栏标题：实体标题为空时给出行动提示 */
        private val titleText: String

        init {
            val host = url.substringAfter("://").substringBefore('/')
            badgeText = if (host.contains("bilibili") || host.contains("b23.tv")) "B站视频" else "视频"
            titleText = title.ifBlank { "点击播放" }
        }

        // —— 媒体舞台（参考稿 .video-stage：纯黑底 + 封面海报）——
        private val stagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        private val posterPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var scrimShaderHeight = 0f
        private val shaderMatrix = Matrix()
        private var posterShader: BitmapShader? = null
        private var posterShaderKey: Bitmap? = null
        private var posterShaderW = 0f
        private var poster: Bitmap? = null
        private var posterRequested = false
        private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x38FFFFFF }
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xA6FFFFFF.toInt()
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
        }
        private val trianglePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

        // —— 信息底栏（随主题）——
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.surface)
        }
        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73000000 }
        private val badgeIconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val badgeTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFFFFF.toInt()
            textSize = baseTextSize * 0.78f
        }
        private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.text_primary)
            textSize = baseTextSize * 0.88f
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.divider_color)
            style = Paint.Style.STROKE
            strokeWidth = 1f * density
        }

        private val radius = 12 * density

        // 尺寸测量结果（getSize 计算，draw 复用，按宽度缓存）
        private var measuredForWidth = -1
        private var totalHeight = 0
        private var stageHeight = 0f
        private var barHeight = 0f
        private var pillWidth = 0f
        private var pillHeight = 0f

        private fun ensureMeasured(width: Int) {
            if (measuredForWidth == width && totalHeight > 0) return
            measuredForWidth = width
            // 舞台/底栏几何统一取整到像素：内嵌播放浮层（InlineVideoPlayer）按同一公式复刻，
            // 两边必须逐像素一致，否则点击播放时浮层与卡片会有细微错位
            stageHeight = (width * 9f / 16f).coerceIn(88f * density, 196f * density)
                .roundToInt().toFloat()
            val badgeFm = badgeTextPaint.fontMetrics
            pillHeight = (badgeFm.descent - badgeFm.ascent + 7f * density)
                .coerceAtLeast(20f * density).roundToInt().toFloat()
            // ▶ 三角边长 BADGE_ICON_SIZE 是 dp 值，必须乘 density（与浮层复刻条一致），否则渲染成小圆点
            pillWidth = 8f * density + BADGE_ICON_SIZE * density + 3f * density +
                badgeTextPaint.measureText(badgeText) + 9f * density
            barHeight = (pillHeight + 21f * density).coerceAtLeast(42f * density)
                .roundToInt().toFloat()
            totalHeight = stageHeight.toInt() + barHeight.toInt()
            requestPoster()
        }

        /** 直链视频异步抽帧做封面海报（参考稿封面位）；完成/失败都不重复请求 */
        private fun requestPoster() {
            if (posterRequested || !DIRECT_MEDIA.matches(url)) return
            posterRequested = true
            poster = videoPoster(appContext, url) { bitmap ->
                poster = bitmap
                tvRef.get()?.invalidate()
            }
        }

        override fun getSize(
            paint: Paint, text: CharSequence, start: Int, end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            val width = contentWidthProvider().coerceAtLeast(1)
            ensureMeasured(width)
            fm?.let {
                it.ascent = -totalHeight
                it.descent = 0
                it.top = it.ascent
                it.bottom = it.descent
            }
            return width
        }

        override fun draw(
            canvas: Canvas, text: CharSequence, start: Int, end: Int,
            x: Float, top: Int, baseline: Int, bottom: Int, paint: Paint
        ) {
            val width = contentWidthProvider().coerceAtLeast(1)
            ensureMeasured(width)
            val rect = RectF(x, top.toFloat(), x + width, (top + totalHeight).toFloat())
            lastRect = RectF(rect)
            val roundPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }

            // 封面：直链视频抽帧（异步）；若缓存里后来有了（如内嵌播放抓帧回填），下次绘制补上
            if (poster == null) {
                poster = cachedVideoPoster(url)
            }

            // 舞台：纯黑底 + 封面海报（centerCrop）+ 底部压暗渐变 + 中央磨砂播放按钮。
            // 圆角统一用带抗锯齿的圆角矩形绘制、不用 clipPath（它无抗锯齿，出现封面后锯齿角会
            // 让圆角观感与播放时浮层（outline 裁切，带抗锯齿）不一致）。
            // 舞台只圆顶部两角，底角由底栏补齐。
            canvas.save()
            canvas.translate(rect.left, rect.top)
            val stageW = rect.width()
            val stageRect = RectF(0f, 0f, stageW, stageHeight)
            val stagePath = Path().apply {
                addRoundRect(
                    stageRect,
                    floatArrayOf(radius, radius, radius, radius, 0f, 0f, 0f, 0f),
                    Path.Direction.CW
                )
            }
            canvas.drawPath(stagePath, stagePaint)
            poster?.let { bitmap ->
                if (posterShaderKey !== bitmap || posterShaderW != stageW) {
                    val scale = max(stageW / bitmap.width, stageHeight / bitmap.height)
                    shaderMatrix.setScale(scale, scale)
                    shaderMatrix.postTranslate(
                        (stageW - bitmap.width * scale) / 2f,
                        (stageHeight - bitmap.height * scale) / 2f
                    )
                    posterShader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                        .apply { setLocalMatrix(shaderMatrix) }
                    posterShaderKey = bitmap
                    posterShaderW = stageW
                }
                posterPaint.shader = posterShader
                canvas.drawPath(stagePath, posterPaint)
                // 封面底部压暗渐变（参考稿 poster::after：4% → 28% 黑）
                if (abs(scrimShaderHeight - stageHeight) > 0.5f) {
                    scrimPaint.shader = LinearGradient(
                        0f, 0f, 0f, stageHeight,
                        0x0A000000, 0x47000000, Shader.TileMode.CLAMP
                    )
                    scrimShaderHeight = stageHeight
                }
                canvas.drawPath(stagePath, scrimPaint)
            }

            // 中央播放按钮：白 22% 圆 + 白 65% 细环 + 白三角，直径≈9.3% 卡宽（参考稿 .thumb-play）
            val cx = stageW / 2f
            val cy = stageHeight / 2f
            val circleRadius = (stageW * 0.0467f).coerceIn(14f * density, 26f * density)
            canvas.drawCircle(cx, cy, circleRadius, circlePaint)
            canvas.drawCircle(cx, cy, circleRadius, ringPaint)
            val t = circleRadius * 0.36f
            val triangle = Path().apply {
                moveTo(cx - t * 0.75f, cy - t)
                lineTo(cx - t * 0.75f, cy + t)
                lineTo(cx + t * 0.95f, cy)
                close()
            }
            canvas.drawPath(triangle, trianglePaint)
            canvas.restore()

            // 信息底栏：▶ 类型角标 + 标题（单行省略），条高随字号自适应；顶角直角、底角随卡片圆角
            canvas.drawPath(
                Path().apply {
                    addRoundRect(
                        RectF(rect.left, rect.top + stageHeight, rect.right, rect.bottom),
                        floatArrayOf(0f, 0f, 0f, 0f, radius, radius, radius, radius),
                        Path.Direction.CW
                    )
                },
                barPaint
            )
            val barCy = rect.top + stageHeight + barHeight / 2f
            val pillLeft = rect.left + 12f * density
            val pillTop = barCy - pillHeight / 2f
            canvas.drawRoundRect(
                pillLeft, pillTop, pillLeft + pillWidth, pillTop + pillHeight,
                pillHeight / 2f, pillHeight / 2f, badgePaint
            )
            val iconCx = pillLeft + 8f * density + BADGE_ICON_SIZE * density / 2f
            val half = BADGE_ICON_SIZE * density / 2f
            val badgeIcon = Path().apply {
                moveTo(iconCx - half * 0.7f, barCy - half)
                lineTo(iconCx - half * 0.7f, barCy + half)
                lineTo(iconCx + half * 0.9f, barCy)
                close()
            }
            canvas.drawPath(badgeIcon, badgeIconPaint)
            val badgeFm = badgeTextPaint.fontMetrics
            canvas.drawText(
                badgeText,
                pillLeft + 8f * density + BADGE_ICON_SIZE + 3f * density,
                barCy - (badgeFm.ascent + badgeFm.descent) / 2f,
                badgeTextPaint
            )

            val titleLeft = pillLeft + pillWidth + 10f * density
            val titleAvail = rect.right - 12f * density - titleLeft
            if (titleAvail > 0 && titleText.isNotEmpty()) {
                val titleFm = titlePaint.fontMetrics
                val ellipsized = TextUtils.ellipsize(titleText, titlePaint, titleAvail, TextUtils.TruncateAt.END)
                canvas.drawText(
                    ellipsized.toString(),
                    titleLeft,
                    barCy - (titleFm.ascent + titleFm.descent) / 2f,
                    titlePaint
                )
            }
            // 全卡细描边：深色舞台与浅色底栏在深色主题下都需要边界感
            canvas.drawPath(roundPath, borderPaint)
        }

        private companion object {
            /** 角标里 ▶ 小三角的边长（dp） */
            const val BADGE_ICON_SIZE = 3.5f
        }
    }

    /**
     * 正文表格：占位一个字符，整表自绘（表头行底色 + 网格线 + 逐格 StaticLayout 文字）。
     * 列宽按各列最长文本长度加权分配；支持单元格内颜色/加粗等富文本（来自 <font>/<b> 等 HTML）。
     * 单元格内的链接/图片不响应点击（表格内的富文本交互从简）。
     */
    private class TableSpan(
        context: Context,
        private val grid: List<List<TableCellData>>,
        private val contentWidthProvider: () -> Int,
        baseTextSize: Float
    ) : ReplacementSpan() {

        private val density = context.resources.displayMetrics.density
        private val cellPaddingH = (8 * density).toInt()
        private val cellPaddingV = (6 * density).toInt()
        private val minColWidth = (64 * density).toInt()
        private val cellPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.text_primary)
            textSize = baseTextSize * 0.9f
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ContextCompat.getColor(context, R.color.divider)
            strokeWidth = density
        }
        private val headerPaint = Paint().apply {
            color = ContextCompat.getColor(context, R.color.surface_raised)
        }

        private var laidOutWidth = -1
        private var colWidths: IntArray = IntArray(0)
        private var cellLayouts: Array<Array<StaticLayout?>> = arrayOf()
        private var rowHeights: IntArray = IntArray(0)
        private var totalHeight = 0

        override fun getSize(
            paint: Paint, text: CharSequence, start: Int, end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            val width = contentWidthProvider().coerceAtLeast(1)
            if (width != laidOutWidth) layout(width)
            fm?.let {
                it.ascent = -totalHeight
                it.descent = 0
                it.top = it.ascent
                it.bottom = it.descent
            }
            return width
        }

        /** 按内容宽度布局：列宽加权分配 + 逐格 StaticLayout + 行高取每格最大值 */
        private fun layout(width: Int) {
            laidOutWidth = width
            val cols = grid.maxOf { it.size }.coerceAtLeast(1)
            val weights = IntArray(cols) { c ->
                grid.maxOf { row -> row.getOrNull(c)?.text?.length ?: 0 }.coerceIn(4, 30)
            }
            val weightSum = weights.sum().coerceAtLeast(1)
            val usable = (width - linePaint.strokeWidth * (cols + 1)).coerceAtLeast((minColWidth * cols).toFloat())
            colWidths = IntArray(cols) { c -> (usable * weights[c] / weightSum).toInt().coerceAtLeast(minColWidth) }
            // 取整误差吸收到最后一列
            colWidths[cols - 1] = (usable - colWidths.dropLast(1).sum()).toInt().coerceAtLeast(minColWidth)

            cellLayouts = Array(grid.size) { arrayOfNulls(cols) }
            rowHeights = IntArray(grid.size)
            for (r in grid.indices) {
                var maxH = 0
                for (c in 0 until cols) {
                    val cell = grid[r].getOrNull(c) ?: continue
                    val textWidth = (colWidths[c] - 2 * cellPaddingH).coerceAtLeast(1)
                    val cellLayout = StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, cellPaint, textWidth)
                        .setAlignment(cell.align)
                        .build()
                    cellLayouts[r][c] = cellLayout
                    maxH = maxOf(maxH, cellLayout.height)
                }
                rowHeights[r] = maxH + 2 * cellPaddingV
            }
            totalHeight = (rowHeights.sum() + linePaint.strokeWidth.toInt()).coerceAtLeast(1)
        }

        override fun draw(
            canvas: Canvas, text: CharSequence, start: Int, end: Int,
            x: Float, top: Int, baseline: Int, bottom: Int, paint: Paint
        ) {
            if (laidOutWidth < 0) layout(contentWidthProvider().coerceAtLeast(1))
            val width = laidOutWidth.coerceAtLeast(1)
            val bottomY = (top + totalHeight).toFloat()

            // 表头底色
            if (rowHeights.isNotEmpty()) {
                canvas.drawRect(x, top.toFloat(), x + width, (top + rowHeights[0]).toFloat(), headerPaint)
            }

            // 单元格文字
            var y = top
            for (r in grid.indices) {
                var cx = x
                for (c in colWidths.indices) {
                    val cellLayout = cellLayouts[r][c] ?: run { cx += colWidths[c]; continue }
                    canvas.save()
                    canvas.translate(cx + cellPaddingH, (y + cellPaddingV).toFloat())
                    cellLayout.draw(canvas)
                    canvas.restore()
                    cx += colWidths[c]
                }
                y += rowHeights[r]
            }

            // 网格线：横线 + 竖线
            var lineY = top.toFloat()
            for (r in grid.indices) {
                canvas.drawLine(x, lineY, x + width, lineY, linePaint)
                lineY += rowHeights[r]
            }
            canvas.drawLine(x, lineY, x + width, lineY, linePaint)
            var lineX = x
            canvas.drawLine(lineX, top.toFloat(), lineX, bottomY, linePaint)
            for (c in colWidths.indices) {
                lineX += colWidths[c]
                canvas.drawLine(lineX, top.toFloat(), lineX, bottomY, linePaint)
            }
        }
    }

    /**
     * 已解码图片的显示尺寸缓存（key = 图片地址 + 排版可用宽度）。
     * 列表滚动复用、重进页面时命中缓存即可**第一次排版就用真实尺寸**，
     * 不必等异步回调再重排，避免图片「先挤在 1px 宽、再跳变」的重叠与闪烁。
     */
    private val imageSizeCache = LruCache<String, IntArray>(64)

    /** 普通图片的显示高度上限（不铺满宽度的图压到这个高度以内） */
    private const val MAX_IMAGE_HEIGHT_DP = 240f

    /** 高宽比（高 ÷ 宽）大于该值的图视为「长图」，才铺满宽度 */
    private const val FILL_WIDTH_ASPECT = 4f

    /** 解码时预留的最大纵向比例：覆盖 4:1 长图在原生分辨率下解满宽度的需要 */
    private const val DECODE_MAX_ASPECT = 6f

    /**
     * CCW 编辑器图片尺寸的显示宽度比例（占正文可用宽，即去掉两侧安全区的宽度）：
     * 最小（LINK）与缩略图（BRIEF）→ 50%，小尺寸（NORMAL）→ 75%，大尺寸（FULLSCREEN）→ 铺满 100%。
     */
    private const val IMAGE_WIDTH_FRACTION_THUMBNAIL = 0.5f
    private const val IMAGE_WIDTH_FRACTION_SMALL = 0.75f

    /**
     * 正文图片 drawable：**bounds 宽度恒为正文可用宽**，图片在 bounds 内水平居中绘制。
     * 这样不管是铺满宽度的长图还是原始尺寸的小图，都天生居中（ImageSpan 自身无法居中）。
     */
    private class ArticleImageDrawable(private val corner: Float) : Drawable() {
        var bitmap: Bitmap? = null

        /** 图片实际绘制尺寸（可能小于 bounds 宽 = 居中留白） */
        private var displayWidth = 1
        private var displayHeight = 1
        private val path = Path()

        fun setImageSize(width: Int, height: Int, spanWidth: Int) {
            displayWidth = width.coerceAtLeast(1)
            displayHeight = height.coerceAtLeast(1)
            setBounds(0, 0, spanWidth.coerceAtLeast(1), displayHeight)
        }

        override fun draw(c: Canvas) {
            val bmp = bitmap ?: return
            val left = bounds.left + (bounds.width() - displayWidth) / 2f
            val top = bounds.top.toFloat()
            path.reset()
            path.addRoundRect(
                left, top, left + displayWidth, top + displayHeight,
                corner, corner, Path.Direction.CW
            )
            c.withClip(path) { drawBitmap(bmp, null, RectF(left, top, left + displayWidth, top + displayHeight), null) }
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(f: ColorFilter?) {}
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    /**
     * 正文图片：圆角 drawable + Glide 异步加载，加载完成后按原图比例决定尺寸：
     * - 带编辑器尺寸类型（data-image-type，见 [collectImageTypes]）→ 宽度按正文可用宽的固定比例：
     *   最小/缩略图（LINK/BRIEF）50%，小尺寸（NORMAL）75%，大尺寸（FULLSCREEN）铺满 100%，
     *   高度跟随原图比例，不再套 240dp 高度上限；
     * - 高宽比 > 4:1（长截图 / 竖长图）→ 等比放大到**宽度铺满**正文可用宽；
     * - 其它 → 保持旧规则：小图不放大、宽不超过可用宽、高不超过 240dp。
     * 三种情况都居中显示（bounds 恒为可用宽，图片在 bounds 内居中绘制）。
     */
    private fun createImageGetter(
        tv: TextView,
        imageTypes: Map<String, String> = emptyMap()
    ): Html.ImageGetter = Html.ImageGetter { source ->
        if (!source.startsWith("http://") && !source.startsWith("https://")) return@ImageGetter null
        val dm = tv.resources.displayMetrics
        val drawable = ArticleImageDrawable(8 * dm.density)

        // 编辑器尺寸类型 → 固定宽度比例；无类型的图（markdown/评论/旧数据）保持原规则
        val widthFraction = when (imageTypes[source]) {
            "LINK", "BRIEF" -> IMAGE_WIDTH_FRACTION_THUMBNAIL
            "NORMAL" -> IMAGE_WIDTH_FRACTION_SMALL
            "FULLSCREEN" -> 1f
            else -> null
        }

        // 可用宽度：优先取实际内容宽，布局未完成时退化为 300dp（与 contentWidthProvider 一致）
        val contentWidth = (tv.width - tv.paddingLeft - tv.paddingRight).takeIf { it > 0 }
            ?: (tv.layout?.width ?: 0).takeIf { it > 0 }
            ?: (300 * dm.density).toInt()

        // 尺寸未知：先占 1px（此刻拿不到真实大小），回调里算好再触发重排
        drawable.setImageSize(1, 1, contentWidth)
        // 命中缓存：先用上次算好的尺寸参与本次排版，避免「先挤成 1px 再跳变」；
        // 位图仍然要发起加载（Glide 内存缓存命中即为同步回调），不能直接 return。
        // 缓存 key 带上尺寸类型：同一 URL 在不同尺寸下显示宽度不同
        imageSizeCache.get("$source|$contentWidth|$widthFraction")?.let { size ->
            drawable.setImageSize(size[0], size[1], contentWidth)
        }

        // 解码尺寸：宽按目标显示宽解（铺满/按比例显示的图都要解到目标像素），
        // 高度按 1:6 预留——既覆盖长图在原生分辨率下解满宽度的需要，又不至于让超长图吃掉过多内存
        val decodeWidth = widthFraction?.let { (contentWidth * it).toInt() } ?: contentWidth
        val maxDecodeHeight = (decodeWidth * DECODE_MAX_ASPECT).toInt()
            .coerceAtLeast((480 * dm.density).toInt())
        Glide.with(tv.context)
            .asBitmap()
            .load(source)
            .downsample(DownsampleStrategy.CENTER_INSIDE)
            .override(decodeWidth, maxDecodeHeight)
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(r: Bitmap, t: Transition<in Bitmap>?) {
                    // 回调时视图通常已经有真实宽度了，优先按当前内容宽算（布局未完成时才退回首帧估值）
                    val current = (tv.width - tv.paddingLeft - tv.paddingRight).takeIf { it > 0 }
                    val spanWidth = (current ?: contentWidth).coerceAtLeast(1)
                    val aspect = r.height.toFloat() / r.width
                    val w: Int
                    val h: Int
                    if (widthFraction != null) {
                        // 编辑器尺寸图：宽度 = 可用宽 × 固定比例，高度跟随原图比例
                        w = (spanWidth * widthFraction).toInt().coerceAtLeast(1)
                        h = (w * aspect).toInt().coerceAtLeast(1)
                    } else if (aspect > FILL_WIDTH_ASPECT) {
                        // 长图：等比放大到宽度铺满（高度完全由原图比例决定）
                        w = spanWidth
                        h = (spanWidth * aspect).toInt().coerceAtLeast(1)
                    } else {
                        // 其它：不放大原图，宽不超可用宽，高压到 240dp 以内
                        val scale = minOf(
                            1f,
                            spanWidth.toFloat() / r.width,
                            MAX_IMAGE_HEIGHT_DP * tv.resources.displayMetrics.density / r.height
                        )
                        w = (r.width * scale).toInt().coerceAtLeast(1)
                        h = (r.height * scale).toInt().coerceAtLeast(1)
                    }
                    imageSizeCache.put("$source|$spanWidth|$widthFraction", intArrayOf(w, h))
                    drawable.bitmap = r
                    // bounds 宽度恒为可用宽，图片在 bounds 内居中绘制
                    drawable.setImageSize(w, h, spanWidth)
                    scheduleSpanRelayout(tv)
                }

                override fun onLoadCleared(p: Drawable?) {}
            })
        drawable
    }

    /** 自定义链接 span：保留 URLSpan 的外观（链接色 + 下划线），点击行为交给调用方 */
    private class LinkClickSpan(
        private val url: String,
        private val onClick: (String) -> Unit
    ) : ClickableSpan() {
        override fun onClick(widget: View) = onClick(url)
    }

    /**
     * 视频卡片点击 span：把「当前卡片绘制区域」提供器连同 URL 交给调用方，供原地内嵌播放。
     * 提供器每次取值都从宿主 TextView 当前文本里核对卡片 span 是否仍然有效
     * （正文重渲染会换掉旧 span）：有效返回最近绘制区域，失效返回 null，浮层据此自动关闭。
     */
    private class VideoClickSpan(
        private val url: String,
        private val title: String,
        private val onClick: (String, String, () -> RectF?) -> Unit
    ) : ClickableSpan() {
        override fun onClick(widget: View) {
            val tv = widget as? TextView ?: return
            val spanned = tv.text as? Spanned ?: return
            val start = spanned.getSpanStart(this)
            val end = spanned.getSpanEnd(this)
            if (start < 0 || end <= start) return
            val card = spanned.getSpans(start, end, VideoCardSpan::class.java).firstOrNull() ?: return
            val tvRef = WeakReference(tv)
            val cardRef = WeakReference(card)
            // 点击瞬间的卡片绘制区域：正文重渲染会换掉旧 span，若此时再取 only-null 的 live rect，
            // 浮层会因锚点失效而直接放弃起播（表现为「点了只剩封面播放图标」），故留一份快照兜底。
            val snapshot = card.lastRect?.let { RectF(it) }
            onClick(url, title) {
                val currentTv = tvRef.get()
                val currentCard = cardRef.get()
                val text = currentTv?.text as? Spanned
                if (currentTv == null || currentCard == null || text == null ||
                    text.getSpanStart(currentCard) < 0
                ) {
                    snapshot
                } else {
                    currentCard.lastRect ?: snapshot
                }
            }
        }

        override fun updateDrawState(ds: TextPaint) {}
    }

    /**
     * 统一的手势处理：代码框复制按钮、正文图片、超链接。
     * 继承 [LinkMovementMethod]，未命中复制/图片时交回父类处理链接点击。
     *
     * 长按优先：宿主挂了长按监听（如评论区长按复制）且长按已经触发时，抬手不再触发任何点击
     * （链接 / 图片 / 复制按钮），整段手势归长按。
     */
    private class TapMovementMethod(private val imageCallback: ((String) -> Unit)?) : LinkMovementMethod() {
        override fun onTouchEvent(widget: TextView, buffer: Spannable, event: MotionEvent): Boolean {
            if (event.actionMasked == MotionEvent.ACTION_UP && longPressFired(widget, event)) {
                // 清掉按下时父类给链接加的高亮；不能再走 super，否则长按复制后抬手仍会点开链接
                Selection.removeSelection(buffer)
                return true
            }
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                // 事件坐标转换为 Layout 坐标（与绘制坐标系一致）
                val x = event.x - widget.totalPaddingLeft + widget.scrollX
                val y = event.y - widget.totalPaddingTop + widget.scrollY
                // 1) 代码框复制按钮
                for (span in buffer.getSpans(0, buffer.length, CodeBlockSpan::class.java)) {
                    val rect = span.buttonRect ?: continue
                    if (rect.contains(x, y)) {
                        copyToClipboard(widget.context, span.code)
                        span.markCopied()
                        widget.invalidate()
                        // 1.5s 后重绘，把「已复制」还原为「复制」
                        widget.postDelayed({ widget.invalidate() }, 1500)
                        return true
                    }
                }

                // 2) 正文图片（表情 img 带专用 scheme，不进入预览）
                if (imageCallback != null) {
                    val layout = widget.layout
                    if (layout != null) {
                        val line = layout.getLineForVertical(y.toInt())
                        val offset = layout.getOffsetForHorizontal(line, x)
                        val src = buffer.getSpans(offset, offset, ImageSpan::class.java)
                            .firstOrNull()?.source
                        if (src != null) {
                            imageCallback.invoke(src)
                            return true
                        }
                    }
                }
            }
            return super.onTouchEvent(widget, buffer, event)
        }

        /**
         * 本次手势的长按是否已经触发，判定与 View.onTouchEvent 一致：宿主有长按监听，
         * 且按住时长 ≥ 系统长按阈值。长按触发后 View 自己不会再补发点击，但
         * [LinkMovementMethod] 在抬手时无条件点开链接，必须在抬手时拦住
         * （否则长按复制评论的同时会跳转评论里的链接）。
         */
        private fun longPressFired(widget: TextView, event: MotionEvent): Boolean =
            widget.hasOnLongClickListeners() &&
                event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()

        private fun copyToClipboard(context: Context, code: String) {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return
            manager.setPrimaryClip(ClipData.newPlainText("code", code))
        }
    }

    /**
     * 正文表情的长按查看名称（评论、消息、文章正文共用）。
     *
     * 走 [View.OnTouchListener] 而非 MovementMethod：MovementMethod 在 `View.onTouchEvent` 之后执行，
     * 长按抬手时 View 仍会补发一次点击（评论正文会因此弹出回复框）；触摸监听命中表情时直接消费整段手势，
     * 可以同时跳过 onTouchEvent 的点击与长按逻辑。
     */
    private class EmojiNameTouchListener : View.OnTouchListener {
        private val handler = Handler(Looper.getMainLooper())

        /** 本次手势命中的表情；非空表示手势由我们接管 */
        private var pressedEmoji: EmojiImageSpan? = null
        private var downX = 0f
        private var downY = 0f
        private var longPressFired = false
        private var longPressRunnable: Runnable? = null

        override fun onTouch(v: View, event: MotionEvent): Boolean {
            val widget = v as? TextView ?: return false
            val buffer = widget.text as? Spannable ?: return false
            // 事件坐标转换为 Layout 坐标（与绘制坐标系一致）
            val x = event.x - widget.totalPaddingLeft + widget.scrollX
            val y = event.y - widget.totalPaddingTop + widget.scrollY
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val emoji = findEmojiSpan(widget, buffer, x, y) ?: return false
                    pressedEmoji = emoji
                    longPressFired = false
                    downX = x
                    downY = y
                    scheduleLongPress(widget, buffer, emoji)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (pressedEmoji == null) return false
                    val slop = ViewConfiguration.get(widget.context).scaledTouchSlop
                    if (abs(x - downX) > slop || abs(y - downY) > slop) {
                        // 手指划动 → 交给列表滚动，放弃长按
                        cancelLongPress()
                        pressedEmoji = null
                        return false
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    if (pressedEmoji == null) return false
                    val fired = longPressFired
                    reset()
                    // 长按已弹出名称气泡时不再触发点击；普通轻点照旧把点击透传给条目
                    if (!fired) clickThrough(widget)
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    if (pressedEmoji == null) return false
                    reset()
                    return true
                }
            }
            return false
        }

        /** 命中正文里的表情图（表情图按 2 倍行高绘制，命中区域按图片实际高度算） */
        private fun findEmojiSpan(widget: TextView, buffer: Spannable, x: Float, y: Float): EmojiImageSpan? {
            val layout = widget.layout ?: return null
            if (x < 0 || y < 0 || x > layout.width || y > layout.height) return null
            val slop = 6 * widget.resources.displayMetrics.density
            for (span in buffer.getSpans(0, buffer.length, EmojiImageSpan::class.java)) {
                val start = buffer.getSpanStart(span)
                val end = buffer.getSpanEnd(span)
                if (start < 0 || end <= start) continue
                val line = layout.getLineForOffset(start)
                val left = layout.getPrimaryHorizontal(start)
                val right = layout.getPrimaryHorizontal(end)
                val lineTop = layout.getLineTop(line).toFloat()
                val lineBottom = layout.getLineBottom(line).toFloat()
                val height = span.drawable?.bounds?.height()?.takeIf { it > 0 }?.toFloat()
                    ?: (lineBottom - lineTop)
                val top = lineBottom - height
                if (x >= left - slop && x <= right + slop && y >= top - slop && y <= lineBottom + slop) {
                    return span
                }
            }
            return null
        }

        private fun scheduleLongPress(widget: TextView, buffer: Spannable, span: EmojiImageSpan) {
            cancelLongPress()
            val runnable = Runnable {
                longPressRunnable = null
                // 列表回收复用后 TextView 可能已换成别的内容，旧 buffer 上的表情不再有意义
                if (!widget.isAttachedToWindow || widget.text !== buffer) return@Runnable
                longPressFired = true
                widget.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                EmojiNameTip.show(widget, buffer, span)
            }
            longPressRunnable = runnable
            handler.postDelayed(runnable, ViewConfiguration.getLongPressTimeout().toLong())
        }

        private fun cancelLongPress() {
            longPressRunnable?.let { handler.removeCallbacks(it) }
            longPressRunnable = null
        }

        private fun reset() {
            cancelLongPress()
            pressedEmoji = null
            longPressFired = false
        }

        /**
         * 轻点表情时整段手势被我们消费，这里补一次点击，保持原来的点击穿透行为：
         * TextView 装过 MovementMethod 后一定是 clickable 的，此时 performClick 与旧行为一致
         * （没挂监听就什么都不发生）；自身不可点击时找最近的可点击父容器。
         */
        private fun clickThrough(widget: View) {
            if (widget.isClickable) {
                widget.performClick()
                return
            }
            var view: View? = widget.parent as? View
            while (view != null) {
                if (view.hasOnClickListeners() || view.isClickable) {
                    view.performClick()
                    return
                }
                view = view.parent as? View
            }
        }
    }

    /**
     * 正文表情的长按名称气泡：在表情图正上方浮出「分类名_表情名」，
     * 约 1.6 秒自动消失，点外部也会消失；样式与表情面板的气泡保持一致。
     */
    private object EmojiNameTip {
        private val handler = Handler(Looper.getMainLooper())
        private var popup: PopupWindow? = null
        private val dismissRunnable = Runnable { dismiss() }

        fun show(anchor: TextView, buffer: Spanned, span: EmojiImageSpan) {
            dismiss()
            val layout = anchor.layout ?: return
            val start = buffer.getSpanStart(span)
            val end = buffer.getSpanEnd(span)
            if (start < 0 || end <= start) return
            if (!anchor.isAttachedToWindow) return

            val context = anchor.context
            val density = context.resources.displayMetrics.density
            val screenWidth = context.resources.displayMetrics.widthPixels
            val margin = (8 * density).toInt()
            val gap = (6 * density).toInt()
            val maxLabelWidth = minOf((248 * density).toInt(), screenWidth - margin * 2)

            val label = TextView(context).apply {
                text = span.emojiKey
                textSize = 12.5f
                gravity = Gravity.CENTER
                maxLines = 1
                maxWidth = maxLabelWidth
                ellipsize = TextUtils.TruncateAt.END
                setPadding(
                    (12 * density).toInt(), (6 * density).toInt(),
                    (12 * density).toInt(), (6 * density).toInt()
                )
                setBackgroundResource(R.drawable.bg_emoji_tip)
                setTextColor(ContextCompat.getColorStateList(context, R.color.filter_option_text))
            }
            val window = PopupWindow(
                label, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false
            ).apply {
                isOutsideTouchable = true
                elevation = 4 * density
                setOnDismissListener { if (popup === this) popup = null }
            }
            popup = window
            // 先测量再定位：宽度最多 maxLabelWidth（超长名截断），高度按内容
            label.measure(
                View.MeasureSpec.makeMeasureSpec(maxLabelWidth, View.MeasureSpec.AT_MOST),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )

            val location = IntArray(2)
            anchor.getLocationOnScreen(location)
            val line = layout.getLineForOffset(start)
            val left = layout.getPrimaryHorizontal(start)
            val right = layout.getPrimaryHorizontal(end)
            val lineBottom = layout.getLineBottom(line)
            val lineTop = layout.getLineTop(line)
            val height = span.drawable?.bounds?.height()?.takeIf { it > 0 } ?: (lineBottom - lineTop)
            // 表情图中心（屏幕坐标），气泡水平居中于它、紧贴其上方
            val emojiCenterX = location[0] + anchor.totalPaddingLeft - anchor.scrollX + ((left + right) / 2f).toInt()
            val emojiTopY = location[1] + anchor.totalPaddingTop - anchor.scrollY + (lineBottom - height)
            val maxLeft = (screenWidth - label.measuredWidth - margin).coerceAtLeast(margin)
            val x = (emojiCenterX - label.measuredWidth / 2).coerceIn(margin, maxLeft)
            val y = (emojiTopY - label.measuredHeight - gap).coerceAtLeast(margin)
            window.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
            handler.removeCallbacks(dismissRunnable)
            handler.postDelayed(dismissRunnable, 1600)
        }

        fun dismiss() {
            handler.removeCallbacks(dismissRunnable)
            val current = popup
            popup = null
            current?.dismiss()
        }
    }
}