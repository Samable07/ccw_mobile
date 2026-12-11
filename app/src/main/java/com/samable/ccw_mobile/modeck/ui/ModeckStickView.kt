package com.samable.ccw_mobile.modeck.ui

import android.content.Context
import android.graphics.Outline
import android.util.AttributeSet
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView
import com.samable.ccw_mobile.R
import kotlin.math.hypot

/**
 * 摇杆控件：底座 + 可平移摇杆帽。
 * 触摸输出归一化向量（Y 轴向上为正），含 8% 死区，幅度 clamp 到 1。
 * 单指跟踪：激活期间忽略其它按下的手指，避免误触重置跟踪。
 */
class ModeckStickView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    interface OnStickListener {
        /** @param pointerId 触点 id，作 controller 的 ownerId */
        fun onMove(pointerId: Int, x: Float, y: Float)

        /** @param pointerId 抬起/取消的触点 id */
        fun onRelease(pointerId: Int)
    }

    // 注意：base/knob 必须先于 label 声明——属性初始化按声明顺序执行，
    // label 的默认值 "" 会走 setter 触碰 knob
    private val base = View(context)
    private val knob = TextView(context)
    private var activePointerId = -1
    private val deadZone = 0.08f

    var listener: OnStickListener? = null

    var label: CharSequence = ""
        set(value) {
            field = value
            knob.text = value
        }

    init {
        base.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        base.setBackgroundResource(R.drawable.bg_modeck_stick_base)
        addView(base)

        // 摇杆帽 56dp：在 124dp 底座内留出约 34dp 单侧行程，兼顾可动范围与拇指触感
        val knobSize = (56 * resources.displayMetrics.density).toInt()
        knob.layoutParams = LayoutParams(knobSize, knobSize, Gravity.CENTER)
        knob.setBackgroundResource(R.drawable.bg_modeck_stick)
        knob.gravity = Gravity.CENTER
        knob.textSize = 10f
        knob.setTextColor(context.getColor(R.color.text_on_media))
        // 圆形轮廓 + 投影：帽子浮在凹座上的立体感（背景是 layer-list，轮廓需手动指定椭圆）
        knob.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setOval(0, 0, view.width.coerceAtLeast(1), view.height.coerceAtLeast(1))
            }
        }
        knob.elevation = 5 * resources.displayMetrics.density
        addView(knob)

        isClickable = true
        isFocusable = true
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        centerKnob()
    }

    private fun centerKnob() {
        knob.translationX = 0f
        knob.translationY = 0f
    }

    private fun maxOffset(): Float =
        (width - knob.layoutParams.width).coerceAtLeast(0) / 2f

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (activePointerId != -1) return true
                activePointerId = event.getPointerId(0)
                update(event)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val index = event.findPointerIndex(activePointerId)
                if (index >= 0) update(event, index)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val id = activePointerId
                activePointerId = -1
                centerKnob()
                if (id >= 0) listener?.onRelease(id)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun update(event: MotionEvent, index: Int = 0) {
        if (width == 0 || height == 0) return
        val cx = width / 2f
        val cy = height / 2f
        val radius = minOf(width, height) / 2f
        val dx = (event.getX(index) - cx) / radius
        val dy = (cy - event.getY(index)) / radius // Y 轴翻转：向上推为正
        val mag = hypot(dx, dy)
        if (mag < deadZone) {
            centerKnob()
            listener?.onMove(activePointerId, 0f, 0f)
            return
        }
        val clamped = minOf(mag, 1f)
        val nx = dx / mag * clamped
        val ny = dy / mag * clamped
        val offset = maxOffset()
        knob.translationX = nx * offset
        knob.translationY = -ny * offset
        listener?.onMove(activePointerId, nx, ny)
    }
}
