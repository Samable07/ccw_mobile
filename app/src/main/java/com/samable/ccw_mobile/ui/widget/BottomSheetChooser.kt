package com.samable.ccw_mobile.ui.widget

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.OneShotPreDrawListener
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.addCallback
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.ThemeManager

/**
 * OS 风格底部选择弹窗：面板贴屏幕底部，显现时自底部向上滑入、遮罩同步淡入，
 * 选项纵向排列，当前选中项行尾带强调色对勾；关闭时反向滑出。点遮罩或返回键收起。
 *
 * 不单独开 Dialog 窗口，直接画在宿主页面的窗口里：系统「虚拟机」、分屏、小窗等模式下，
 * 独立弹窗窗口的位置/尺寸会与页面可见区域对不上（面板落到下面看不见）；
 * 与页面同属一个窗口则始终贴着页面底边。
 *
 * 与项目其余弹窗一样自绘（不用 Material 组件）：配色全部走语义色，日/夜间自动适配。
 * [context] 需为 Activity。
 */
object BottomSheetChooser {

    private const val ENTER_MILLIS = 300L
    private const val EXIT_MILLIS = 280L

    /**
     * 弹出底部选择弹窗。
     * @param checkedIndex 当前选中项下标，无选中（纯动作列表，如「更换图片/清除封面」）传 -1
     * @param immersive 已无作用：弹窗与宿主同窗口，宿主隐藏的系统栏不会冒出来（保留参数兼容调用方）
     * @param onPick 点击某项回调，回调后弹窗自动收起
     */
    @Suppress("UNUSED_PARAMETER")
    fun show(
        context: Context,
        title: CharSequence?,
        labels: List<CharSequence>,
        checkedIndex: Int = -1,
        immersive: Boolean = false,
        onPick: (Int) -> Unit
    ) {
        val activity = context.findActivity() ?: return
        val density = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        // 根布局：铺满宿主窗口 = 遮罩 + 底部面板
        val scrim = View(context).apply {
            background = GradientDrawable().apply {
                setColor(ContextCompat.getColor(context, R.color.dialog_scrim))
            }
        }
        val root = FrameLayout(context)
        root.addView(
            scrim,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                // 仅上两角圆角，下两角贴屏幕底边
                cornerRadii = floatArrayOf(
                    dp(22).toFloat(), dp(22).toFloat(),
                    dp(22).toFloat(), dp(22).toFloat(),
                    0f, 0f, 0f, 0f
                )
                setColor(ContextCompat.getColor(context, R.color.surface))
            }
            // 底部按导航栏高度避让（宿主窗口延伸到导航条区域时才有值）
            ViewCompat.setOnApplyWindowInsetsListener(this) { v, insets ->
                val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
                v.setPadding(0, 0, 0, dp(12) + bars.bottom)
                insets
            }
        }
        root.addView(
            sheet,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        )

        // 同一页面上一个弹窗还没收完就又弹新的：直接移除旧的，避免叠两层
        previousRemovers[activity]?.invoke()

        val decor = activity.window.decorView as ViewGroup
        var backCallback: OnBackPressedCallback? = null
        var wasClipToPadding = decor.clipToPadding
        /** 从宿主窗口移除弹窗视图，并还原宿主 decor 的裁剪设置 */
        lateinit var remove: () -> Unit

        var closing = false
        fun animateOut(after: () -> Unit) {
            if (closing) return
            closing = true
            // 出场：面板滑出 + 遮罩淡出，动画播完才移除视图并执行后续动作
            backCallback?.isEnabled = false
            scrim.animate().alpha(0f).setDuration(EXIT_MILLIS).start()
            sheet.animate()
                .translationY(sheet.height.toFloat())
                .setDuration(EXIT_MILLIS)
                .setInterpolator(AccelerateInterpolator(1.0f))
                .withEndAction {
                    remove()
                    after()
                }
                .start()
        }
        fun close() = animateOut { }
        // 点遮罩收起；返回键由宿主的返回分发器接管（弹窗已不是独立窗口，收不到窗口按键）
        scrim.setOnClickListener { close() }

        remove = {
            if (previousRemovers[activity] === remove) previousRemovers.remove(activity)
            if (root.parent === decor) {
                decor.removeView(root)
                backCallback?.remove()
                decor.clipToPadding = wasClipToPadding
            }
        }

        // 顶部小横条把手（OS 弹层的视觉标识）
        val grabber = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor(ContextCompat.getColor(context, R.color.overlay_stroke))
            }
        }
        sheet.addView(
            grabber,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10)
                bottomMargin = dp(4)
            }
        )

        val titleView = TextView(context).apply {
            text = title
            gravity = Gravity.CENTER
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.text_primary))
            setPadding(dp(20), dp(12), dp(20), dp(6))
        }
        sheet.addView(titleView)

        val listWrap = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { index, label ->
            val selected = index == checkedIndex
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(54)
                setPadding(dp(20), 0, dp(20), 0)
                if (selected) {
                    // 选中项：强调色填充的圆角条（文字/对勾白色保证可读）
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12).toFloat()
                        setColor(ThemeManager.accentColor(context))
                    }
                }
                setOnClickListener {
                    // 先播收起动画再执行动作：动作可能重建页面（如切换配色/语言），
                    // 若立即执行，弹窗会随页面销毁而瞬间消失，动画来不及播放
                    animateOut { onPick(index) }
                }
            }
            row.addView(TextView(context).apply {
                text = label
                textSize = 16f
                setTextColor(
                    if (selected) ContextCompat.getColor(context, R.color.white)
                    else ContextCompat.getColor(context, R.color.text_primary)
                )
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            listWrap.addView(
                row,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    // 选中项四周留 8dp 间隙，与相邻选项和面板边缘分开
                    if (selected) {
                        marginStart = dp(8)
                        topMargin = dp(8)
                        marginEnd = dp(8)
                        bottomMargin = dp(8)
                    }
                }
            )
        }
        val listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = false
            addView(
                listWrap,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
        }
        sheet.addView(listScroll)

        // 选项过多时限制面板不超过宿主窗口高度的 72%，列表部分滚动
        val hostHeight = decor.height.takeIf { it > 0 }
            ?: context.resources.displayMetrics.heightPixels
        val maxHeight = (hostHeight * 0.72f).toInt() - dp(36)
        val widthSpec = View.MeasureSpec.makeMeasureSpec(
            decor.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels,
            View.MeasureSpec.EXACTLY
        )
        sheet.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (sheet.measuredHeight > maxHeight) {
            val listHeight = listScroll.measuredHeight - (sheet.measuredHeight - maxHeight)
            listScroll.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                listHeight.coerceAtLeast(dp(120))
            )
        }

        // 贴到 decor（窗口根视图）上而不是内容容器：内容容器带状态栏避让 padding，遮罩盖不到状态栏。
        // decor 自身若为系统栏留了 padding，用负边距把弹窗顶回窗口四边，并放开裁剪让遮罩铺满。
        wasClipToPadding = decor.clipToPadding
        decor.clipToPadding = false
        decor.addView(
            root,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            ).apply {
                leftMargin = -decor.paddingLeft
                topMargin = -decor.paddingTop
                rightMargin = -decor.paddingRight
                bottomMargin = -decor.paddingBottom
            }
        )
        backCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = close()
        }.also { callback ->
            (activity as? androidx.activity.ComponentActivity)
                ?.onBackPressedDispatcher?.addCallback(activity, callback)
        }
        previousRemovers[activity] = remove
        ViewCompat.requestApplyInsets(sheet)

        // 入场：遮罩淡入；面板在首帧绘制前先摆到自身高度之外再滑入，避免闪现最终位置
        scrim.alpha = 0f
        scrim.animate().alpha(1f).setDuration(ENTER_MILLIS * 2 / 3).start()
        OneShotPreDrawListener.add(sheet) {
            sheet.translationY = sheet.height.toFloat()
            sheet.animate()
                .translationY(0f)
                .setDuration(ENTER_MILLIS)
                .setInterpolator(DecelerateInterpolator(1.6f))
                .start()
        }
    }

    /** 每个宿主 Activity 当前挂着的弹窗及其移除动作 */
    private val previousRemovers = java.util.WeakHashMap<Activity, () -> Unit>()

    /** 从（可能被包装过的）Context 里找到宿主 Activity */
    private fun Context.findActivity(): Activity? {
        var ctx: Context? = this
        while (ctx is ContextWrapper) {
            if (ctx is Activity) return ctx
            ctx = ctx.baseContext
        }
        return null
    }
}
