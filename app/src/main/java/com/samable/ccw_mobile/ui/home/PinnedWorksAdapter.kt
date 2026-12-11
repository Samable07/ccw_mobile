package com.samable.ccw_mobile.ui.home

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.drawable.Drawable
import android.view.HapticFeedbackConstants
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.utils.PinnedWork
import com.samable.ccw_mobile.utils.ThemePlaceholder

/**
 * 首页 Pin 小栏的封面卡片列表。
 *
 * 卡片高度固定为普通作品卡片的一半（由 [R.layout.item_work_card] 实测高度折半推导），
 * 宽度按封面图片自身的宽高比推导，因此封面是「完整显示、不裁切」的原始比例，
 * 不会像固定宽度那样把 16:9 封面裁成更扁的形状。
 *
 * 尺寸推导不依赖 parent.width（adapter 可能早于 RecyclerView 首次布局被设置，
 * 此时父宽为 0 会导致卡片宽高为 0 而完全不显示），统一按屏幕宽度推算基准宽度。
 *
 * 长按任意封面进入「管理态」：[actionMode] 为 true 时**所有**卡片的右上角都会出现
 * 取消 Pin 按钮；再长按一次或点击任意卡片正文即退出。
 */
class PinnedWorksAdapter(
    private val onClick: (PinnedWork) -> Unit,
    private val onUnpin: (PinnedWork) -> Unit
) : RecyclerView.Adapter<PinnedWorksAdapter.ViewHolder>() {

    private var data: List<PinnedWork> = emptyList()

    /** 普通作品卡片的实测高度（基准宽度下测量一次后缓存） */
    private var normalCardHeight = 0

    /** 普通作品卡片宽度（按屏幕宽度推算，整个 adapter 只算一次） */
    private var baseCardWidth = 0

    /** 已解析出的封面宽高比（key = 作品 oid），避免 Holder 复用时卡片宽度反复跳变 */
    private val ratioCache = HashMap<String, Float>()

    /** 管理态：所有卡片右上角都显示「取消 Pin」按钮 */
    private var actionMode = false

    /** 首次出现时播放一次错落入场动画 */
    private var enterAnimationPlayed = false

    fun submit(list: List<PinnedWork>) {
        if (list == data) return
        val structureChanged = list.size != data.size || list.map { it.oid } != data.map { it.oid }
        data = list
        if (data.isEmpty()) actionMode = false
        if (structureChanged) {
            // 条目增减：整表刷新（按钮态在 bind 时按 actionMode 重新应用）
            notifyDataSetChanged()
        } else {
            // 仅封面/标题等元数据变化：不带结构变化的刷新
            notifyItemRangeChanged(0, data.size, PAYLOAD_META)
        }
    }

    /** 退出管理态（页面切走等场景由外部调用） */
    fun exitActionMode() {
        if (!actionMode) return
        actionMode = false
        notifyItemRangeChanged(0, itemCount, PAYLOAD_ACTION)
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: ImageView = view.findViewById(R.id.iv_pinned_cover)
        val unpin: ImageView = view.findViewById(R.id.btn_unpin)

        /** 管理态下左右摇摆的无限动画 */
        var wobble: ObjectAnimator? = null
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_pinned_work_card, parent, false)
        // 先按默认 16:9 占位，真实比例在图片加载完成后修正
        applySize(view, cardHeight(view.context), DEFAULT_RATIO)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = data[position]
        val context = holder.itemView.context
        val height = cardHeight(context)
        // Holder 复用：先复位可能残留的动画终态（退场动画后的透明/缩放）
        stopWobble(holder)
        holder.itemView.animate().cancel()
        holder.itemView.alpha = 1f
        holder.itemView.scaleX = 1f
        holder.itemView.scaleY = 1f
        holder.itemView.rotation = 0f
        holder.itemView.translationY = 0f
        // Holder 会被复用，每项都重置尺寸；已解析过的比例直接用，未知时按 16:9 兜底
        applySize(holder.itemView, height, ratioCache[item.oid] ?: DEFAULT_RATIO)

        bindClick(holder, item)
        bindTouchFeedback(holder)
        bindActionState(holder, position, animate = false)
        playEnterAnimation(holder, position)

        Glide.with(context)
            .load(item.coverUrl)
            .placeholder(ThemePlaceholder.color(context, R.color.surface_raised))
            .error(ThemePlaceholder.color(context, R.color.surface_raised))
            .addListener(object : RequestListener<Drawable> {
                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    // 用封面真实宽高比修正卡片宽度，保证封面按原始比例完整显示
                    val w = resource.intrinsicWidth
                    val h = resource.intrinsicHeight
                    if (w > 0 && h > 0) {
                        val ratio = w.toFloat() / h
                        ratioCache[item.oid] = ratio
                        applySize(holder.itemView, height, ratio)
                    }
                    return false
                }

                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean
                ): Boolean = false
            })
            .into(holder.cover)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        // 元数据变化需要重新加载封面，直接走完整绑定
        if (payloads.isEmpty() || payloads.contains(PAYLOAD_META)) {
            onBindViewHolder(holder, position)
            return
        }
        if (payloads.contains(PAYLOAD_ACTION)) {
            bindActionState(holder, position, animate = true)
        }
    }

    /** 点击：管理态下先退出管理态，否则进入试玩页；长按：切换管理态 */
    private fun bindClick(holder: ViewHolder, item: PinnedWork) {
        holder.itemView.setOnClickListener {
            if (actionMode) {
                exitActionMode()
            } else {
                onClick(item)
            }
        }
        holder.itemView.setOnLongClickListener { view ->
            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            toggleActionMode()
            true
        }
    }

    /** 按下时轻微缩一下、抬起回弹，给封面卡片「可按」的触感 */
    private fun bindTouchFeedback(holder: ViewHolder) {
        holder.itemView.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> view.animate()
                    .scaleX(0.94f).scaleY(0.94f)
                    .setDuration(110L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.animate()
                    .scaleX(1f).scaleY(1f)
                    .setDuration(200L)
                    .setInterpolator(OvershootInterpolator(1.6f))
                    .start()
            }
            false
        }
    }

    /**
     * 应用管理态外观：按钮出现/收起 + 封面轻微压暗。
     *
     * [animate] 为 true 时按钮按位置错落入场（爆开回弹 + 旋转归位），
     * 否则直接落到终态（Holder 复用 / 首次绑定不应重播动画）。
     */
    private fun bindActionState(holder: ViewHolder, position: Int, animate: Boolean) {
        val button = holder.unpin
        val cover = holder.cover
        button.animate().cancel()
        cover.animate().cancel()
        button.setOnClickListener { unpinWithAnimation(holder) }

        if (actionMode) {
            startWobble(holder, position)
            cover.animate().alpha(ACTION_DIM_ALPHA).setDuration(180L).start()
            if (button.visibility == View.VISIBLE) {
                button.alpha = 1f
                button.scaleX = 1f
                button.scaleY = 1f
                button.rotation = 0f
                return
            }
            button.visibility = View.VISIBLE
            button.alpha = 0f
            button.scaleX = 0.3f
            button.scaleY = 0.3f
            button.rotation = -90f
            button.animate()
                .alpha(1f).scaleX(1f).scaleY(1f).rotation(0f)
                .setStartDelay(if (animate) position.coerceAtMost(6) * STAGGER_MS else 0L)
                .setDuration(260L)
                .setInterpolator(OvershootInterpolator(1.8f))
                .start()
        } else {
            stopWobble(holder)
            cover.animate().alpha(1f).setDuration(180L).start()
            if (button.visibility != View.VISIBLE) return
            button.animate()
                .alpha(0f).scaleX(0.4f).scaleY(0.4f).rotation(80f)
                .setDuration(140L)
                .setInterpolator(AccelerateInterpolator())
                .withEndAction {
                    if (!actionMode) {
                        button.visibility = View.GONE
                        button.rotation = 0f
                        button.alpha = 1f
                    }
                }
                .start()
        }
    }

    /** 管理态：卡片绕中心左右轻摆（±1.4°），按位置错开相位，像 iOS 编辑态 */
    private fun startWobble(holder: ViewHolder, position: Int) {
        if (holder.wobble?.isRunning == true) return
        holder.wobble?.cancel()
        holder.itemView.animate().cancel()
        val anim = ObjectAnimator.ofFloat(holder.itemView, View.ROTATION, -WOBBLE_DEGREE, WOBBLE_DEGREE)
        anim.duration = WOBBLE_HALF_CYCLE_MS
        // 错相位，避免整排卡片同步摆动显得机械
        anim.startDelay = (position % 4) * WOBBLE_STAGGER_MS
        anim.repeatMode = ObjectAnimator.REVERSE
        anim.repeatCount = ObjectAnimator.INFINITE
        anim.interpolator = LinearInterpolator()
        anim.start()
        holder.wobble = anim
    }

    /** 停摆并转回正向：已离开屏幕的卡片直接复位，可见的平滑回正 */
    private fun stopWobble(holder: ViewHolder) {
        val wasWobbling = holder.wobble != null
        holder.wobble?.cancel()
        holder.wobble = null
        val view = holder.itemView
        if (wasWobbling && view.isAttachedToWindow && view.rotation != 0f) {
            view.animate().rotation(0f).setDuration(120L)
                .setInterpolator(DecelerateInterpolator())
                .start()
        } else {
            view.rotation = 0f
        }
    }

    /** 取消 Pin 时，卡片先缩小淡出，动画结束再真正移除，避免生硬消失 */
    private fun unpinWithAnimation(holder: ViewHolder) {
        val pos = holder.bindingAdapterPosition
        if (pos == RecyclerView.NO_POSITION) return
        val target = data.getOrNull(pos) ?: return
        val view = holder.itemView
        view.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        // 退场前先停摆并回正，避免缩小的时候还歪着
        view.animate().cancel()
        holder.wobble?.cancel()
        holder.wobble = null
        view.rotation = 0f
        view.animate()
            .alpha(0f).scaleX(0.6f).scaleY(0.6f)
            .setDuration(180L)
            .setInterpolator(AccelerateInterpolator())
            .start()
        // 动画期间卡片仍挂在列表上，结束后再让宿主移除数据
        view.postDelayed({ onUnpin(target) }, UNPIN_REMOVE_DELAY_MS)
    }

    /** 小栏首次出现：卡片由下往上淡入，按位置错落 */
    private fun playEnterAnimation(holder: ViewHolder, position: Int) {
        if (enterAnimationPlayed) return
        enterAnimationPlayed = true
        val view = holder.itemView
        val from = dp(view.context, 10).toFloat()
        view.alpha = 0f
        view.translationY = from
        view.animate()
            .alpha(1f).translationY(0f)
            .setStartDelay(position.toLong() * STAGGER_MS)
            .setDuration(320L)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /** 切换管理态：进入时整个 Pin 栏的按钮依次弹入，退出时一起缩回 */
    private fun toggleActionMode() {
        actionMode = !actionMode
        notifyItemRangeChanged(0, itemCount, PAYLOAD_ACTION)
    }

    /** 当前是否处于长按展开的「管理态」 */
    val isInActionMode: Boolean
        get() = actionMode

    override fun getItemCount(): Int = data.size

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        holder.wobble?.cancel()
        holder.wobble = null
    }

    /** 按封面宽高比设置卡片尺寸：高度固定（普通卡片的一半），宽度随比例变化 */
    private fun applySize(view: View, height: Int, ratio: Float) {
        if (height <= 0) return
        val safeRatio = if (ratio.isFinite() && ratio > 0f) {
            ratio.coerceIn(MIN_RATIO, MAX_RATIO)
        } else {
            DEFAULT_RATIO
        }
        val width = (height * safeRatio).toInt().coerceAtLeast(dp(view.context, 60))
        val lp = view.layoutParams
        if (lp != null && lp.width == width && lp.height == height) return
        if (lp == null) {
            view.layoutParams = ViewGroup.LayoutParams(width, height)
        } else {
            lp.width = width
            lp.height = height
            view.layoutParams = lp
        }
    }

    /** 普通作品卡片宽度：屏幕宽度扣掉栏目卡片的左右留白（20dp 外边距 + 20dp 列表内边距），
     *  再按栏目卡片的 1.8 分栏，保证 Pin 卡片高度与栏目卡片高度成固定比例 */
    private fun baseCardWidth(context: Context): Int {
        if (baseCardWidth > 0) return baseCardWidth
        val available = context.resources.displayMetrics.widthPixels - dp(context, SECTION_HORIZONTAL_INSET_DP)
        baseCardWidth = (available / 1.8f - dp(context, 8)).toInt().coerceAtLeast(dp(context, 120))
        return baseCardWidth
    }

    /** Pin 卡片高度 = 普通作品卡片高度的一半 */
    private fun cardHeight(context: Context): Int {
        if (normalCardHeight <= 0) {
            val card = LayoutInflater.from(context).inflate(R.layout.item_work_card, null, false)
            val width = baseCardWidth(context)
            card.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            normalCardHeight = card.measuredHeight.takeIf { it > 0 } ?: dp(context, 150)
        }
        return (normalCardHeight / 2).coerceAtLeast(dp(context, 48))
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        /** 首页栏目卡片的左右留白之和：item_home_section 外边距 20dp×2 + 列表内边距 20dp×2 */
        const val SECTION_HORIZONTAL_INSET_DP = 80

        /** 封面比例未知时的兜底比例 */
        const val DEFAULT_RATIO = 16f / 9f

        /** 封面比例钳制范围：避免极端竖图/超宽图把卡片撑得过大或过小 */
        const val MIN_RATIO = 0.8f
        const val MAX_RATIO = 2.4f

        /** 管理态下封面压暗后的不透明度 */
        const val ACTION_DIM_ALPHA = 0.78f

        /** 管理态下左右摇摆的幅度（度） */
        const val WOBBLE_DEGREE = 1.6f

        /** 摇摆单程时长：来回一轮约 200ms */
        const val WOBBLE_HALF_CYCLE_MS = 100L

        /** 相邻卡片摇摆的相位错开间隔 */
        const val WOBBLE_STAGGER_MS = 55L

        /** 相邻卡片动画的错落间隔 */
        const val STAGGER_MS = 40L

        /** 取消 Pin 时卡片退场动画结束后再移除数据的延时 */
        const val UNPIN_REMOVE_DELAY_MS = 190L

        /** 局部刷新载荷：仅更新管理态按钮 */
        const val PAYLOAD_ACTION = "pinned_action"

        /** 局部刷新载荷：仅更新封面/标题等元数据 */
        const val PAYLOAD_META = "pinned_meta"
    }
}
