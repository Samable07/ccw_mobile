package com.samable.ccw_mobile.modeck.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.modeck.custom.CustomKeyDirection
import com.samable.ccw_mobile.modeck.custom.CustomKeyInput
import com.samable.ccw_mobile.modeck.custom.CustomKeyItem
import com.samable.ccw_mobile.modeck.custom.SHAPE_ROUND_RECT
import com.samable.ccw_mobile.modeck.custom.directionKeys
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 单个自定义按键组件（按钮 / 摇杆），编辑页与试玩页共用。
 *
 * 自身不存坐标：位置/尺寸以比例值存在 [item] 里，由 [applyBounds] 按父容器尺寸换算成
 * FrameLayout 边距与宽高（尺寸按父容器短边换算，横屏即高度）。
 * - 运行态：按钮按下/抬起派发映射的全部键位；摇杆按 45° 扇区判八方向，
 *   斜向扇区同时按下两侧方向的键位（例如右上 = 上方向键位 + 右方向键位，混合输入）。
 * - 编辑态：拖动移动、右下角手柄缩放、右上角手柄删除；四角留白 [framePad] 给手柄。
 */
class CustomKeyView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    interface Listener {
        /** 编辑态：拖动/缩放后（item 已是最新值） */
        fun onItemChanged(item: CustomKeyItem) {}

        /** 编辑态：点选了某个按键 */
        fun onItemSelected(item: CustomKeyItem) {}

        /** 编辑态：点击了删除手柄 */
        fun onItemDelete(item: CustomKeyItem) {}

        /** 运行态：某键被按下/抬起（派发已由 [keyInput] 完成，这里只供界面反馈） */
        fun onKey(key: String, down: Boolean) {}
    }

    var listener: Listener? = null

    /** 键位派发出口；为 null 时不派发（编辑页试玩） */
    var keyInput: CustomKeyInput? = null

    /** 是否响应触摸；预览置 false */
    var inputEnabled: Boolean = true

    var editMode: Boolean = false
        set(value) {
            field = value
            applyBounds()
            invalidate()
        }

    /** 编辑态是否被选中（复用 View 的选中态：选中时画虚线框与手柄） */
    override fun setSelected(value: Boolean) {
        super.setSelected(value)
        invalidate()
    }

    var item: CustomKeyItem? = null
        private set

    /** 编辑态手柄的外扩留白（px） */
    private val framePad = 16 * resources.displayMetrics.density
    private val handleRadius = 11 * resources.displayMetrics.density

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        color = Color.WHITE
    }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val shapePath = Path()
    private val rect = RectF()
    private val tempRect = RectF()

    /** 跟踪中的触点 id；-1 = 未按下 */
    private var activePointer = INVALID_POINTER
    private var pressed = false

    // 摇杆帽位移（屏幕坐标，向下为正，幅度 0~1）与已触发的方向
    private var stickX = 0f
    private var stickY = 0f
    private val activeDirs = mutableSetOf<CustomKeyDirection>()

    /** 当前生效的方向扇区（0=上，顺时针每 45° 一格）；-1 = 未触发 */
    private var activeSector = -1

    // 编辑态手势
    private var gesture = GESTURE_NONE
    private var downRawX = 0f
    private var downRawY = 0f
    private var downCx = 0f
    private var downCy = 0f

    /** 绑定/替换数据（属性面板改动后也走这里），同时复位按压状态 */
    fun bind(newItem: CustomKeyItem) {
        releaseOwnKeys()
        item = newItem
        pressed = false
        stickX = 0f
        stickY = 0f
        applyBounds()
        invalidate()
    }

    /** 宿主切后台时调用：抬起本组件按下的键，并复位按压/摇杆状态 */
    fun resetInput() {
        releaseOwnKeys()
        activePointer = INVALID_POINTER
        pressed = false
        stickX = 0f
        stickY = 0f
        activeDirs.clear()
        activeSector = -1
        invalidate()
    }

    /**
     * 按 item 的比例坐标重算自身在父容器中的位置与尺寸。
     *
     * 尺寸依赖父容器，而 [CustomKeyOverlay.setItems] 常常发生在容器首次布局之前
     * （详情页预览、编辑页初始化），那时算不出尺寸；[CustomKeyOverlay.onLayout] 会在
     * 布局完成后统一重算一遍，所以这里直接返回即可。
     * 值没变化时不重复设置 layoutParams —— 否则在父容器 onLayout 里调用会无限请求布局。
     */
    fun applyBounds() {
        val it = item ?: return
        val parentView = parent as? View ?: return
        val base = min(parentView.width, parentView.height).toFloat()
        if (base <= 0f) return
        val pad = if (editMode) framePad else 0f
        val w = it.w * base + pad * 2
        val h = it.h * base + pad * 2
        val lp = layoutParams as? FrameLayout.LayoutParams ?: return
        val width = w.toInt()
        val height = h.toInt()
        val leftMargin = (it.cx * parentView.width - w / 2f).toInt()
        val topMargin = (it.cy * parentView.height - h / 2f).toInt()
        if (lp.width == width && lp.height == height &&
            lp.leftMargin == leftMargin && lp.topMargin == topMargin
        ) {
            return
        }
        lp.width = width
        lp.height = height
        lp.leftMargin = leftMargin
        lp.topMargin = topMargin
        layoutParams = lp
    }

    /** 试玩页切到后台/销毁时由宿主调用：把本组件按下的键全部抬起 */
    private fun releaseOwnKeys() {
        val current = item
        if (activePointer != INVALID_POINTER) {
            keyInput?.releaseOwner(ownerId())
        }
        if (current != null) {
            activeDirs.toList().forEach { dir -> keyInput?.release(current.directionKeys(dir), dirOwnerId(dir)) }
        }
        activeDirs.clear()
        activeSector = -1
    }

    // ===================== 绘制 =====================

    override fun onDraw(canvas: Canvas) {
        val it = item ?: return
        val pad = if (editMode) framePad else 0f
        val w = width - pad * 2f
        val h = height - pad * 2f
        if (w <= 0f || h <= 0f) return
        val color = runCatching { Color.parseColor(it.color) }.getOrDefault(Color.parseColor("#1C2733"))
        val alpha = (it.opacity.coerceIn(0f, 1f) * 255).toInt()

        if (it.isJoystick) {
            drawJoystick(canvas, it, pad, w, h, color, alpha)
        } else {
            // MoDeck 的按键按下时不位移，只靠明暗与描边变化表达
            drawCap(
                canvas, it.shape, color, alpha,
                pad, pad, pad + w, pad + h, it.label, pressed,
            )
        }

        if (editMode && isSelected) {
            drawFrame(canvas, w, h, pad)
        }
    }

    // ---------- 摇杆 ----------

    /** 摇杆整体：平底盘 + 会跟着手指走的摇杆帽（材质同 MoDeck 的 stick / stick_base） */
    private fun drawJoystick(canvas: Canvas, it: CustomKeyItem, pad: Float, w: Float, h: Float, color: Int, alpha: Int) {
        val cx = pad + w / 2f
        val cy = pad + h / 2f
        val r = min(w, h) / 2f
        rect.set(pad, pad, pad + w, pad + h)
        buildShape(shapePath, rect, it.shape)
        drawJoyBase(canvas, cx, cy, r, color, alpha)

        // 帽直径占短边 44%，行程 = 半径 - 帽半径，推到边时帽正好贴住外沿
        val d = min(w, h) * JOY_CAP
        val travel = r * (1f - JOY_CAP)
        val kcx = cx + stickX * travel
        val kcy = cy + stickY * travel
        // 投影裁进底座内：帽推到边时阴影不会溢出摇杆外沿
        canvas.save()
        canvas.clipPath(shapePath)
        drawJoyShadow(canvas, kcx, kcy, d)
        canvas.restore()

        tempRect.set(kcx - d / 2f, kcy - d / 2f, kcx + d / 2f, kcy + d / 2f)
        buildShape(shapePath, tempRect, it.shape)
        drawJoyCap(canvas, color, alpha, tempRect, activeDirs.isNotEmpty())
        drawCapText(canvas, it.label, alpha, tempRect.left, tempRect.top, tempRect.right, tempRect.bottom)
    }

    /** 底座：半透明深色平盘 + 一圈很淡的亮边，和 MoDeck 底座一样只有「平盘 + 细边」，不做内壁高光 */
    private fun drawJoyBase(canvas: Canvas, cx: Float, cy: Float, r: Float, color: Int, alpha: Int) {
        fillPaint.shader = null
        fillPaint.style = Paint.Style.FILL
        fillPaint.color = color
        fillPaint.alpha = (alpha * 0.40f).toInt()
        canvas.drawPath(shapePath, fillPaint)

        strokePaint.shader = null
        strokePaint.strokeWidth = dp(1f)
        strokePaint.color = Color.WHITE
        strokePaint.alpha = (alpha * 0.24f).toInt()
        canvas.drawPath(shapePath, strokePaint)

        drawDirMarks(canvas, cx, cy, r, alpha)
    }

    /** 四向三角标记（同 MoDeck 十字键的圆角三角），当前触发的方向提亮 */
    private fun drawDirMarks(canvas: Canvas, cx: Float, cy: Float, r: Float, alpha: Int) {
        val tip = r * 0.68f
        val half = (r * 0.13f).coerceAtLeast(dp(4f))
        fillPaint.shader = null
        fillPaint.style = Paint.Style.FILL_AND_STROKE
        fillPaint.strokeJoin = Paint.Join.ROUND
        fillPaint.strokeCap = Paint.Cap.ROUND
        DIR_ORDER.forEachIndexed { index, dir ->
            val on = activeDirs.contains(dir)
            canvas.save()
            canvas.rotate(index * 90f, cx, cy)
            shapePath.reset()
            shapePath.moveTo(cx, cy - tip)
            shapePath.lineTo(cx - half, cy - tip + half * 1.45f)
            shapePath.lineTo(cx + half, cy - tip + half * 1.45f)
            shapePath.close()
            fillPaint.color = Color.WHITE
            // 描边宽度把三个角磨圆：静置很淡，触发时实心
            fillPaint.alpha = (alpha * if (on) 0.96f else 0.30f).toInt()
            fillPaint.strokeWidth = half * 0.55f
            canvas.drawPath(shapePath, fillPaint)
            canvas.restore()
        }
        fillPaint.style = Paint.Style.FILL
        fillPaint.strokeJoin = Paint.Join.MITER
        fillPaint.strokeCap = Paint.Cap.BUTT
        fillPaint.alpha = 255

        // 当前扇区的沿口高亮弧：斜向时能看出是「右上/左下」这种混合方向
        if (activeSector >= 0) {
            val inset = dp(1.5f)
            tempRect.set(cx - r + inset, cy - r + inset, cx + r - inset, cy + r - inset)
            strokePaint.shader = null
            strokePaint.strokeWidth = dp(1.8f)
            strokePaint.strokeCap = Paint.Cap.ROUND
            strokePaint.color = Color.WHITE
            strokePaint.alpha = (alpha * 0.55f).toInt()
            canvas.drawArc(tempRect, activeSector * 45f - 112.5f, 45f, false, strokePaint)
            strokePaint.strokeCap = Paint.Cap.BUTT
            strokePaint.alpha = 255
        }
    }

    /** 摇杆帽落在底座上的软投影，帽推到边上时跟着走 */
    private fun drawJoyShadow(canvas: Canvas, cx: Float, cy: Float, d: Float) {
        fillPaint.shader = RadialGradient(
            cx, cy + d * 0.26f, d * 0.60f,
            Color.argb(0x4D, 0, 0, 0), Color.argb(0x00, 0, 0, 0),
            Shader.TileMode.CLAMP,
        )
        fillPaint.alpha = 255
        tempRect.set(cx - d * 0.56f, cy + d * 0.04f, cx + d * 0.56f, cy + d * 0.56f)
        canvas.drawOval(tempRect, fillPaint)
        fillPaint.shader = null
    }

    /**
     * 摇杆帽：MoDeck 同款「哑光圆片 + 同心内圈 + 深色细边」，没有任何高光。
     * 推杆时整体提亮一档并换浅色描边（对应 bg_modeck_stick 的 pressed 态）。
     */
    private fun drawJoyCap(canvas: Canvas, color: Int, alpha: Int, cap: RectF, active: Boolean) {
        val d = cap.width()
        val cx = cap.centerX()
        val cy = cap.centerY()

        fillPaint.shader = LinearGradient(
            cap.left, cap.top, cap.left, cap.bottom,
            ColorUtils.blendARGB(color, Color.WHITE, 0.12f + if (active) 0.12f else 0f),
            ColorUtils.blendARGB(color, Color.BLACK, 0.26f),
            Shader.TileMode.CLAMP,
        )
        fillPaint.alpha = alpha
        canvas.drawPath(shapePath, fillPaint)
        fillPaint.shader = null

        // 同心内圈：MoDeck 帽面里那圈 10dp 的内圆，约占帽径 64%
        fillPaint.color = ColorUtils.blendARGB(color, Color.BLACK, if (active) 0.16f else 0.30f)
        fillPaint.alpha = alpha
        canvas.drawCircle(cx, cy, d * 0.32f, fillPaint)

        strokePaint.shader = null
        strokePaint.strokeWidth = dp(if (active) 1.5f else 1f)
        strokePaint.color = if (active) RIM_LIGHT else ColorUtils.blendARGB(color, Color.BLACK, 0.58f)
        strokePaint.alpha = if (active) (alpha * 0.85f).toInt() else alpha
        canvas.drawPath(shapePath, strokePaint)
    }

    /**
     * 画一个键帽（按钮本体）。材质对齐 MoDeck 的按键素材（bg_modeck_button / _round）：
     * 哑光竖向渐变、1dp 深色细边，按下时键面提亮并换成浅色描边，没有高光、投影和位移。
     */
    private fun drawCap(
        canvas: Canvas, shape: String, color: Int, alpha: Int,
        left: Float, top: Float, right: Float, bottom: Float, label: String?, pressed: Boolean,
    ) {
        tempRect.set(left, top, right, bottom)
        buildShape(shapePath, tempRect, shape)
        drawGradedBody(canvas, color, alpha, pressed, left, top, right, bottom)
        drawCapText(canvas, label, alpha, left, top, right, bottom)
    }

    /** 外沿：静置是压暗的深边；按下（MoDeck 同款反馈）换成浅色 1.5dp 细边 */
    private fun drawRim(canvas: Canvas, color: Int, alpha: Int, lit: Boolean, widthDp: Float = 1f) {
        strokePaint.shader = null
        strokePaint.strokeWidth = dp(if (lit) widthDp * 1.5f else widthDp)
        strokePaint.color = if (lit) RIM_LIGHT else ColorUtils.blendARGB(color, Color.BLACK, 0.58f)
        strokePaint.alpha = if (lit) (alpha * 0.85f).toInt().coerceAtMost(255) else alpha
        canvas.drawPath(shapePath, strokePaint)
    }

    /** MoDeck 标准键：上浅下深的竖向渐变 + 1dp 深边，按下整体提亮并换浅边 */
    private fun drawGradedBody(
        canvas: Canvas, color: Int, alpha: Int, pressed: Boolean,
        l: Float, t: Float, r: Float, b: Float,
    ) {
        fillPaint.shader = LinearGradient(
            l, t, l, b,
            if (pressed) ColorUtils.blendARGB(color, Color.WHITE, 0.34f)
            else ColorUtils.blendARGB(color, Color.WHITE, 0.16f),
            ColorUtils.blendARGB(color, Color.BLACK, if (pressed) 0.04f else 0.32f),
            Shader.TileMode.CLAMP,
        )
        fillPaint.alpha = alpha
        canvas.drawPath(shapePath, fillPaint)
        fillPaint.shader = null
        drawRim(canvas, color, alpha, pressed)
    }

    /** 键帽文字：先按高度定字号，再按实际宽度收，长标签/中文不会溢出键帽 */
    private fun drawCapText(canvas: Canvas, label: String?, alpha: Int, l: Float, t: Float, r: Float, b: Float) {
        val text = label?.trim()?.take(4).orEmpty()
        if (text.isEmpty()) return
        val w = r - l
        val h = b - t
        val chars = text.codePointCount(0, text.length)
        textPaint.textSize = min(w, h) * if (chars > 2) 0.30f else 0.42f
        val maxWidth = w * 0.76f
        val measured = textPaint.measureText(text)
        if (measured > maxWidth) textPaint.textSize *= maxWidth / measured

        textPaint.color = Color.WHITE
        // 文字跟着透明度走，但留一点下限，拉低透明度时字还看得清
        textPaint.alpha = (alpha * 1.5f).toInt().coerceIn(120, 255)
        val fm = textPaint.fontMetrics
        textPaint.setShadowLayer(dp(2.5f), 0f, dp(1f), Color.argb(0x8C, 0, 0, 0))
        canvas.drawText(text, (l + r) / 2f, (t + b) / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
        textPaint.setShadowLayer(0f, 0f, 0f, 0)
    }

    private fun dp(value: Float) = value * resources.displayMetrics.density

    private fun buildShape(out: Path, r: RectF, shape: String) {
        out.reset()
        if (shape == SHAPE_ROUND_RECT) {
            // 圆角半径跟短边走，比原来略收一点，接近实体键帽的倒角
            val radius = min(r.width(), r.height()) * 0.27f
            out.addRoundRect(r, radius, radius, Path.Direction.CW)
        } else {
            out.addOval(r, Path.Direction.CW)
        }
    }

    /** 编辑态选中框 + 右下缩放手柄 + 右上删除手柄（实线圆角框，手柄带白描边保证在任意底色上清晰） */
    private fun drawFrame(canvas: Canvas, w: Float, h: Float, pad: Float) {
        val density = resources.displayMetrics.density
        val inset = 5 * density
        rect.set(pad - inset, pad - inset, pad + w + inset, pad + h + inset)
        framePaint.color = ThemeManager.accentColor(context)
        framePaint.strokeWidth = 2f * density
        val corner = 14 * density
        canvas.drawRoundRect(rect, corner, corner, framePaint)

        // 删除手柄（右上）
        drawHandle(canvas, pad + w, pad, ContextCompat.getColor(context, R.color.accent_danger), delete = true)
        // 缩放手柄（右下）
        drawHandle(canvas, pad + w, pad + h, ThemeManager.accentColor(context), delete = false)
    }

    /** 圆点手柄：实心强调色 + 白色描边 + 白色图标 */
    private fun drawHandle(canvas: Canvas, cx: Float, cy: Float, color: Int, delete: Boolean) {
        val density = resources.displayMetrics.density
        fillPaint.shader = null
        fillPaint.setShadowLayer(0f, 0f, 0f, 0)
        fillPaint.alpha = 255
        fillPaint.color = color
        canvas.drawCircle(cx, cy, handleRadius, fillPaint)

        strokePaint.strokeWidth = 2f * density
        strokePaint.color = Color.WHITE
        strokePaint.alpha = 255
        canvas.drawCircle(cx, cy, handleRadius - density, strokePaint)

        val a = 4.2f * density
        if (delete) {
            canvas.drawLine(cx - a, cy - a, cx + a, cy + a, strokePaint)
            canvas.drawLine(cx - a, cy + a, cx + a, cy - a, strokePaint)
        } else {
            // 右下角双箭头：一条对角斜线 + 两端箭头
            canvas.drawLine(cx - a, cy + a, cx + a, cy - a, strokePaint)
            val t = 2.4f * density
            canvas.drawLine(cx + a, cy - a, cx + a - t, cy - a, strokePaint)
            canvas.drawLine(cx + a, cy - a, cx + a, cy - a + t, strokePaint)
            canvas.drawLine(cx - a, cy + a, cx - a + t, cy + a, strokePaint)
            canvas.drawLine(cx - a, cy + a, cx - a, cy + a - t, strokePaint)
        }
    }

    // ===================== 触摸 =====================

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val it = item ?: return false
        if (!inputEnabled) return false
        return when {
            editMode -> handleEditTouch(event, it)
            it.isJoystick -> handleStickTouch(event, it)
            else -> handleButtonTouch(event, it)
        }
    }

    private fun ownerId() = "${item?.id}:$activePointer"
    private fun dirOwnerId(dir: CustomKeyDirection) = "${item?.id}:${dir.name}"

    /** 按钮：按下即派发全部映射键，抬起/取消时全部释放 */
    private fun handleButtonTouch(event: MotionEvent, it: CustomKeyItem): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePointer != INVALID_POINTER) return true
                activePointer = event.getPointerId(0)
                pressed = true
                if (it.keys.isNotEmpty()) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                keyInput?.press(it.keys, ownerId())
                it.keys.forEach { k -> listener?.onKey(k, true) }
                invalidate()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.getPointerId(0) != activePointer) return true
                keyInput?.release(it.keys, ownerId())
                it.keys.forEach { k -> listener?.onKey(k, false) }
                activePointer = INVALID_POINTER
                pressed = false
                invalidate()
            }
            else -> return false
        }
        return true
    }

    /** 摇杆：单指跟踪，输出归一化向量；某方向分量过半即触发该方向的键位 */
    private fun handleStickTouch(event: MotionEvent, it: CustomKeyItem): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePointer != INVALID_POINTER) return true
                activePointer = event.getPointerId(0)
                updateStick(event, 0, it)
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointer)
                if (index >= 0) updateStick(event, index, it)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (event.getPointerId(0) != activePointer) return true
                releaseDirections(it)
                activePointer = INVALID_POINTER
                stickX = 0f
                stickY = 0f
                invalidate()
            }
            else -> return false
        }
        return true
    }

    private fun updateStick(event: MotionEvent, index: Int, it: CustomKeyItem) {
        val pad = if (editMode) framePad else 0f
        val side = min(width, height) - pad * 2f
        if (side <= 0f) return
        val dx = (event.getX(index) - width / 2f) / (side / 2f)
        val dy = (event.getY(index) - height / 2f) / (side / 2f)
        val mag = hypot(dx, dy)
        val scale = when {
            mag < DEAD_ZONE -> 0f
            mag > 1f -> 1f / mag
            else -> 1f
        }
        stickX = dx * scale
        stickY = dy * scale
        updateDirections(it)
        invalidate()
    }

    /** 方向判定：角度按 45° 切成八扇区——正对某方向只按该方向，落在两方向之间（如右上）
     *  就同时按下两侧方向的键位（混合输入）。扇区交界留 [DIR_HYSTERESIS] 度迟滞，
     *  避免手指在交界处抖动导致按键反复按下/抬起。 */
    private fun updateDirections(it: CustomKeyItem) {
        val mag = hypot(stickX, stickY)
        // 幅度也做迟滞：出键要拉到 ENTER，松键要缩回 EXIT 以下，避免停在临界幅度上反复按/抬
        val gate = if (activeSector >= 0) DIR_EXIT_MAG else DIR_ENTER_MAG
        if (mag < gate) {
            releaseDirections(it)
            return
        }
        // 0° 指向正上，顺时针增大（右=90°，下=180°，左=270°）
        var deg = Math.toDegrees(atan2(stickX.toDouble(), -stickY.toDouble())).toFloat()
        if (deg < 0f) deg += 360f
        var sector = ((deg + 22.5f) / 45f).toInt() % 8
        if (activeSector >= 0 && sector != activeSector) {
            val center = activeSector * 45f
            val delta = abs(deg - center)
            if (min(delta, 360f - delta) <= 22.5f + DIR_HYSTERESIS) sector = activeSector
        }
        val want = SECTOR_DIRS[sector]
        var changed = false
        (want - activeDirs).forEach { dir ->
            val keys = it.directionKeys(dir)
            if (keys.isNotEmpty()) {
                keyInput?.press(keys, dirOwnerId(dir))
                changed = true
            }
        }
        (activeDirs - want).forEach { dir ->
            keyInput?.release(it.directionKeys(dir), dirOwnerId(dir))
        }
        if (changed) performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        activeDirs.clear()
        activeDirs.addAll(want)
        activeSector = sector
    }

    /** 回中/取消时抬起所有已触发方向 */
    private fun releaseDirections(it: CustomKeyItem) {
        activeDirs.forEach { dir -> keyInput?.release(it.directionKeys(dir), dirOwnerId(dir)) }
        activeDirs.clear()
        activeSector = -1
    }

    // ===================== 编辑手势 =====================

    private fun handleEditTouch(event: MotionEvent, it: CustomKeyItem): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val pad = framePad
                val onResize = near(event.x, event.y, width - pad, height - pad)
                if (isSelected) {
                    if (near(event.x, event.y, width - pad, pad)) {
                        listener?.onItemDelete(it)
                        return true
                    }
                    gesture = if (onResize) GESTURE_RESIZE else GESTURE_DRAG
                } else {
                    // 未选中时直接碰右下角：选中的同时直接进入缩放
                    isSelected = true
                    listener?.onItemSelected(it)
                    gesture = if (onResize) GESTURE_RESIZE else GESTURE_DRAG
                }
                downRawX = event.rawX
                downRawY = event.rawY
                downCx = it.cx
                downCy = it.cy
                parent?.requestDisallowInterceptTouchEvent(true)
                (parent as? CustomKeyOverlay)?.showGuides(null, null)
            }
            MotionEvent.ACTION_MOVE -> {
                val parentView = parent as? View ?: return true
                val loc = IntArray(2)
                parentView.getLocationOnScreen(loc)
                if (gesture == GESTURE_DRAG) {
                    val base = min(parentView.width, parentView.height).toFloat()
                    val halfW = it.w * base / 2f
                    val halfH = it.h * base / 2f
                    var cxPx = clampCenter(
                        downCx * parentView.width + event.rawX - downRawX, halfW, parentView.width.toFloat(),
                    )
                    var cyPx = clampCenter(
                        downCy * parentView.height + event.rawY - downRawY, halfH, parentView.height.toFloat(),
                    )
                    // 贴近画布中线/三分线或其它按键的边与中心时吸附过去，并画出对应的参考线
                    (parentView as? CustomKeyOverlay)?.let { overlay ->
                        var guideX: Float? = null
                        var guideY: Float? = null
                        snapBoxCenter(cxPx, halfW, guideCandidates(it.id, vertical = true))?.let { (delta, line) ->
                            // 贴到屏幕边时钳制会吃掉平移量：这种情况下不点亮参考线，避免线亮着却没对齐
                            val target = cxPx + delta
                            val moved = clampCenter(target, halfW, parentView.width.toFloat())
                            if (abs(moved - target) < 0.5f) {
                                cxPx = moved
                                guideX = line
                            }
                        }
                        snapBoxCenter(cyPx, halfH, guideCandidates(it.id, vertical = false))?.let { (delta, line) ->
                            val target = cyPx + delta
                            val moved = clampCenter(target, halfH, parentView.height.toFloat())
                            if (abs(moved - target) < 0.5f) {
                                cyPx = moved
                                guideY = line
                            }
                        }
                        overlay.showGuides(guideX, guideY)
                    }
                    val updated = it.copy(cx = cxPx / parentView.width, cy = cyPx / parentView.height)
                    if (updated != it) {
                        item = updated
                        applyBounds()
                        listener?.onItemChanged(updated)
                    }
                } else if (gesture == GESTURE_RESIZE) {
                    resizeTo(it, event.rawX - loc[0], event.rawY - loc[1], parentView)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gesture = GESTURE_NONE
                (parent as? CustomKeyOverlay)?.showGuides(null, null)
            }
            else -> return false
        }
        return true
    }

    /** 以中心为锚缩放：新尺寸 = 触点到中心的距离 × 2；摇杆/圆形等宽高，圆角矩形宽高分别取 */
    private fun resizeTo(it: CustomKeyItem, px: Float, py: Float, parentView: View) {
        val base = min(parentView.width, parentView.height).toFloat()
        if (base <= 0f) return
        // 拉出来的角也参与吸附：触点靠近参考线时先吸过去，尺寸随之对齐
        val overlay = parentView as? CustomKeyOverlay
        val centerX = it.cx * parentView.width
        val centerY = it.cy * parentView.height
        val maxSide = if (it.isJoystick) 0.9f else 0.7f
        // 吸附会改变尺寸：落到可缩放的区间之外就放弃吸附，免得参考线亮着、尺寸却没跟上
        fun snapEdge(value: Float, center: Float, lines: List<Float>): Float? {
            val line = snapPoint(value, lines) ?: return null
            val size = abs(line - center) * 2f / base
            return if (size < MIN_SIZE || size > maxSide) null else line
        }
        val snapX = if (overlay != null) snapEdge(px, centerX, guideCandidates(it.id, vertical = true)) else null
        val snapY = if (overlay != null) snapEdge(py, centerY, guideCandidates(it.id, vertical = false)) else null
        overlay?.showGuides(snapX, snapY)
        val edgeX = snapX ?: px
        val edgeY = snapY ?: py
        val distX = abs(edgeX - centerX) * 2f / base
        val distY = abs(edgeY - centerY) * 2f / base
        // 等宽高的按键取两轴里拉得较远的那个：手柄常贴着屏幕边，手指只能沿一个轴拉
        val uniform = it.shape != SHAPE_ROUND_RECT || it.isJoystick
        var nw = (if (uniform) max(distX, distY) else distX).coerceIn(MIN_SIZE, maxSide)
        var nh = (if (uniform) max(distX, distY) else distY).coerceIn(MIN_SIZE, maxSide)
        // 尺寸变了以后把中心点收回边界内，避免按键被拖出屏幕（中心点先换成像素再钳制，最后除回比例）
        val cx = clampCenter(it.cx * parentView.width, nw * base / 2f, parentView.width.toFloat()) / parentView.width
        val cy = clampCenter(it.cy * parentView.height, nh * base / 2f, parentView.height.toFloat()) / parentView.height
        val updated = it.copy(w = nw, h = nh, cx = cx, cy = cy).normalizedShape()
        if (updated != it) {
            item = updated
            applyBounds()
            listener?.onItemChanged(updated)
        }
    }

    /** 中心点限制在 [half, extent - half]；按键比容器还大时退回居中（coerceIn 遇到倒置区间会抛异常） */
    private fun clampCenter(value: Float, half: Float, extent: Float): Float =
        if (half * 2f >= extent) extent / 2f else value.coerceIn(half, extent - half)

    /** 命中判定：判定区与手柄圆的实际大小一致（半径 [handleRadius]），不做额外放大，
     *  否则贴着角拖动时会被误判成缩放/删除 */
    private fun near(x: Float, y: Float, cx: Float, cy: Float): Boolean =
        hypot(x - cx, y - cy) <= handleRadius

    // ===================== 布局参考线 =====================

    /** 吸附阈值（约 6dp）：够近才贴线，避免影响精细摆放 */
    private val snapThreshold = 6f * resources.displayMetrics.density

    /**
     * 候选对齐线（像素）：画布的三分线与中线 + 其它按键的左/中/右（或上/中/下）边。
     * @param vertical true 取竖直参考线（比较 x），false 取水平参考线（比较 y）
     */
    private fun guideCandidates(excludeId: String, vertical: Boolean): List<Float> {
        val overlay = parent as? CustomKeyOverlay ?: return emptyList()
        val extent = (if (vertical) overlay.width else overlay.height).toFloat()
        val base = min(overlay.width, overlay.height).toFloat()
        if (extent <= 0f || base <= 0f) return emptyList()
        val lines = mutableListOf(extent / 3f, extent * 2f / 3f, extent / 2f)
        overlay.items.forEach { other ->
            if (other.id == excludeId) return@forEach
            val center = if (vertical) other.cx * overlay.width else other.cy * overlay.height
            val half = (if (vertical) other.w else other.h) * base / 2f
            lines += center - half
            lines += center
            lines += center + half
        }
        return lines
    }

    /**
     * 拖动时的吸附：按键的左/中/右（或上/中/下）任一处贴近候选线就整体平移过去。
     * @return (需要平移的像素量, 命中的参考线位置)；阈值外返回 null
     */
    private fun snapBoxCenter(center: Float, half: Float, lines: List<Float>): Pair<Float, Float>? {
        var bestLine = 0f
        var bestDelta = 0f
        var bestDistance = snapThreshold
        var found = false
        val points = floatArrayOf(center - half, center, center + half)
        points.forEach { point ->
            lines.forEach { line ->
                val distance = abs(line - point)
                if (distance <= bestDistance) {
                    bestDistance = distance
                    bestLine = line
                    bestDelta = line - point
                    found = true
                }
            }
        }
        return if (found) bestDelta to bestLine else null
    }

    /** 缩放时的吸附：把触点吸到最近的候选线，返回该线位置（阈值外 null） */
    private fun snapPoint(value: Float, lines: List<Float>): Float? {
        var bestLine: Float? = null
        var bestDistance = snapThreshold
        lines.forEach { line ->
            val distance = abs(line - value)
            if (distance <= bestDistance) {
                bestDistance = distance
                bestLine = line
            }
        }
        return bestLine
    }

    /** 覆盖层尺寸变化后调用（父容器 onSizeChanged 转发） */
    fun refreshBounds() = applyBounds()

    /**
     * 由覆盖层在 onLayout 里直接摆放（[View.layout]），不依赖自身的 LayoutParams 与测量流程。
     * 预览卡片这类容器里子项可能以 0×0 参与测量，只靠 [applyBounds] 会画不出来，这里兜底。
     */
    fun placeIn(parentWidth: Int, parentHeight: Int) {
        val it = item ?: return
        val base = min(parentWidth, parentHeight).toFloat()
        if (base <= 0f) return
        val pad = if (editMode) framePad else 0f
        val boxW = (it.w * base + pad * 2).toInt()
        val boxH = (it.h * base + pad * 2).toInt()
        val left = (it.cx * parentWidth - boxW / 2f).toInt()
        val top = (it.cy * parentHeight - boxH / 2f).toInt()
        if (left == this.left && top == this.top && boxW == width && boxH == height) return
        layout(left, top, left + boxW, top + boxH)
    }

    companion object {
        private const val INVALID_POINTER = -1
        private const val GESTURE_NONE = 0
        private const val GESTURE_DRAG = 1
        private const val GESTURE_RESIZE = 2

        /** 摇杆死区与方向触发阈值（归一化幅度） */
        private const val DEAD_ZONE = 0.12f

        /** 摇杆帽直径占底座短边的比例，行程圈半径 = 0.56 × 底座半径 */
        private const val JOY_CAP = 0.44f

        /** 按下/推杆时的浅色描边：同 bg_modeck_button 的 pressed 描边 #DDE3E9 */
        private const val RIM_LIGHT = 0xFFDDE3E9.toInt()

        /** 四向标记的绘制顺序（顺时针，和 [SECTOR_DIRS] 的扇区下标对齐） */
        private val DIR_ORDER = arrayOf(
            CustomKeyDirection.UP,
            CustomKeyDirection.RIGHT,
            CustomKeyDirection.DOWN,
            CustomKeyDirection.LEFT,
        )

        /** 出键的最小拉伸幅度（占半径比例），松键阈值更低形成迟滞 */
        private const val DIR_ENTER_MAG = 0.32f
        private const val DIR_EXIT_MAG = 0.22f

        /** 扇区交界迟滞角（度）：越过交界超过该角度才切换方向，避免交界抖动 */
        private const val DIR_HYSTERESIS = 6f

        /** 八个扇区对应哪些方向：上 / 右上 / 右 / 右下 / 下 / 左下 / 左 / 左上；斜向扇区混合两侧 */
        private val SECTOR_DIRS = arrayOf(
            setOf(CustomKeyDirection.UP),
            setOf(CustomKeyDirection.UP, CustomKeyDirection.RIGHT),
            setOf(CustomKeyDirection.RIGHT),
            setOf(CustomKeyDirection.DOWN, CustomKeyDirection.RIGHT),
            setOf(CustomKeyDirection.DOWN),
            setOf(CustomKeyDirection.DOWN, CustomKeyDirection.LEFT),
            setOf(CustomKeyDirection.LEFT),
            setOf(CustomKeyDirection.UP, CustomKeyDirection.LEFT),
        )

        private const val MIN_SIZE = 0.05f
    }
}
