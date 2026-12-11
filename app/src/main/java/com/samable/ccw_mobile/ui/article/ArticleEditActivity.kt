package com.samable.ccw_mobile.ui.article

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.LruCache
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.ImageViewCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.samable.ccw_mobile.ui.widget.BottomSheetChooser
import com.samable.ccw_mobile.ui.widget.EditHistory
import com.samable.ccw_mobile.ui.widget.ToolbarEditText
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.widget.AppDialog
import com.samable.ccw_mobile.utils.CommunityApi
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.LinkCards
import com.samable.ccw_mobile.utils.OssUploader
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * 文章编辑页（重写版）。
 *
 * ## 交互结构
 * 顶栏：返回 / 标题 + 保存状态 / 撤销 · 重做 · 发布
 * 滚动区：16:9 封面 → 标题 → 分类标签（单行可横滑）→ 摘要 → 正文
 * 底栏：格式工具栏（H1~H6 / 粗体 / 斜体 / 下划线 / 图片 / 链接 / 列表 / 有序列表 / 引用 /
 * 作品卡片 / 用户卡片），贴键盘上沿、可横滑。光标落在某个 Markdown 样式里时，对应按钮立刻变成
 * 「强调色图标 + 圆角矩形淡色块」；卡片、图片是插入动作而非状态，不参与回显。
 * 保存只有自动保存（3 秒防抖 + 退出兜底），不提供手动「存草稿」按钮。
 *
 * ## 编辑手感（对标成熟富文本编辑器）
 * - **标题平铺**：H1~H6 六个按钮直接排在工具栏最前，点哪个设哪一级，再点同一级回到正文；
 * - **格式可来回切**：加粗/斜体/下划线再点一次即取消，能识别 `***粗斜***` 这类叠加标记，
 *   空标记对（`**|**`）再点一次直接收掉，不会越点越乱；跨行选区按行各包一对标记；
 * - **回车跟手**：列表里回车自动续下一项（有序列表序号自增）、引用里回车继续引用、
 *   空列表项回车退出列表、标题行回车回到正文；
 * - **撤销 / 重做**：按打字停顿合并成一步（[EditHistory]），格式化按钮的改动也能撤回；
 * - **光标不跑丢**：工具栏按钮不抢焦点，格式操作后把光标滚回可视区；点正文下方空白即回到写作；
 * - **字数只算正文**：Markdown 标记、图片与卡片占位行不计入。
 *
 * ## 保存逻辑（与网页端一致，但更稳）
 * - 任何输入变更 → 标记 dirty → 3 秒防抖自动存草稿；空文档不落库（避免「未命名」僵尸草稿）；
 * - 首次保存走 POST /post/create（带 draftContent，一次到位），之后始终 POST /post/update；
 * - 保存期间继续输入不会被丢弃：用 generation 计数比对，改动仍在则再存一轮；
 * - 顶栏状态实时显示 未保存 / 正在保存… / 已保存到草稿箱 / 保存失败（可点重试）。
 *
 * ## 发布逻辑
 * 校验（标题 / 正文 / 标签）→ 先落草稿（create+update）→ 认证等级兜底提示 → POST /post/publish。
 * publish 以业务码为准：code=="200" 成功、"10001" 敏感信息、其它按 msg 提示。
 *
 * 正文编辑区是「所见即所得」的：输入的同时由 [ArticleRichText] 把 Markdown 标记就地染成最终样式
 * （语法符号折叠、标题放大加粗、粗体/斜体/下划线实时生效），不必跳浏览器预览。样式只改 span，
 * 文本内容不变，所以下面这套 ⇄ 转换仍然照旧。
 *
 * 正文仍是「Markdown 子集 ⇄ Draft.js blocks」双向转换：
 * `# `~`###### ` 标题（工具栏 H1~H6 直接点，再点同一级回到正文）、`> ` 引用、
 * `- ` / `1. ` 列表、`**粗体**`、`*斜体*`、`***粗斜体***`、`~下划线~`、`![](url)` 图片；
 * 作品卡片 / 用户卡片落成占位行 `[[card:w|oid|标题]]` / `[[card:u|oid|昵称]]`，
 * 保存时转成网页端同款实体（project/WORK_CARD、user/RICH）；显示上由 [ArticleCardSpan]
 * 原地换成 item_work_card / item_user_card 的真实卡片，卡片就嵌在正文文字流里，
 * 点它直接进入卡片编辑（切换作品/用户 / 删除），选中卡片时正文不聚焦、不显示光标；
 * 正文图片同理由 [ArticleImageSpan] 内联绘制，点它弹「切换图片 / 删除图片」，选中态与卡片一致。
 * 本编辑器无法表达的内容块（链接卡片/视频/表格/蓝图等）保留为「[[ccw:块序号|类型]]」占位行，
 * 保存时原样还原，避免无损内容被破坏。
 */
class ArticleEditActivity : BaseActivity() {

    // ===================== 视图 =====================

    private lateinit var etTitle: EditText
    private lateinit var etExcerpt: EditText
    private lateinit var etContent: ToolbarEditText
    private lateinit var tvHeaderTitle: TextView
    private lateinit var tvSaveState: TextView
    private lateinit var tvCharCount: TextView
    private lateinit var btnPublish: TextView
    private lateinit var ivCoverPreview: ImageView
    private lateinit var chipGroup: ChipGroup
    private lateinit var coverPlaceholder: View
    private lateinit var coverLoading: View
    private lateinit var coverActions: View
    private lateinit var flCover: View
    private lateinit var btnUndo: ImageView
    private lateinit var btnRedo: ImageView

    // ===================== 正文 WebView 编辑器（设置「文章 > webview 渲染内容」开启时启用） =====================

    private lateinit var webEditorView: WebView
    private var webEditor: ArticleEditorWebView? = null

    /** 当前是否由 WebView 承担正文的显示与输入（et_content 隐藏，作为 Markdown 数据的载体） */
    private var webEditorActive = false

    /** 正在把 WebView 回传的 Markdown 写回 et_content：期间不回推、不重排，避免光标被重置 */
    private var applyingFromWeb = false

    /** WebView 里当前的光标选区（Markdown 字符偏移），工具栏插入/格式化都以它为准 */
    private var webSelStart = 0
    private var webSelEnd = 0

    /** WebView 最新汇报的光标纵向位置（CSS px = dp） */
    private var lastCaretTopDp = 0
    private var lastCaretBottomDp = 0

    /** 程序化插入后要让 WebView 把光标落到的位置（占位行 / 文本），用一次就清掉 */
    private var pendingFocusLine: String? = null
    private var pendingFocusText: String? = null

    /** 点工具栏插入时的光标位置（选图 / 填链接都是异步的，回来时光标可能已被重置） */
    private var pendingInsertStart = -1

    /** H1~H6 六个按钮，点哪个设哪一级，再点同一级回到正文 */
    private val headingButtonIds = intArrayOf(
        R.id.btn_heading_1, R.id.btn_heading_2, R.id.btn_heading_3,
        R.id.btn_heading_4, R.id.btn_heading_5, R.id.btn_heading_6
    )

    /** 正文撤销 / 重做栈 */
    private lateinit var history: EditHistory

    /** 自己在补列表前缀时置位，避免「自己触发自己」 */
    private var autoContinuing = false

    /** 回车续行 / 退出列表用的行首识别（与 [ArticleRichText] 的渲染规则保持一致） */
    private val listLineRegex = Regex("^(\\s*)([-*+]|\\d+[.、)）])(\\s+)")
    private val quoteLineRegex = Regex("^(\\s*)>\\s?")

    /** 工具栏里会回显「当前光标样式」的按钮（卡片 / 图片不算）：按钮 → 是否激活。文字/图标混合，按 View 登记 */
    private lateinit var styleButtons: List<Pair<View, (ArticleRichText.LineStyles) -> Boolean>>

    private var accentColor: Int = 0

    /** 工具栏图标的常态色，与 XML 里 @color/icon_secondary 同源，日夜各自一份 */
    private var toolIconIdleColor: Int = 0

    /** 常态 / 激活态图标色，缓存成 ColorStateList，选区每次移动都复用 */
    private val toolIdleTint: ColorStateList by lazy { ColorStateList.valueOf(toolIconIdleColor) }
    private val toolActiveTint: ColorStateList by lazy { ColorStateList.valueOf(accentColor) }

    /** 工具栏图标的内边距（px），取自 Widget.Ccw.ToolIcon 的 6dp；换背景后要按它还原，见 applyToolState */
    private var toolIconPadding: Int = -1

    // ===================== 状态 =====================

    private enum class SaveState { BLANK, DIRTY, SAVING, SAVED, FAILED }

    private var editingOid: String? = null
    private var slug: String? = null
    private var coverUrl: String = ""
    private var originalDraft: JSONObject? = null

    private var saveState = SaveState.BLANK
    private var hasPendingChanges = false

    /** 每次输入自增，用来判断保存期间是否又改了内容 */
    private var editGeneration = 0

    /** 回填数据期间不触发 dirty / 自动保存 */
    private var suppressWatchers = true

    private var saving = false
    private var publishing = false
    private var uploadingCover = false

    private var authRankFetched = false
    private var authRank: String? = null
    private var blueprintNotified = false

    /** 已插入卡片的展示数据缓存，key = "w:oid" / "u:oid" */
    private val cardCache = LinkedHashMap<String, ArticleCards.Info>()

    /** 已经发起过拉取的卡片，避免重复请求 */
    private val cardFetching = mutableSetOf<String>()

    /** 卡片拉取失败次数（最多重试 3 次） */
    private val cardFetchAttempts = mutableMapOf<String, Int>()

    /** 正文里已生成的内联卡片 span，key = "第几次出现|占位行文本"（避免同一内容多次插入时互相覆盖） */
    private val cardSpans = LinkedHashMap<String, ArticleCardSpan>()
    private val cardUsage = mutableMapOf<String, Int>()
    private val imageUsage = mutableMapOf<String, Int>()

    /** 正文触摸起点 / 按下时刻，用来区分「点击卡片/图片」和「滑动滚动、长按选词」 */
    private var tapDownX = 0f
    private var tapDownY = 0f
    private var tapDownTime = 0L

    /** 按下时命中的卡片 / 图片（存 ref、url，避免渲染刷新重建 span 后引用失效） */
    private var cardTapRef: ArticleCards.Ref? = null
    private var imageTapUrl: String? = null
    private var linkTapUrl: String? = null
    private var linkTapSpanStart: Int = -1

    /** 按下媒体前的光标位置：点卡片/图片不该把光标挪进媒体行 */
    private var caretBeforeTap = 0

    /** 「切换图片」时待替换的旧图地址，选图结果回来后读取 */
    private var pendingReplaceImageUrl: String? = null

    private val handler = Handler(Looper.getMainLooper())
    private val autoSaveTask = Runnable { autoSave() }

    /** 正文「所见即所得」样式刷新：合并到下一帧执行，避免每个按键都全量重排 */
    private val richStyleTask = Runnable {
        // 同一张卡片/图片可能在正文里出现多次，每轮渲染重新按出现次序分配 span 实例
        cardUsage.clear()
        imageUsage.clear()
        ArticleRichText.render(etContent, richHost)
        refreshToolbarState()
    }

    /** 正文渲染宿主：卡片与图片都由这里现场生成（数据没到就先退回文字标签） */
    private val richHost = object : ArticleRichText.SpanHost {
        override fun cardSpanFor(placeholderLine: String, widthPx: Int): ArticleCardSpan? =
            buildCardSpan(placeholderLine, widthPx)

        override fun imageSpanFor(url: String, widthPx: Int): ArticleImageSpan? =
            buildImageSpan(url, widthPx)

        override fun ccwImageSpanFor(placeholderLine: String, widthPx: Int): ArticleImageSpan? {
            val url = resolveCcwImageUrl(placeholderLine) ?: return null
            return buildImageSpan(url, widthPx)
        }
    }

    /** 可选的分类标签（与网页端 selectTag:true 的 7 项一致） */
    private val tagPairs: List<Pair<Int, String>> = listOf(
        R.id.chip_tag_free to "自由讨论",
        R.id.chip_tag_tutorial to "教程",
        R.id.chip_tag_game_guide to "游戏攻略",
        R.id.chip_tag_novel to "小说连载",
        R.id.chip_tag_help to "创作求助",
        R.id.chip_tag_midnight to "午夜新闻转播",
        R.id.chip_tag_studio to "工作室"
    )

    // ===================== 生命周期 =====================

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_article_edit)

        bindViews()
        editingOid = intent.getStringExtra(EXTRA_OID)
        tvHeaderTitle.setText(
            if (editingOid == null) R.string.article_edit_title else R.string.article_edit_title_edit
        )

        setupActions()
        setupWatchers()
        setupBodyWebEditor()
        bindBottomBarInsets()
        updateCharCount()
        refreshSaveStateUi()
        refreshActionButtons()

        // 首帧还没量出宽度时，卡片/图片用的是兜底宽度；布局完成后再刷一次
        etContent.post { scheduleRichStyle() }

        editingOid?.let { loadDetail(it) }
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // 视图状态（EditText 文本、chip 勾选）恢复完成后再放开监听
        suppressWatchers = false
        // 旋转 / 重建后恢复出来的正文不该被撤销回空文档
        if (::history.isInitialized) history.reset()
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(autoSaveTask)
        // 离开页面时把未保存内容落盘（发布中不打断）
        if (hasPendingChanges && !saving && !publishing && hasSomethingToSave()) {
            save(silent = true)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacks(autoSaveTask)
        handler.removeCallbacks(richStyleTask)
        if (::history.isInitialized) history.release()
        webEditor?.destroy()
        webEditor = null
    }

    private fun bindViews() {
        etTitle = findViewById(R.id.et_title)
        etExcerpt = findViewById(R.id.et_excerpt)
        etContent = findViewById(R.id.et_content)
        tvHeaderTitle = findViewById(R.id.tv_header_title)
        tvSaveState = findViewById(R.id.tv_save_state)
        tvCharCount = findViewById(R.id.tv_char_count)
        btnPublish = findViewById(R.id.btn_publish)
        ivCoverPreview = findViewById(R.id.iv_cover_preview)
        chipGroup = findViewById(R.id.chip_group_tags)
        coverPlaceholder = findViewById(R.id.cover_placeholder)
        coverLoading = findViewById(R.id.cover_loading)
        coverActions = findViewById(R.id.cover_actions)
        flCover = findViewById(R.id.fl_cover)
        btnUndo = findViewById(R.id.btn_undo)
        btnRedo = findViewById(R.id.btn_redo)
        webEditorView = findViewById(R.id.web_editor)
        val tv = TypedValue()
        accentColor = if (theme.resolveAttribute(R.attr.accentColor, tv, true)) {
            if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
        } else {
            ContextCompat.getColor(this, R.color.accent_teal)
        }
        toolIconIdleColor = ContextCompat.getColor(this, R.color.icon_secondary)
        bindStyleButtons()
    }

    /**
     * 正文 WebView 编辑器：设置里「文章 > webview 渲染内容」开启时才启用（与详情页同一个开关）。
     *
     * 开启后正文的显示与输入交给 WebView（样式与详情页正文同源：assets/article/editor.html +
     * article.css），Markdown 仍然写回隐藏的 et_content，自动保存 / 字数 / 发布校验逻辑不变。
     * 关闭或 WebView 初始化失败时保持原生富文本编辑器。
     */
    private fun setupBodyWebEditor() {
        if (!SettingsManager.isArticleWebViewRenderEnabled(this)) return
        val renderer = try {
            ArticleEditorWebView(this, webEditorView, bodyEditorListener)
        } catch (e: Exception) {
            Log.e(TAG, "正文 WebView 编辑器创建失败，使用原生编辑器", e)
            null
        }
        if (renderer == null || !renderer.isAvailable) {
            webEditorView.visibility = View.GONE
            return
        }
        renderer.cardInfoProvider = { kind, oid -> cardCache[ArticleCards.key(kind, oid)] }
        webEditor = renderer
        webEditorActive = true
        webEditorView.visibility = View.VISIBLE
        etContent.visibility = View.GONE
        // 工具栏高亮 / 撤销重做状态改由 WebView 汇报
        renderer.render(etContent.text?.toString().orEmpty())
    }

    /** WebView 正文编辑器的事件回调 */
    private val bodyEditorListener = object : ArticleEditorWebView.Listener {

        override fun onEditorContentChanged(markdown: String) {
            // 内容没变就不用再次回灌（避免重复 setText 触发保存计时）
            if (etContent.text?.toString() == markdown) return
            // 回灌到 Markdown 载体：自动保存 / 字数 / 发布全部沿用原有逻辑
            applyingFromWeb = true
            try {
                etContent.setText(markdown)
            } finally {
                applyingFromWeb = false
            }
            updateCharCount()
            // 新插入的卡片可能需要补数据
            refreshInlineCards()
        }

        override fun onEditorStateChanged(state: JSONObject) {
            val start = state.optInt("start", -1)
            val end = state.optInt("end", -1)
            if (start >= 0) {
                webSelStart = start
                webSelEnd = if (end >= start) end else start
            }
            applyToolbarState(state)
            refreshHistoryButtons(
                canUndo = state.optBoolean("canUndo", true),
                canRedo = state.optBoolean("canRedo", false)
            )
        }

        override fun onEditorCaret(topDp: Int, bottomDp: Int) {
            lastCaretTopDp = topDp
            lastCaretBottomDp = bottomDp
            scrollEditorToCaret(topDp, bottomDp)
        }

        override fun onEditorTapCard(line: String) {
            val ref = cardRefOf(line) ?: return
            showCardEditor(ref)
        }

        override fun onEditorTapImage(line: String) {
            val url = imageLineUrl(line) ?: return
            showImageEditor(url)
        }

        override fun onEditorTapLink(offset: Int) {
            // 只有「独立成行的链接」才有编辑/打开/移除面板，行内链接保持普通文字
            val link = linkLineAt(offset) ?: return
            showLinkEditorPanel(link)
        }

        override fun onEditorReady() {
            // 页面就绪后把当前 Markdown 推一次（首帧可能早于 JS 环境）
            webEditor?.render(etContent.text?.toString().orEmpty())
        }
    }

    /** WebView 汇报的光标样式 → 工具栏高亮（与原生编辑器同一套判定结果） */
    private fun applyToolbarState(state: JSONObject) {
        if (!::styleButtons.isInitialized) return
        val inline = mutableSetOf<ArticleRichText.InlineMark>()
        if (state.optBoolean("bold")) inline.add(ArticleRichText.InlineMark.BOLD)
        if (state.optBoolean("italic")) inline.add(ArticleRichText.InlineMark.ITALIC)
        if (state.optBoolean("underline")) inline.add(ArticleRichText.InlineMark.UNDERLINE)
        val block = when {
            state.optInt("heading", 0) > 0 -> ArticleRichText.BlockMark.HEADING
            state.optBoolean("quote") -> ArticleRichText.BlockMark.QUOTE
            state.optBoolean("bullet") -> ArticleRichText.BlockMark.BULLET
            state.optBoolean("ordered") -> ArticleRichText.BlockMark.ORDERED
            else -> ArticleRichText.BlockMark.NONE
        }
        val styles = ArticleRichText.LineStyles(block, state.optInt("heading", 0), inline)
        styleButtons.forEach { (button, isActive) -> applyToolState(button, isActive(styles)) }
    }

    /** 把 WebView 编辑区里的光标滚进可视范围（WebView 自身不滚动，滚动交给外层） */
    private fun scrollEditorToCaret(topDp: Int, bottomDp: Int) {
        if (!webEditorActive) return
        val scroller = findViewById<android.widget.ScrollView>(R.id.scroll_editor) ?: return
        val density = resources.displayMetrics.density
        val y1 = webEditorView.top + (topDp * density).toInt()
        val y2 = webEditorView.top + (bottomDp * density).toInt()
        val pad = (80 * density).toInt()
        val visibleTop = scroller.scrollY
        val visibleBottom = visibleTop + scroller.height - (96 * density).toInt()
        if (y1 - pad >= visibleTop && y2 + pad <= visibleBottom) return
        scroller.scrollTo(0, (y1 - pad).coerceAtLeast(0))
    }

    /**
     * 把当前 Markdown 推给 WebView 重渲染（程序化改动后调用）。
     * [focusLine] / [focusText]：重渲染后光标落到哪，避免插入完光标跳走。
     */
    private fun syncWebEditor(focusLine: String? = null, focusText: String? = null) {
        val editor = webEditor ?: return
        editor.render(
            etContent.text?.toString().orEmpty(),
            pendingFocusLine ?: focusLine,
            pendingFocusText ?: focusText
        )
        pendingFocusLine = null
        pendingFocusText = null
    }

    /**
     * 正文 WebView 编辑器在编辑时，把光标挪到 WebView 汇报的位置再执行插入，
     * 这样卡片 / 图片 / 链接插到用户真正在写的地方。
     */
    private fun withWebCaret(action: () -> Unit) {
        if (webEditorActive) {
            pendingInsertStart = webSelStart.coerceAtLeast(0)
            val text = etContent.text
            if (text != null) {
                val s = webSelStart.coerceIn(0, text.length)
                val e = webSelEnd.coerceIn(s, text.length)
                etContent.setSelection(s, e)
            }
        }
        action()
    }

    /** 插入位置：WebView 模式下优先用点按钮那一刻的光标，避免异步回来后被 setText 重置到行首 */
    private fun resolveInsertOffset(len: Int): Int {
        if (webEditorActive && pendingInsertStart >= 0) {
            return pendingInsertStart.coerceIn(0, len)
        }
        return etContent.selectionStart.coerceIn(0, len)
    }

    /**
     * 把工具栏里「有样式语义」的按钮登记下来，与 [ArticleRichText.stylesAt] 的结果一一对应。
     * 列表 / 有序列表 / 引用是块级（整行生效），粗体 / 斜体 / 下划线是行内（成对标记生效），
     * 标题按级别区分（H1~H6 各自一个按钮，当前级别高亮）；
     * 作品卡片、用户卡片、插入图片是「动作」不是「状态」，不参与回显。
     */
    private fun bindStyleButtons() {
        fun icon(id: Int): ImageView = findViewById(id)
        styleButtons = listOf(
            icon(R.id.btn_heading_1) to { s: ArticleRichText.LineStyles -> s.headingLevel == 1 },
            icon(R.id.btn_heading_2) to { s: ArticleRichText.LineStyles -> s.headingLevel == 2 },
            icon(R.id.btn_heading_3) to { s: ArticleRichText.LineStyles -> s.headingLevel == 3 },
            icon(R.id.btn_heading_4) to { s: ArticleRichText.LineStyles -> s.headingLevel == 4 },
            icon(R.id.btn_heading_5) to { s: ArticleRichText.LineStyles -> s.headingLevel == 5 },
            icon(R.id.btn_heading_6) to { s: ArticleRichText.LineStyles -> s.headingLevel == 6 },
            icon(R.id.btn_format_bold) to { s: ArticleRichText.LineStyles ->
                ArticleRichText.InlineMark.BOLD in s.inline
            },
            icon(R.id.btn_format_italic) to { s: ArticleRichText.LineStyles ->
                ArticleRichText.InlineMark.ITALIC in s.inline
            },
            icon(R.id.btn_format_underline) to { s: ArticleRichText.LineStyles ->
                ArticleRichText.InlineMark.UNDERLINE in s.inline
            },
            icon(R.id.btn_format_list) to { s: ArticleRichText.LineStyles ->
                s.block == ArticleRichText.BlockMark.BULLET
            },
            icon(R.id.btn_format_ordered) to { s: ArticleRichText.LineStyles ->
                s.block == ArticleRichText.BlockMark.ORDERED
            },
            icon(R.id.btn_format_quote) to { s: ArticleRichText.LineStyles ->
                s.block == ArticleRichText.BlockMark.QUOTE
            }
        )
        // 初始一律按常态色上色：与 XML 里的 @color/icon_secondary 同源，这里显式再设一次，
        // 保证「主题强调色切换后」也不会残留旧颜色
        styleButtons.forEach { (button, _) ->
            applyToolColor(button, toolIdleTint)
            // 顺手记下样式里给的图标内边距（Widget.Ccw.ToolIcon = 6dp）：
            // 这个值只在这里读一次，之后换背景会把 View 的 padding 改掉
            if (toolIconPadding < 0) toolIconPadding = button.paddingLeft
        }
        // 图标按钮没有文字，长按给一句说明（系统 tooltip），新用户不用靠猜
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            intArrayOf(
                R.id.btn_heading_1, R.id.btn_heading_2, R.id.btn_heading_3,
                R.id.btn_heading_4, R.id.btn_heading_5, R.id.btn_heading_6,
                R.id.btn_format_bold, R.id.btn_format_italic,
                R.id.btn_format_underline, R.id.btn_insert_image, R.id.btn_insert_link,
                R.id.btn_format_list, R.id.btn_format_ordered, R.id.btn_format_quote,
                R.id.btn_insert_work, R.id.btn_insert_user, R.id.btn_undo, R.id.btn_redo
            ).forEach { id ->
                findViewById<View>(id).tooltipText = findViewById<View>(id).contentDescription
            }
        }
    }

    /** 工具栏按钮着色：文字按钮走 setTextColor，图标按钮走 tint（强调色随主题变，两种都要发） */
    private fun applyToolColor(button: View, tint: ColorStateList) {
        when (button) {
            is TextView -> button.setTextColor(tint)
            is ImageView -> ImageViewCompat.setImageTintList(button, tint)
        }
    }

    private fun setupActions() {
        findViewById<View>(R.id.iv_back).setOnClickListener { confirmExit() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = confirmExit()
        })

        btnPublish.setOnClickListener { confirmPublish() }
        tvSaveState.setOnClickListener { if (saveState == SaveState.FAILED) manualSave() }
        btnUndo.setOnClickListener {
            if (webEditorActive) {
                webEditor?.command("undo")
            } else {
                history.undo()
                ensureCaretVisible()
            }
        }
        btnRedo.setOnClickListener {
            if (webEditorActive) {
                webEditor?.command("redo")
            } else {
                history.redo()
                ensureCaretVisible()
            }
        }
        // 正文以外的空白区（正文下方留白）点一下就回到写作，不用精确点到输入框
        findViewById<View>(R.id.layout_editor_content).setOnClickListener { focusEditorAtEnd() }
        findViewById<View>(R.id.btn_insert_image).setOnClickListener {
            withWebCaret { pickInlineImage.launch("image/*") }
        }
        findViewById<View>(R.id.btn_insert_link).setOnClickListener {
            withWebCaret { showLinkSheet() }
        }

        flCover.setOnClickListener { if (!uploadingCover) pickCover.launch("image/*") }
        findViewById<View>(R.id.btn_cover_change).setOnClickListener {
            if (!uploadingCover) pickCover.launch("image/*")
        }
        findViewById<View>(R.id.btn_cover_clear).setOnClickListener { setCover("") }

        // 标题 1~6 全摊在工具栏上，点哪个设哪一级（再点一次同一级回到正文）
        headingButtonIds.forEachIndexed { index, id ->
            findViewById<View>(id).setOnClickListener {
                val level = index + 1
                if (webEditorActive) {
                    webEditor?.command("h$level")
                    return@setOnClickListener
                }
                setHeadingLevel(if (currentHeadingLevel() == level) 0 else level)
                ensureCaretVisible()
                refreshToolbarState()
            }
        }
        findViewById<View>(R.id.btn_format_bold).setOnClickListener {
            if (webEditorActive) webEditor?.command("bold")
            else toggleInlineFormat(ArticleRichText.InlineMark.BOLD, "**")
        }
        findViewById<View>(R.id.btn_format_italic).setOnClickListener {
            if (webEditorActive) webEditor?.command("italic")
            else toggleInlineFormat(ArticleRichText.InlineMark.ITALIC, "*")
        }
        findViewById<View>(R.id.btn_format_underline).setOnClickListener {
            if (webEditorActive) webEditor?.command("underline")
            else toggleInlineFormat(ArticleRichText.InlineMark.UNDERLINE, "~")
        }
        findViewById<View>(R.id.btn_format_list).setOnClickListener {
            if (webEditorActive) webEditor?.command("ul") else toggleBulletList()
        }
        findViewById<View>(R.id.btn_format_ordered).setOnClickListener {
            if (webEditorActive) webEditor?.command("ol") else toggleOrderedList()
        }
        findViewById<View>(R.id.btn_format_quote).setOnClickListener {
            if (webEditorActive) webEditor?.command("quote") else toggleQuote()
        }
        findViewById<View>(R.id.btn_insert_work).setOnClickListener {
            withWebCaret { openCardPicker(ArticleCards.WORK) }
        }
        findViewById<View>(R.id.btn_insert_user).setOnClickListener {
            withWebCaret { openCardPicker(ArticleCards.USER) }
        }
    }

    /**
     * 底部固定区（格式工具栏 + 存草稿 / 发布）贴键盘上沿。
     * targetSdk 36 强制 edge-to-edge，`adjustResize` 不再自动缩小窗口，IME 需要自己吃 inset；
     * 键盘收起时退回系统导航栏高度，避免按钮压在手势条上。
     */
    private fun bindBottomBarInsets() {
        val bar = findViewById<View>(R.id.layout_bottom_bar)
        var imeShown = false
        ViewCompat.setOnApplyWindowInsetsListener(bar) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(ime, nav))
            // 键盘弹出会让正文区变矮，系统不会自动把光标滚回视野里，这里补一次
            if (ime > 0 && !imeShown) {
                imeShown = true
                handler.postDelayed({ ensureCaretVisible() }, 120)
            } else if (ime == 0) {
                imeShown = false
            }
            insets
        }
        ViewCompat.requestApplyInsets(bar)
    }

    private fun setupWatchers() {
        etTitle.addTextWatcher { onEdited() }
        etExcerpt.addTextWatcher { onEdited() }
        etContent.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // WebView 回灌的整段内容不是「用户敲的回车」，不做续行处理
                if (applyingFromWeb) return
                // 只认「敲了一次回车」：插入恰好 1 个换行，且不是自己补前缀造成的
                if (autoContinuing || suppressWatchers) return
                if (count != 1 || before != 0) return
                if (s == null || start !in s.indices || s[start] != '\n') return
                handler.post { continueBlockOnNewline(start) }
            }

            override fun afterTextChanged(s: Editable?) {
                updateCharCount()
                // WebView 模式下正文的样式由 JS 负责，不再对隐藏的 EditText 做富文本重排
                if (!webEditorActive) scheduleRichStyle()
                onEdited()
            }
        })
        chipGroup.setOnCheckedStateChangeListener { _, _ -> onEdited() }
        etContent.setOnTouchListener { _, event -> handleContentTouch(event) }
        // 光标/选区变了就重算工具栏高亮（点工具栏按钮、点正文、方向键、长按选择都会走到这里）
        etContent.onSelectionChanged = { refreshToolbarState() }

        history = EditHistory(etContent)
        history.onChanged = { refreshHistoryButtons() }
        history.attach()
        refreshHistoryButtons()
    }

    // ===================== 回车续行 / 退出列表 =====================

    /**
     * 回车的行为跟手（成熟编辑器的默认手感）：
     * - 在列表项里回车 → 下一行自动带同样的符号，有序列表序号自增；
     * - 在引用里回车 → 下一行继续引用；
     * - 在「空列表项 / 空引用」上回车 → 退出该块，回到普通段落（把空行连前缀一起收回）；
     * - 标题行回车 → 下一行是正文（标题不继承，避免整篇都是标题）。
     *
     * 只在「刚好插入一个换行且光标紧跟其后」时介入，粘贴、批量替换都不受影响。
     */
    private fun continueBlockOnNewline(newlinePos: Int) {
        if (autoContinuing) return
        val text = etContent.text ?: return
        if (newlinePos > text.length) return
        val caret = etContent.selectionStart
        if (caret != newlinePos + 1 || etContent.selectionEnd != caret) return

        val before = text.subSequence(0, newlinePos)
        val prevStart = if (newlinePos == 0) 0 else before.lastIndexOf('\n') + 1
        val prevLine = text.subSequence(prevStart, newlinePos).toString()
        if (prevLine.isEmpty()) return

        val marker: String
        val listMatch = listLineRegex.find(prevLine)
        val quoteMatch = if (listMatch == null) quoteLineRegex.find(prevLine) else null
        when {
            listMatch != null -> {
                val indent = listMatch.groupValues[1]
                val symbol = listMatch.groupValues[2]
                val content = prevLine.substring(listMatch.value.length)
                if (content.isBlank()) {
                    exitBlock(prevStart, newlinePos)
                    return
                }
                marker = if (symbol.first().isDigit()) {
                    val number = symbol.dropLast(1).toIntOrNull() ?: 1
                    "$indent${number + 1}${symbol.last()} "
                } else {
                    "$indent$symbol "
                }
            }
            quoteMatch != null -> {
                val content = prevLine.substring(quoteMatch.value.length)
                if (content.isBlank()) {
                    exitBlock(prevStart, newlinePos)
                    return
                }
                marker = quoteMatch.groupValues[1] + "> "
            }
            else -> return
        }

        autoContinuing = true
        try {
            text.insert(newlinePos + 1, marker)
            etContent.setSelection(newlinePos + 1 + marker.length)
        } catch (e: Exception) {
            Log.w(TAG, "自动续行失败", e)
        } finally {
            autoContinuing = false
        }
    }

    /** 空项回车退出列表 / 引用：把这一行的前导标记和刚打出的换行一起收掉 */
    private fun exitBlock(prevStart: Int, newlinePos: Int) {
        val text = etContent.text ?: return
        autoContinuing = true
        try {
            text.delete(prevStart, newlinePos + 1)
            etContent.setSelection(prevStart.coerceIn(0, text.length))
        } catch (e: Exception) {
            Log.w(TAG, "退出列表失败", e)
        } finally {
            autoContinuing = false
        }
    }

    /** 点正文下方空白：焦点回到正文，需要的话顺带把键盘叫出来 */
    private fun focusEditorAtEnd() {
        if (webEditorActive) {
            webEditor?.focus()
            return
        }
        if (etContent.hasFocus()) return
        etContent.requestFocus()
        showContentCursor(true)
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.showSoftInput(etContent, InputMethodManager.SHOW_IMPLICIT)
    }

    private fun refreshHistoryButtons(canUndo: Boolean? = null, canRedo: Boolean? = null) {
        if (!::history.isInitialized || !::btnUndo.isInitialized) return
        // WebView 模式下撤销/重做由浏览器栈负责，状态由 JS 汇报
        val undoable = canUndo ?: history.canUndo
        val redoable = canRedo ?: history.canRedo
        btnUndo.isEnabled = undoable
        btnRedo.isEnabled = redoable
        btnUndo.alpha = if (undoable) 0.9f else 0.25f
        btnRedo.alpha = if (redoable) 0.9f else 0.25f
    }

    // ===================== 编辑模式：加载已有文章 =====================

    private fun loadDetail(oid: String) {
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        thread {
            try {
                val body = CommunityApi.signedPost(
                    token,
                    "$BASE/post/detail",
                    JSONObject().apply { put("oid", oid) },
                    getString(R.string.article_load_list_failed)
                )
                runOnUiThread { applyDetail(body) }
            } catch (e: Exception) {
                runOnUiThread { toast(e.message ?: getString(R.string.article_load_list_failed)) }
            }
        }
    }

    private fun applyDetail(body: JSONObject) {
        suppressWatchers = true
        etTitle.setText(body.optStringSafe("title"))
        etExcerpt.setText(body.optStringSafe("excerpt"))
        slug = body.optStringSafe("slug").takeIf { it.isNotEmpty() }

        val url = body.optJSONObject("featureImage")?.optStringSafe("url").orEmpty()
        setCover(url)

        val tags = body.optJSONArray("tags")
        if (tags != null) {
            val names = (0 until tags.length()).mapNotNull { i ->
                tags.optString(i).takeIf { it.isNotEmpty() }
            }
            tagPairs.forEach { (id, name) ->
                findViewById<Chip>(id).isChecked = name in names
            }
            // 已发布的运营标签（如「带蓝图」）不在可选项里，原样保留，下次保存时带回去
            preservedExtraTags.clear()
            names.filter { name -> tagPairs.none { it.second == name } }
                .forEach { preservedExtraTags.add(it) }
        }

        var draftRaw = body.optStringSafe("draftContent")
        if (draftRaw.isEmpty()) draftRaw = body.optStringSafe("content")
        if (draftRaw.isNotEmpty()) {
            val parsed = runCatching { JSONObject(draftRaw) }.getOrNull()
            if (parsed != null && parsed.optJSONArray("blocks") != null) {
                originalDraft = parsed
                val markdown = draftToMarkdown(draftRaw)
                etContent.setText(markdown)
                updateCharCount()
                if (webEditorActive) webEditor?.render(markdown) else ArticleRichText.render(etContent)
                val placeholderCount = Regex("\\[\\[ccw:\\d+").findAll(markdown).count()
                if (placeholderCount > 0) {
                    AppDialog.Builder(this)
                        .title(R.string.article_editor_notice_title)
                        .message(getString(R.string.article_editor_notice_message, placeholderCount))
                        .positive(R.string.article_acknowledge)
                        .show()
                }
            }
        }

        suppressWatchers = false
        hasPendingChanges = false
        // 回填的正文是新起点，撤销栈从这里重新开始
        history.reset()
        saveState = if (hasSomethingToSave()) SaveState.SAVED else SaveState.BLANK
        refreshSaveStateUi()
        refreshActionButtons()
        // 回填正文后把原文里已有的作品/用户卡片补上
        refreshInlineCards()
    }

    /** 详情里带回来的、非可选项的标签（运营标签），保存时需原样回传 */
    private val preservedExtraTags = mutableListOf<String>()

    private fun JSONObject.optStringSafe(name: String): String =
        if (isNull(name) || optString(name) == "null") "" else optString(name)

    // ===================== 封面 =====================

    private val pickCover = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { uploadImage(it) { url -> setCover(url) } }
    }

    /** 正文插图：上传成功后把 ![](url) 插到光标处 */
    private val pickInlineImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { uploadImage(it, showCoverOverlay = false) { url -> insertInlineImage(url) } }
    }

    /** 「切换图片」专用选图入口：与插入分开，取消/上传失败都不会污染插入流程 */
    private val pickReplacementImage = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val oldUrl = pendingReplaceImageUrl
        pendingReplaceImageUrl = null
        if (uri != null && oldUrl != null && oldUrl.isNotEmpty()) {
            uploadImage(uri, showCoverOverlay = false) { url -> replaceImageLine(oldUrl, url) }
        }
    }

    private fun insertInlineImage(url: String) {
        val text = etContent.text ?: return
        val cursor = resolveInsertOffset(text.length)
        pendingInsertStart = -1
        val needLeadingBreak = cursor > 0 && text.getOrNull(cursor - 1) != '\n'
        val insert = (if (needLeadingBreak) "\n" else "") + "![]($url)\n"
        text.insert(cursor, insert)
        etContent.setSelection((cursor + insert.length).coerceAtMost(text.length))
        ensureCaretVisible()
        if (webEditorActive) {
            pendingFocusLine = "![]($url)"
            scheduleRichStyle()
        }
        toast(getString(R.string.article_image_inserted))
    }

    /** 从相册读图 → 上传 → 回调引用 URL（封面与正文插图共用） */
    private fun uploadImage(uri: Uri, showCoverOverlay: Boolean = true, onDone: (String) -> Unit) {
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        val bytes = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes() }
        } catch (e: Exception) {
            null
        }
        if (bytes == null || bytes.isEmpty()) {
            toast(getString(R.string.article_read_image_failed))
            return
        }
        if (bytes.size > 10 * 1024 * 1024) {
            toast(getString(R.string.article_image_too_large))
            return
        }
        val ext = resolveImageExt(uri, bytes) ?: run {
            toast(getString(R.string.article_unsupported_image))
            return
        }

        uploadingCover = true
        if (showCoverOverlay) coverLoading.visibility = View.VISIBLE
        refreshActionButtons()

        thread {
            try {
                val url = OssUploader.uploadImage(this@ArticleEditActivity, bytes, ext)
                runOnUiThread { onDone(url) }
            } catch (e: Exception) {
                Log.e(TAG, "图片上传失败", e)
                runOnUiThread { toast(getString(R.string.article_cover_upload_failed, e.message.orEmpty())) }
            } finally {
                runOnUiThread {
                    uploadingCover = false
                    coverLoading.visibility = View.GONE
                    refreshActionButtons()
                }
            }
        }
    }

    /** 依据 MIME 与文件头判断扩展名 */
    private fun resolveImageExt(uri: Uri, bytes: ByteArray): String? {
        val mime = contentResolver.getType(uri)
        val byMime = when (mime) {
            "image/jpeg", "image/jpg" -> "jpeg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            else -> null
        }
        if (byMime != null) return byMime
        return when {
            bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpeg"
            bytes.size > 4 && bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
                bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte() -> "png"
            bytes.size > 12 && String(bytes, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                String(bytes, 8, 4, Charsets.US_ASCII) == "WEBP" -> "webp"
            bytes.size > 4 && String(bytes, 0, 3, Charsets.US_ASCII) == "GIF" -> "gif"
            else -> null
        }
    }

    private fun setCover(url: String) {
        coverUrl = url
        if (url.isEmpty()) {
            ivCoverPreview.visibility = View.GONE
            coverActions.visibility = View.GONE
            coverPlaceholder.visibility = View.VISIBLE
            flCover.setBackgroundResource(R.drawable.bg_cover_placeholder)
        } else {
            Glide.with(this).load(url).into(ivCoverPreview)
            ivCoverPreview.visibility = View.VISIBLE
            coverActions.visibility = View.VISIBLE
            coverPlaceholder.visibility = View.GONE
            flCover.background = null
        }
        if (!suppressWatchers) onEdited()
    }

    // ===================== 标签 =====================

    private fun collectTags(): List<String> {
        val result = mutableListOf<String>()
        tagPairs.forEach { (id, name) ->
            if (findViewById<Chip>(id).isChecked) result.add(name)
        }
        preservedExtraTags.forEach { if (it !in result) result.add(it) }
        return result
    }

    // ===================== 编辑态 / 保存状态 =====================

    private fun onEdited() {
        if (suppressWatchers) return
        editGeneration++
        hasPendingChanges = true
        setSaveState(SaveState.DIRTY)
        scheduleAutoSave()
    }

    private fun scheduleAutoSave() {
        handler.removeCallbacks(autoSaveTask)
        handler.postDelayed(autoSaveTask, AUTO_SAVE_DELAY_MS)
    }

    private fun hasSomethingToSave(): Boolean =
        etTitle.text.isNotBlank() || etContent.text?.isNotBlank() == true || coverUrl.isNotEmpty()

    private fun setSaveState(state: SaveState) {
        saveState = state
        refreshSaveStateUi()
    }

    private fun refreshSaveStateUi() {
        val (text, visible) = when (saveState) {
            SaveState.BLANK -> "" to false
            SaveState.DIRTY -> getString(R.string.article_state_unsaved) to true
            SaveState.SAVING -> getString(R.string.article_state_saving) to true
            SaveState.SAVED -> getString(R.string.article_state_saved) to true
            SaveState.FAILED -> getString(R.string.article_state_failed) to true
        }
        tvSaveState.text = text
        tvSaveState.visibility = if (visible) View.VISIBLE else View.GONE
        tvSaveState.alpha = if (saveState == SaveState.FAILED) 0.9f else 0.75f
        // 状态点随状态着色：保存中/已保存=强调色，未保存=次级灰，失败=危险红
        val dotColor = when (saveState) {
            SaveState.SAVING, SaveState.SAVED -> accentColor
            SaveState.FAILED -> ContextCompat.getColor(this, R.color.accent_danger)
            else -> toolIconIdleColor
        }
        tvSaveState.compoundDrawablesRelative?.getOrNull(0)
            ?.mutate()?.setTint(dotColor)
    }

    private fun refreshActionButtons() {
        val working = saving || publishing
        // 发布：顶栏实心按钮，忙碌/上传封面时置灰不可点（没有文字位变化，用透明度表达状态）
        btnPublish.isEnabled = !working && !uploadingCover
        btnPublish.alpha = if (btnPublish.isEnabled) 1f else 0.4f
    }

    private fun autoSave() {
        if (!hasPendingChanges) return
        if (saving || publishing) {
            scheduleAutoSave()
            return
        }
        if (!hasSomethingToSave()) {
            setSaveState(SaveState.BLANK)
            return
        }
        save(silent = true)
    }

    private fun manualSave() {
        if (saving || publishing || uploadingCover) return
        if (!hasSomethingToSave()) {
            toast(getString(R.string.article_empty_content))
            return
        }
        save(silent = false)
    }

    /** 当前编辑内容快照：在 UI 线程采集，交给后台线程落库 */
    private data class Snapshot(
        val title: String,
        val excerpt: String,
        val content: String,
        val tags: List<String>,
        val coverUrl: String,
        val draft: JSONObject,
        val generation: Int
    )

    private fun takeSnapshot(): Snapshot {
        val title = etTitle.text.toString().trim()
        val excerpt = etExcerpt.text.toString().trim()
        val content = etContent.text.toString()
        val tags = collectTags().toMutableList()
        val draft = buildDraftContent(content)
        // 网页端行为：正文含蓝图/代码块实体时自动补「带蓝图」标签
        if (containsBlueprint(draft) && "带蓝图" !in tags) {
            tags.add("带蓝图")
            if (!blueprintNotified) {
                blueprintNotified = true
                toast(getString(R.string.article_blueprint_tag_added))
            }
        }
        return Snapshot(title, excerpt, content, tags, coverUrl, draft, editGeneration)
    }

    private fun save(silent: Boolean) {
        if (saving || publishing) return
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        val snapshot = takeSnapshot()
        saving = true
        handler.removeCallbacks(autoSaveTask)
        setSaveState(SaveState.SAVING)
        refreshActionButtons()

        thread {
            try {
                val oid = ensureSavedOnServer(token, snapshot)
                runOnUiThread {
                    saving = false
                    editingOid = oid
                    if (snapshot.generation == editGeneration) {
                        hasPendingChanges = false
                        setSaveState(SaveState.SAVED)
                    } else {
                        // 保存期间又改了内容：紧接着再存一轮
                        setSaveState(SaveState.DIRTY)
                        scheduleAutoSave()
                    }
                    refreshSaveStateUi()
                    refreshActionButtons()
                    if (!silent) toast(getString(R.string.article_saved))
                }
            } catch (e: Exception) {
                Log.e(TAG, "保存草稿失败", e)
                runOnUiThread {
                    saving = false
                    setSaveState(SaveState.FAILED)
                    refreshActionButtons()
                    toast(e.message ?: getString(R.string.article_network_error))
                }
            }
        }
    }

    /**
     * 保证服务端已有这篇草稿并写入最新内容，返回 oid。
     * 首次调用走 create（带 draftContent，一次到位），之后一律 update。
     */
    private fun ensureSavedOnServer(token: String, snapshot: Snapshot): String {
        val existing = editingOid
        if (existing == null) {
            val payload = JSONObject().apply {
                put("title", snapshot.title.ifBlank { getString(R.string.article_default_title) })
                put("tags", JSONArray().apply {
                    (snapshot.tags.ifEmpty { listOf("自由讨论") }).forEach { put(it) }
                })
                put("draftContent", snapshot.draft)
                if (snapshot.excerpt.isNotEmpty()) put("excerpt", snapshot.excerpt)
                if (snapshot.coverUrl.isNotEmpty()) put("featureImage", featureImage(snapshot.coverUrl))
            }
            val json = CommunityApi.signedPost(token, "$BASE/post/create", payload, "创建文章失败")
            val oid = json.optStringSafe("oid")
            if (oid.isEmpty()) throw IllegalStateException(getString(R.string.article_create_missing_id))
            json.optStringSafe("slug").takeIf { it.isNotEmpty() }?.let { slug = it }
            return oid
        }
        updateArticle(token, existing, snapshot)
        return existing
    }

    private fun updateArticle(token: String, oid: String, snapshot: Snapshot) {
        val payload = JSONObject().apply {
            put("oid", oid)
            put("title", snapshot.title.ifBlank { getString(R.string.article_default_title) })
            put("excerpt", snapshot.excerpt)
            put("draftContent", snapshot.draft)
            put("tags", JSONArray().apply { snapshot.tags.forEach { put(it) } })
            // 清空封面时传空对象（网页端删除封面也是这么做的）
            put(
                "featureImage",
                if (snapshot.coverUrl.isEmpty()) JSONObject() else featureImage(snapshot.coverUrl)
            )
        }
        val json = CommunityApi.signedPost(token, "$BASE/post/update", payload, "保存内容失败")
        json.optStringSafe("slug").takeIf { it.isNotEmpty() }?.let { slug = it }
    }

    private fun featureImage(url: String) = JSONObject().apply {
        put("alt", "")
        put("caption", "")
        put("url", url)
    }

    // ===================== 发布 =====================

    private fun confirmPublish() {
        if (publishing || saving || uploadingCover) return
        if (etTitle.text.isBlank()) {
            toast(getString(R.string.article_enter_title))
            etTitle.requestFocus()
            return
        }
        if ((etContent.text?.length ?: 0) == 0) {
            toast(getString(R.string.article_enter_content))
            etContent.requestFocus()
            return
        }
        if (collectTags().none { it != "带蓝图" }) {
            toast(getString(R.string.article_select_tag))
            return
        }
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }

        val snapshot = takeSnapshot()
        publishing = true
        handler.removeCallbacks(autoSaveTask)
        setSaveState(SaveState.SAVING)
        refreshActionButtons()

        thread {
            try {
                val oid = ensureSavedOnServer(token, snapshot)
                runOnUiThread { editingOid = oid }

                // 认证等级兜底：未认证账号发布后需人工审核，先提示再决定
                val rank = fetchAuthRank(token)
                if (rank == "L0") {
                    runOnUiThread { showAuthHint(token, oid) }
                    return@thread
                }
                doPublish(token, oid)
            } catch (e: Exception) {
                Log.e(TAG, "发布前置保存失败", e)
                failPublish(e)
            }
        }
    }

    /** 认证等级（students/profile → identityAuthRank），读不到返回 null 不阻塞发布 */
    private fun fetchAuthRank(token: String): String? {
        if (authRankFetched) return authRank
        authRank = try {
            val body = CommunityApi.signedPost(
                token, "$BASE/students/profile", JSONObject(), "读取账号信息失败"
            )
            body.optStringSafe("identityAuthRank").takeIf { it.isNotEmpty() }
        } catch (e: Exception) {
            Log.w(TAG, "读取认证等级失败", e)
            null
        }
        authRankFetched = true
        return authRank
    }

    private fun showAuthHint(token: String, oid: String) {
        AppDialog.Builder(this)
            .title(R.string.article_auth_title)
            .message(R.string.article_auth_message)
            .positive(R.string.article_auth_go) {
                openBrowser("https://ccw.site/profile/verify")
                resetPublishState()
                hasPendingChanges = false
                setSaveState(SaveState.SAVED)
            }
            .negative(R.string.article_auth_continue) {
                publishing = true
                refreshActionButtons()
                thread {
                    try {
                        doPublish(token, oid)
                    } catch (e: Exception) {
                        failPublish(e)
                    }
                }
            }
            .cancelable(false)
            .show()
    }

    /** 真正调用发布接口（后台线程）。publish 以业务码为准，不能只看 status */
    private fun doPublish(token: String, oid: String) {
        val raw = CommunityApi.signedPostRaw(
            token, "$BASE/post/publish", JSONObject().apply { put("oid", oid) }, "发布失败"
        )
        val code = runCatching { JSONObject(raw).optString("code") }.getOrNull()
        // 少数情况直接返回纯文本（如「发布成功」），此时视为成功
        val plainText = code == null || raw.trimStart().startsWith("\"")
        when {
            code == "200" || plainText -> publishSucceeded()
            code == "10001" -> throw CommunityApi.ApiError(getString(R.string.article_publish_sensitive))
            else -> {
                val msg = runCatching { JSONObject(raw).optString("msg") }.getOrNull()
                throw CommunityApi.ApiError(
                    if (msg.isNullOrEmpty()) getString(R.string.article_publish_failed, code.orEmpty())
                    else getString(R.string.article_publish_failed, msg)
                )
            }
        }
    }

    private fun publishSucceeded() {
        runOnUiThread {
            publishing = false
            hasPendingChanges = false
            refreshActionButtons()
            setResult(RESULT_OK)
            AppDialog.Builder(this)
                .title(R.string.article_publish_success_title)
                .message(R.string.article_publish_success_message)
                .positive(R.string.article_acknowledge) { finish() }
                .cancelable(false)
                .show()
        }
    }

    private fun failPublish(e: Exception) {
        Log.e(TAG, "发布失败", e)
        runOnUiThread {
            resetPublishState()
            // 发布失败时正文已存草稿，状态回到「已保存」
            setSaveState(if (editingOid != null) SaveState.SAVED else SaveState.DIRTY)
            toast(e.message ?: getString(R.string.article_network_error))
        }
    }

    private fun resetPublishState() {
        publishing = false
        refreshActionButtons()
    }

    // ===================== 退出 / 预览 =====================

    private fun confirmExit() {
        if (publishing) return
        if (!hasPendingChanges || !hasSomethingToSave()) {
            finish()
            return
        }
        AppDialog.Builder(this)
            .title(R.string.article_leave_title)
            .message(R.string.article_leave_message)
            .positive(R.string.article_leave_save) {
                handler.removeCallbacks(autoSaveTask)
                saveAndFinish()
            }
            .negative(R.string.article_leave_discard) { finish() }
            .cancelable(true)
            .show()
    }

    private fun saveAndFinish() {
        if (saving) {
            finish()
            return
        }
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            finish()
            return
        }
        val snapshot = takeSnapshot()
        saving = true
        setSaveState(SaveState.SAVING)
        thread {
            try {
                ensureSavedOnServer(token, snapshot)
                runOnUiThread {
                    saving = false
                    setResult(RESULT_OK)
                    finish()
                }
            } catch (e: Exception) {
                Log.e(TAG, "退出前保存失败", e)
                runOnUiThread {
                    saving = false
                    refreshSaveStateUi()
                    toast(e.message ?: getString(R.string.article_network_error))
                    finish()
                }
            }
        }
    }

    private fun openBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast(getString(R.string.open_link_failed))
        }
    }

    // ===================== 格式工具栏 =====================

    private fun currentLineBounds(text: Editable, cursor: Int): Pair<Int, Int> {
        val start = if (cursor == 0) 0 else text.lastIndexOf('\n', cursor - 1) + 1
        val end = text.indexOf('\n', cursor).let { if (it == -1) text.length else it }
        return start to end
    }

    /** 选区覆盖的整块（首行行首 ~ 末行行尾）+ 原始选区，供所有「整块格式」操作复用 */
    private class EditBlock(
        val start: Int,
        val end: Int,
        val text: String,
        val selStart: Int,
        val selEnd: Int,
    )

    private fun selectedBlock(): EditBlock? {
        val text = etContent.text ?: return null
        val selStart = etContent.selectionStart.coerceIn(0, text.length)
        val selEnd = etContent.selectionEnd.coerceIn(0, text.length)
        val lo = minOf(selStart, selEnd)
        val hi = maxOf(selStart, selEnd)
        val start = if (lo == 0) 0 else text.lastIndexOf('\n', lo - 1) + 1
        val end = text.indexOf('\n', hi).let { if (it < 0) text.length else it }
        return EditBlock(start, end, text.subSequence(start, end).toString(), selStart, selEnd)
    }

    /**
     * 整块回写并还原光标：
     * 单行（光标）时按整块长度差平移，多行（选区）时保留整块选中，
     * 这样连续点两次「列表」不会把光标弹到别处。
     */
    private fun replaceBlock(block: EditBlock, newBlock: String) {
        val text = etContent.text ?: return
        if (newBlock == block.text) return
        text.replace(block.start, block.end, newBlock)
        val newEnd = block.start + newBlock.length
        if (block.selStart == block.selEnd) {
            val delta = newBlock.length - block.text.length
            etContent.setSelection((block.selStart + delta).coerceIn(block.start, newEnd))
        } else {
            etContent.setSelection(block.start, newEnd)
        }
        ensureCaretVisible()
    }

    private val bulletRegex = Regex("^(\\s*)[-*+]\\s+")
    private val orderedRegex = Regex("^(\\s*)\\d+[.、)）]\\s+")
    private val quoteRegex = Regex("^(\\s*)>\\s?")

    /**
     * 列表 / 引用整块切换（可跨行）：
     * 块内所有非空行都已带该标记 → 全部去掉；否则全部补齐。
     * 补齐时先剥掉旧标记再重新加，混着写的行也能一次规整，有序列表顺带重新编号。
     */
    private fun toggleBlockStyle(strip: Regex, marker: (ordinal: Int) -> String) {
        val block = selectedBlock() ?: return
        val lines = block.text.split('\n')
        val meaningful = lines.filter { it.isNotBlank() }
        if (meaningful.isEmpty()) {
            // 空行上点列表：先把标记落下来，光标停在标记后面，接着输入就是第一项
            val indent = block.text.takeWhile { it == ' ' || it == '\t' }
            replaceBlock(block, indent + marker(1))
            return
        }
        val allMarked = meaningful.all { strip.containsMatchIn(it) }
        var ordinal = 0
        val newLines = lines.map { line ->
            if (line.isBlank()) {
                line
            } else {
                ordinal++
                val body = line.replaceFirst(strip, "\\$1")
                val indent = body.takeWhile { it == ' ' || it == '\t' }
                val rest = body.substring(indent.length)
                if (allMarked) indent + rest else indent + marker(ordinal) + rest
            }
        }
        replaceBlock(block, newLines.joinToString("\n"))
    }

    private fun toggleBulletList() = toggleBlockStyle(bulletRegex) { "- " }

    private fun toggleOrderedList() = toggleBlockStyle(orderedRegex) { "$it. " }

    private fun toggleQuote() = toggleBlockStyle(quoteRegex) { "> " }

    /** 光标所在行的段落样式；0 = 正文 */
    private fun currentHeadingLevel(): Int {
        val text = etContent.text ?: return 0
        return ArticleRichText.headingLevelAt(text, etContent.selectionStart)
    }

    /**
     * 把整块设成指定标题级别（0 = 去掉标题标记）。
     * 跨行选区逐行处理；`# ` 前缀长度变化时按差值平移光标，不会跳到行首。
     */
    private fun setHeadingLevel(level: Int) {
        val block = selectedBlock() ?: return
        val headingPrefix = Regex("^(#{1,6})\\s+")
        val newLines = block.text.split('\n').map { line ->
            val rest = headingPrefix.find(line)?.let { line.substring(it.value.length) } ?: line
            if (level in 1..6) "#".repeat(level) + " " + rest else rest
        }
        replaceBlock(block, newLines.joinToString("\n"))
    }

    /** 工具栏回显：光标落在哪个样式里，就给哪个按钮加圆角矩形底 + 强调色图标 */
    private fun refreshToolbarState() {
        if (!::styleButtons.isInitialized) return
        // WebView 模式的选中态只认 JS 回报的光标样式（applyToolbarState），
        // 这里要是再用隐藏 EditText 的假光标算一遍，会把刚亮起来的按钮刷灭
        if (webEditorActive) return
        val text = etContent.text
        val styles = if (text == null) {
            ArticleRichText.LineStyles()
        } else {
            ArticleRichText.stylesAt(text, etContent.selectionStart)
        }
        styleButtons.forEach { (button, isActive) ->
            applyToolState(button, isActive(styles))
        }
    }

    /** 单个按钮的激活视觉：常态无色块 + 次级着色，激活态淡强调色圆角框 + 强调色着色 */
    private fun applyToolState(button: View, active: Boolean) {
        // 选区每动一下就回调，状态没变直接跳过（背景/着色都不重复下发）
        if (button.isActivated == active) return
        button.isActivated = active
        // 两种态都保留按下涟漪：来回切几次格式后按钮不会变成「按下去没反应」
        button.background = if (active) newActiveRipple() else newIdleRipple()
        applyToolColor(button, if (active) toolActiveTint else toolIdleTint)
        restoreToolPadding(button)
    }

    /**
     * 把图标内边距钉回样式里的 6dp。
     *
     * View.setBackground() 会无条件把「背景自身的 padding」写回 View（见 View#setBackgroundDrawable），
     * 而激活态背景是内缩 4dp 的 InsetDrawable，于是 40dp 触控区的内边距被顶成 4dp、
     * 内容区从 28dp 变成 32dp —— 32dp 的矢量图本来要被缩小到 28dp，现在按原尺寸铺满，
     * 看起来就是「点一下 H1~H6 图标变大了」；切回常态背景也不会自动还原（背景没 padding 时不写回）。
     */
    private fun restoreToolPadding(button: View) {
        val pad = toolIconPadding
        if (pad <= 0) return
        if (button.paddingLeft != pad || button.paddingTop != pad ||
            button.paddingRight != pad || button.paddingBottom != pad
        ) {
            button.setPadding(pad, pad, pad, pad)
        }
    }

    /** 常态按下涟漪：与 XML 里的 selectableItemBackgroundBorderless 同源，被激活态覆盖后还能还原 */
    private fun newIdleRipple(): Drawable? {
        val tv = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, tv, true) &&
            tv.resourceId != 0
        ) {
            ContextCompat.getDrawable(this, tv.resourceId)
        } else {
            null
        }
    }

    /** 激活态：淡强调色圆角底 + 同色涟漪；每次新建，避免多个按钮共用同一份 bounds */
    private fun newActiveRipple(): Drawable = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(accentColor, 0x33)),
        buildToolActiveBg(),
        null
    )

    private fun buildToolActiveBg(): Drawable {
        val density = resources.displayMetrics.density
        val shape = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 9f * density
            setColor(ColorUtils.setAlphaComponent(accentColor, 0x1F))       // 12% 填充
            setStroke((1f * density).toInt(), ColorUtils.setAlphaComponent(accentColor, 0x4D)) // 30% 描边
        }
        // 40dp 触控区里内缩 4dp，视觉上是 32dp 的圆角框，相邻按钮不会连成一条
        val inset = (4 * density).toInt()
        return InsetDrawable(shape, inset, inset, inset, inset)
    }

    /**
     * 行内格式开关：加粗 / 斜体 / 下划线。
     *
     * 与老实现的差别在于「再点一次能取消」——
     * - 光标在已有样式的文字里：直接摘掉那一对标记（`***粗斜***` 摘 `**` 后剩斜体）；
     * - 有选区且整段已被同一对标记包住：连标记一起删；
     * - 跨行选区：每行各包一对，避免一套标记横跨多行时渲染只认第一行。
     */
    private fun toggleInlineFormat(mark: ArticleRichText.InlineMark, delim: String) {
        val text = etContent.text ?: return
        val selStart = etContent.selectionStart.coerceIn(0, text.length)
        val selEnd = etContent.selectionEnd.coerceIn(0, text.length)

        if (selStart == selEnd) {
            // 空标记对（刚点过按钮还没输入）：再点一次就收掉，别叠成一堆 `****`
            val emptyPair = selStart >= delim.length && selStart + delim.length <= text.length &&
                text.subSequence(selStart - delim.length, selStart).toString() == delim &&
                text.subSequence(selStart, selStart + delim.length).toString() == delim
            if (emptyPair) {
                text.delete(selStart, selStart + delim.length)
                text.delete(selStart - delim.length, selStart)
                etContent.setSelection(selStart - delim.length)
                return
            }
            if (mark in ArticleRichText.stylesAt(text, selStart).inline) {
                val run = ArticleRichText.inlineRunAt(text, selStart, mark)
                if (run != null) {
                    val contentStart = run.first
                    val contentEnd = run.last + 1
                    text.delete(contentEnd, contentEnd + delim.length)
                    text.delete(contentStart - delim.length, contentStart)
                    etContent.setSelection(
                        (selStart - delim.length).coerceIn(contentStart - delim.length, contentEnd - delim.length)
                    )
                    ensureCaretVisible()
                    return
                }
            }
            // 没有样式：插入一对空标记并把光标放中间，接着敲字即是该样式
            text.insert(selStart, delim + delim)
            etContent.setSelection(selStart + delim.length)
            return
        }

        val lo = minOf(selStart, selEnd)
        val hi = maxOf(selStart, selEnd)
        val selected = text.subSequence(lo, hi).toString()

        // 选区自身就带着标记 → 连标记一起摘掉
        if (selected.length > delim.length * 2 &&
            selected.startsWith(delim) && selected.endsWith(delim)
        ) {
            text.delete(hi - delim.length, hi)
            text.delete(lo, lo + delim.length)
            etContent.setSelection(lo, hi - delim.length * 2)
            return
        }
        // 标记紧贴在选区两侧（常见于双击选词）→ 同样视为已生效
        if (lo - delim.length >= 0 && hi + delim.length <= text.length &&
            text.subSequence(lo - delim.length, lo).toString() == delim &&
            text.subSequence(hi, hi + delim.length).toString() == delim
        ) {
            text.delete(hi, hi + delim.length)
            text.delete(lo - delim.length, lo)
            etContent.setSelection(lo - delim.length, hi - delim.length)
            return
        }

        if (selected.contains('\n')) {
            val block = selectedBlock() ?: return
            val newLines = block.text.split('\n').map { line ->
                val body = line.trim()
                if (body.isEmpty() || (body.startsWith(delim) && body.endsWith(delim) && body.length > delim.length * 2)) {
                    line
                } else {
                    delim + line + delim
                }
            }
            replaceBlock(block, newLines.joinToString("\n"))
            return
        }

        text.insert(hi, delim)
        text.insert(lo, delim)
        etContent.setSelection(lo, hi + delim.length * 2)
        ensureCaretVisible()
    }

    /**
     * 切段时把光标滚回可视区：点工具栏按钮不改变焦点，系统不会自动滚动，
     * 段落样式 / 列表这类会改变行高的操作尤其需要。
     */
    private fun ensureCaretVisible() {
        if (webEditorActive) {
            scrollEditorToCaret(lastCaretTopDp, lastCaretBottomDp)
            return
        }
        etContent.post {
            val layout = etContent.layout ?: return@post
            if (layout.text.isEmpty()) return@post
            val offset = etContent.selectionStart.coerceIn(0, layout.text.length)
            val line = layout.getLineForOffset(offset)
            val top = layout.getLineTop(line)
            val bottom = layout.getLineBottom(line)
            // 上下各留一点余量，光标不会贴边；余量不随正文高度无限变大
            val pad = (etContent.height / 3)
                .coerceAtMost((120 * resources.displayMetrics.density).toInt())
            etContent.requestRectangleOnScreen(
                Rect(0, top - pad, etContent.width, bottom + pad), true
            )
        }
    }

    /**
     * 字数统计：按「汉字 1 字 / 连续英文与数字 1 词」计，顺带去掉 Markdown 标记与占位行，
     * 不会把 `**`、`# `、图片 URL 算进字数里。
     */
    private fun updateCharCount() {
        val raw = etContent.text?.toString().orEmpty()
        tvCharCount.text = getString(R.string.article_char_count, countCharacters(raw))
    }

    private fun countCharacters(raw: String): Int {
        if (raw.isEmpty()) return 0
        val cleaned = raw
            // 富内容占位行（卡片 / 图片 / 无法表达的原生块）不计入字数
            .replace(Regex("(?m)^\\s*!\\[[^\\]]*\\]\\([^)]*\\)\\s*$"), "")
            .replace(Regex("(?m)^\\s*\\[\\[(?:card|ccw):[^\\]]*\\]\\]\\s*$"), "")
            // 行内链接只保留文字
            .replace(Regex("\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        var count = 0
        var inWord = false
        for (c in cleaned) {
            when {
                c.isWhitespace() -> inWord = false
                isCjk(c) -> {
                    count++
                    inWord = false
                }
                c.isLetterOrDigit() -> {
                    if (!inWord) {
                        count++
                        inWord = true
                    }
                }
                else -> inWord = false   // 标点、Markdown 标记不计
            }
        }
        return count
    }

    private fun isCjk(c: Char): Boolean =
        c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF

    /** 文本变了就重刷一次正文样式（批量编辑期间合并成一次） */
    private fun scheduleRichStyle() {
        if (webEditorActive) {
            // WebView 模式下正文由 JS 渲染：只有「程序化改动」（插入卡片 / 图片 / 链接、回填数据）
            // 才需要整体重推；WebView 自己输入的内容不回推，否则光标会被重置
            if (!applyingFromWeb) syncWebEditor()
            return
        }
        handler.removeCallbacks(richStyleTask)
        handler.post(richStyleTask)
    }

    // ===================== 作品卡片 / 用户卡片（内联在正文里） =====================

    private fun openCardPicker(kind: String) {
        if (CookieManager.getToken(this).isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        ArticleCardPicker(this, kind) { oid, label, _ ->
            // 选完对象后还要选展示类型（作品：最小/卡片/舞台/教程示例；用户：文字链~横向）
            if (kind == ArticleCards.WORK) {
                showWorkTypePicker(null) { type -> insertCard(kind, oid, label, type) }
            } else {
                showUserTypePicker(null) { type -> insertCard(kind, oid, label, type) }
            }
        }.show()
    }

    /** 展示类型选择弹层（与卡片编辑面板同款 BottomSheetChooser）；current 非空时高亮当前类型 */
    private fun showWorkTypePicker(current: String?, onPick: (String) -> Unit) {
        val options = ArticleCards.WORK_TYPE_OPTIONS
        BottomSheetChooser.show(
            this,
            getString(R.string.article_card_type_title),
            options.map { typeLabel(ArticleCards.WORK, it) },
            options.indexOf(ArticleCards.normalizeType(ArticleCards.WORK, current))
        ) { index -> onPick(ArticleCards.normalizeType(ArticleCards.WORK, options[index])) }
    }

    /** 用户卡片展示类型选择弹层（文字链/缩略图/小尺寸/大尺寸/横向），移动端展示不变、仅保存类型 */
    private fun showUserTypePicker(current: String?, onPick: (String) -> Unit) {
        val options = ArticleCards.USER_TYPE_OPTIONS
        BottomSheetChooser.show(
            this,
            getString(R.string.article_card_type_title),
            options.map { typeLabel(ArticleCards.USER, it) },
            options.indexOf(ArticleCards.normalizeType(ArticleCards.USER, current))
        ) { index -> onPick(ArticleCards.normalizeType(ArticleCards.USER, options[index])) }
    }

    private fun typeLabel(kind: String, type: String): String = getString(
        when (type) {
            ArticleCards.TYPE_TEXT_LINK -> R.string.article_card_type_min
            ArticleCards.TYPE_STAGE_CARD -> R.string.article_card_type_stage
            ArticleCards.TYPE_TUTORIAL_EXAMPLE -> R.string.article_card_type_tutorial
            ArticleCards.TYPE_WORK_CARD, ArticleCards.TYPE_DEFAULT -> R.string.article_card_type_card
            ArticleCards.UTYPE_TEXT_LINK -> R.string.article_card_utype_text_link
            ArticleCards.UTYPE_BRIEF -> R.string.article_card_utype_brief
            ArticleCards.UTYPE_NORMAL -> R.string.article_card_utype_normal
            ArticleCards.UTYPE_CROSSWISE -> R.string.article_card_utype_crosswise
            else -> if (kind == ArticleCards.WORK) R.string.article_card_type_card else R.string.article_card_utype_rich
        }
    )

    /** 在光标处插入卡片占位行；渲染时由 [ArticleCardSpan] 原地画成真实卡片 */
    private fun insertCard(kind: String, oid: String, label: String, type: String? = null) {
        val text = etContent.text ?: return
        val cursor = resolveInsertOffset(text.length)
        pendingInsertStart = -1
        val display = sanitizeCardLabel(kind, label)
        val line = ArticleCards.placeholder(kind, oid, display, ArticleCards.normalizeType(kind, type))

        // 空行直接占位；有内容的行则在其后另起一行，避免把正在写的段落截断成两段
        val (lineStart, lineEnd) = currentLineBounds(text, cursor)
        val currentLine = text.subSequence(lineStart, lineEnd).toString()
        if (currentLine.isBlank()) {
            text.replace(lineStart, lineEnd, line)
            etContent.setSelection((lineStart + line.length).coerceAtMost(text.length))
        } else {
            text.insert(lineEnd, "\n" + line)
            etContent.setSelection((lineEnd + 1 + line.length).coerceAtMost(text.length))
        }

        // 已加载过的卡片数据直接复用；新卡片才建占位信息并补拉（loadCardInfo 只在
        // 缓存新建时触发，无脑覆盖会让第二张同作品卡片永远停在空白占位）
        val key = ArticleCards.key(kind, oid)
        if (cardCache[key]?.loaded != true && cardFetching.add(key)) {
            val info = ArticleCards.Info(kind, oid, title = display)
            cardCache[key] = info
            loadCardInfo(ArticleCards.Ref(kind, oid, display), info)
        }
        cardSpans.clear()
        if (webEditorActive) pendingFocusLine = line
        scheduleRichStyle()
        ensureCaretVisible()
        toast(getString(R.string.article_card_added))
    }

    /**
     * 「链接」卡片输入底部弹层（与插入作品/用户卡片的选择面板同一套交互范式）。
     * existing 非空 = 修改已有链接卡片（预填 URL 与标题）；为空 = 在光标处插入独立链接卡片行。
     */
    private fun showLinkSheet(existing: LinkLineRef? = null) {
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.sheet_article_link_input, null)
        val etUrl = view.findViewById<EditText>(R.id.et_link_url)
        val etTitle = view.findViewById<EditText>(R.id.et_link_title)
        val btnOk = view.findViewById<TextView>(R.id.btn_link_apply)
        view.findViewById<TextView>(R.id.tv_sheet_title).setText(
            if (existing == null) R.string.article_insert_link else R.string.article_link_edit
        )
        etUrl.setText(existing?.url.orEmpty())
        // 标题等于 URL 时视为没填过标题，清空让用户重填
        etTitle.setText(existing?.text?.takeIf { it != existing.url }.orEmpty())

        btnOk.setOnClickListener {
            val url = etUrl.text.toString().trim()
            if (!url.startsWith("http://") && !url.startsWith("https://")) {
                toast(getString(R.string.article_link_need_url))
                return@setOnClickListener
            }
            val title = etTitle.text.toString().trim()
                .replace("[", "（").replace("]", "）").replace("\n", " ")
                .ifBlank { url }
            if (existing != null) replaceLinkLine(existing, title, url) else insertLinkLine(title, url)
            sheet.dismiss()
        }
        sheet.setContentView(view)
        sheet.show()
        etUrl.requestFocus()
    }

    /** 在光标处插入独立链接卡片行（光标行空白直接占位，否则另起一行，与插入作品卡片一致） */
    private fun insertLinkLine(title: String, url: String) {
        val text = etContent.text ?: return
        val cursor = resolveInsertOffset(text.length)
        pendingInsertStart = -1
        val line = "[$title]($url)"
        val (lineStart, lineEnd) = currentLineBounds(text, cursor)
        val currentLine = text.subSequence(lineStart, lineEnd).toString()
        if (currentLine.isBlank()) {
            text.replace(lineStart, lineEnd, line)
            etContent.setSelection((lineStart + line.length).coerceAtMost(text.length))
        } else {
            text.insert(lineEnd, "\n" + line)
            etContent.setSelection((lineEnd + 1 + line.length).coerceAtMost(text.length))
        }
        cardSpans.clear()
        if (webEditorActive) pendingFocusText = title
        scheduleRichStyle()
    }

    /** 用新的标题/URL 重写链接卡片所在行 */
    private fun replaceLinkLine(existing: LinkLineRef, title: String, url: String) {
        val text = etContent.text ?: return
        val line = "[$title]($url)"
        text.replace(existing.start, existing.end, line)
        etContent.setSelection((existing.start + line.length).coerceAtMost(text.length))
        cardSpans.clear()
        scheduleRichStyle()
    }

    /** 独立成行的链接卡片（从占位行解析，用于修改 / 打开 / 移除） */
    private data class LinkLineRef(val start: Int, val end: Int, val text: String, val url: String)

    /** 解析 [offset] 所在的独立链接行（整行就是一个 `[文本](url)`）；不是独立链接行返回 null */
    private fun linkLineAt(offset: Int): LinkLineRef? {
        val content = etContent.text ?: return null
        if (content.isEmpty()) return null
        val pos = offset.coerceIn(0, content.length - 1)
        val lineStart = if (pos == 0) 0 else content.lastIndexOf('\n', pos - 1) + 1
        val lineEnd = content.indexOf('\n', pos).let { if (it < 0) content.length else it }
        if (lineEnd <= lineStart) return null
        val line = content.substring(lineStart, lineEnd)
        val m = Regex("^\\s*\\[([^\\]]*)\\]\\((https?://[^)\\s]+)\\)\\s*$").find(line) ?: return null
        return LinkLineRef(lineStart, lineEnd, m.groupValues[1], m.groupValues[2])
    }

    /** 独立链接卡片的编辑面板：修改 / 打开 / 移除（与作品卡片编辑面板同款） */
    private fun showLinkEditorPanel(link: LinkLineRef) {
        BottomSheetChooser.show(
            this,
            getString(R.string.article_insert_link),
            listOf(
                getString(R.string.article_link_edit),
                getString(R.string.article_link_open),
                getString(R.string.article_link_remove)
            )
        ) { index ->
            when (index) {
                0 -> showLinkSheet(link)
                1 -> SiteLinkRouter.openOrBrowser(this, link.url)
                else -> {
                    val content = etContent.text
                    if (content != null) {
                        content.replace(link.start, link.end, link.text)
                        etContent.setSelection((link.start + link.text.length).coerceAtMost(content.length))
                        cardSpans.clear()
                        scheduleRichStyle()
                    }
                }
            }
        }
    }

    private fun sanitizeCardLabel(kind: String, label: String): String {
        val fallback = getString(
            if (kind == ArticleCards.WORK) R.string.article_card_work else R.string.article_card_user
        )
        return label.ifBlank { fallback }.replace("|", "/").replace("\n", " ")
    }

    /** 扫一遍正文里的卡片行：补拉缺的数据、清掉已删除的卡片缓存，然后重渲染 */
    private fun refreshInlineCards() {
        val raw = etContent.text?.toString().orEmpty()
        if (raw.isEmpty()) {
            cardSpans.clear()
            return
        }
        val alive = HashSet<String>()
        raw.split("\n").forEach { line ->
            val ref = cardRefOf(line) ?: return@forEach
            alive.add(line)
            val key = ArticleCards.key(ref.kind, ref.oid)
            val info = cardCache.getOrPut(key) { ArticleCards.Info(ref.kind, ref.oid, title = ref.label) }
            if (info.title.isBlank()) info.title = ref.label
            if (!info.loaded && cardFetchAttempts.getOrDefault(key, 0) < 3 && cardFetching.add(key)) {
                loadCardInfo(ref, info)
            }
        }
        cardSpans.keys.retainAll { key -> alive.contains(key.substringAfter('|')) }
        val aliveImages = raw.split("\n").mapNotNull { line ->
            ArticleRichText.imageUrlOf(line) ?: resolveCcwImageUrl(line)
        }.toSet()
        imageSpans.keys.retainAll { key -> aliveImages.contains(key.substringAfter('|')) }
        if (!webEditorActive) scheduleRichStyle()
    }

    /** 占位行 → 卡片引用（新插入的 [[card:..]]，或已保存文档里的 [[ccw:N]] 卡片块） */
    private fun cardRefOf(line: String): ArticleCards.Ref? =
        ArticleCards.parsePlaceholder(line) ?: resolveCcwCard(line)

    /** 「[[ccw:N|作品卡片]]」占位行 → 从原始 draft 的实体里取 oid（老草稿兼容路径） */
    private fun resolveCcwCard(line: String): ArticleCards.Ref? {
        val m = Regex("^\\[\\[ccw:(\\d+)\\|[^\\]]*\\]\\]$").find(line.trim()) ?: return null
        val draft = originalDraft ?: return null
        val block = draft.optJSONArray("blocks")?.optJSONObject(m.groupValues[1].toInt()) ?: return null
        val key = block.optJSONArray("entityRanges")?.optJSONObject(0)?.optString("key") ?: return null
        val entity = draft.optJSONObject("entityMap")?.optJSONObject(key) ?: return null
        val data = entityData(entity) ?: return null
        return when (entity.optString("type")) {
            "project", "project-list" -> data.firstString("creationId", "creationOid", "projectOid", "oid")
                .takeIf { it.isNotEmpty() }?.let {
                    ArticleCards.Ref(
                        ArticleCards.WORK, it, "",
                        ArticleCards.normalizeType(ArticleCards.WORK, data.firstString("projectType"))
                    )
                }
            "user" -> data.firstString("userId", "studentOid", "userOid", "oid")
                .takeIf { it.isNotEmpty() }?.let {
                    ArticleCards.Ref(
                        ArticleCards.USER, it, "",
                        ArticleCards.normalizeType(ArticleCards.USER, data.firstString("userType"))
                    )
                }
            else -> null
        }
    }

    private fun loadCardInfo(ref: ArticleCards.Ref, info: ArticleCards.Info) {
        val key = ArticleCards.key(ref.kind, ref.oid)
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            cardFetching.remove(key)
            return
        }
        thread {
            val fetched = ArticleCards.fetch(token, ref.kind, ref.oid)
            runOnUiThread {
                cardFetching.remove(key)
                if (fetched == null) {
                    // 失败的卡片先用占位内容显示；允许后续重试，但最多 3 次，避免每次输入都打接口
                    val attempts = cardFetchAttempts.getOrDefault(key, 0) + 1
                    cardFetchAttempts[key] = attempts
                    if (attempts >= 3) info.loaded = true
                } else {
                    if (fetched.title.isBlank()) fetched.title = info.title
                    cardCache[key] = fetched
                }
                // 数据变了，卡片要用真实内容重画
                cardSpans.clear()
                if (webEditorActive) {
                    webEditor?.refreshPayload(etContent.text?.toString().orEmpty())
                } else {
                    scheduleRichStyle()
                }
            }
        }
    }

    /** 渲染时按占位行生成（或复用）内联卡片；数据没到也先画卡片，拿到数据后再重画 */
    private fun buildCardSpan(line: String, widthPx: Int): ArticleCardSpan? {
        if (widthPx <= 0) return null
        val ref = cardRefOf(line) ?: return null
        val key = ArticleCards.key(ref.kind, ref.oid)
        val info = cardCache.getOrPut(key) {
            ArticleCards.Info(ref.kind, ref.oid, title = ref.label).also {
                if (cardFetching.add(key)) loadCardInfo(ref, it)
            }
        }
        if (info.title.isBlank()) info.title = ref.label

        val occurrence = cardUsage.getOrDefault(line, 0).also { cardUsage[line] = it + 1 }
        val cacheKey = "$occurrence|$line"
        cardSpans[cacheKey]?.let { if (it.widthPx == widthPx) return it }

        val view = ArticleCards.createInlineCard(this, info, ref.type) {
            // 封面/头像加载完：卡片不在视图树上，需要手动让编辑区重绘
            handler.post { etContent.invalidate() }
        }
        val (gapTop, gapBottom) = ArticleCards.cardGaps(this)
        // 普通作品卡片（卡片类型）缩窄居中（与详情页一致）；最小 / 大卡片 / 用户卡片占满整行
        val fraction = if (ref.kind == ArticleCards.WORK && !ArticleCards.isLargeType(ref.type) &&
            ref.type != ArticleCards.TYPE_TEXT_LINK
        ) {
            ArticleCards.NORMAL_CARD_WIDTH_FRACTION
        } else 1f
        return ArticleCardSpan(ref, view, widthPx, gapTop, gapBottom, null, fraction)
            .also { cardSpans[cacheKey] = it }
    }

    // ---------- 内联图片 ----------

    /** `[[ccw:N|图片]]` 占位行 → 原始 draft 里该块的图片地址 */
    private fun resolveCcwImageUrl(line: String): String? {
        val m = Regex("^\\[\\[ccw:(\\d+)\\|[^\\]]*\\]\\]$").find(line.trim()) ?: return null
        val draft = originalDraft ?: return null
        val block = draft.optJSONArray("blocks")?.optJSONObject(m.groupValues[1].toInt()) ?: return null
        val key = block.optJSONArray("entityRanges")?.optJSONObject(0)?.optString("key") ?: return null
        val entity = draft.optJSONObject("entityMap")?.optJSONObject(key) ?: return null
        if (entity.optString("type") != "images") return null
        return entity.optJSONObject("data")?.optString("url")?.takeIf { it.isNotEmpty() }
    }

    /** 已解码的正文图片（按字节数限制，避免长文吃内存） */
    private val imageBitmaps = object : LruCache<String, Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val imageSpans = LinkedHashMap<String, ArticleImageSpan>()
    private val imageLoading = mutableSetOf<String>()

    private fun buildImageSpan(url: String, widthPx: Int): ArticleImageSpan? {
        if (url.isBlank() || widthPx <= 0) return null
        val density = resources.displayMetrics.density
        val occurrence = imageUsage.getOrDefault(url, 0).also { imageUsage[url] = it + 1 }
        val cacheKey = "$occurrence|$url"
        imageSpans[cacheKey]?.let { cached ->
            if (cached.widthPx == widthPx) {
                if (!cached.hasBitmap) requestImage(url, widthPx, cached)
                return cached
            }
        }
        val span = ArticleImageSpan(
            url,
            widthPx,
            (8 * density).toInt(),
            (12 * density).toInt(),
            12 * density,
            ContextCompat.getColor(this, R.color.background)
        )
        imageSpans[cacheKey] = span
        val bitmap = imageBitmaps.get(url)
        if (bitmap != null) span.setBitmap(bitmap) else requestImage(url, widthPx, span)
        return span
    }

    private fun requestImage(url: String, widthPx: Int, span: ArticleImageSpan) {
        if (!imageLoading.add(url)) return
        Glide.with(this)
            .asBitmap()
            .load(url)
            .override(widthPx.coerceAtLeast(1))
            .into(object : CustomTarget<Bitmap>() {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    imageLoading.remove(url)
                    // Glide 的 Bitmap 来自复用池，正文要长期持有，复制一份更安全
                    val stable = runCatching {
                        resource.copy(Bitmap.Config.ARGB_8888, false)
                    }.getOrNull() ?: resource
                    imageBitmaps.put(url, stable)
                    span.setBitmap(stable)
                    // 行高变了要重新排版
                    scheduleRichStyle()
                }

                override fun onLoadCleared(placeholder: Drawable?) {
                    imageLoading.remove(url)
                }
            })
    }

    // ---------- 内联媒体（卡片 / 图片）点击 → 编辑面板 ----------

    /**
     * 正文触摸。
     * 不消费事件：光标定位、滚动、选词都照旧交给 EditText，避免从卡片/图片上起手就滑不动；
     * 只在「按下和抬手都命中媒体、位移 < touchSlop 且未到长按时长」时算一次点击。
     * 点卡片或图片 = 直接弹编辑选项。选中期间正文不进编辑态：光标隐藏、焦点撤掉、键盘收起，
     * 并把光标还原到按下前的位置；点正文其它位置（或滑动）立即恢复光标。
     */
    private fun handleContentTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tapDownX = event.x
                tapDownY = event.y
                tapDownTime = event.eventTime
                caretBeforeTap = etContent.selectionStart
                cardTapRef = null
                imageTapUrl = null
                linkTapUrl = null
                // 只记 ref / url，避免渲染刷新重建 span 后引用失效
                val downHit = findRichSpanAt(event.x, event.y)
                when (downHit) {
                    is ArticleCardSpan -> cardTapRef = downHit.ref
                    is ArticleImageSpan -> imageTapUrl = downHit.url
                    is LinkCards.LinkCardSpan -> {
                        linkTapUrl = downHit.linkUrl
                        linkTapSpanStart = etContent.text?.getSpanStart(downHit) ?: -1
                    }
                }
                // 命中媒体先藏光标，EditText 随后处理这次触摸时也不会闪出光标
                showContentCursor(cardTapRef == null && imageTapUrl == null && linkTapUrl == null)
            }
            MotionEvent.ACTION_MOVE -> {
                if (tapMoved(event)) {
                    cardTapRef = null
                    imageTapUrl = null
                    linkTapUrl = null
                    linkTapSpanStart = -1
                    showContentCursor(true)
                }
            }
            MotionEvent.ACTION_UP -> {
                val tap = (cardTapRef != null || imageTapUrl != null || linkTapUrl != null) &&
                    !tapMoved(event) &&
                    event.eventTime - tapDownTime <= ViewConfiguration.getLongPressTimeout().toLong()
                val hit = findRichSpanAt(event.x, event.y)
                when {
                    tap && hit is ArticleCardSpan -> selectMediaForAction { showCardEditor(hit.ref) }
                    tap && hit is ArticleImageSpan -> selectMediaForAction { showImageEditor(hit.url) }
                    tap && hit is LinkCards.LinkCardSpan -> {
                        // 独立成行的链接卡片 → 编辑面板（修改/打开/移除）；行内链接 → 直接打开
                        val linkLine = if (linkTapSpanStart >= 0) linkLineAt(linkTapSpanStart) else null
                        selectMediaForAction {
                            if (linkLine != null) showLinkEditorPanel(linkLine)
                            else SiteLinkRouter.openOrBrowser(this@ArticleEditActivity, hit.linkUrl)
                        }
                    }
                    else -> {
                        showContentCursor(true)
                        handler.post { refreshToolbarState() }
                    }
                }
                cardTapRef = null
                imageTapUrl = null
                linkTapUrl = null
                linkTapSpanStart = -1
            }
            MotionEvent.ACTION_CANCEL -> {
                cardTapRef = null
                imageTapUrl = null
                linkTapUrl = null
                linkTapSpanStart = -1
                showContentCursor(true)
            }
        }
        return false
    }

    /** 位移超过手势阈值 = 在滚动，不算点击媒体 */
    private fun tapMoved(event: MotionEvent): Boolean {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        return abs(event.x - tapDownX) > slop || abs(event.y - tapDownY) > slop
    }

    /** 光标显隐：选中卡片/图片时隐藏，点正文 / 滑动 / 取消时恢复 */
    private fun showContentCursor(visible: Boolean) {
        if (etContent.isCursorVisible != visible) etContent.isCursorVisible = visible
    }

    /** 媒体点击：撤掉正文焦点和光标后弹出编辑选项 */
    private fun selectMediaForAction(action: () -> Unit) {
        // 事件仍会走完 EditText 的 onTouchEvent，等它处理完再复位，否则光标/焦点会被它覆盖
        handler.post {
            showContentCursor(false)
            val length = etContent.text?.length ?: 0
            etContent.setSelection(caretBeforeTap.coerceIn(0, length))
            etContent.clearFocus()
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(etContent.windowToken, 0)
            action()
        }
    }

    /** 按屏幕坐标找落点属于哪张卡片 / 哪张图片 */
    private fun findRichSpanAt(x: Float, y: Float): Any? {
        if (etContent.layout == null) return null
        val text = etContent.text ?: return null
        if (text.isEmpty()) return null
        val offset = etContent.getOffsetForPosition(x, y).coerceIn(0, text.length - 1)
        text.getSpans(offset, offset + 1, ArticleCardSpan::class.java).firstOrNull()?.let { return it }
        val linkSpan = text.getSpans(offset, offset + 1, LinkCards.LinkCardSpan::class.java).firstOrNull()
        if (linkSpan != null) return linkSpan
        return text.getSpans(offset, offset + 1, ArticleImageSpan::class.java).firstOrNull()
    }

    /** 图片编辑面板：切换图片 / 删除图片（与卡片面板同款，选中态也一致） */
    private fun showImageEditor(url: String) {
        BottomSheetChooser.show(
            this,
            getString(R.string.article_image_action_title),
            listOf(
                getString(R.string.article_image_action_switch),
                getString(R.string.article_image_delete_title)
            )
        ) { index ->
            when (index) {
                0 -> {
                    pendingReplaceImageUrl = url
                    pickReplacementImage.launch("image/*")
                }
                1 -> removeImageLine(url)
            }
        }
    }

    /** 某行是不是指向这张图（Markdown 图片行，或老草稿的 ccw 图片占位行） */
    private fun imageLineUrl(line: String): String? =
        ArticleRichText.imageUrlOf(line.trim()) ?: resolveCcwImageUrl(line.trim())

    /** 「切换图片」：把该行整行换成新图的 ![](url) */
    private fun replaceImageLine(oldUrl: String, newUrl: String) {
        val text = etContent.text ?: return
        val raw = text.toString()
        val lines = raw.split("\n").toMutableList()
        val index = lines.indexOfFirst { imageLineUrl(it) == oldUrl }
        if (index < 0) return
        lines[index] = "![]($newUrl)"
        val caret = etContent.selectionStart.coerceIn(0, raw.length)
        etContent.setText(lines.joinToString("\n"))
        etContent.setSelection(caret.coerceAtMost(etContent.text?.length ?: 0))
        imageSpans.entries.removeAll { it.key.substringAfter('|') == oldUrl }
        toast(getString(R.string.article_image_replaced))
        scheduleRichStyle()
        onEdited()
    }

    /** 「删除图片」：移除正文里第一条指向该图的行 */
    private fun removeImageLine(url: String) {
        val text = etContent.text ?: return
        val raw = text.toString()
        val lines = raw.split("\n").toMutableList()
        val index = lines.indexOfFirst { imageLineUrl(it) == url }
        if (index < 0) return
        lines.removeAt(index)
        val caret = etContent.selectionStart.coerceIn(0, raw.length)
        etContent.setText(lines.joinToString("\n"))
        etContent.setSelection(caret.coerceAtMost(etContent.text?.length ?: 0))
        imageSpans.entries.removeAll { it.key.substringAfter('|') == url }
        toast(getString(R.string.article_image_removed))
        scheduleRichStyle()
        onEdited()
    }

    /**
     * 卡片编辑面板（自绘 BottomSheetChooser，与设置页同款）：切换作品/用户 → 展示类型 → 删除；
     * 展示类型进二级菜单，当前值高亮。
     */
    private fun showCardEditor(ref: ArticleCards.Ref) {
        val isWork = ref.kind == ArticleCards.WORK
        val actions = listOf(
            getString(
                if (isWork) R.string.article_card_action_switch_work
                else R.string.article_card_action_switch_user
            ),
            getString(R.string.article_card_action_switch_type),
            getString(R.string.article_card_action_delete)
        )
        BottomSheetChooser.show(
            this,
            getString(if (isWork) R.string.article_card_work else R.string.article_card_user),
            actions
        ) { index ->
            when (index) {
                0 -> pickCardFor(ref)
                1 -> showCardTypePicker(ref)
                else -> removeCard(ref)
            }
        }
    }

    /** 展示类型二级菜单：作品（最小/卡片/舞台/教程示例）、用户（文字链~横向），当前值高亮 */
    private fun showCardTypePicker(ref: ArticleCards.Ref) {
        val options = if (ref.kind == ArticleCards.WORK) ArticleCards.WORK_TYPE_OPTIONS else ArticleCards.USER_TYPE_OPTIONS
        BottomSheetChooser.show(
            this,
            getString(R.string.article_card_type_title),
            options.map { typeLabel(ref.kind, it) },
            options.indexOf(ArticleCards.normalizeType(ref.kind, ref.type))
        ) { index ->
            changeCardType(ref, ArticleCards.normalizeType(ref.kind, options[index]))
        }
    }

    /** 打开选择弹层，选中后把这张卡片换成同类型的另一个作品 / 用户 */
    private fun pickCardFor(ref: ArticleCards.Ref) {
        if (CookieManager.getToken(this).isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        ArticleCardPicker(this, ref.kind) { oid, label, _ -> replaceCard(ref, ref.kind, oid, label) }.show()
    }

    private fun replaceCard(old: ArticleCards.Ref, kind: String, oid: String, label: String) {
        // 切换作品/用户时保留原卡片的展示类型（换了种类则按新种类取默认值）
        replaceCardLine(old, kind, oid, label, if (kind == old.kind) old.type else ArticleCards.normalizeType(kind, null))
    }

    /** 只改作品卡片的展示类型，不换作品 */
    private fun changeCardType(old: ArticleCards.Ref, type: String) {
        replaceCardLine(old, old.kind, old.oid, old.label, type)
        toast(typeLabel(old.kind, type))
    }

    private fun replaceCardLine(old: ArticleCards.Ref, kind: String, oid: String, label: String, type: String) {
        val text = etContent.text ?: return
        val raw = text.toString()
        val lines = raw.split("\n").toMutableList()
        val index = lines.indexOfFirst { line -> cardRefMatches(line, old) }
        if (index < 0) return

        // 旧占位行里已有标题（legacy [[ccw:N]] 路径的 ref.label 可能为空）就沿用
        val existing = cardRefOf(lines[index])
        val display = sanitizeCardLabel(kind, label.ifBlank { existing?.label.orEmpty() })
        lines[index] = ArticleCards.placeholder(kind, oid, display, type)
        val caret = etContent.selectionStart.coerceIn(0, raw.length)
        etContent.setText(lines.joinToString("\n"))
        etContent.setSelection(caret.coerceAtMost(etContent.text?.length ?: 0))

        // 缓存里已有加载完的数据就保留（只换类型/换 oid 时不许把卡片刷成空壳）；
        // 没有或还没加载到才重建并补拉，避免改完一行后卡片永远停在空白占位
        val key = ArticleCards.key(kind, oid)
        val cached = cardCache[key]
        if (cached == null || !cached.loaded) {
            val info = ArticleCards.Info(kind, oid, title = display)
            cardCache[key] = info
            if (cardFetching.add(key)) loadCardInfo(ArticleCards.Ref(kind, oid, display, type), info)
        }
        cardSpans.clear()
        scheduleRichStyle()
        onEdited()
    }

    /** 移除正文里第一条指向该卡片的行 */
    private fun removeCard(ref: ArticleCards.Ref) {
        val text = etContent.text ?: return
        val raw = text.toString()
        val lines = raw.split("\n").toMutableList()
        val index = lines.indexOfFirst { line -> cardRefMatches(line, ref) }
        if (index < 0) return

        lines.removeAt(index)
        val caret = etContent.selectionStart.coerceIn(0, raw.length)
        etContent.setText(lines.joinToString("\n"))
        etContent.setSelection(caret.coerceAtMost(etContent.text?.length ?: 0))
        cardSpans.clear()
        toast(getString(R.string.article_card_removed))
        scheduleRichStyle()
        onEdited()
    }

    private fun cardRefMatches(line: String, ref: ArticleCards.Ref): Boolean {
        val parsed = cardRefOf(line) ?: return false
        return parsed.kind == ref.kind && parsed.oid == ref.oid
    }

    // ===================== 正文 ⇄ Draft.js =====================

    /**
     * draftContent JSON → 编辑器文本。
     * 可编辑块转 Markdown；其余块（图片/链接卡片/视频/表格等）转占位行「[[ccw:块序号|类型]]」。
     */
    private fun draftToMarkdown(draftRaw: String): String {
        if (draftRaw.isEmpty() || draftRaw == "null") return ""
        return try {
            val draft = JSONObject(draftRaw)
            val blocks = draft.optJSONArray("blocks") ?: JSONArray()
            val entityMap = draft.optJSONObject("entityMap") ?: JSONObject()
            val lines = mutableListOf<String>()
            for (i in 0 until blocks.length()) {
                val block = blocks.optJSONObject(i) ?: continue
                val type = block.optString("type")
                val text = block.optString("text")
                when (type) {
                    "atomic" -> lines.add(atomicPlaceholder(i, block, entityMap))
                    "header-one", "header-two", "header-three", "header-four", "header-five", "header-six" ->
                        lines.add("#".repeat(headerTypeToLevel(type)) + " " + applyInlineMarkers(text, block, entityMap))
                    "blockquote" -> lines.add("> " + applyInlineMarkers(text, block, entityMap))
                    "unordered-list-item" -> lines.add("- " + applyInlineMarkers(text, block, entityMap))
                    "ordered-list-item" -> lines.add("1. " + applyInlineMarkers(text, block, entityMap))
                    "unstyled" -> lines.add(applyInlineMarkers(text, block, entityMap))
                    else -> lines.add("[[ccw:$i|内容块]]")
                }
            }
            lines.joinToString("\n")
        } catch (e: Exception) {
            Log.e(TAG, "draftContent 解析失败", e)
            ""
        }
    }

    /**
     * atomic 块 → 占位行。
     *
     * 作品卡片 / 用户卡片直接还原成 `[[card:w|oid|标题]]`，把 oid 写进正文，
     * 这样重新打开草稿时不必再从 entityMap 里反查（旧写法一旦实体字段对不上就永远显示成灰色文字）。
     * 其它 atomic 块（图片 / 视频 / 链接卡片 / 代码块…）仍用 `[[ccw:N|类型]]`。
     */
    private fun atomicPlaceholder(index: Int, block: JSONObject, entityMap: JSONObject): String {
        val entity = block.optJSONArray("entityRanges")?.optJSONObject(0)
            ?.let { entityMap.optJSONObject(it.optString("key")) }
        val data = entityData(entity)
        if (data != null) {
            when (entity?.optString("type")) {
                "project", "project-list" -> {
                    val oid = data.firstString("creationId", "creationOid", "projectOid", "oid")
                    if (oid.isNotEmpty()) {
                        val title = data.firstString("title", "name", "creationTitle")
                        return ArticleCards.placeholder(
                            ArticleCards.WORK,
                            oid,
                            sanitizeCardLabel(ArticleCards.WORK, title),
                            // 带上展示类型，重新编辑时不用再去 entityMap 反查
                            data.firstString("projectType").takeIf { it.isNotEmpty() }
                        )
                    }
                }
                "user" -> {
                    val oid = data.firstString("userId", "studentOid", "userOid", "oid")
                    if (oid.isNotEmpty()) {
                        val name = data.firstString("name", "nickname", "userName")
                        return ArticleCards.placeholder(
                            ArticleCards.USER,
                            oid,
                            sanitizeCardLabel(ArticleCards.USER, name),
                            // 带上展示类型，重新编辑时不用再去 entityMap 反查
                            data.firstString("userType").takeIf { it.isNotEmpty() }
                        )
                    }
                }
            }
        }
        return "[[ccw:$index|${entityLabel(block, entityMap)}]]"
    }

    /** 依次取第一个非空字符串字段（接口/实体字段名不同版本间有出入，逐个兜底） */
    private fun JSONObject.firstString(vararg names: String): String {
        for (name in names) {
            val value = optString(name)
            if (value.isNotEmpty() && value != "null") return value
        }
        return ""
    }

    /**
     * 取实体里的 data：既可能是对象，也可能是 JSON 字符串；
     * 个别版本把它埋在内层对象里（creation / project / student / user），一并兜底。
     */
    private fun entityData(entity: JSONObject?): JSONObject? {
        if (entity == null) return null
        val raw = entity.opt("data")
        val data = when (raw) {
            is JSONObject -> raw
            is String -> runCatching { JSONObject(raw) }.getOrNull()
            else -> null
        } ?: return null
        if (data.has("creationId") || data.has("userId") || data.has("studentOid") ||
            data.has("creationOid") || data.has("oid")
        ) {
            return data
        }
        for (wrapper in arrayOf("creation", "project", "student", "user", "info")) {
            data.optJSONObject(wrapper)?.let { nested ->
                if (nested.has("creationId") || nested.has("userId") || nested.has("oid") ||
                    nested.has("studentOid") || nested.has("creationOid")
                ) {
                    return nested
                }
            }
        }
        return data
    }

    private fun entityLabel(block: JSONObject, entityMap: JSONObject): String {
        val entity = block.optJSONArray("entityRanges")?.optJSONObject(0)
            ?.let { entityMap.optJSONObject(it.optString("key")) }
        return when (entity?.optString("type")) {
            "images" -> {
                val title = entity?.optJSONObject("data")?.optString("title").orEmpty()
                if (title.isNotEmpty()) "图片：$title" else "图片"
            }
            "link" -> "链接卡片"
            "videos" -> "视频"
            "embed" -> "嵌入视频"
            "project", "project-list" -> "作品卡片"
            "user" -> "用户卡片"
            "block" -> "蓝图/代码块"
            else -> "内容块"
        }
    }

    private fun headerTypeToLevel(type: String): Int = when (type) {
        "header-one" -> 1
        "header-two" -> 2
        "header-four" -> 4
        "header-five" -> 5
        "header-six" -> 6
        else -> 3
    }

    /**
     * 把 Draft.js 的行内样式与链接实体还原成编辑器 Markdown 文本：
     * 加粗/斜体/下划线样式插回标记，LINK 行内实体插回 `[文本](url)`。
     * 插入顺序与优先级：同一位置先插链接闭合标记 `](url)`（让它落在最右），
     * 再插样式标记，最后插链接起始 `[`（让它落在最左），得到 `[**文本**](url)` 这类正确嵌套。
     */
    private fun applyInlineMarkers(text: String, block: JSONObject, entityMap: JSONObject): String {
        val ranges = block.optJSONArray("inlineStyleRanges") ?: JSONArray()
        data class Mark(val pos: Int, val mark: String, val order: Int)
        val marks = mutableListOf<Mark>()
        for (i in 0 until ranges.length()) {
            val r = ranges.optJSONObject(i) ?: continue
            val (mark, order) = when (r.optString("style")) {
                "BOLD" -> "**" to 0
                "ITALIC" -> "*" to 1
                "UNDERLINE" -> "~" to 2
                else -> continue
            }
            val offset = r.optInt("offset")
            val length = r.optInt("length")
            if (offset < 0 || offset + length > text.length) continue
            marks.add(Mark(offset + length, mark, order))
            marks.add(Mark(offset, mark, order))
        }
        // 行内链接实体（图片/视频实体不是文本链接，跳过）
        val entityRanges = block.optJSONArray("entityRanges") ?: JSONArray()
        for (i in 0 until entityRanges.length()) {
            val r = entityRanges.optJSONObject(i) ?: continue
            val entity = entityMap.optJSONObject(r.optString("key")) ?: continue
            val entityType = entity.optString("type")
            if (entityType.contains("image", true) || entityType.contains("video", true) ||
                entityType == "embed"
            ) continue
            val url = entity.optJSONObject("data")?.optString("url").orEmpty()
            if (url.isEmpty() || url == "null") continue
            val offset = r.optInt("offset")
            val length = r.optInt("length")
            if (offset < 0 || offset + length > text.length) continue
            marks.add(Mark(offset + length, "]($url)", -1))
            marks.add(Mark(offset, "[", 10))
        }
        if (marks.isEmpty()) return text
        val sb = StringBuilder(text)
        // 同一位置先插 ** 再插 *，得到 *** 粗斜体
        marks.sortedWith(compareByDescending<Mark> { it.pos }.thenBy { it.order })
            .forEach { sb.insert(it.pos.coerceAtMost(sb.length), it.mark) }
        return sb.toString()
    }

    /**
     * 编辑器文本 → Draft.js raw。
     * - 占位行「[[ccw:N]]」→ 还原 originalDraft 里序号为 N 的原始块；
     * - `![](url)` 行 → atomic 块 + images 实体；
     * - 其余行按 Markdown 解析；行数与原块数一致且文本未变时整块复用，保留本编辑器不支持的样式。
     */
    private fun buildDraftContent(content: String): JSONObject {
        val blocks = JSONArray()
        val orig = originalDraft
        val origBlocks = orig?.optJSONArray("blocks")
        val entityMap = JSONObject()
        orig?.optJSONObject("entityMap")?.let { src ->
            val names = src.names()
            if (names != null) {
                for (i in 0 until names.length()) {
                    val name = names.optString(i)
                    entityMap.put(name, src.opt(name) ?: JSONObject())
                }
            }
        }
        var entityIndex = entityMap.length()

        val lines = content.lines()
        val list = if (lines.size == 1 && lines[0].isBlank()) listOf("") else lines
        val countMatches = origBlocks != null && origBlocks.length() == list.size
        val placeholderRegex = Regex("^\\[\\[ccw:(\\d+)(?:\\|[^\\]]*)?\\]\\]$")

        for ((index, raw) in list.withIndex()) {
            val line = raw.trimEnd()
            val origBlock = if (countMatches) origBlocks?.optJSONObject(index) else null

            val placeholder = placeholderRegex.find(line)
            if (placeholder != null) {
                origBlocks?.optJSONObject(placeholder.groupValues[1].toInt())?.let { saved ->
                    blocks.put(saved)
                    continue
                }
            }

            // 卡片占位行：[[card:w|oid|标题]] / [[card:u|oid|昵称]] → atomic 块 + 实体
            val cardRef = ArticleCards.parsePlaceholder(line)
            if (cardRef != null && cardRef.oid.isNotEmpty()) {
                blocks.put(buildCardBlock(cardRef, entityMap, entityIndex++))
                continue
            }

            val type: String
            var text: String
            val heading = Regex("^(#{1,6})\\s+(.*)$").find(line)
            val ordered = Regex("^(\\d+)[.、）)]\\s+(.*)$").find(line)
            val image = Regex("^!\\[([^\\]]*)\\]\\((https?://[^)\\s]+)\\)$").find(line)
            when {
                image != null -> {
                    val currentEntity = entityIndex++
                    entityMap.put("$currentEntity", JSONObject().apply {
                        put("type", "images")
                        put("mutability", "MUTABLE")
                        put("data", JSONObject().apply {
                            put("imageType", "BRIEF")
                            put("file", JSONObject())
                            put("url", image.groupValues[2])
                            put("title", image.groupValues[1])
                            put("isUpload", false)
                            put("blocks", "image")
                        })
                    })
                    blocks.put(JSONObject().apply {
                        put("key", UUID.randomUUID().toString().substring(0, 5))
                        put("text", " ")
                        put("type", "atomic")
                        put("depth", 0)
                        put("inlineStyleRanges", JSONArray())
                        put("entityRanges", JSONArray().apply {
                            put(JSONObject().apply {
                                put("offset", 0)
                                put("length", 1)
                                put("key", currentEntity)
                            })
                        })
                        put("data", JSONObject())
                    })
                    continue
                }
                heading != null -> {
                    type = "header-${listOf("one", "two", "three", "four", "five", "six")[heading.groupValues[1].length - 1]}"
                    text = heading.groupValues[2]
                }
                line == ">" -> { type = "blockquote"; text = "" }
                line.startsWith("> ") -> { type = "blockquote"; text = line.removePrefix("> ") }
                line.startsWith("- ") -> { type = "unordered-list-item"; text = line.removePrefix("- ") }
                ordered != null -> { type = "ordered-list-item"; text = ordered.groupValues[2] }
                else -> { type = "unstyled"; text = line }
            }
            val (ranges, plain, inlineLinks) = parseInline(text)

            if (origBlock != null && origBlock.optString("text") == plain &&
                origBlock.optString("type") == type && origBlock.optString("type") != "atomic"
            ) {
                blocks.put(origBlock)
                continue
            }

            // Markdown 链接 → LINK 行内实体（与网页端一致，详情页渲染为可点击链接）
            val entityRanges = JSONArray()
            for (link in inlineLinks) {
                val key = entityIndex++
                entityMap.put("$key", JSONObject().apply {
                    put("type", "LINK")
                    put("mutability", "MUTABLE")
                    put("data", JSONObject().apply { put("url", link.url) })
                })
                entityRanges.put(JSONObject().apply {
                    put("offset", link.offset)
                    put("length", link.length)
                    put("key", "$key")
                })
            }

            blocks.put(JSONObject().apply {
                put("key", UUID.randomUUID().toString().substring(0, 5))
                put("text", plain)
                put("type", type)
                put("depth", 0)
                put("inlineStyleRanges", ranges)
                put("entityRanges", entityRanges)
                put("data", JSONObject())
            })
        }
        return JSONObject().apply {
            put("blocks", blocks)
            put("entityMap", entityMap)
        }
    }

    /** 卡片占位行 → atomic 块（实体格式与网页端一致：project/<展示类型>、user/<展示类型>） */
    private fun buildCardBlock(
        ref: ArticleCards.Ref,
        entityMap: JSONObject,
        entityIndex: Int
    ): JSONObject {
        val isWork = ref.kind == ArticleCards.WORK
        entityMap.put("$entityIndex", JSONObject().apply {
            put("type", if (isWork) "project" else "user")
            put("mutability", if (isWork) "IMMUTABLE" else "MUTABLE")
            put("data", JSONObject().apply {
                if (isWork) {
                    put("creationId", ref.oid)
                    put("projectType", ref.type)
                } else {
                    put("userId", ref.oid)
                    put("userType", ArticleCards.normalizeType(ArticleCards.USER, ref.type))
                }
            })
        })
        return JSONObject().apply {
            put("key", UUID.randomUUID().toString().substring(0, 5))
            put("text", " ")
            put("type", "atomic")
            put("depth", 0)
            put("inlineStyleRanges", JSONArray())
            put("entityRanges", JSONArray().apply {
                put(JSONObject().apply {
                    put("offset", 0)
                    put("length", 1)
                    put("key", entityIndex)
                })
            })
            put("data", JSONObject())
        }
    }

    /** 正文里是否含蓝图/代码块实体（决定是否自动补「带蓝图」标签） */
    private fun containsBlueprint(draft: JSONObject): Boolean {
        val entityMap = draft.optJSONObject("entityMap") ?: return false
        val names = entityMap.names() ?: return false
        for (i in 0 until names.length()) {
            val entity = entityMap.optJSONObject(names.optString(i)) ?: continue
            val data = entity.optJSONObject("data") ?: continue
            // 与网页端一致：data.blocks === "block"（代码块/蓝图实体）或 data.content.id 存在
            val blocksFlag = data.opt("blocks")
            if (blocksFlag is String && blocksFlag == "block") return true
            val contentObj = data.optJSONObject("content")
            if (contentObj != null && contentObj.has("id")) return true
        }
        return false
    }

    /** 解析行内 `**粗体**`、`*斜体*`、`***粗斜体***`、`~下划线~` 标记：返回 (inlineStyleRanges, 去除标记后的文本) */
    /** 行内链接解析结果：offset/length 是链接文本在纯文本里的区间，url 为目标地址 */
    private class InlineLink(val offset: Int, val length: Int, val url: String)

    /**
     * 编辑器文本 → 行内样式 + 链接。
     * - `**粗体**` / `*斜体*` / `~下划线~` → inlineStyleRanges；
     * - `[文本](http(s)://…)` → [InlineLink]，由调用方转成 Draft.js LINK 行内实体。
     * 返回（样式区间, 纯文本, 链接列表）。粗体/斜体内层的链接不解析（与样式嵌套同一限制）。
     */
    private fun parseInline(text: String): Triple<JSONArray, String, List<InlineLink>> {
        class R(val offset: Int, val length: Int, val style: String)
        val ranges = mutableListOf<R>()
        val links = mutableListOf<InlineLink>()
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            when {
                // 三星号 = 粗体 + 斜体，先于两星号判断，否则会被拆成「*粗体*」这种半截结果
                text.startsWith("***", i) -> {
                    val end = text.indexOf("***", i + 3)
                    if (end > i + 3) {
                        ranges.add(R(sb.length, end - i - 3, "BOLD"))
                        ranges.add(R(sb.length, end - i - 3, "ITALIC"))
                        sb.append(text, i + 3, end)
                        i = end + 3
                        continue
                    }
                    sb.append(text[i]); i++
                }
                text.startsWith("**", i) -> {
                    val end = text.indexOf("**", i + 2)
                    if (end != -1) {
                        ranges.add(R(sb.length, end - i - 2, "BOLD"))
                        sb.append(text, i + 2, end)
                        i = end + 2
                        continue
                    }
                    sb.append(text[i]); i++
                }
                text[i] == '*' -> {
                    val end = text.indexOf('*', i + 1)
                    if (end > i + 1) {
                        ranges.add(R(sb.length, end - i - 1, "ITALIC"))
                        sb.append(text, i + 1, end)
                        i = end + 1
                        continue
                    }
                    sb.append(text[i]); i++
                }
                text[i] == '~' -> {
                    val end = text.indexOf('~', i + 1)
                    if (end > i + 1) {
                        ranges.add(R(sb.length, end - i - 1, "UNDERLINE"))
                        sb.append(text, i + 1, end)
                        i = end + 1
                        continue
                    }
                    sb.append(text[i]); i++
                }
                // Markdown 链接（http/https）；不匹配就按普通文本输出
                text[i] == '[' -> {
                    val close = text.indexOf(']', i + 1)
                    val urlEnd = if (close != -1 && text.startsWith("](", close + 1)) {
                        text.indexOf(')', close + 2)
                    } else -1
                    if (close > i && urlEnd > close + 2) {
                        val url = text.substring(close + 2, urlEnd)
                        if (url.startsWith("http://") || url.startsWith("https://")) {
                            links.add(InlineLink(sb.length, close - i - 1, url))
                            sb.append(text, i + 1, close)
                            i = urlEnd + 1
                            continue
                        }
                    }
                    sb.append(text[i]); i++
                }
                else -> { sb.append(text[i]); i++ }
            }
        }
        val arr = JSONArray()
        ranges.forEach { r ->
            arr.put(JSONObject().apply {
                put("offset", r.offset)
                put("length", r.length)
                put("style", r.style)
            })
        }
        return Triple(arr, sb.toString(), links)
    }

    // ===================== 工具 =====================

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private inline fun EditText.addTextWatcher(crossinline onChanged: () -> Unit) {
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = onChanged()
        })
    }

    companion object {
        private const val TAG = "ArticleEdit"
        private const val BASE = "https://community-web.ccw.site"
        private const val AUTO_SAVE_DELAY_MS = 3000L

        /** Intent extra：传入即进入编辑模式（编辑已有文章） */
        const val EXTRA_OID = "oid"
    }
}
