package com.samable.ccw_mobile.ui.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.samable.ccw_mobile.R
import kotlin.math.roundToInt

/**
 * 底部平滑渐变遮罩：把封面图柔和地「化」进页面背景色。
 *
 * 曲线刻意对齐「我的」页（fragment_profile）封面那套观感 —— 那里 150dp 盖 232dp 的封面，
 * 全程匀速变浓、一直吃到封面底边，眼睛找不到「渐变停住」的地方，所以看着顺：
 *  1. **近线性**：以线性为主，只掺 20% smoothstep 磨钝起手处（避免一条「起笔线」）。
 *     别用整段 smoothstep：中段斜率会被抬到 1.5 倍，反而更「冲」。
 *  2. **不留实色尾段**（[solidTailRatio] = 0）：渐变一直走到最底边，末端的纯色只是「刚好到 1」，
 *     不存在一段恒定不透明的带子 —— 那条带子的上沿就是最容易被看出来的接缝。
 *  3. **同色相**：透明端是「背景色 + alpha=0」，只变浓淡不变色相。
 *  4. **抗色带**：32 段采样 + dither，暗色模式的低对比长渐变不再分层。
 *
 * 颜色默认取 `R.color.background`（自动跟随日/夜间值），可用 [fadeColor] 覆盖。
 * 用法：在布局里替代 `View + android:background="@drawable/bg_gradient_fade"`；
 * 高度就是渐变长度，越长越柔（「我的」页 = 封面高度 ≈ 65%）。
 */
class SmoothFadeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }

    private var shader: LinearGradient? = null

    /** 渐变终色（不透明端），默认跟随主题背景色 */
    var fadeColor: Int = context.getColor(R.color.background)
        set(value) {
            if (field != value) {
                field = value
                rebuildShader()
                invalidate()
            }
        }

    /**
     * 底部实色占比：0（默认）表示渐变一直吃到最底边，和「我的」页封面同一套路 ——
     * 全程都在变，眼睛找不到「渐变停住」的那条边界；>0 则末段用纯色收尾。
     */
    var solidTailRatio: Float = 0f
        set(value) {
            field = value.coerceIn(0f, 0.9f)
            rebuildShader()
            invalidate()
        }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // 夜间模式在部分场景下不走 Activity 重建，这里主动跟一次背景色
        fadeColor = context.getColor(R.color.background)
    }

    private fun rebuildShader() {
        val h = height.toFloat()
        if (h <= 0f) {
            shader = null
            return
        }
        val positions = FloatArray(STEPS)
        val colors = IntArray(STEPS)
        val lastIndex = STEPS - 1

        // 透明度曲线：在 fadeEnd 之前完成 0 → 1 的过渡，之后保持不透明
        val fadeEnd = (1f - solidTailRatio).coerceAtLeast(0.05f)

        for (i in 0 until STEPS) {
            val t = i.toFloat() / lastIndex
            positions[i] = t

            val p = (t / fadeEnd).coerceIn(0f, 1f)
            // 以线性为主（和「我的」页观感一致：全程匀速变化，找不出停住的地方），
            // 只掺 20% 的 smoothstep 把起手那一下磨钝，避免进图处出现一条「起笔线」。
            // 注意别把 smoothstep 的比例调高：那会让中段斜率变大、过渡反而更「冲」。
            val smooth = p * p * (3f - 2f * p)
            val eased = SMOOTH_WEIGHT * smooth + (1f - SMOOTH_WEIGHT) * p

            colors[i] = ColorUtils.setAlphaComponent(fadeColor, (eased * 255f).roundToInt())
        }

        shader = LinearGradient(
            0f, 0f, 0f, h,
            colors, positions,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(canvas: Canvas) {
        val s = shader ?: return
        paint.shader = s
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    private companion object {
        /** 采样段数：32 段在肉眼阈值内已完全看不出分层，再多只增加绘制成本 */
        const val STEPS = 32

        /**
         * smoothstep 与线性的混合权重。以线性为主（0.2）——
         * 这正是「我的」页封面渐变的观感：匀速、没有停顿点；纯 smoothstep（1.0）
         * 会把中段斜率抬到 1.5 倍，反而更容易看出过渡的「冲」。
         */
        const val SMOOTH_WEIGHT = 0.2f
    }
}
