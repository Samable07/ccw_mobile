package com.samable.ccw_mobile.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.text.Editable
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.ReplacementSpan
import android.util.AttributeSet
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.inputmethod.BaseInputConnection
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.EmojiManager
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 评论输入框（文章 / 作品 / 主页留言 / 消息中心四处共用）。
 *
 * 文本里的两种「内联对象」会被显示成**文本胶囊**，而不是一长串原始语法：
 * - markdown 图片 `![alt](url)` → 胶囊标签取 alt，空则「图片」，左侧带一个小图片图标；
 * - 站内表情 token `(分类名_表情名)` → 胶囊标签取表情名（必须是表情库里真实存在的）。
 *
 * 胶囊是 [ReplacementSpan]：宽度由内容算出，原始文本被整体覆盖绘制，视觉上只剩一颗圆角
 * 胶囊；胶囊右侧画一个 ×，点击 × 把这一整段（语法 + 内容）从输入框删除。点击胶囊本体则把
 * 光标落到胶囊前面，避免光标卡进语法中间。
 *
 * 输入框里的**真实文本始终是原始 markdown / 表情 token**，发送时 `text.toString()` 拿到的
 * 就是服务端需要的格式，不需要任何反向转换。
 */
class CapsuleEditText @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.editTextStyle
) : AppCompatEditText(context, attrs, defStyleAttr) {

    private companion object {
        /** markdown 图片：![alt](url)，url 不含空白与右括号（与 MarkdownRenderer 保持一致） */
        val IMAGE_REGEX = Regex("!\\[([^]\\n]{0,64})]\\([^)\\s]{1,512}\\)")

        /** 表情 token：(分类名_表情名)，分类名/表情名里不含括号与换行 */
        val EMOJI_REGEX = Regex("\\(([^()\\n]{1,60})_([^()\\n]{1,60})\\)")

        /** 图片胶囊没写 alt 时的占位文案 */
        const val IMAGE_LABEL = "图片"

        /** 单颗胶囊的最大宽度（超出则标签截断加省略号） */
        const val MAX_CAPSULE_WIDTH_DP = 200f
    }

    // ===================== 尺寸与画笔（构造期一次性备好，绘制时零分配） =====================

    private val density = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private val padLeft = dp(9f)
    private val padRight = dp(8f)
    private val iconSize = dp(12.5f)
    private val iconGap = dp(4f)
    private val labelGap = dp(6f)
    private val closeBox = dp(15f)

    /** 胶囊的理想高度；同时会写进行高，让胶囊所在行留出上下边距 */
    private val capsuleHeight = dp(21f)

    /** 标签最大可用宽度：预留图标 + × 的最宽情况，保证两种胶囊都不会超宽 */
    private val maxLabelWidth = dp(MAX_CAPSULE_WIDTH_DP) -
            (padLeft + padRight + closeBox + labelGap + iconSize + iconGap)

    private val labelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 12.5f, resources.displayMetrics
        )
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.2f)
        strokeCap = Paint.Cap.ROUND
    }

    private val rect = RectF()
    private val iconPath = Path()

    private val capsuleColor = ContextCompat.getColor(context, R.color.surface_raised)
    private val capsulePressedColor = ContextCompat.getColor(context, R.color.list_item_pressed)
    private val capsuleTextColor = ContextCompat.getColor(context, R.color.text_primary)
    private val capsuleIconColor = ContextCompat.getColor(context, R.color.text_secondary)
    private val closeColor = ContextCompat.getColor(context, R.color.text_secondary)

    // ===================== 状态 =====================

    /** 正在删除胶囊内容（避免重复进入） */
    private var syncing = false

    /** 手指按下时命中的胶囊与是否按在 × 上 */
    private var pressedSpan: CapsuleSpan? = null
    private var pressingClose = false

    /** 表情数据加载完成后的重绘回调（数据到位后把 token 变成胶囊） */
    private var emojiUnregister: Runnable? = null

    init {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (s != null) syncCapsules(s)
            }
        })
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        text?.let { syncCapsules(it) }
        EmojiManager.preload(context)
        if (emojiUnregister == null) {
            emojiUnregister = EmojiManager.addListener { text?.let { syncCapsules(it) } }
        }
    }

    override fun onDetachedFromWindow() {
        emojiUnregister?.run()
        emojiUnregister = null
        super.onDetachedFromWindow()
    }

    // ===================== 文本 → 胶囊的同步 =====================

    private data class Piece(val start: Int, val end: Int, val label: String, val isImage: Boolean)

    /**
     * 扫描全文，为所有「完整」的图片语法和表情 token 挂上胶囊 span，其余一律保持纯文本。
     * 内容没变化时直接返回，避免每次敲字都拆掉重挂（会让输入框反复重新排版）。
     */
    private fun syncCapsules(editable: Editable) {
        if (syncing) return
        val content = editable.toString()
        val wanted = ArrayList<Piece>()
        IMAGE_REGEX.findAll(content).forEach { m ->
            val alt = m.groupValues.getOrNull(1).orEmpty().trim()
            wanted += Piece(
                start = m.range.first,
                end = m.range.last + 1,
                label = fitLabel(alt.ifEmpty { IMAGE_LABEL }),
                isImage = true
            )
        }
        EMOJI_REGEX.findAll(content).forEach { m ->
            val inner = "${m.groupValues[1]}_${m.groupValues[2]}"
            if (EmojiManager.lookup(inner) != null) {
                wanted += Piece(
                    start = m.range.first,
                    end = m.range.last + 1,
                    label = fitLabel(m.groupValues[2]),
                    isImage = false
                )
            }
        }

        // 输入法正在组合的这段（拼音候选等）不加胶囊，等上屏后再处理
        val composingStart = BaseInputConnection.getComposingSpanStart(editable)
        val composingEnd = BaseInputConnection.getComposingSpanEnd(editable)
        val pieces = (if (composingStart < 0 || composingEnd <= composingStart) {
            wanted
        } else {
            wanted.filterNot { it.start < composingEnd && it.end > composingStart }
        }).sortedBy { it.start }

        val existing = editable.getSpans(0, editable.length, CapsuleSpan::class.java)
            .sortedBy { editable.getSpanStart(it) }
        val unchanged = existing.size == pieces.size && existing.indices.all { i ->
            val span = existing[i]
            val piece = pieces[i]
            editable.getSpanStart(span) == piece.start &&
                    editable.getSpanEnd(span) == piece.end &&
                    span.label == piece.label &&
                    span.isImage == piece.isImage
        }
        if (unchanged) return

        syncing = true
        try {
            existing.forEach { editable.removeSpan(it) }
            pressedSpan = null
            pieces.forEach { piece ->
                editable.setSpan(
                    CapsuleSpan(piece.label, piece.isImage),
                    piece.start,
                    piece.end,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        } finally {
            syncing = false
        }
    }

    /** 标签太长就截断加省略号，保证胶囊不超宽 */
    private fun fitLabel(raw: String): String {
        val label = raw.replace(Regex("\\s+"), " ").trim()
        if (label.isEmpty()) return label
        if (labelPaint.measureText(label) <= maxLabelWidth) return label
        var end = label.length
        while (end > 1 && labelPaint.measureText(label.substring(0, end) + "…") > maxLabelWidth) {
            end--
        }
        return label.substring(0, end) + "…"
    }

    // ===================== 胶囊 span =====================

    private inner class CapsuleSpan(val label: String, val isImage: Boolean) : ReplacementSpan() {

        /** 测量得到的宽度，绘制时直接复用，避免两边算法不一致出现错位 */
        private var width = 0f

        override fun getSize(
            paint: Paint,
            text: CharSequence?,
            start: Int,
            end: Int,
            fm: Paint.FontMetricsInt?
        ): Int {
            width = measureWidth(isImage, label)
            // 撑高行距：让胶囊所在行有足够高度，胶囊上下不被挤压（不影响纯文本行）
            if (fm != null) {
                val half = (capsuleHeight / 2f).roundToInt()
                if (-half < fm.ascent) fm.ascent = -half
                if (half > fm.descent) fm.descent = half
            }
            return width.toInt()
        }

        override fun draw(
            canvas: Canvas,
            text: CharSequence?,
            start: Int,
            end: Int,
            x: Float,
            top: Int,
            y: Int,
            bottom: Int,
            paint: Paint
        ) {
            if (width <= 0f) width = measureWidth(isImage, label)
            val w = width
            val height = min(capsuleHeight, (bottom - top).toFloat())
            val centerY = (top + bottom) / 2f
            rect.set(x, centerY - height / 2f, x + w, centerY + height / 2f)

            bgPaint.color = if (pressedSpan === this) capsulePressedColor else capsuleColor
            canvas.drawRoundRect(rect, height / 2f, height / 2f, bgPaint)

            var cursorX = x + padLeft
            if (isImage) {
                drawPhotoIcon(canvas, cursorX, centerY)
                cursorX += iconSize + iconGap
            }

            labelPaint.color = capsuleTextColor
            val textY = centerY - (labelPaint.descent() + labelPaint.ascent()) / 2f
            canvas.drawText(label, cursorX, textY, labelPaint)

            drawClose(canvas, x + w - padRight - closeBox / 2f, centerY)
        }

        /** 胶囊里的小图片图标：一个相框 + 太阳 + 山，纯线稿，随主题变色 */
        private fun drawPhotoIcon(canvas: Canvas, left: Float, centerY: Float) {
            val size = iconSize
            val top = centerY - size / 2f
            linePaint.color = capsuleIconColor
            val radius = dp(2.5f)
            canvas.drawRoundRect(left, top, left + size, top + size, radius, radius, linePaint)
            // 相框里的「太阳」
            bgPaint.color = capsuleIconColor
            canvas.drawCircle(left + size * 0.3f, top + size * 0.32f, size * 0.1f, bgPaint)
            // 相框里的「山」
            iconPath.reset()
            iconPath.moveTo(left + size * 0.14f, top + size * 0.82f)
            iconPath.lineTo(left + size * 0.46f, top + size * 0.42f)
            iconPath.lineTo(left + size * 0.78f, top + size * 0.82f)
            canvas.drawPath(iconPath, linePaint)
        }

        /** 胶囊右侧的 × */
        private fun drawClose(canvas: Canvas, centerX: Float, centerY: Float) {
            val arm = closeBox * 0.26f
            linePaint.color = closeColor
            linePaint.strokeWidth = dp(1.4f)
            canvas.drawLine(centerX - arm, centerY - arm, centerX + arm, centerY + arm, linePaint)
            canvas.drawLine(centerX - arm, centerY + arm, centerX + arm, centerY - arm, linePaint)
            linePaint.strokeWidth = dp(1.2f)
        }
    }

    /** 胶囊的绘制宽度（测量与命中判定共用同一套算法） */
    private fun measureWidth(isImage: Boolean, label: String): Float {
        var w = padLeft + padRight + closeBox + labelGap
        if (isImage) w += iconSize + iconGap
        return w + labelPaint.measureText(label)
    }

    // ===================== 触摸：点 × 删除、点本体定位光标 =====================

    private data class Hit(val span: CapsuleSpan, val onClose: Boolean)

    /** 找到 (x, y) 命中的胶囊；onClose 表示落点是否在右侧 × 的热区内 */
    private fun findCapsuleAt(x: Float, y: Float): Hit? {
        val editable = text ?: return null
        val layout = layout ?: return null
        val intY = y.toInt()
        for (span in editable.getSpans(0, editable.length, CapsuleSpan::class.java)) {
            val start = editable.getSpanStart(span)
            val end = editable.getSpanEnd(span)
            if (start < 0 || end <= start) continue
            val line = layout.getLineForOffset(start)
            if (intY < layout.getLineTop(line) || intY > layout.getLineBottom(line)) continue
            val left = layout.getPrimaryHorizontal(start)
            val right = layout.getPrimaryHorizontal(end)
            if (x < left || x > right) continue
            val closeWidth = padRight + closeBox + labelGap / 2f
            return Hit(span, x >= right - closeWidth)
        }
        return null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val hit = findCapsuleAt(event.x, event.y)
                if (hit != null) {
                    if (hit.onClose) {
                        // 按在 × 上：先高亮，抬手再删（避免误触直接删掉内容）
                        pressedSpan = hit.span
                        pressingClose = true
                        invalidate()
                    } else {
                        // 点在胶囊本体：光标落到胶囊前面，不进入语法中间
                        val editable = text
                        if (editable != null) {
                            val start = editable.getSpanStart(hit.span)
                            if (start >= 0) {
                                val needFocus = !hasFocus()
                                if (needFocus) requestFocus()
                                setSelection(start.coerceIn(0, editable.length))
                                if (needFocus) post { showKeyboard() }
                            }
                        }
                    }
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (pressingClose) {
                    val hit = findCapsuleAt(event.x, event.y)
                    if (hit == null || hit.span !== pressedSpan || !hit.onClose) {
                        pressedSpan = null
                        pressingClose = false
                        invalidate()
                    }
                    return true
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pressingClose) {
                    val span = pressedSpan
                    pressedSpan = null
                    pressingClose = false
                    invalidate()
                    if (event.actionMasked == MotionEvent.ACTION_UP && span != null) {
                        deleteCapsule(span)
                    }
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * 退格/删除键落在胶囊边界上时整颗删掉，别让它退化成半截语法。
     * （大多数输入法用 deleteSurroundingText 走不到这里，走到时体验更好，走不到也不影响。）
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val editable = text
            val del = event.keyCode == KeyEvent.KEYCODE_DEL
            val forwardDel = event.keyCode == KeyEvent.KEYCODE_FORWARD_DEL
            if (editable != null && (del || forwardDel) &&
                selectionStart >= 0 && selectionStart == selectionEnd
            ) {
                val cursor = selectionStart
                val target = editable.getSpans(0, editable.length, CapsuleSpan::class.java)
                    .firstOrNull {
                        if (del) editable.getSpanEnd(it) == cursor else editable.getSpanStart(it) == cursor
                    }
                if (target != null) {
                    deleteCapsule(target)
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** 点胶囊本体时若原先没有焦点，补一次软键盘（消费了手势，View 自己的"点击弹键盘"逻辑不会跑） */
    private fun showKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        imm.showSoftInput(this, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    /** 删除一整颗胶囊：语法 + 内容一起删，光标落在原位置 */
    private fun deleteCapsule(span: CapsuleSpan) {
        val editable = text ?: return
        val start = editable.getSpanStart(span)
        var end = editable.getSpanEnd(span)
        if (start < 0 || end <= start || end > editable.length) return
        // 顺手吃掉一侧多余的空白，避免删完留下双空格
        val before = if (start > 0) editable[start - 1] else ' '
        if (end < editable.length && editable[end] == ' ' && before == ' ') end++
        editable.delete(start, end)
        val cursor = start.coerceIn(0, editable.length)
        setSelection(cursor)
    }

    // ===================== 对外：把某段文本变成胶囊 =====================

    /**
     * 光标前紧挨着一颗胶囊时整颗删掉，返回 true（供表情面板的退格键复用，
     * 否则图片胶囊会被退格成半截 markdown 原文）。
     */
    fun deleteCapsuleBeforeCursor(): Boolean {
        val editable = text ?: return false
        val cursor = if (hasFocus()) maxOf(selectionStart, selectionEnd) else editable.length
        if (cursor <= 0) return false
        val target = editable.getSpans(0, editable.length, CapsuleSpan::class.java)
            .firstOrNull { editable.getSpanEnd(it) == cursor } ?: return false
        deleteCapsule(target)
        return true
    }

    /**
     * 主动为当前内容做一次胶囊化（一般不用调，文本变化时会自动同步；
     * 仅用于外部先 setText 再立刻读取视觉状态的场景）。
     */
    fun refreshCapsules() {
        text?.let { syncCapsules(it) }
    }
}
