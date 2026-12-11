package com.samable.ccw_mobile.ui.article

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Editable
import android.text.Layout
import android.text.Spanned
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.util.TypedValue
import android.widget.EditText
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.LinkCards
import kotlin.math.max

/**
 * 正文「所见即所得」渲染。
 *
 * 只改样式，不动文本：所有 Markdown 语法标记（`# `、`**`、`*`、`~`、`[[card:…]]` 的前后缀）
 * 都用「近乎 0 字号 + 全透明」折叠掉，正文内容按最终样式渲染。因此：
 * - 用户边写边看到成品效果，不必跳浏览器预览；
 * - 保存时仍然是同一份 Markdown 文本，[ArticleEditActivity.buildDraftContent] 的解析逻辑不用改。
 *
 * 每次输入变化后整体重刷（行数 × 行内扫描，O(n)），span 全部经过 [bucket] 记账，只清自己加的，
 * 不会误伤输入法的 composing span 与选区。
 */
object ArticleRichText {

    /** 只用作 setTag 的 key，与控件 id 无实际关系 */
    private val TAG_SPANS = R.id.et_content
    private val HEADING = Regex("^(#{1,6})\\s+")
    private val QUOTE = Regex("^>\\s?")
    private val LIST = Regex("^(\\s*)([-*+]|\\d+[.、)）])(\\s+)")
    private val CARD_LINE = Regex("^\\[\\[card:[wu]\\|[^|]*\\|(.*)\\]\\]$")
    private val CCW_LINE = Regex("^(\\[\\[ccw:\\d+\\|)([^\\]]*)(\\]\\])$")
    private val IMAGE_LINE = Regex("^(!\\[[^\\]]*\\]\\()(https?://[^)\\s]+)(\\))$")
    // 独占一整行的链接（Markdown 链接或裸 URL）：整行渲染成通栏链接卡片（与详情页一致）
    private val LINK_LINE = Regex("^\\s*(?:\\[([^\\]]*)\\]\\((https?://[^)\\s]+)\\)|(https?://[^)\\s]+))\\s*$")

    /**
     * 标题 1~6 相对正文的放大倍率（正文 17sp → H1~H6 = 22/20/18/17/16/15sp，文档式缓阶梯）。
     * 详情页在 [MarkdownRenderer.forceContentColors] 里把 Html.fromHtml 的
     * 1.5/1.4/1.3/1.2/1.1/1.0 重映射为同一组倍率，两侧所见即所得保持一致。
     */
    private val HEADING_SCALE = floatArrayOf(1.294f, 1.176f, 1.059f, 1.00f, 0.941f, 0.882f)

    /** 正文里超过这个长度就不做渲染，避免极端长文在输入时掉帧 */
    private const val MAX_RENDER_LENGTH = 60_000

    /** 宿主提供正文里的富内容（卡片 / 图片）；返回 null 时降级成文字标签 */
    interface SpanHost {
        /** 占位行 → 内联卡片；数据还没到返回 null */
        fun cardSpanFor(placeholderLine: String, widthPx: Int): ArticleCardSpan?

        /** 图片地址 → 内联图片；返回 null 时按文字标签显示 */
        fun imageSpanFor(url: String, widthPx: Int): ArticleImageSpan?

        /** 已保存文档里的原生图片块占位行（`[[ccw:3|图片]]`）→ 内联图片；不是图片返回 null */
        fun ccwImageSpanFor(placeholderLine: String, widthPx: Int): ArticleImageSpan?
    }

    /** 取一行里的图片地址（`![](url)`），没有返回 null */
    fun imageUrlOf(line: String): String? = IMAGE_LINE.find(line)?.groupValues?.get(2)

    // ===================== 光标处的样式回显（给底部工具栏用） =====================

    /** 块级样式：整行生效的那一类 */
    enum class BlockMark { NONE, HEADING, QUOTE, BULLET, ORDERED }

    /** 行内样式：由成对标记包住的那些 */
    enum class InlineMark { BOLD, ITALIC, UNDERLINE }

    /** 光标所在行的样式快照 */
    data class LineStyles(
        val block: BlockMark = BlockMark.NONE,
        val headingLevel: Int = 0,
        val inline: Set<InlineMark> = emptySet(),
    )

    /**
     * 读光标所在行的样式，用于工具栏高亮。
     *
     * 判定规则与 [Renderer] 完全一致（同一批正则、同一套行内扫描顺序），
     * 所以「工具栏亮着的按钮」和「屏幕上看到的格式」不会打架。
     * 卡片 / 图片 / 原生块占位行是富内容、不是文本样式，一律返回空。
     */
    fun stylesAt(text: CharSequence, cursor: Int): LineStyles {
        if (text.isEmpty()) return LineStyles()
        val pos = cursor.coerceIn(0, text.length)
        val lineStart = if (pos == 0) 0 else text.lastIndexOf('\n', pos - 1) + 1
        val lineEnd = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
        if (lineStart >= lineEnd) return LineStyles()

        val line = text.subSequence(lineStart, lineEnd).toString()
        val at = (pos - lineStart).coerceIn(0, line.length)

        // 富内容行不参与样式回显（卡片、图片、无法表达的原生块）
        if (CARD_LINE.containsMatchIn(line) ||
            CCW_LINE.containsMatchIn(line) ||
            IMAGE_LINE.containsMatchIn(line)
        ) {
            return LineStyles()
        }

        HEADING.find(line)?.let { m ->
            return LineStyles(BlockMark.HEADING, m.groupValues[1].length, inlineMarks(line, m.value.length, at))
        }
        QUOTE.find(line)?.let { m ->
            return LineStyles(BlockMark.QUOTE, 0, inlineMarks(line, m.value.length, at))
        }
        LIST.find(line)?.let { m ->
            val ordered = m.groupValues[2].first().isDigit()
            return LineStyles(
                if (ordered) BlockMark.ORDERED else BlockMark.BULLET,
                0,
                inlineMarks(line, m.value.length, at),
            )
        }
        return LineStyles(BlockMark.NONE, 0, inlineMarks(line, 0, at))
    }

    /** 光标处的标题级别；0 = 正文（供工具栏 toggle 用，避免另写一套正则） */
    fun headingLevelAt(text: CharSequence, cursor: Int): Int = stylesAt(text, cursor).headingLevel

    /**
     * 找出光标所在的、指定行内样式的「内容区间」（不含两侧标记，闭区间）。
     *
     * 供工具栏做「再点一次取消格式」用：[ArticleEditActivity] 拿到内容区间后，
     * 只要在 `first` 之前、`last + 1` 之后各删掉与标记等长的字符即可还原，
     * 对 `***粗斜***` 这种叠加标记同样成立（删外侧两个 `*` 留斜体）。
     *
     * 扫描顺序与 [Renderer.inlineFormats] 一致，找不到返回 null。
     */
    fun inlineRunAt(text: CharSequence, cursor: Int, mark: InlineMark): IntRange? {
        if (text.isEmpty()) return null
        val pos = cursor.coerceIn(0, text.length)
        val lineStart = if (pos == 0) 0 else text.lastIndexOf('\n', pos - 1) + 1
        val lineEnd = text.indexOf('\n', pos).let { if (it < 0) text.length else it }
        if (lineStart >= lineEnd) return null
        val line = text.subSequence(lineStart, lineEnd).toString()
        val at = (pos - lineStart).coerceIn(0, line.length)

        fun run(open: Int, contentStart: Int, contentEnd: Int): IntRange? {
            if (at < contentStart || at > contentEnd) return null
            if (contentStart >= contentEnd) return null
            return (lineStart + contentStart)..(lineStart + contentEnd - 1)
        }

        var i = 0
        while (i < line.length) {
            if (line.startsWith("***", i)) {
                val e = line.indexOf("***", i + 3)
                if (e in (i + 4)..(line.length - 3)) {
                    if (mark == InlineMark.BOLD || mark == InlineMark.ITALIC) {
                        run(i, i + 3, e)?.let { return it }
                    }
                    i = e + 3
                    continue
                }
            }
            if (line.startsWith("**", i)) {
                val e = line.indexOf("**", i + 2)
                if (e in (i + 3)..(line.length - 2)) {
                    if (mark == InlineMark.BOLD) run(i, i + 2, e)?.let { return it }
                    i = e + 2
                    continue
                }
            }
            if (line[i] == '*' && i + 1 < line.length && line[i + 1] != '*') {
                val e = line.indexOf('*', i + 1)
                if (e in (i + 2)..(line.length - 1) && (e == line.length - 1 || line[e + 1] != '*')) {
                    if (mark == InlineMark.ITALIC) run(i, i + 1, e)?.let { return it }
                    i = e + 1
                    continue
                }
            }
            if (line[i] == '~' && i + 1 < line.length) {
                val e = line.indexOf('~', i + 1)
                if (e in (i + 2)..(line.length - 1)) {
                    if (mark == InlineMark.UNDERLINE) run(i, i + 1, e)?.let { return it }
                    i = e + 1
                    continue
                }
            }
            i++
        }
        return null
    }

    /**
     * 按 [Renderer.inlineFormats] 的同一套规则扫描 [from] 之后的行内标记，
     * 返回光标落在其中的那些。标记本身（`**`）不算，只有夹在两侧标记之间才算。
     */
    private fun inlineMarks(line: String, from: Int, at: Int): Set<InlineMark> {
        val marks = linkedSetOf<InlineMark>()
        var i = from
        while (i < line.length) {
            if (line.startsWith("***", i)) {
                val e = line.indexOf("***", i + 3)
                if (e in (i + 4)..(line.length - 3)) {
                    if (at in (i + 3)..e) {
                        marks += InlineMark.BOLD
                        marks += InlineMark.ITALIC
                    }
                    i = e + 3
                    continue
                }
            }
            if (line.startsWith("**", i)) {
                val e = line.indexOf("**", i + 2)
                if (e in (i + 3)..(line.length - 2)) {
                    if (at in (i + 2)..e) marks += InlineMark.BOLD
                    i = e + 2
                    continue
                }
            }
            if (line[i] == '*' && i + 1 < line.length && line[i + 1] != '*') {
                val e = line.indexOf('*', i + 1)
                if (e in (i + 2)..(line.length - 1) && (e == line.length - 1 || line[e + 1] != '*')) {
                    if (at in (i + 1)..e) marks += InlineMark.ITALIC
                    i = e + 1
                    continue
                }
            }
            if (line[i] == '~' && i + 1 < line.length) {
                val e = line.indexOf('~', i + 1)
                if (e in (i + 2)..(line.length - 1)) {
                    if (at in (i + 1)..e) marks += InlineMark.UNDERLINE
                    i = e + 1
                    continue
                }
            }
            i++
        }
        // 刚点按钮插入的空标记对（`**|**`）还没内容，正则扫不到，单独认一下
        if (marks.isEmpty()) marks += emptyPairMarks(line, at)
        return marks
    }

    /** 光标正好夹在一对空标记中间时算激活 */
    private fun emptyPairMarks(line: String, at: Int): Set<InlineMark> = when {
        pairAt(line, at, "***") -> setOf(InlineMark.BOLD, InlineMark.ITALIC)
        pairAt(line, at, "**") -> setOf(InlineMark.BOLD)
        pairAt(line, at, "*") -> setOf(InlineMark.ITALIC)
        pairAt(line, at, "~") -> setOf(InlineMark.UNDERLINE)
        else -> emptySet()
    }

    private fun pairAt(line: String, at: Int, delim: String): Boolean =
        at - delim.length >= 0 && at + delim.length <= line.length &&
            line.regionMatches(at - delim.length, delim, 0, delim.length) &&
            line.regionMatches(at, delim, 0, delim.length)

    fun render(et: EditText, host: SpanHost? = null) {
        val text = et.text ?: return
        val spans = bucket(et)
        if (text.length > MAX_RENDER_LENGTH) {
            clearSpans(text, spans)
            return
        }
        et.beginBatchEdit()
        try {
            clearSpans(text, spans)
            val raw = text.toString()
            if (raw.isEmpty()) return
            val palette = Palette(et.context)
            // 卡片宽度按编辑区可用宽度算；首帧布局还没完成时用屏宽兜底
            val metrics = et.resources.displayMetrics
            val contentWidth = (et.width - et.paddingLeft - et.paddingRight).takeIf { it > 0 }
                ?: (metrics.widthPixels - (56 * metrics.density).toInt())
            var lineStart = 0
            while (lineStart <= raw.length) {
                val nl = raw.indexOf('\n', lineStart)
                val lineEnd = if (nl < 0) raw.length else nl
                if (lineEnd > lineStart) {
                    Renderer(et, text, raw, spans, palette, host, contentWidth).line(lineStart, lineEnd)
                }
                if (nl < 0) break
                lineStart = nl + 1
            }
        } finally {
            et.endBatchEdit()
        }
    }

    // ===================== span 记账 =====================

    @Suppress("UNCHECKED_CAST")
    private fun bucket(et: EditText): MutableList<Any> =
        (et.getTag(TAG_SPANS) as? MutableList<Any>)
            ?: mutableListOf<Any>().also { et.setTag(TAG_SPANS, it) }

    private fun clearSpans(text: Editable, spans: MutableList<Any>) {
        spans.forEach { if (text.getSpanStart(it) >= 0) text.removeSpan(it) }
        spans.clear()
    }

    // ===================== 单行渲染 =====================

    private class Renderer(
        private val et: EditText,
        private val text: Editable,
        private val raw: String,
        private val applied: MutableList<Any>,
        private val palette: Palette,
        private val host: SpanHost?,
        private val contentWidth: Int,
    ) {

        fun line(start: Int, end: Int) {
            val line = raw.substring(start, end)

            // 1) 标题：整行放大加粗，`# ` 折叠
            HEADING.find(line)?.let { m ->
                val level = m.groupValues[1].length
                add(SizeSpan(HEADING_SCALE[level - 1]), start, end)
                add(StyleSpan(Typeface.BOLD), start, end)
                add(ForegroundColorSpan(palette.primary), start, end)
                hide(start, start + m.value.length)
                inlineFormats(start + m.value.length, end)
                return
            }

            // 2) 卡片占位行：整行换成一张真实的卡片（数据没到就先显示文字标签）
            CARD_LINE.find(line)?.let { m ->
                val cardSpan = host?.cardSpanFor(line, contentWidth)
                if (cardSpan != null) {
                    add(cardSpan, start, end)
                    return
                }
                val prefixLen = m.value.length - m.groupValues[1].length - 2
                hide(start, start + prefixLen)
                hide(end - 2, end)
                val bodyStart = start + prefixLen
                add(StyleSpan(Typeface.BOLD), bodyStart, end - 2)
                add(ForegroundColorSpan(palette.accent), bodyStart, end - 2)
                add(BackgroundColorSpan(palette.block), bodyStart, end - 2)
                return
            }

            // 3) 原生块占位：能还原成图片的直接画图，其余只显示类型名
            CCW_LINE.find(line)?.let { m ->
                val imageSpan = host?.ccwImageSpanFor(line, contentWidth)
                if (imageSpan != null) {
                    add(imageSpan, start, end)
                    return
                }
                hide(start, start + m.groupValues[1].length)
                hide(end - 2, end)
                val bodyStart = start + m.groupValues[1].length
                add(ForegroundColorSpan(palette.secondary), bodyStart, end - 2)
                add(BackgroundColorSpan(palette.block), bodyStart, end - 2)
                return
            }

            // 4) 图片行：整行换成一张真图（还没加载出来时按文字标签显示）
            IMAGE_LINE.find(line)?.let { m ->
                val group1 = m.groupValues[1]           // "![alt]("
                val url = m.groupValues[2]
                val imageSpan = host?.imageSpanFor(url, contentWidth)
                if (imageSpan != null) {
                    add(imageSpan, start, end)
                    return
                }
                val altLen = (group1.length - 4).coerceAtLeast(0)
                val altStart = start + 2
                val altEnd = altStart + altLen
                val urlStart = start + group1.length
                val urlEnd = urlStart + url.length

                hide(start, start + 2)                  // "!["
                hide(altEnd, altEnd + 2)                // "]("
                hide(urlEnd, urlEnd + 1)                // ")"
                // URL 只留文件名，域名与路径折叠掉
                val slash = url.lastIndexOf('/')
                if (slash > 0) hide(urlStart, urlStart + slash + 1)

                val labelStart = if (altLen > 0) altStart else urlStart + slash + 1
                if (labelStart < urlEnd) {
                    add(BackgroundColorSpan(palette.block), labelStart, urlEnd)
                    add(ForegroundColorSpan(palette.secondary), labelStart, urlEnd)
                    add(SizeSpan(0.86f), labelStart, urlEnd)
                }
                return
            }

            // 5) 独占一行的链接（Markdown 链接或裸 URL）：整行渲染成通栏链接卡片（评论区链接卡片同款）
            LINK_LINE.find(line)?.let { m ->
                val markdownText = m.groupValues[1]
                val markdownUrl = m.groupValues[2]
                val bareUrl = m.groupValues[3]
                val url = markdownUrl.ifEmpty { bareUrl }
                val linkText = when {
                    markdownText.isNotEmpty() -> markdownText
                    markdownUrl.isNotEmpty() -> markdownUrl
                    else -> bareUrl
                }
                val kind = LinkCards.resolve(url)?.kind ?: LinkCards.Kind.LINK
                add(
                    LinkCards.LinkCardSpan(
                        et.context, kind, url, url, linkText, et.paint.textSize
                    ) { contentWidth },
                    start, end
                )
                return
            }

            // 6) 引用：整行次级色 + 左侧 2dp 细线（与摘要竖线同一根线，不抢戏），`> ` 折叠
            QUOTE.find(line)?.let { m ->
                add(QuoteBarSpan(palette.quoteBar), start, end)
                add(ForegroundColorSpan(palette.secondary), start, end)
                hide(start, start + m.value.length)
                inlineFormats(start + m.value.length, end)
                return
            }

            // 7) 列表：保留符号但用正文色，安静让位给内容
            LIST.find(line)?.let { m ->
                val markStart = start + m.groupValues[1].length
                val markEnd = markStart + m.groupValues[2].length
                add(ForegroundColorSpan(palette.primary), markStart, markEnd)
                inlineFormats(start + m.value.length, end)
                return
            }

            // 8) 普通段落
            inlineFormats(start, end)
        }

        /** 扫描 [from, to) 内的行内标记：***粗斜*** > **粗** > *斜* > ~下划线~ > [链接](url) */
        private fun inlineFormats(from: Int, to: Int) {
            var i = from
            while (i < to) {
                if (matchDelim(i, to, "***")) {
                    val e = raw.indexOf("***", i + 3)
                    if (e in (i + 4)..(to - 3)) {
                        add(StyleSpan(Typeface.BOLD_ITALIC), i + 3, e)
                        hide(i, i + 3)
                        hide(e, e + 3)
                        i = e + 3
                        continue
                    }
                }
                if (matchDelim(i, to, "**")) {
                    val e = raw.indexOf("**", i + 2)
                    if (e in (i + 3)..(to - 2)) {
                        add(StyleSpan(Typeface.BOLD), i + 2, e)
                        hide(i, i + 2)
                        hide(e, e + 2)
                        i = e + 2
                        continue
                    }
                }
                // Markdown 链接：标记折叠，文本按强调色 + 下划线渲染（与详情页文字链接一致）
                if (raw[i] == '[') {
                    val close = raw.indexOf(']', i + 1)
                    if (close in (i + 1)..(to - 4) && raw.startsWith("](", close + 1)) {
                        val urlEnd = raw.indexOf(')', close + 2)
                        if (urlEnd in (close + 3)..(to - 1)) {
                            val url = raw.substring(close + 2, urlEnd)
                            if (url.startsWith("http://") || url.startsWith("https://")) {
                                add(ForegroundColorSpan(palette.accent), i + 1, close)
                                add(UnderlineSpan(), i + 1, close)
                                hide(i, i + 1)              // "["
                                hide(close, close + 2)      // "]("
                                hide(urlEnd, urlEnd + 1)    // ")"
                                i = urlEnd + 1
                                continue
                            }
                        }
                    }
                }
                if (raw[i] == '*' && i + 1 < to && raw[i + 1] != '*') {
                    val e = raw.indexOf('*', i + 1)
                    if (e in (i + 2)..(to - 1) && (e == to - 1 || raw[e + 1] != '*')) {
                        add(StyleSpan(Typeface.ITALIC), i + 1, e)
                        hide(i, i + 1)
                        hide(e, e + 1)
                        i = e + 1
                        continue
                    }
                }
                if (raw[i] == '~' && i + 1 < to) {
                    val e = raw.indexOf('~', i + 1)
                    if (e in (i + 2)..(to - 1)) {
                        add(UnderlineSpan(), i + 1, e)
                        hide(i, i + 1)
                        hide(e, e + 1)
                        i = e + 1
                        continue
                    }
                }
                i++
            }
        }

        private fun matchDelim(i: Int, to: Int, delim: String): Boolean =
            i + delim.length <= to && raw.startsWith(delim, i)

        private fun add(span: Any, start: Int, end: Int) {
            if (start < 0 || end > text.length || start >= end) return
            text.setSpan(span, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            applied.add(span)
        }

        private fun hide(start: Int, end: Int) {
            add(MarkSpan(), start, end)
        }
    }

    /** 把语法标记折叠掉：字宽缩到几乎为 0 且全透明（文本内容不变，光标索引也不受影响） */
    private class MarkSpan : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) {
            paint.textSize = max(1f, paint.textSize * 0.02f)
        }

        override fun updateDrawState(paint: TextPaint) {
            paint.textSize = max(1f, paint.textSize * 0.02f)
            paint.color = Color.TRANSPARENT
            paint.isUnderlineText = false
            paint.bgColor = 0
        }
    }

    /** 按倍率缩放字号（相对当前字号做乘法，可安全叠加在其它 span 之外） */
    private class SizeSpan(private val factor: Float) : MetricAffectingSpan() {
        override fun updateMeasureState(paint: TextPaint) {
            paint.textSize *= factor
        }

        override fun updateDrawState(paint: TextPaint) {
            paint.textSize *= factor
        }
    }

    /**
     * 引用行左侧的竖线（与详情页 MarkdownRenderer 的引用条同款）：
     * 2dp 细线 + 12dp 整行缩进，颜色随日/夜取 md_quote_bar（白天与 divider 同值）。
     */
    private class QuoteBarSpan(private val barColor: Int) : LeadingMarginSpan {
        private val d = android.content.res.Resources.getSystem().displayMetrics.density

        override fun getLeadingMargin(first: Boolean) = ((2 + 12) * d).toInt()

        override fun drawLeadingMargin(
            c: Canvas, p: Paint, x: Int, dir: Int,
            top: Int, baseline: Int, bottom: Int,
            text: CharSequence, start: Int, end: Int,
            first: Boolean, layout: Layout
        ) {
            val old = p.color
            p.color = barColor
            c.drawRoundRect(x.toFloat(), top.toFloat(), x + dir * 2 * d, bottom.toFloat(), 1 * d, 1 * d, p)
            p.color = old
        }
    }

    private class Palette(context: Context) {
        val primary: Int = ContextCompat.getColor(context, R.color.text_primary)
        val secondary: Int = ContextCompat.getColor(context, R.color.text_secondary)
        val block: Int = ContextCompat.getColor(context, R.color.background)
        val quoteBar: Int = ContextCompat.getColor(context, R.color.md_quote_bar)
        val accent: Int = run {
            val tv = TypedValue()
            if (context.theme.resolveAttribute(R.attr.accentColor, tv, true)) {
                if (tv.resourceId != 0) ContextCompat.getColor(context, tv.resourceId) else tv.data
            } else {
                ContextCompat.getColor(context, R.color.accent_teal)
            }
        }
    }
}
