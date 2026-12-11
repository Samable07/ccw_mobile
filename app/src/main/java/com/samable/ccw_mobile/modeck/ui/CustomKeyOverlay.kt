package com.samable.ccw_mobile.modeck.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.graphics.ColorUtils
import com.samable.ccw_mobile.modeck.custom.CustomKeyInput
import com.samable.ccw_mobile.modeck.custom.CustomKeyItem
import com.samable.ccw_mobile.utils.ThemeManager

/**
 * 自定义按键覆盖层：按比例坐标摆放一组 [CustomKeyView]。
 *
 * 运行态铺在试玩页 WebView 之上：自身不消费触摸，空白处的触摸穿透到作品；
 * 编辑态（编辑页）铺网格并接管「点空白处取消选中」。
 * 子项位置由各 CustomKeyView 按本容器尺寸自行换算，容器换尺寸时统一刷新。
 */
class CustomKeyOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var listener: CustomKeyView.Listener? = null

    /** 转发给每个子项的键位派发出口 */
    var keyInput: CustomKeyInput? = null
        set(value) {
            field = value
            views.values.forEach { it.keyInput = value }
        }

    var editMode: Boolean = false
        set(value) {
            field = value
            // 编辑态需要消费空白处的点击（取消选中），运行态必须穿透
            isClickable = value
            views.values.forEach { it.editMode = value }
            if (!value) {
                selectedId = null
                showGuides(null, null)
            }
            invalidate()
        }

    /** 是否响应触摸；预览（详情页卡片）置 false，只展示不拦截滚动 */
    var inputEnabled: Boolean = true
        set(value) {
            field = value
            views.values.forEach { it.inputEnabled = value }
        }

    var items: List<CustomKeyItem> = emptyList()
        private set

    var selectedId: String? = null
        private set

    /** 选中项变化或条目增删后回调（编辑页据此刷新属性面板）；拖动/缩放不走这里 */
    var onSelectionChanged: ((CustomKeyItem?) -> Unit)? = null

    private val views = LinkedHashMap<String, CustomKeyView>()

    /**
     * 运行态空白处触摸的穿透目标（试玩页的 WebView）；为 null 时不拆分手势。
     *
     * 手势的第一根手指落在按键上后，后续落下的手指由系统直接交给下方目标，但那条触摸流
     * 以「第 N 根手指按下」开头、没有「首指按下」，浏览器不把它当成一次正常点击
     * （按住摇杆再点屏幕，作品没反应）。设置后把后续每根手指拆成独立的标准单指事件流，
     * 按落点转发给它下面的按键或本目标；落在空白处（本目标）的起落同时回调 [onPassthroughTap]。
     */
    var passthroughTarget: View? = null

    /**
     * 落在穿透目标上的手指状态变化；坐标为穿透目标自己的像素坐标。
     * [down]：true 按下、false 抬起、null 移动（已限频）。供宿主做页面侧兜底
     * （见 WebViewInjector 的 tapDown / tapMove / tapUp）。
     */
    var onPassthroughTouch: ((down: Boolean?, x: Float, y: Float) -> Unit)? = null

    /** 上一次向宿主上报移动的时刻，用来限频 */
    private var lastMoveSent = 0L

    /** 第一根手指的触点 id；[INVALID_POINTER] = 该手指已抬起 / 起始于空白处 */
    private var primaryId = INVALID_POINTER

    /** 被拆出去单独转发的手指：触点 id → 接收方 */
    private val routed = LinkedHashMap<Int, View>()

    private companion object {
        const val INVALID_POINTER = -1

        /** 移动位置上报给宿主的最小间隔：与常见帧率相当，再密页面也用不上 */
        const val MOVE_REPORT_INTERVAL_MS = 16L
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x12FFFFFF
        strokeWidth = 1f
    }

    /** 拖动/缩放时出现对齐参考线（像素坐标，null = 该轴不显示） */
    private var guideX: Float? = null
    private var guideY: Float? = null

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val d = resources.displayMetrics.density
        strokeWidth = 1.2f * d
        pathEffect = DashPathEffect(floatArrayOf(5f * d, 4f * d), 0f)
    }

    /** 参考线底下的淡白光晕，让虚线在深色画布与任何主题色下都能辨认 */
    private val guideGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x1FFFFFFF
        strokeWidth = 3f * resources.displayMetrics.density
    }

    /** 由子项在拖动/缩放时调用：贴到某条参考线就传坐标，离开（null）即隐藏 */
    fun showGuides(vertical: Float?, horizontal: Float?) {
        if (vertical == guideX && horizontal == guideY) return
        guideX = vertical
        guideY = horizontal
        invalidate()
    }

    init {
        clipChildren = false
        clipToPadding = false
        setOnClickListener { select(null) }
        // setOnClickListener 会置 clickable；运行态必须保持不可点，触摸才能穿透到作品
        isClickable = false
    }

    fun setItems(list: List<CustomKeyItem>) {
        items = list
        views.clear()
        removeAllViews()
        list.forEach { addViewFor(it) }
        selectedId = null
        // 容器已经有尺寸时立即算（没有的话由 onLayout 兜底）
        views.values.forEach { it.refreshBounds() }
        requestLayout()
    }

    fun addItem(item: CustomKeyItem): CustomKeyItem {
        items = items + item
        addViewFor(item)
        select(item.id)
        return item
    }

    fun removeItem(id: String) {
        items = items.filterNot { it.id == id }
        views.remove(id)?.let { removeView(it) }
        if (selectedId == id) selectedId = null
        onSelectionChanged?.invoke(selectedItem())
    }

    /** 属性面板改了某项的样式/键位/形状等（不改位置尺寸也可以走这里） */
    fun replaceItem(item: CustomKeyItem) {
        items = items.map { if (it.id == item.id) item else it }
        views[item.id]?.bind(item)
    }

    fun select(id: String?) {
        selectedId = id?.takeIf { views.containsKey(it) }
        views.forEach { (key, view) -> view.isSelected = key == selectedId }
        onSelectionChanged?.invoke(selectedItem())
    }

    fun selectedItem(): CustomKeyItem? = items.firstOrNull { it.id == selectedId }

    /** 宿主切后台时调用：抬起所有按键并复位按压/摇杆状态 */
    fun resetInput() {
        views.values.forEach { it.resetInput() }
        // 还按在空白处的手指不会再有抬起事件：逐个补一次抬起，避免页面侧的点击卡在按下（坐标传负数 = 位置未知）
        routed.values.filter { it === passthroughTarget }.forEach { onPassthroughTouch?.invoke(false, -1f, -1f) }
        routed.clear()
        primaryId = INVALID_POINTER
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (passthroughTarget == null || editMode || !inputEnabled) {
            return super.dispatchTouchEvent(event)
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                routed.clear()
                primaryId = if (childAt(event.x, event.y) != null) event.getPointerId(0) else INVALID_POINTER
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val index = event.actionIndex
                val id = event.getPointerId(index)
                val target = childAt(event.getX(index), event.getY(index)) ?: passthroughTarget
                if (target != null) {
                    routed[id] = target
                    forward(target, event, index, MotionEvent.ACTION_DOWN, event.eventTime)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> routeUp(event, MotionEvent.ACTION_UP)
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                routed.toList().forEach { (id, target) ->
                    val index = event.findPointerIndex(id)
                    if (index >= 0) forward(target, event, index, event.actionMasked, event.downTime)
                }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            routed.clear()
        }
        return dispatchPrimary(event)
    }

    /** 触点下的按键子项（按布局边界判定，与系统派发的落点一致） */
    private fun childAt(x: Float, y: Float): View? =
        views.values.firstOrNull {
            it.visibility == View.VISIBLE && x >= it.left && x < it.right && y >= it.top && y < it.bottom
        }

    private fun routeUp(event: MotionEvent, action: Int) {
        val index = event.actionIndex
        val id = event.getPointerId(index)
        val target = routed.remove(id) ?: return
        forward(target, event, index, action, event.eventTime)
    }

    /** 把某个触点包成单指事件派发给接收方，坐标换到接收方自己的坐标系 */
    private fun forward(target: View, event: MotionEvent, index: Int, action: Int, downTime: Long) {
        val single = slice(event, intArrayOf(index), action, downTime)
        val selfLoc = IntArray(2)
        val targetLoc = IntArray(2)
        getLocationInWindow(selfLoc)
        target.getLocationInWindow(targetLoc)
        single.offsetLocation((selfLoc[0] - targetLoc[0]).toFloat(), (selfLoc[1] - targetLoc[1]).toFloat())
        if (target === passthroughTarget) {
            // 页面侧兜底与真实触摸并行：先排队回调，不依赖转发是否被页面处理
            when (action) {
                MotionEvent.ACTION_DOWN -> onPassthroughTouch?.invoke(true, single.x, single.y)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onPassthroughTouch?.invoke(false, single.x, single.y)
                MotionEvent.ACTION_MOVE -> {
                    // 移动事件按触控采样频率涌来：限频后再排队，免得拖动时挤占页面主线程
                    val now = SystemClock.uptimeMillis()
                    if (now - lastMoveSent >= MOVE_REPORT_INTERVAL_MS) {
                        lastMoveSent = now
                        onPassthroughTouch?.invoke(null, single.x, single.y)
                    }
                }
            }
        }
        target.dispatchTouchEvent(single)
        single.recycle()
    }

    /**
     * 第一根手指的事件照常交给按键。其余手指已拆走，所以把动作归一成单指流：
     * 别的手指起落只当作 MOVE，本手指先于其它手指抬起时（系统给的是 POINTER_UP）补发 UP，
     * 否则按键要等到整只手势结束才复位。
     */
    private fun dispatchPrimary(event: MotionEvent): Boolean {
        val index = event.findPointerIndex(primaryId)
        if (index < 0) {
            // 起始于空白处的单指：原样交给系统派发，返回 false 才能穿透到下方
            return if (event.actionMasked == MotionEvent.ACTION_DOWN) super.dispatchTouchEvent(event) else true
        }
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> MotionEvent.ACTION_MOVE
            MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                if (id == primaryId) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE
            }
            else -> return super.dispatchTouchEvent(event)
        }
        if (action == MotionEvent.ACTION_UP) primaryId = INVALID_POINTER
        val single = slice(event, intArrayOf(index), action, event.downTime)
        val handled = super.dispatchTouchEvent(single)
        single.recycle()
        return handled
    }

    private fun slice(event: MotionEvent, indices: IntArray, action: Int, downTime: Long): MotionEvent {
        val count = indices.size
        val props = arrayOfNulls<MotionEvent.PointerProperties>(count)
        val coords = arrayOfNulls<MotionEvent.PointerCoords>(count)
        for (out in 0 until count) {
            props[out] = MotionEvent.PointerProperties().also { event.getPointerProperties(indices[out], it) }
            coords[out] = MotionEvent.PointerCoords().also { event.getPointerCoords(indices[out], it) }
        }
        return MotionEvent.obtain(
            downTime, event.eventTime, action, count, props, coords,
            event.metaState, event.buttonState, event.xPrecision, event.yPrecision,
            event.deviceId, event.edgeFlags, event.source, event.flags,
        )
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (width <= 0 || height <= 0) return
        // 子项位置/尺寸都是本容器尺寸的比例：布局完成后直接落位 + 同步 LayoutParams。
        // setItems 常发生在首次布局之前（详情页预览、编辑页初始化），那时算不出尺寸，
        // 只走 setLayoutParams 会让子项停在 0×0（表现就是预览区一片空），这里兜底。
        // 两边都只在数值变化时才动，因此不会形成布局循环
        views.values.forEach {
            it.placeIn(width, height)
            it.refreshBounds()
        }
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (!editMode || width == 0 || height == 0) return
        // 编辑态参考网格：三分线 + 中线
        val xs = floatArrayOf(width / 3f, width * 2f / 3f, width / 2f)
        val ys = floatArrayOf(height / 3f, height * 2f / 3f, height / 2f)
        xs.forEach { x -> canvas.drawLine(x, 0f, x, height.toFloat(), gridPaint) }
        ys.forEach { y -> canvas.drawLine(0f, y, width.toFloat(), y, gridPaint) }

        // 对齐参考线画在最上层（细虚线 + 强调色提亮），拖动/缩放贴近时才出现
        guidePaint.color = ColorUtils.blendARGB(ThemeManager.accentColor(context), 0xFFFFFFFF.toInt(), 0.18f)
        guidePaint.alpha = 0xE6
        guideX?.let { x ->
            canvas.drawLine(x, 0f, x, height.toFloat(), guideGlowPaint)
            canvas.drawLine(x, 0f, x, height.toFloat(), guidePaint)
        }
        guideY?.let { y ->
            canvas.drawLine(0f, y, width.toFloat(), y, guideGlowPaint)
            canvas.drawLine(0f, y, width.toFloat(), y, guidePaint)
        }
    }

    private fun addViewFor(item: CustomKeyItem) {
        val view = CustomKeyView(context)
        view.listener = viewListener
        view.keyInput = keyInput
        view.inputEnabled = inputEnabled
        view.editMode = editMode
        view.layoutParams = LayoutParams(0, 0)
        views[item.id] = view
        addView(view)
        view.bind(item)
    }

    private val viewListener = object : CustomKeyView.Listener {
        override fun onItemChanged(item: CustomKeyItem) {
            items = items.map { if (it.id == item.id) item else it }
            listener?.onItemChanged(item)
        }

        override fun onItemSelected(item: CustomKeyItem) {
            select(item.id)
            listener?.onItemSelected(item)
        }

        override fun onItemDelete(item: CustomKeyItem) {
            removeItem(item.id)
            listener?.onItemDelete(item)
        }

        override fun onKey(key: String, down: Boolean) {
            listener?.onKey(key, down)
        }
    }
}
