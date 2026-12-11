package com.samable.ccw_mobile.ui.article

import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Matrix
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.animation.DecelerateInterpolator
import androidx.appcompat.widget.AppCompatImageView
import kotlin.math.hypot
import kotlin.math.min

/**
 * 可缩放 / 拖动的大图视图。
 *
 * 交互约定（对齐主流看图软件）：
 * - 双指捏合缩放，缩放锚点始终是双指焦点下的图像内容；缩到小于适应比例时松手自动回弹；
 * - 双击在「适应屏幕」与「放大 2.5 倍」之间切换，带 220ms 缓动，不再瞬移；
 * - 放大后单指自由平移，边界钳制在图片范围内；
 * - 未放大时单指任意方向拖动 → 图片跟手移动、缩小、淡出，松手超过阈值或快速轻扫沿方向飞出，
 *   通过 [onDismissProgress] 让调用方同步淡出工具条；
 * - 单击（非双击）通过 [onSingleTap] 回调，供调用方切换工具条显隐。
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : AppCompatImageView(context, attrs) {

    /** 关闭进度 0..1：拖拽与飞出过程中同步推进，调用方据此淡出工具条（背景保持纯黑，不透出下层同图） */
    var onDismissProgress: ((Float) -> Unit)? = null

    /** 松手判定为关闭时回调一次 */
    var onDismiss: (() -> Unit)? = null

    /** 单击（双击不触发）回调 */
    var onSingleTap: (() -> Unit)? = null

    /** 是否允许「未放大时单指拖动跟手关闭」；关闭后未放大拖动不做任何响应 */
    var dragToDismissEnabled: Boolean = true

    private val matrixValue = Matrix()
    private val density = resources.displayMetrics.density

    /** 适应屏幕时的缩放比例（图片像素 → 视图像素） */
    private var baseScale = 1f

    /** 相对「适应屏幕」的放大倍数，1f 表示整图刚好显示完整 */
    private var zoom = 1f
    private var offsetX = 0f
    private var offsetY = 0f

    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private var dismissDragging = false

    /** 本次手势是否允许触发下滑关闭：双指缩放结束后的余留手指只平移，避免误关 */
    private var dismissAllowed = true

    /** 双击缩放动画进行中：此时抬起手指不能打断动画，也不能把手抖当成平移 */
    private var doubleTapInProgress = false
    private var animator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null

    /** 触发关闭所需的拖拽距离（屏幕高度的 55%，至少 320dp） */
    private val dismissDistance: Float
        get() = (height * 0.55f).coerceAtLeast(320f * density)

    /** 松手即判定关闭的拖拽距离 */
    private val dismissThreshold: Float
        get() = (height * 0.1f).coerceIn(80f * density, 160f * density)

    /** 快速轻扫判定为关闭的速度（像素/秒） */
    private val flingThreshold: Float
        get() = 1100f * density

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (drawable == null) return false
            cancelAnimator()
            val target = (zoom * detector.scaleFactor).coerceIn(MIN_ZOOM, maxZoom())
            if (target == zoom) return true
            val ratio = target / zoom
            // 增量缩放：焦点下的图像内容保持不动
            offsetX = detector.focusX - (detector.focusX - offsetX) * ratio
            offsetY = detector.focusY - (detector.focusY - offsetY) * ratio
            zoom = target
            if (zoom >= 1f) clampPan()
            applyMatrix()
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            if (zoom < 1f) animateToFit() else clampToBounds()
        }
    })

    private val tapDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            performClick()
            onSingleTap?.invoke()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (dismissDragging) return true
            doubleTapInProgress = true
            val target = if (zoom > 1.01f) 1f else min(DOUBLE_TAP_ZOOM, maxZoom())
            animateZoomTo(target, e.x, e.y)
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
        isClickable = true
        // 双击缩放自己做，关闭 ScaleGestureDetector 的「双击后单指拉伸」模式：
        // 否则点按后紧接着的垂直滑动会被误判成缩放，抢走下滑关闭手势
        scaleDetector.setQuickScaleEnabled(false)
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        post { fitImageToViewport() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fitImageToViewport()
    }

    override fun onDetachedFromWindow() {
        cancelAnimator()
        velocityTracker?.recycle()
        velocityTracker = null
        super.onDetachedFromWindow()
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** 图片按原始比例完整显示在可视区内 */
    private fun fitImageToViewport() {
        val drawable = drawable ?: return
        if (width <= 0 || height <= 0 || drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return

        baseScale = minOf(
            width.toFloat() / drawable.intrinsicWidth,
            height.toFloat() / drawable.intrinsicHeight
        )
        zoom = 1f
        offsetX = (width - drawable.intrinsicWidth * baseScale) / 2f
        offsetY = (height - drawable.intrinsicHeight * baseScale) / 2f
        resetDragTransform()
        applyMatrix()
    }

    private fun applyMatrix() {
        val scale = baseScale * zoom
        matrixValue.reset()
        matrixValue.setScale(scale, scale)
        matrixValue.postTranslate(offsetX, offsetY)
        imageMatrix = matrixValue
    }

    /** 平移钳制：图片比视口大时边缘不露空隙，比视口小时居中 */
    private fun clampPan() {
        val (x, y) = clampOffsetFor(baseScale * zoom, offsetX, offsetY)
        offsetX = x
        offsetY = y
    }

    private fun clampToBounds() {
        clampPan()
        applyMatrix()
    }

    private fun clampOffsetFor(scale: Float, x: Float, y: Float): Pair<Float, Float> {
        val drawable = drawable ?: return x to y
        if (drawable.intrinsicWidth <= 0 || drawable.intrinsicHeight <= 0) return x to y
        val scaledWidth = drawable.intrinsicWidth * scale
        val scaledHeight = drawable.intrinsicHeight * scale
        val clampedX = if (scaledWidth <= width) {
            (width - scaledWidth) / 2f
        } else {
            x.coerceIn(width - scaledWidth, 0f)
        }
        val clampedY = if (scaledHeight <= height) {
            (height - scaledHeight) / 2f
        } else {
            y.coerceIn(height - scaledHeight, 0f)
        }
        return clampedX to clampedY
    }

    /** 缩放上限：按「原图 3 倍像素」折算，避免小图被放大成一团马赛克，同时又够看清大图细节 */
    private fun maxZoom(): Float {
        if (baseScale <= 0f) return MAX_ZOOM
        return (3f / baseScale).coerceIn(2.5f, 6f)
    }

    private fun resetDragTransform() {
        translationX = 0f
        translationY = 0f
        scaleX = 1f
        scaleY = 1f
        alpha = 1f
    }

    private fun cancelAnimator() {
        animator?.cancel()
        animator = null
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)

        scaleDetector.onTouchEvent(event)
        trackVelocity(event)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimator()
                // 新手势从原位开始：清掉上次动画遗留的位移/缩放/透明度
                resetDragTransform()
                onDismissProgress?.invoke(0f)
                lastX = event.x
                lastY = event.y
                dragging = true
                dismissDragging = false
                dismissAllowed = true
                doubleTapInProgress = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                dragging = false
                dismissAllowed = false
                doubleTapInProgress = false
                if (dismissDragging) {
                    // 拖拽关闭中落下第二根手指：先平滑弹回，避免停在半移出状态再叠加缩放
                    dismissDragging = false
                    animateRecover()
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // 回到单指时把基准点重置到剩余手指上（event.x/y 指向的是刚抬起的那根手指）
                val upIndex = event.actionIndex
                for (i in 0 until event.pointerCount) {
                    if (i != upIndex) {
                        lastX = event.getX(i)
                        lastY = event.getY(i)
                        break
                    }
                }
                // 捏合后余留的手指继续跟随平移，但本次手势不再触发关闭
                dragging = true
                dismissAllowed = false
            }

            MotionEvent.ACTION_MOVE -> if (!scaleDetector.isInProgress && !doubleTapInProgress &&
                event.pointerCount == 1 && dragging
            ) {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (zoom > 1.001f) {
                    offsetX += dx
                    offsetY += dy
                    clampPan()
                    applyMatrix()
                } else if (dismissAllowed && dragToDismissEnabled) {
                    startDismissDrag(dx, dy)
                }
                lastX = event.x
                lastY = event.y
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                dragging = false
                finishGesture(cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }

        // 手势检测放在状态处理之后：双击在第二次 DOWN 时就会回调并启动缩放动画，
        // 若先检测，随后的 ACTION_DOWN 状态重置会把刚启动的动画立刻取消
        tapDetector.onTouchEvent(event)
        return true
    }

    private fun trackVelocity(event: MotionEvent) {
        if (velocityTracker == null) velocityTracker = VelocityTracker.obtain()
        velocityTracker?.addMovement(event)
    }

    /** 未放大时的拖拽关闭：图片跟手、缩小、淡出；背景保持纯黑，避免下层同图产生双影 */
    private fun startDismissDrag(dx: Float, dy: Float) {
        dismissDragging = true
        translationX += dx
        translationY += dy
        val progress = (dragDistance() / dismissDistance).coerceIn(0f, 1f)
        val scale = 1f - DISMISS_SHRINK * progress
        scaleX = scale
        scaleY = scale
        alpha = 1f - DISMISS_FADE * progress
        onDismissProgress?.invoke(progress)
    }

    private fun finishGesture(cancelled: Boolean) {
        // 双击缩放动画期间抬手：让动画自然跑完，不按拖拽/回弹处理
        if (doubleTapInProgress) {
            doubleTapInProgress = false
            if (cancelled) cancelAnimator()
            velocityTracker?.recycle()
            velocityTracker = null
            return
        }
        cancelAnimator()
        velocityTracker?.computeCurrentVelocity(1000)
        val vx = velocityTracker?.xVelocity ?: 0f
        val vy = velocityTracker?.yVelocity ?: 0f
        velocityTracker?.recycle()
        velocityTracker = null

        if (!dismissDragging) {
            if (zoom > 1.001f) clampToBounds()
            return
        }
        dismissDragging = false

        val distance = dragDistance()
        val speed = hypot(vx, vy)
        val shouldDismiss = !cancelled && distance > 2f &&
            (distance > dismissThreshold || speed > flingThreshold)

        if (shouldDismiss) {
            animateDismiss(translationX / distance, translationY / distance)
        } else {
            animateRecover()
        }
    }

    /** 当前跟手位移的直线距离 */
    private fun dragDistance(): Float = hypot(translationX, translationY)

    /** 双击 / 回弹共用：以焦点为锚点缩放到目标倍率 */
    private fun animateZoomTo(targetZoom: Float, focusX: Float, focusY: Float) {
        if (width <= 0 || height <= 0) return
        val endZoom = targetZoom.coerceIn(1f, maxZoom())
        val startScale = baseScale * zoom
        val endScale = baseScale * endZoom
        val imageX = if (startScale > 0f) (focusX - offsetX) / startScale else 0f
        val imageY = if (startScale > 0f) (focusY - offsetY) / startScale else 0f
        val (endX, endY) = clampOffsetFor(endScale, focusX - imageX * endScale, focusY - imageY * endScale)
        animateTransform(endZoom, endX, endY, 220)
    }

    /** 缩到小于适应比例后松手：回弹到整图居中 */
    private fun animateToFit() {
        val (endX, endY) = clampOffsetFor(baseScale, 0f, 0f)
        animateTransform(1f, endX, endY, 200)
    }

    private fun animateTransform(targetZoom: Float, targetX: Float, targetY: Float, duration: Long) {
        val startZoom = zoom
        val startX = offsetX
        val startY = offsetY
        if (startZoom == targetZoom && startX == targetX && startY == targetY) return
        cancelAnimator()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                zoom = startZoom + (targetZoom - startZoom) * t
                offsetX = startX + (targetX - startX) * t
                offsetY = startY + (targetY - startY) * t
                applyMatrix()
            }
            start()
        }
    }

    /** 图片沿拖拽方向缩小、淡出并飞出屏幕，结束后回调关闭 */
    private fun animateDismiss(dirX: Float, dirY: Float) {
        cancelAnimator()
        val fromX = translationX
        val fromY = translationY
        val fromAlpha = alpha
        // 飞出距离取屏幕对角线，保证任意方向都能完全离开屏幕
        val flyDistance = hypot(width.toFloat(), height.toFloat())
        val targetX = fromX + dirX * flyDistance
        val targetY = fromY + dirY * flyDistance
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                translationX = fromX + (targetX - fromX) * t
                translationY = fromY + (targetY - fromY) * t
                val progress = (dragDistance() / dismissDistance).coerceIn(0f, 1f)
                val scale = 1f - DISMISS_SHRINK * progress
                scaleX = scale
                scaleY = scale
                // 图片同步淡出，避免与透出的下层同图形成两份图片
                alpha = fromAlpha * (1f - t)
                onDismissProgress?.invoke(t)
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) onDismiss?.invoke()
                }
            })
            start()
        }
    }

    /** 未达到关闭阈值：弹回原位并恢复大小与不透明度 */
    private fun animateRecover() {
        cancelAnimator()
        // 从「已开始淡出」的状态恢复时，工具条也要一起回到可见
        onDismissProgress?.invoke(0f)
        val fromX = translationX
        val fromY = translationY
        val fromScale = scaleX
        val fromAlpha = alpha
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 200
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                translationX = fromX * (1f - t)
                translationY = fromY * (1f - t)
                val scale = fromScale + (1f - fromScale) * t
                scaleX = scale
                scaleY = scale
                alpha = fromAlpha + (1f - fromAlpha) * t
            }
            start()
        }
    }

    private companion object {
        const val MIN_ZOOM = 0.6f
        const val MAX_ZOOM = 4f
        const val DOUBLE_TAP_ZOOM = 2.5f

        /** 拖到最远时缩到 0.8 倍 */
        const val DISMISS_SHRINK = 0.2f

        /** 拖到最远时透明度降到 0.3 */
        const val DISMISS_FADE = 0.7f
    }
}
