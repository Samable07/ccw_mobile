package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.EmojiEntry
import com.samable.ccw_mobile.model.EmojiGroup
import com.samable.ccw_mobile.ui.comment.EmojiAdapter
import com.samable.ccw_mobile.widget.CapsuleEditText
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/**
 * 评论输入栏的表情面板（消息中心 / 文章 / 作品 / 主页留言 四处共用，每页一个实例）：
 * - 点表情按钮展开/收起面板，展开时收起软键盘（光标与已输入内容保留）；
 * - 顶部按分类图标切换（category/list 的标志图；无图标分类回退分类名文字），长按图标弹出分类名气泡，
 *   网格点选后把「(分类名_表情名)」插入光标处，正文渲染时即显示为表情图；
 * - 数据来自 [EmojiManager]（emoji/all + emoji/category/list，本地缓存优先）。
 *
 * 布局约定：输入栏内包含表情按钮 btn_emoji 与面板（emoji_panel / emoji_category_tabs /
 * emoji_recycler / tv_emoji_empty），面板放在输入行下方。
 */
class EmojiPanelHelper(
    private val context: Context,
    private val bar: View,
    private val editText: EditText
) {
    private companion object {
        /** 网格列数（一行 5 个，单格更大便于辨认） */
        const val SPAN_COUNT = 5

        /** 单元格高度，与 item_emoji.xml 保持一致（退格键按它对齐） */
        const val CELL_HEIGHT_DP = 64

        /** 网格基础内边距：与布局里 emoji_recycler 的 8dp 对齐 */
        const val GRID_PADDING_DP = 8

        /** 退格键与最后一行之间的间距，用于计算整数行时的额外留白 */
        const val BACKSPACE_GAP_DP = 8

        /** “最近使用”分类的固定 id/名称（不等同于服务端分类，仅面板内部使用） */
        const val RECENT_ID = "__recent__"
        const val RECENT_NAME = "最近使用"

        /** 最近使用最多保留的数量 */
        const val RECENT_MAX = 20

        /** 本地记录最近点击表情的偏好文件与键 */
        const val RECENT_PREFS = "emoji_panel_recent"
        const val RECENT_KEY = "recent_v1"
    }

    private val panel: View? = bar.findViewById(R.id.emoji_panel)
    private val button: ImageView? = bar.findViewById(R.id.btn_emoji)
    private val tabs: LinearLayout? = bar.findViewById(R.id.emoji_category_tabs)
    private val recycler: RecyclerView? = bar.findViewById(R.id.emoji_recycler)
    private val empty: TextView? = bar.findViewById(R.id.tv_emoji_empty)
    private val backspace: View? = bar.findViewById(R.id.btn_emoji_backspace)

    private val adapter = EmojiAdapter(
        onPick = { entry ->
            insert(entry)
            recordRecent(entry)
        },
        onLongPress = { entry, anchor -> showTooltip(anchor, entry.name) }
    )

    private var groups: List<EmojiGroup> = emptyList()
    private var selectedId: String? = null
    private var unregister: Runnable? = null
    private var released = false

    /** 光标前是一个完整表情 token「(分类名_表情名)」时匹配它，用于整段删除 */
    private val emojiTokenTail = Regex("\\([^()\\n]{1,60}_[^()\\n]{1,60}\\)$")

    // —— 面板内左右滑动切换分类的手势状态 ——

    /** 本次手势起点是否落在面板内 */
    private var swipeTracking = false
    private var swipeDownX = 0f
    private var swipeDownY = 0f

    // —— 软键盘与面板互斥 ——

    /** 监听软键盘显隐的布局回调（键盘一出现就收起面板） */
    private var imeWatcher: ViewTreeObserver.OnGlobalLayoutListener? = null
    private var imeWatchedRoot: View? = null
    private var imeVisible = false

    /** 刚展开面板时短暂忽略键盘检测，避免键盘收起动画未结束就误判 */
    private var ignoreImeUntil = 0L

    // —— 分类图标的长按名称气泡 ——

    private val tooltipHandler = Handler(Looper.getMainLooper())
    private var tooltip: PopupWindow? = null
    private val dismissTooltipRunnable = Runnable { tooltip?.dismiss() }

    /** 触发滑动切换的最小水平位移（按密度折算的触摸阈值） */
    private val swipeSlop: Float by lazy {
        android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat() * 2f
    }

    /** 面板当前是否展开 */
    val isOpen: Boolean
        get() = panel?.visibility == View.VISIBLE

    /** 初始化：挂点击、建网格、订阅表情数据 */
    fun attach() {
        val p = panel ?: return
        val b = button ?: return
        val rv = recycler ?: return
        p.visibility = View.GONE
        b.isSelected = false
        b.setOnClickListener { toggle() }
        // 面板展开时点输入框：收回面板并唤回软键盘，方便继续打字
        editText.setOnClickListener {
            if (isOpen) {
                close()
                editText.post { showKeyboard() }
            }
        }
        rv.layoutManager = GridLayoutManager(context, SPAN_COUNT)
        rv.adapter = adapter
        backspace?.setOnClickListener { deleteOne() }
        // 退格键浮在网格右下角：滚动/重排后，压在它下面的表情格要隐藏
        rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                syncOverlapCells()
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                syncOverlapCells()
            }
        })
        rv.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            sizeBackspaceToCell()
            syncOverlapCells()
        }
        rv.addOnChildAttachStateChangeListener(
            object : RecyclerView.OnChildAttachStateChangeListener {
                override fun onChildViewAttachedToWindow(view: View) = syncOverlapCells()
                override fun onChildViewDetachedFromWindow(view: View) = Unit
            }
        )
        unregister = EmojiManager.addListener { if (!released) render() }
        EmojiManager.ensureLoaded(context)
        watchIme()
        render()
    }

    /** 页面销毁时调用：注销数据回调 */
    fun release() {
        released = true
        dismissTooltip()
        unregister?.run()
        unregister = null
        imeWatcher?.let { imeWatchedRoot?.viewTreeObserver?.removeOnGlobalLayoutListener(it) }
        imeWatcher = null
        imeWatchedRoot = null
    }

    /**
     * 监听软键盘显隐：键盘一旦弹出，就收起表情面板（面板与键盘互斥）。
     * 用可见区域高度差判断，兼容 adjustResize / adjustNothing 与 edge-to-edge。
     */
    private fun watchIme() {
        if (imeWatcher != null) return
        val root = bar.rootView ?: return
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            if (released) return@OnGlobalLayoutListener
            val visible = isImeVisible()
            if (visible == imeVisible) return@OnGlobalLayoutListener
            imeVisible = visible
            if (!visible) return@OnGlobalLayoutListener
            if (SystemClock.uptimeMillis() < ignoreImeUntil) return@OnGlobalLayoutListener
            if (isOpen) close()
        }
        imeWatcher = listener
        imeWatchedRoot = root
        root.viewTreeObserver.addOnGlobalLayoutListener(listener)
        imeVisible = isImeVisible()
    }

    /** 软键盘当前是否可见：可见区域底部被顶起的距离超过 120dp 即认为键盘展开 */
    private fun isImeVisible(): Boolean {
        val root = imeWatchedRoot ?: bar.rootView ?: return false
        val rootHeight = root.height
        if (rootHeight <= 0) return false
        val rect = Rect()
        bar.getWindowVisibleDisplayFrame(rect)
        val covered = rootHeight - rect.bottom
        return covered > (120 * context.resources.displayMetrics.density).toInt()
    }

    /**
     * 把退格键的触控区域对齐到网格里的一个单元格（宽 = 列宽，高 = 单元格高）。
     * 视觉上的圆角矩形由 bg_emoji_backspace 的 inset 从四边收进来，所以按键本身是矩形键、
     * 不是方块；而热区仍是一整格，点得中。
     */
    private fun sizeBackspaceToCell() {
        val bs = backspace ?: return
        val rv = recycler ?: return
        if (rv.width <= 0) return
        val cellW = (rv.width - rv.paddingLeft - rv.paddingRight) / SPAN_COUNT
        val cellH = (CELL_HEIGHT_DP * context.resources.displayMetrics.density).toInt()
        if (cellW <= 0 || cellH <= 0) return
        val lp = bs.layoutParams ?: return
        if (lp.width == cellW && lp.height == cellH) return
        lp.width = cellW
        lp.height = cellH
        bs.layoutParams = lp
    }

    /**
     * 退格键固定在网格右下角（与表情格同尺寸），谁滑到它下面谁就让位：
     * 与退格键重叠的表情格会被隐藏并禁止点击，退格键本身始终可见可用。
     */
    private fun syncOverlapCells() {
        val bs = backspace ?: return
        val rv = recycler ?: return
        // 退格键在父容器(FrameLayout)里的位置，换算到网格坐标系
        val box = Rect()
        bs.getHitRect(box)
        box.offset(-rv.left, -rv.top)
        for (i in 0 until rv.childCount) {
            val cell = rv.getChildAt(i)
            if (cell.width <= 0 || cell.height <= 0) continue
            val covered = cell.left < box.right && cell.right > box.left &&
                    cell.top < box.bottom && cell.bottom > box.top
            val target = if (covered) View.INVISIBLE else View.VISIBLE
            if (cell.visibility != target) cell.visibility = target
            if (cell.isEnabled == covered) cell.isEnabled = !covered
        }
    }

    /** 展开/收起表情面板 */
    fun toggle() {
        if (isOpen) close() else open()
    }

    /** 展开面板：收起软键盘，保留输入框焦点与内容 */
    fun open() {
        val p = panel ?: return
        if (p.visibility == View.VISIBLE) return
        p.visibility = View.VISIBLE
        button?.isSelected = true
        // 面板与键盘互斥：展开面板立刻收起软键盘（焦点保留，光标位置不变）
        ignoreImeUntil = SystemClock.uptimeMillis() + 400
        ReplyInputBarHelper.hideKeyboard(editText)
        render()
        recycler?.post {
            sizeBackspaceToCell()
            syncOverlapCells()
        }
    }

    /** 收起面板 */
    fun close() {
        val p = panel ?: return
        if (p.visibility != View.VISIBLE) return
        p.visibility = View.GONE
        button?.isSelected = false
        dismissTooltip()
    }

    /**
     * 在 Activity.dispatchTouchEvent 最先调用：面板展开时点击输入栏以外的区域就收回面板。
     * 只做收起，不消费手势（后续逻辑照常处理）。
     */
    fun closeIfOutside(ev: android.view.MotionEvent) {
        if (ev.actionMasked != android.view.MotionEvent.ACTION_DOWN) return
        if (!isOpen) return
        if (bar.visibility != View.VISIBLE || bar.width <= 0 || bar.height <= 0) {
            close()
            return
        }
        val location = IntArray(2)
        bar.getLocationOnScreen(location)
        val inside = ev.rawX >= location[0] && ev.rawX < location[0] + bar.width &&
                ev.rawY >= location[1] && ev.rawY < location[1] + bar.height
        if (!inside) close()
    }

    private fun showKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        imm.showSoftInput(editText, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    /** 按当前数据刷新分类标签与网格 */
    private fun render() {
        val rv = recycler ?: return
        val tabBar = tabs ?: return
        val emptyView = empty ?: return
        groups = displayGroups()
        if (groups.isEmpty()) {
            emptyView.visibility = View.VISIBLE
            emptyView.text = "表情加载中…"
            rv.visibility = View.GONE
            tabBar.visibility = View.GONE
            return
        }
        emptyView.visibility = View.GONE
        rv.visibility = View.VISIBLE
        tabBar.visibility = View.VISIBLE
        val target = groups.firstOrNull { it.id == selectedId }
            ?: groups.firstOrNull { it.id == RECENT_ID && it.entries.isNotEmpty() }
            ?: groups.firstOrNull { it.id != RECENT_ID }
            ?: groups.first()
        selectedId = target.id
        buildTabs(tabBar)
        applyEntries(target)
    }

    /**
     * 面板实际展示的分类列表：「最近使用」固定在第一位（本地记录，最多 [RECENT_MAX] 个），
     * 其后才是服务端的表情分类。服务端数据还没到时返回空列表，交给空态文案处理。
     */
    private fun displayGroups(): List<EmojiGroup> {
        val remote = EmojiManager.groups()
        if (remote.isEmpty()) return remote
        val recent = EmojiGroup(name = RECENT_NAME, id = RECENT_ID, entries = loadRecent())
        return listOf(recent) + remote
    }

    /**
     * 网格底部留白：表情数量正好是列数的整数倍时，最后一行是满的、右下角那格会被退格键压住，
     * 这时补一段留白（一个单元格 + 间距），让最后一行能再往上滑一点、从退格键上方完整露出来；
     * 数量不是整数倍时最后一行右侧本来就空着，不需要额外留白。
     */
    private fun updateGridBottomPadding(count: Int) {
        val rv = recycler ?: return
        val density = context.resources.displayMetrics.density
        val base = (GRID_PADDING_DP * density).toInt()
        val extra = if (count > 0 && count % SPAN_COUNT == 0) {
            ((CELL_HEIGHT_DP + BACKSPACE_GAP_DP) * density).toInt()
        } else {
            0
        }
        val bottom = base + extra
        if (rv.paddingBottom != bottom) {
            rv.setPadding(rv.paddingLeft, rv.paddingTop, rv.paddingRight, bottom)
        }
    }

    /** 把某个分类的表情填进网格；「最近使用」为空时给出提示文案 */
    private fun applyEntries(group: EmojiGroup) {
        val rv = recycler ?: return
        val emptyView = empty ?: return
        adapter.submitData(group.entries)
        updateGridBottomPadding(group.entries.size)
        if (group.entries.isEmpty()) {
            emptyView.text = if (group.id == RECENT_ID) "还没有最近使用的表情" else "这个分类还没有表情"
            emptyView.visibility = View.VISIBLE
            rv.visibility = View.INVISIBLE
        } else {
            emptyView.visibility = View.GONE
            rv.visibility = View.VISIBLE
        }
        rv.post { syncOverlapCells() }
    }

    /** 生成分类标签：有标志图的分类显示图标（长按弹分类名气泡），无图标的回退分类名文字 */
    private fun buildTabs(tabBar: LinearLayout) {
        dismissTooltip()
        tabBar.removeAllViews()
        val density = context.resources.displayMetrics.density
        groups.forEachIndexed { index, group ->
            val chip: View
            val lp: LinearLayout.LayoutParams
            if (group.id == RECENT_ID) {
                // 最近使用：本地矢量图标（clock-hour-3），选中时随文字一起变成强调色
                val iconSize = (36 * density).toInt()
                val pad = (7 * density).toInt()
                chip = ImageView(context).apply {
                    setPadding(pad, pad, pad, pad)
                    setBackgroundResource(R.drawable.bg_emoji_chip)
                    setImageResource(R.drawable.ic_emoji_recent)
                    imageTintList = ContextCompat.getColorStateList(context, R.color.filter_option_text)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    isSelected = group.id == selectedId
                    contentDescription = group.name
                    setOnClickListener { selectGroup(index) }
                    setOnLongClickListener {
                        showTooltip(this, group.name)
                        true
                    }
                }
                lp = LinearLayout.LayoutParams(iconSize, iconSize)
            } else if (!group.iconUrl.isNullOrBlank()) {
                val iconSize = (36 * density).toInt()
                val pad = (5 * density).toInt()
                chip = ImageView(context).apply {
                    setPadding(pad, pad, pad, pad)
                    setBackgroundResource(R.drawable.bg_emoji_chip)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    isSelected = group.id == selectedId
                    contentDescription = group.name
                    Glide.with(this)
                        .load(group.iconUrl)
                        .override(iconSize - 2 * pad, iconSize - 2 * pad)
                        .centerInside()
                        .into(this)
                    setOnClickListener { selectGroup(index) }
                    setOnLongClickListener {
                        showTooltip(this, group.name)
                        true
                    }
                }
                lp = LinearLayout.LayoutParams(iconSize, iconSize)
            } else {
                chip = TextView(context).apply {
                    text = group.name
                    textSize = 13f
                    gravity = Gravity.CENTER
                    setPadding(
                        (12 * density).toInt(), (5 * density).toInt(),
                        (12 * density).toInt(), (5 * density).toInt()
                    )
                    setBackgroundResource(R.drawable.bg_emoji_chip)
                    setTextColor(ContextCompat.getColorStateList(context, R.color.filter_option_text))
                    isSelected = group.id == selectedId
                    setOnClickListener { selectGroup(index) }
                }
                lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            lp.marginEnd = (6 * density).toInt()
            tabBar.addView(chip, lp)
        }
    }

    /** 在 anchor 图标正上方弹出分类名气泡，约 1.5 秒后自动消失 */
    private fun showTooltip(anchor: View, text: String) {
        dismissTooltip()
        val density = context.resources.displayMetrics.density
        val label = TextView(context).apply {
            this.text = text
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(
                (10 * density).toInt(), (4 * density).toInt(),
                (10 * density).toInt(), (4 * density).toInt()
            )
            setBackgroundResource(R.drawable.bg_emoji_tip)
            setTextColor(ContextCompat.getColorStateList(context, R.color.filter_option_text))
        }
        val popup = PopupWindow(
            label, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, false
        ).apply { isOutsideTouchable = true }
        tooltip = popup
        // 先测量再定位：水平居中于图标、紧贴其上方
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        val offsetY = -(label.measuredHeight + anchor.height + (4 * density).toInt())
        popup.showAsDropDown(anchor, (anchor.width - label.measuredWidth) / 2, offsetY)
        tooltipHandler.postDelayed(dismissTooltipRunnable, 1500)
    }

    private fun dismissTooltip() {
        tooltipHandler.removeCallbacks(dismissTooltipRunnable)
        tooltip?.dismiss()
        tooltip = null
    }

    /** 选中第 [index] 个分类：刷新标签选中态、网格数据并回到顶部 */
    private fun selectGroup(index: Int) {
        val group = groups.getOrNull(index) ?: return
        if (group.id == selectedId) return
        selectedId = group.id
        val tabBar = tabs
        if (tabBar != null) {
            for (i in 0 until tabBar.childCount) {
                tabBar.getChildAt(i).isSelected = groups.getOrNull(i)?.id == group.id
            }
            // 标签栏保持原位，不跟随选中项滚动
        }
        applyEntries(group)
        recycler?.scrollToPosition(0)
    }

    /** 左右滑动切换分类：delta = -1 上一个分类，+1 下一个分类 */
    fun switchCategory(delta: Int) {
        if (groups.isEmpty()) return
        val current = groups.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: 0
        selectGroup((current + delta).coerceIn(0, groups.size - 1))
    }

    /**
     * 面板内的横向滑动：在 Activity.dispatchTouchEvent 里转发，用于左右滑动切换表情分类。
     * 只识别「起点在面板内、水平位移明显大于垂直」的手势，不消费事件（点选表情照常工作）。
     */
    fun onPanelTouch(ev: MotionEvent) {
        val p = panel ?: return
        if (!isOpen) return
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 起点落在分类标签栏内（拖动标签横向滚动）不算面板切换手势
                val inTabs = tabs?.let { t ->
                    isInside(t.parent as? View ?: t, ev.rawX, ev.rawY)
                } ?: false
                swipeTracking = !inTabs && isInside(p, ev.rawX, ev.rawY)
                swipeDownX = ev.rawX
                swipeDownY = ev.rawY
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swipeTracking) return
                // 已经明显斜向/纵向滑动的手势不再当作分类切换
                val dy = ev.rawY - swipeDownY
                if (abs(dy) > swipeSlop * 2) swipeTracking = false
            }
            MotionEvent.ACTION_UP -> {
                if (swipeTracking) {
                    val dx = ev.rawX - swipeDownX
                    val dy = ev.rawY - swipeDownY
                    if (abs(dx) > swipeSlop && abs(dx) > abs(dy) * 1.5f) {
                        switchCategory(if (dx < 0) 1 else -1)
                    }
                }
                swipeTracking = false
            }
            MotionEvent.ACTION_CANCEL -> swipeTracking = false
        }
    }

    /** 屏幕坐标 (rawX, rawY) 是否落在视图当前边界内 */
    private fun isInside(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX < location[0] + view.width &&
                rawY >= location[1] && rawY < location[1] + view.height
    }

    /** 把「(分类名_表情名)」插入光标处，并把光标移到新内容之后 */
    private fun insert(entry: EmojiEntry) {
        val token = recentToken(entry)
        val editable: Editable = editText.text ?: return
        // 未聚焦时（输入框还没点过）没有有效光标，追加到末尾
        val from: Int
        val to: Int
        if (editText.hasFocus()) {
            from = minOf(editText.selectionStart, editText.selectionEnd).coerceIn(0, editable.length)
            to = maxOf(editText.selectionStart, editText.selectionEnd).coerceIn(0, editable.length)
        } else {
            from = editable.length
            to = editable.length
        }
        editable.replace(from, to, token)
        editText.setSelection((from + token.length).coerceAtMost(editable.length))
    }

    /** 表情面板右下角的退格：删一个表情包 / 一个字符（有选中区域时先删选中） */
    private fun deleteOne() {
        val editable: Editable = editText.text ?: return
        if (editable.isEmpty()) return

        val hasSelection = editText.hasFocus() &&
                editText.selectionStart >= 0 && editText.selectionEnd >= 0
        var start = if (hasSelection) editText.selectionStart else editable.length
        var end = if (hasSelection) editText.selectionEnd else editable.length
        if (start > end) {
            val swap = start
            start = end
            end = swap
        }

        // 有选中内容：先整段删掉选中，算一次退格
        if (start != end) {
            editable.delete(start, end)
            editText.setSelection(start)
            return
        }
        if (start <= 0) return

        // 光标前是一颗完整的图片/表情胶囊：整颗删掉（否则图片胶囊会被退成半截 markdown 原文）
        (editText as? CapsuleEditText)?.let { if (it.deleteCapsuleBeforeCursor()) return }

        // 光标前是一个完整的「(分类名_表情名)」就整段删，否则只删一个字符
        val from = tokenStartBefore(editable, start)
        editable.delete(from, start)
        editText.setSelection(from)
    }

    /** 计算 [end] 之前要被删掉的起点：是表情 token 就返回 token 起点，否则返回前一个字符的起点 */
    private fun tokenStartBefore(text: CharSequence, end: Int): Int {
        // 表情 token 不会太长，只截取光标前一小段做匹配，避免整段文本参与正则
        val windowStart = (end - 140).coerceAtLeast(0)
        val tail = text.subSequence(windowStart, end).toString()
        emojiTokenTail.find(tail)?.let { match ->
            // 只有「分类名_表情名」确实存在于当前表情库里，才算表情 token；
            // 普通括号文本（如「(a_b)」这种手打的）仍按一个字符删除
            val inner = tail.substring(match.range.first + 1, match.range.last)
            if (isKnownEmojiToken(inner)) return windowStart + match.range.first
        }
        // 普通字符：emoji（代理对）要整个删掉，别只删半个
        var index = end - 1
        if (index > 0 && Character.isLowSurrogate(text[index]) &&
            Character.isHighSurrogate(text[index - 1])
        ) {
            index -= 1
        }
        return index
    }

    /**
     * 「分类名_表情名」是否是真实存在的表情：
     * 1) 前缀的分类必须是当前面板里有的分类（排除“最近使用”这种本地合成分组）；
     * 2) 整串必须能在表情索引里查到（索引按「分类名_表情名」与「分类id_表情名」收录）。
     * 两条都满足才整段删除，否则按普通字符处理。
     */
    private fun isKnownEmojiToken(inner: String): Boolean {
        if (inner.isEmpty()) return false
        val categoryExists = groups.any { group ->
            group.id != RECENT_ID && group.name.isNotEmpty() && inner.startsWith(group.name + "_")
        }
        if (!categoryExists) return false
        return EmojiManager.lookup(inner) != null
    }

    // —— 最近使用：本地记录，最多 RECENT_MAX 个，最新点击的在最前 ——

    /** 表情的唯一标识，与插入正文的 token 保持一致 */
    private fun recentToken(entry: EmojiEntry): String = "(${entry.categoryName}_${entry.name})"

    /** 记录一次点击：去重后移到最前、截断到 RECENT_MAX，并同步“最近使用”页签内容 */
    private fun recordRecent(entry: EmojiEntry) {
        if (entry.name.isBlank() || entry.url.isBlank()) return
        val key = recentToken(entry)
        val recent = loadRecent().filterNot { recentToken(it) == key }.toMutableList()
        recent.add(0, entry)
        while (recent.size > RECENT_MAX) recent.removeAt(recent.lastIndex)
        saveRecent(recent)

        val index = groups.indexOfFirst { it.id == RECENT_ID }
        if (index < 0) return
        val updated = groups.toMutableList()
        updated[index] = updated[index].copy(entries = recent)
        groups = updated
        // 正在看“最近使用”时立刻刷新，让刚点的表情出现在第一位
        if (selectedId == RECENT_ID) applyEntries(updated[index])
    }

    /** 读取本地记录的最近使用表情（按点击时间倒序） */
    private fun loadRecent(): List<EmojiEntry> {
        val raw = context.getSharedPreferences(RECENT_PREFS, Context.MODE_PRIVATE)
            .getString(RECENT_KEY, null) ?: return emptyList()
        return runCatching {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { i ->
                val item = array.optJSONObject(i) ?: return@mapNotNull null
                EmojiEntry(
                    name = item.optString("name"),
                    url = item.optString("url"),
                    categoryName = item.optString("categoryName"),
                    categoryId = item.optString("categoryId")
                )
            }.filter { it.name.isNotBlank() && it.url.isNotBlank() }
        }.getOrDefault(emptyList())
    }

    /** 写回本地记录 */
    private fun saveRecent(list: List<EmojiEntry>) {
        val array = JSONArray()
        list.forEach { entry ->
            array.put(JSONObject().apply {
                put("name", entry.name)
                put("url", entry.url)
                put("categoryName", entry.categoryName)
                put("categoryId", entry.categoryId)
            })
        }
        context.getSharedPreferences(RECENT_PREFS, Context.MODE_PRIVATE)
            .edit().putString(RECENT_KEY, array.toString()).apply()
    }
}
