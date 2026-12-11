package com.samable.ccw_mobile.utils

import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextWatcher
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 评论回复输入栏的交互行为（消息中心 / 文章 / 作品 / 主页留言 四处共用）：
 * - 聚焦时输入区高度由工具栏的「放大/缩小」按钮切换：紧凑约 3.5 行、放大约 10.5 行，
 *   内容超出可视高度时在框内滚动，文本区始终上下铺满圆角框、无底部留白；
 * - 失焦时收合回单行（与放大/缩小档位无关，档位只在聚焦状态下体现）；
 * - 点击输入栏以外区域：取消聚焦并收起键盘（输入栏本身保留，点 X 才整体取消）。
 *
 * 布局约定：输入区是一个固定背景的容器（reply_input_container）内含多行 EditText，
 * 容器通栏独占一行；表情/图片/放大缩小/发送在输入框下方的工具栏（reply_toolbar）里，
 * 不挤占输入宽度。「取消/清空」统一放在输入框上方的回复提示条（reply_target_box 的
 * btn_clear_reply）里，因此 EditText 右侧不再需要预留 40dp。EditText 上下不留 padding，
 * 长文本滚动时文字区上下铺满圆角容器（容器 clipToOutline 裁剪到圆角轮廓）。
 */
object ReplyInputBarHelper {

    /** 收合高度：单行 */
    const val COLLAPSED_HEIGHT_DP = 40

    /** 聚焦后的紧凑档高度：约 3.5 行字 */
    private const val COMPACT_LINES = 3.5f

    /** 聚焦后的放大档高度：约 15.5 行字 */
    private const val LARGE_LINES = 15.5f

    /** 各页面输入区当前是否处于放大档（默认紧凑；用 WeakHashMap 避免持有已销毁页面的 View） */
    private val expandedInputs = WeakHashMap<View, Boolean>()

    /** 当前手势是否为"点栏外收起"的手势（DOWN 判定，整段手势都要消费） */
    private var consumingGesture = false

    // —— 输入框内纵向拖动滚动的 dispatch 层接管状态 ——

    /** 本次手势起点落在输入区容器内（聚焦时），可能演变为拖动滚动 */
    private var scrollCandidate = false

    /** 拖动方向已判定（只判一次） */
    private var scrollDecided = false

    /** 已接管本次手势的纵向拖动：后续 MOVE/UP 在 dispatch 层消费，不再下发给子视图 */
    private var scrollGesture = false

    private var scrollDownX = 0f
    private var scrollDownY = 0f
    private var scrollStartY = 0
    private var touchSlop = -1

    /** 进行中的容器高度动画；切换档位/展开收合时先取消，避免两段动画互相覆盖 */
    private var heightAnimator: ValueAnimator? = null

    /** 已挂接拖动滚动的输入框（WeakHashMap，不持有已销毁页面的 View） */
    private val dragAttachedInputs = WeakHashMap<EditText, Unit>()

    /**
     * 焦点变化：聚焦时按当前档位展开输入区（紧凑 3.5 行 / 放大 10.5 行），失焦收合回单行。
     */
    fun onFocusChange(editText: EditText, container: View, hasFocus: Boolean) {
        // EditText 无上下 padding，文字/滚动条会到达容器上下边缘，裁剪到圆角轮廓内
        // 避免在圆角处画出容器外（android:clipToOutline 属性需 API 31，故代码设置）
        container.clipToOutline = true
        // API 26 起 EditText 参与嵌套滚动：文本滚到边缘后剩余的拖动会上报给上层
        // CoordinatorLayout，被 AppBarLayout 的 Behavior 消费导致背景界面跟着滑动。
        // 输入框内外的滚动互不相干，直接关掉它的嵌套滚动分发。
        editText.isNestedScrollingEnabled = false
        ensureDragScroll(editText)
        applyHeight(editText, container, animated = true)
    }

    /**
     * 「发送」按钮随内容显隐：输入框为空时隐藏（工具栏只留表情/图片两个图标），
     * 有内容时在工具栏右端出现实心圆角按钮。发送中禁用由业务侧自行处理。
     */
    fun attachSendVisibility(editText: EditText, send: View) {
        val update = {
            val empty = editText.text.isNullOrBlank()
            val target = if (empty) View.GONE else View.VISIBLE
            if (send.visibility != target) send.visibility = target
        }
        update()
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = update()
        })
    }

    /**
     * 工具栏「放大/缩小输入框」按钮：点击在紧凑（约 3.5 行）与放大（约 10.5 行）两档之间切换。
     * 按钮 isSelected = 放大档，图标由 selector_ic_comment_input_size 按状态切换；
     * 按钮 tint 固定为 text_secondary（日夜模式随主题），点击/切换档位时不变色。
     * 档位只影响聚焦时的输入区高度：未聚焦仍收合为单行，切换时也不改变当前高度。
     */
    fun attachSizeToggle(button: View, editText: EditText, container: View) {
        button.isSelected = expandedInputs[container] == true
        button.setOnClickListener {
            val expand = expandedInputs[container] != true
            expandedInputs[container] = expand
            button.isSelected = expand
            applyHeight(editText, container, animated = true)
        }
    }

    /**
     * 回复对象提示条文案：「回复 @名字：被回复的内容…」。
     * 名字加粗，整体单行截断（由布局的 maxLines/ellipsize 负责）；被回复内容里的
     * markdown 图片语法替换成占位文字，避免提示条里出现一长串 URL。
     */
    fun setReplyTargetText(target: TextView, name: String, preview: String?) {
        val label = "回复 @$name"
        val body = preview.orEmpty()
            .replace(Regex("!\\[[^\\]]*]\\([^)]*\\)"), "[图片]")
            .replace(Regex("\\s+"), " ")
            .trim()
        val text = if (body.isEmpty()) "$label：" else "$label：$body"
        val spannable = SpannableString(text)
        val nameStart = text.indexOf(name)
        if (nameStart >= 0 && name.isNotEmpty()) {
            spannable.setSpan(
                StyleSpan(Typeface.BOLD),
                nameStart,
                nameStart + name.length,
                Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        target.text = spannable
    }

    /** 接管输入框内的拖动滚动（首次聚焦时挂接，只挂一次） */
    private fun ensureDragScroll(editText: EditText) {
        if (dragAttachedInputs.put(editText, Unit) != null) return
        attachDragToScroll(editText)
    }

    // —— 输入框内拖动滚动 ——

    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragStartScrollY = 0
    private var dragDecided = false
    private var dragScrolling = false

    /**
     * EditText 聚焦后，落在文本上的拖动会被 Editor 当作光标/选择操作而不是滚动，
     * 只有空区域或光标手柄附近才能拖动滚动。这里接管纵向拖动：垂直方向滑动直接滚动
     * 文本内容（跟手、无惯性问题不管），点按定位光标、横向选择、长按选中后拖动等
     * 手势仍原样交还给 EditText 自身处理。
     */
    private fun attachDragToScroll(editText: EditText) {
        val touchSlop = ViewConfiguration.get(editText.context).scaledTouchSlop
        editText.setOnTouchListener { v, ev ->
            val et = v as EditText
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragDownX = ev.x
                    dragDownY = ev.y
                    dragStartScrollY = et.scrollY
                    dragDecided = false
                    dragScrolling = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (ev.pointerCount != 1) {
                        dragScrolling = false
                        return@setOnTouchListener false
                    }
                    if (!dragDecided) {
                        val dx = ev.x - dragDownX
                        val dy = ev.y - dragDownY
                        // 位移超过触摸阈值后只判定一次方向；注意不能用第一个 MOVE 就定案，
                        // 否则起步位移小于阈值的手势会被永久判为"不滚动"
                        if (abs(dy) > touchSlop || abs(dx) > touchSlop) {
                            dragDecided = true
                            if (abs(dy) > abs(dx) && !et.hasSelection() && maxScrollY(et) > 0) {
                                dragScrolling = true
                                // 滚动接管后禁止父级中途抢手势
                                v.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                    }
                    if (dragScrolling) {
                        val target = dragStartScrollY - (ev.y - dragDownY)
                        et.scrollTo(0, target.roundToInt().coerceIn(0, maxScrollY(et)))
                        true
                    } else {
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val was = dragScrolling
                    dragScrolling = false
                    dragDecided = false
                    was
                }
                else -> false
            }
        }
    }

    /** 文本内容超出可视区域的最大滚动距离 */
    private fun maxScrollY(editText: EditText): Int {
        val layout = editText.layout ?: return 0
        val visible = editText.height - editText.compoundPaddingTop - editText.compoundPaddingBottom
        return (layout.height - visible).coerceAtLeast(0)
    }

    /**
     * 按档位调整输入区高度：聚焦时取工具栏「放大/缩小」档对应的行数高度
     * （紧凑 3.5 行 / 放大 10.5 行），内容超高在框内滚动；失焦收合为单行。
     * 对齐：聚焦时高度固定，文字顶部对齐（空输入的光标/hint 从左上开始，输入逐行向下填充）；
     * 失焦时单行高度，垂直居中（hint 在单行内居中）。
     */
    private fun applyHeight(editText: EditText, container: View, animated: Boolean) {
        val density = editText.resources.displayMetrics.density
        val focused = editText.hasFocus()
        val collapsed = (density * COLLAPSED_HEIGHT_DP).toInt()
        val target = if (focused) {
            val lines = if (expandedInputs[container] == true) LARGE_LINES else COMPACT_LINES
            (lineHeightPx(editText) * lines).roundToInt()
        } else {
            collapsed
        }
        editText.gravity = if (focused) Gravity.TOP or Gravity.START else Gravity.CENTER_VERTICAL
        heightAnimator?.cancel()
        val params = container.layoutParams
        if (!animated) {
            if (container.height != target) {
                params.height = target
                container.layoutParams = params
            }
            return
        }
        heightAnimator = ValueAnimator.ofInt(container.height, target).apply {
            duration = 180
            addUpdateListener {
                params.height = it.animatedValue as Int
                container.layoutParams = params
            }
            start()
        }
    }

    /** 单行文字的实际排版高度（含行间距），用于按「行数」换算输入区高度 */
    private fun lineHeightPx(editText: EditText): Int {
        val layout = editText.layout
        if (layout != null && layout.lineCount > 0) {
            val height = layout.getLineBottom(0) - layout.getLineTop(0)
            if (height > 0) return height
        }
        return editText.lineHeight
    }

    /**
     * 在 Activity.dispatchTouchEvent 最先调用：
     * 1. 输入栏可见且已聚焦时，点击落在输入栏以外 → 取消聚焦并收起键盘，返回 true，
     *    Activity 应直接 return true 消费整段手势、不再向子视图下发——否则这次点击会落到
     *    栏外的评论/消息上，立刻触发回复重新聚焦，"点栏外取消聚焦"就形同虚设；
     *    取消聚焦后回复对象与已输入内容保留，下一次点击评论才会重新聚焦。
     * 2. 输入栏可见且已聚焦时，落在输入区容器（[container]）内的纵向拖动由这里接管滚动
     *    文本内容：聚焦状态下 Editor 会把文本上的拖动当光标/选择操作，且光标插入手柄
     *    （独立弹窗窗口）会抢走光标附近的触摸，导致只有部分区域能拖动滚动；在 dispatch
     *    层消费事件可以覆盖整个输入框范围。点按定位光标、横向选择等仍原样交给 EditText。
     *
     * 容器边界每次手势实时读取：输入框高度随内容变化、键盘收起/展开时位置也会移动。
     */
    fun onDispatchTouch(bar: View, container: View, editText: EditText, ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                consumingGesture = false
                scrollCandidate = false
                scrollDecided = false
                scrollGesture = false
                if (touchSlop < 0) {
                    touchSlop = ViewConfiguration.get(editText.context).scaledTouchSlop
                }
                if (bar.visibility == View.VISIBLE && editText.hasFocus()) {
                    if (!isInside(bar, ev.rawX, ev.rawY)) {
                        consumingGesture = true
                        editText.clearFocus()
                        hideKeyboard(editText)
                    } else if (isInside(container, ev.rawX, ev.rawY)) {
                        scrollCandidate = true
                        scrollDownX = ev.rawX
                        scrollDownY = ev.rawY
                        scrollStartY = editText.scrollY
                        // 接管拖动前先隐藏光标：光标插入手柄是独立弹窗，会抢走手柄附近
                        // 触摸导致该区域拖不动；松手恢复后光标仍在原位，点按定位不受影响
                        editText.isCursorVisible = false
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (scrollCandidate && !scrollDecided) {
                    val dx = ev.rawX - scrollDownX
                    val dy = ev.rawY - scrollDownY
                    // 位移超过触摸阈值后只判定一次方向；起步位移小于阈值的手势留待后续 MOVE
                    if (abs(dy) > touchSlop || abs(dx) > touchSlop) {
                        scrollDecided = true
                        if (abs(dy) > abs(dx) && !editText.hasSelection() && maxScrollY(editText) > 0) {
                            scrollGesture = true
                            // 滚动接管后禁止父级中途抢手势
                            editText.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                if (scrollGesture) {
                    val max = maxScrollY(editText).toFloat()
                    val target = (scrollStartY - (ev.rawY - scrollDownY)).coerceIn(0f, max)
                    editText.scrollTo(0, target.roundToInt())
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (scrollGesture) {
                    scrollGesture = false
                    scrollCandidate = false
                    editText.isCursorVisible = true
                    return true
                }
                // 未接管的手势（点按等）恢复光标显示
                if (scrollCandidate) {
                    scrollCandidate = false
                    editText.isCursorVisible = true
                }
            }
        }
        return consumingGesture
    }

    /** 屏幕坐标 (rawX, rawY) 是否落在视图当前边界内 */
    private fun isInside(view: View, rawX: Float, rawY: Float): Boolean {
        if (view.visibility != View.VISIBLE || view.width <= 0 || view.height <= 0) return false
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX < location[0] + view.width &&
                rawY >= location[1] && rawY < location[1] + view.height
    }

    /** 收起软键盘 */
    fun hideKeyboard(editText: EditText) {
        val imm = editText.context.getSystemService(Context.INPUT_METHOD_SERVICE)
            as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(editText.windowToken, 0)
    }
}
