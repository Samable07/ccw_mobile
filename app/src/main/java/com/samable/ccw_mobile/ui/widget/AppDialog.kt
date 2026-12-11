package com.samable.ccw_mobile.ui.widget

import android.app.Dialog
import android.content.Context
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.DialogAppBinding
import kotlin.math.min

/**
 * 应用统一弹窗模板：替代 androidx AlertDialog / MaterialAlertDialogBuilder 的确认类弹窗。
 *
 * 视觉：居中白色圆角卡片（24dp）+ 加粗标题 + 次级说明 + 底部圆角按钮（56dp）。
 *  - 只给主按钮时是「单按钮提示」（如「知道了」）；
 *  - 同时给次按钮时是「双按钮确认」（左浅灰取消、右深色确认）。
 * 配色全部走语义色，日/夜间自动适配；半透明遮罩与系统变暗由本类自行接管。
 *
 * 与项目其他自绘弹层（BottomSheetChooser）一样不使用系统 AlertDialog：
 * 避免浅色模式下白底白字、以及原生弹窗首次弹出的卡顿。
 * [context] 需为 Activity。
 *
 * 用法：
 * ```
 * AppDialog.Builder(this)
 *     .title(R.string.article_delete_title)
 *     .message(getString(R.string.article_delete_message, title))
 *     .negative(R.string.cancel)
 *     .positive(R.string.article_delete) { delete() }
 *     .show()
 * ```
 */
class AppDialog private constructor(
    context: Context,
    private val config: Config
) : Dialog(context) {

    private data class Config(
        val title: CharSequence?,
        val message: CharSequence?,
        val positiveText: CharSequence,
        val onPositive: (() -> Unit)?,
        val negativeText: CharSequence?,
        val onNegative: (() -> Unit)?,
        val cancelable: Boolean,
        val autoDismissOnPositive: Boolean,
        val extraView: View?,
        /** 宿主页面隐藏了系统栏时置 true：弹窗期间同样不显示状态栏/导航条 */
        val immersive: Boolean
    )

    /** onCreate 里创建的根视图，show() 后据此在窗口层隐藏系统栏 */
    private var rootView: View? = null

    override fun show() {
        super.show()
        // 与 BottomSheetChooser 同样的问题：窗口默认比屏幕矮一截（避开系统栏），
        // 遮罩会少铺底部一条、卡片也跟着偏上；这里按宿主窗口像素尺寸强制铺满
        window?.fillScreenFrom(context)
        // 沉浸式页面（试玩、按键编辑）里弹窗不能把系统栏带回来；隐藏须在窗口附着之后设置
        if (config.immersive) rootView?.let { window?.hideSystemBarsInWindow(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = DialogAppBinding.inflate(layoutInflater)
        setContentView(binding.root)
        rootView = binding.root

        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        // 卡片宽度：屏宽减去两侧 20dp 留白，最大 400dp（平板/横屏不无限拉宽）
        val screenWidth = context.resources.displayMetrics.widthPixels
        val cardLp = binding.card.layoutParams as FrameLayout.LayoutParams
        cardLp.width = min(screenWidth - dp(20) * 2, dp(400))
        cardLp.gravity = Gravity.CENTER
        binding.card.layoutParams = cardLp

        binding.tvTitle.text = config.title
        binding.tvTitle.visibility = if (config.title.isNullOrEmpty()) View.GONE else View.VISIBLE
        binding.tvMessage.text = config.message
        binding.tvMessage.visibility = if (config.message.isNullOrEmpty()) View.GONE else View.VISIBLE

        // 可选扩展内容：容器保持 gone 时不占高度，调用方自行控制子 View 的显隐与间距
        config.extraView?.let {
            binding.flExtra.visibility = View.VISIBLE
            binding.flExtra.addView(it)
        }

        val hasNegative = config.negativeText != null
        binding.btnPositive.text = config.positiveText
        binding.btnNegative.visibility = if (hasNegative) View.VISIBLE else View.GONE
        if (hasNegative) binding.btnNegative.text = config.negativeText
        val positiveLp = binding.btnPositive.layoutParams as LinearLayout.LayoutParams
        positiveLp.marginStart = if (hasNegative) dp(12) else 0
        binding.btnPositive.layoutParams = positiveLp

        // 按钮语义与 AlertDialog 一致：点击后先关闭再回调（回调里常会 finish/startActivity）
        binding.btnPositive.setOnClickListener {
            if (config.autoDismissOnPositive) dismiss()
            config.onPositive?.invoke()
        }
        binding.btnNegative.setOnClickListener {
            dismiss()
            config.onNegative?.invoke()
        }

        // 点遮罩关闭；卡片设为 clickable 以吞掉落在卡片空白处的点击，避免误关
        binding.dialogRoot.setOnClickListener { if (config.cancelable) dismiss() }
        setCancelable(config.cancelable)
        setCanceledOnTouchOutside(false)

        window?.apply {
            // 全屏透明窗口，系统默认变暗与窗口动画关掉，遮罩由根布局自己绘制
            clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
            setWindowAnimations(0)
        }

        // 入场：遮罩淡入 + 卡片轻微放大，避免系统弹窗那种生硬的瞬间出现
        binding.dialogRoot.alpha = 0f
        binding.card.scaleX = 0.92f
        binding.card.scaleY = 0.92f
        binding.dialogRoot.animate().alpha(1f).setDuration(160L).start()
        binding.card.animate()
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(200L)
            .setInterpolator(DecelerateInterpolator(1.4f))
            .start()
    }

    /** 链式构造弹窗；所有文本既支持字符串资源 id，也支持已拼接好的 CharSequence */
    class Builder(private val context: Context) {
        private var title: CharSequence? = null
        private var message: CharSequence? = null
        private var positiveText: CharSequence = context.getString(R.string.dialog_ok)
        private var onPositive: (() -> Unit)? = null
        private var negativeText: CharSequence? = null
        private var onNegative: (() -> Unit)? = null
        private var cancelable: Boolean = true
        private var autoDismissOnPositive: Boolean = true
        private var extraView: View? = null
        private var immersive: Boolean = false

        fun title(text: CharSequence) = apply { title = text }
        fun title(resId: Int) = title(context.getString(resId))

        fun message(text: CharSequence) = apply { message = text }
        fun message(resId: Int) = message(context.getString(resId))

        fun positive(text: CharSequence, onClick: (() -> Unit)? = null) = apply {
            positiveText = text
            onPositive = onClick
        }

        fun positive(resId: Int, onClick: (() -> Unit)? = null) =
            positive(context.getString(resId), onClick)

        fun negative(text: CharSequence, onClick: (() -> Unit)? = null) = apply {
            negativeText = text
            onNegative = onClick
        }

        fun negative(resId: Int, onClick: (() -> Unit)? = null) =
            negative(context.getString(resId), onClick)

        /** 是否允许点遮罩或返回键关闭，默认 true */
        fun cancelable(value: Boolean) = apply { cancelable = value }

        /** 主按钮点击后是否自动关闭，默认 true；需要停留在弹窗内展示进度时置 false */
        fun autoDismissOnPositive(value: Boolean) = apply { autoDismissOnPositive = value }

        /** 正文与按钮之间的可选自定义内容（如下载进度），由调用方持有引用自行更新 */
        fun extraView(view: View?) = apply { extraView = view }

        /** 宿主页面隐藏了系统栏（试玩页、按键编辑页）时置 true，弹窗期间也不显示系统栏 */
        fun immersive(value: Boolean = true) = apply { immersive = value }

        fun build(): AppDialog = AppDialog(
            context,
            Config(
                title = title,
                message = message,
                positiveText = positiveText,
                onPositive = onPositive,
                negativeText = negativeText,
                onNegative = onNegative,
                cancelable = cancelable,
                autoDismissOnPositive = autoDismissOnPositive,
                extraView = extraView,
                immersive = immersive
            )
        )

        /** 构造并显示，返回实例供调用方后续主动 dismiss */
        fun show(): AppDialog = build().also { it.show() }
    }
}
