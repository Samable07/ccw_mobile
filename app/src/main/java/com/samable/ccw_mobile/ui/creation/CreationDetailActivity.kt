package com.samable.ccw_mobile.ui.creation

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Spanned
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.RatingBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.google.android.material.appbar.AppBarLayout
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityCreationDetailBinding
import com.samable.ccw_mobile.model.CodeProfiling
import com.samable.ccw_mobile.model.CodeProfilingResponse
import com.samable.ccw_mobile.model.Comment
import com.samable.ccw_mobile.model.CommentCreateResponse
import com.samable.ccw_mobile.model.Commenter
import com.samable.ccw_mobile.model.CommentPageResponse
import com.samable.ccw_mobile.model.CreationAttributeResponse
import com.samable.ccw_mobile.model.CreationDetail
import com.samable.ccw_mobile.model.CreationDetailResponse
import com.samable.ccw_mobile.model.CreationReleasePageResponse
import com.samable.ccw_mobile.model.CreationTeamMember
import com.samable.ccw_mobile.modeck.custom.CustomKeyStore
import com.samable.ccw_mobile.ui.comment.CommentAdapter
import com.samable.ccw_mobile.ui.customkeys.CustomKeyEditorActivity
import com.samable.ccw_mobile.ui.article.ImagePreviewActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.utils.CommentImageUploader
import com.samable.ccw_mobile.utils.ThemeManager
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.EmojiPanelHelper
import com.samable.ccw_mobile.utils.ExtensionReviewTag
import com.samable.ccw_mobile.utils.ExtensionRiskInfo
import com.samable.ccw_mobile.utils.ExtensionRiskManager
import com.samable.ccw_mobile.utils.CreationInteractionManager
import com.samable.ccw_mobile.utils.MarkdownRenderer
import com.samable.ccw_mobile.utils.PinPullController
import com.samable.ccw_mobile.utils.PinnedWorksManager
import com.samable.ccw_mobile.utils.PlaytimeManager
import com.samable.ccw_mobile.utils.ReplyInputBarHelper
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.ThemePlaceholder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 作品详情页
 * 数据：POST /creation/detail 拉取（标题/浏览量/更新日期/作者/点赞收藏/简介/操作说明等）
 * 封面：从跳转来源（作品卡片）通过 Intent extra 传入，避免重复请求
 */
class CreationDetailActivity : BaseActivity() {

    // 封面沉浸式布局，返回按钮的 insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var binding: ActivityCreationDetailBinding

    /** 评论输入栏的表情面板（setupCommentInput 中创建） */
    private var emojiPanel: EmojiPanelHelper? = null

    /** 「图片」按钮：相册选图后上传，把 ![](url) 作为文本插入评论内容 */
    private val pickCommentImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let { uploadCommentImage(it) }
        }

    /** 图片上传中：避免连点重复上传 */
    private var uploadingImage = false

    companion object {
        const val KEY_CREATION_OID = "creationOid"
        const val KEY_COVER_URL = "coverUrl"

        /** 投币长按时长：外环进度满即投 10 枚 */
        private const val DONATE_LONG_PRESS_MS = 1500L
    }

    private var creationOid: String? = null

    /** 当前展示的封面地址（跳转 extra 或详情数据），Pin 时一并保存到本机记录 */
    private var creationCoverUrl: String = ""

    // ===================== 下拉 Pin =====================
    /** 下拉 Pin 手势识别（页面在顶部时向下拖动） */
    private var pinPull: PinPullController? = null

    /** 本次手势是否已向子视图补发过 ACTION_CANCEL */
    private var pinCancelSent = false

    /** 指示器当前是否处于「已达阈值」高亮态 */
    private var pinReady = false

    /** 当前作品是否已被 Pin（本机记录） */
    private var pinned = false

    /** AppBar 当前滚动偏移（0 = 完全展开，即封面未被滚出） */
    private var appBarOffset = 0

    /** 封面是否已由跳转来源的 coverUrl extra 提供（未提供时用详情数据兜底加载） */
    private var coverFromExtra = false
    private var authorOid: String? = null

    /** 「使用的拓展」风险信息悬浮卡片 */
    private var extensionRiskPopup: PopupWindow? = null

    /** 拓展标签渲染批次号：丢弃旧批次的异步回调，避免重建后错乱 */
    private var extensionsRenderToken = 0

    private data class ExtensionChipItem(
        val index: Int,
        val chip: LinearLayout,
        var info: ExtensionRiskInfo? = null,
        var resolved: Boolean = false
    )

    // ===================== 点赞 / 收藏 / 投币 =====================
    private var liked = false
    private var favorited = false
    private var likeCount = 0
    private var favoriteCount = 0
    private var donateCount = 0
    private var likeBusy = false
    private var favoriteBusy = false
    private var donateBusy = false

    // 投币手势状态：按下中 / 已进入长按（进度环显示）/ 待触发长按 / 进度动画
    private var donatePressActive = false
    private var donateLongPressMode = false
    private var donateLongPressRunnable: Runnable? = null
    private var donateProgressAnimator: android.animation.ValueAnimator? = null

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    // ===================== 评论 =====================
    private lateinit var commentsAdapter: CommentAdapter
    private val commentsData = mutableListOf<Comment>()
    private var commentsPage = 1
    private var commentsHasMore = true
    private var commentsLoading = false
    private var commentsLoaded = false

    // ===================== 工程 =====================
    private var projectLoaded = false
    private var projectLoading = false
    private lateinit var versionsAdapter: VersionAdapter

    // ===================== 迭代分页 =====================
    private var versionsPage = 1
    private var versionsHasMore = true
    private var versionsLoading = false

    private val tabs: List<TextView> by lazy {
        listOf(binding.tabInfo, binding.tabComments, binding.tabProject)
    }

    /**
     * 各 Tab 的独立滚动容器：切换只做可见性/位移，滚动位置由各自容器天然记忆。
     * 作品封面与 Tab 栏固定不参与滚动。
     */
    private val sections: List<androidx.core.widget.NestedScrollView> by lazy {
        listOf(binding.scrollInfo, binding.scrollComments, binding.scrollProject)
    }

    // ===================== 发表评论/回复 =====================

    /** 正在回复的评论；null 表示直接评论作品 */
    private var replyTarget: Comment? = null

    /**
     * 被回复对象所在根评论的 id：回复"楼中楼"时负载需带根评论 parentId；
     * null 表示回复的是根评论本身（负载只带 replyToId）
     */
    private var replyRootParentId: Long? = null
    private var posting = false

    /** 作品标题：comment/create 的 topic.outline 取自抓包即作品标题 */
    private var creationTitle: String = ""

    /** 当前选中栏目，供左右滑动切换 */
    private var currentTabIndex = 0

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false

    // 手势驱动的左右拖拽切换（信息 / 评论 / 工程）；横向滚动区域（勋章行/使用的拓展等）不触发
    private val tabSwipe by lazy {
        com.samable.ccw_mobile.utils.DragTabController(
            binding.root,
            object : com.samable.ccw_mobile.utils.DragTabController.Callbacks {
                override fun onDragStart(direction: Int): Boolean {
                    // 往右拖（direction>0）切换到左边栏目，往左拖切换到右边栏目（与 ViewPager 一致）
                    val target = currentTabIndex - direction
                    if (target < 0 || target >= sections.size) return false
                    dragTargetIndex = target
                    dragDirection = direction
                    // 目标栏目从拖入方向的外侧就位，与当前栏目同时可见
                    val w = resources.displayMetrics.widthPixels.toFloat()
                    sections[target].visibility = View.VISIBLE
                    sections[target].translationX = if (direction > 0) -w else w
                    return true
                }

                override fun onDrag(dx: Float, screenWidth: Int) {
                    val cur = sections[currentTabIndex]
                    val tgt = sections[dragTargetIndex]
                    // 前后两页实时跟手：当前页随手指移出，目标页同速补位
                    cur.translationX = dx
                    tgt.translationX = if (dx > 0) dx - screenWidth else dx + screenWidth
                    setIndicatorPosition(currentTabIndex - dragDirection * abs(dx) / screenWidth)
                }

                override fun onDragSettle(direction: Int, switchOver: Boolean) {
                    settleDrag(direction, switchOver)
                }
            }
        )
    }

    /** 拖拽松手结算：达到阈值完成切换，否则整体回弹取消 */
    private fun settleDrag(direction: Int, switchOver: Boolean) {
        val cur = sections[currentTabIndex]
        val tgt = sections[dragTargetIndex]
        val w = resources.displayMetrics.widthPixels.toFloat()
        val duration = if (switchOver) 160L else 220L
        dragSettling = true

        if (switchOver) {
            val to = dragTargetIndex
            // 当前页沿拖动方向飞出屏幕，目标页补位到中间
            cur.animate().translationX(direction * w).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            binding.tabIndicator.animate()
                .translationX(to * indicatorWidth())
                .setDuration(duration).start()
            tgt.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    cur.visibility = View.GONE
                    dragSettling = false
                    selectTab(to, animate = false)
                }.start()
        } else {
            // 未达阈值：两页平滑回弹，目标页弹回屏幕外侧，指示器归位，取消切换
            cur.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            tgt.animate().translationX(if (direction > 0) -w else w).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { tgt.visibility = View.GONE }
                .start()
            binding.tabIndicator.animate()
                .translationX(currentTabIndex * indicatorWidth())
                .setDuration(duration).start()
            dragSettling = false
        }
    }
    /** 指示器单格宽度 = (屏幕宽度 - 左右边距32dp) / 3 */
    private fun indicatorWidth(): Float =
        (resources.displayMetrics.widthPixels - dp(32)) / 3f

    /** 指示器跟手（拖拽中实时调用，position 可为小数格位） */
    private fun setIndicatorPosition(position: Float) {
        val width = indicatorWidth().toInt()
        val lp = binding.tabIndicator.layoutParams
        if (lp.width != width) {
            lp.width = width
            binding.tabIndicator.layoutParams = lp
        }
        binding.tabIndicator.animate().cancel()
        binding.tabIndicator.translationX = position * indicatorWidth()
    }

    /** 拖拽接管后是否已向子视图发过 CANCEL */
    private var dragCancelSent = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 评论输入栏已聚焦时点击栏外区域：取消聚焦并收起键盘，消费整段手势——
        // 否则这次点击落到评论上会立刻触发回复重新聚焦
        // 表情面板展开时点栏外区域：先收回面板（必须在下面的派发逻辑之前，
        // 否则点击栏外会被「取消聚焦」分支直接消费掉，面板留在展开状态）
        if (emojiPanel?.isOpen == true) {
            emojiPanel?.closeIfOutside(ev)
            // 面板内左右滑动切换表情分类（同时该区域的滑动已不触发页面切换，见 DragTabController）
            emojiPanel?.onPanelTouch(ev)
        }
        if (ReplyInputBarHelper.onDispatchTouch(binding.commentInputBar, binding.replyInputContainer, binding.etMessage, ev)) return true
        val handled = tabSwipe.onTouchEvent(ev, resources.displayMetrics.widthPixels)
        if (handled) {
            // 拖拽接管：向子视图补发 CANCEL——清除按压态、停止滚动，避免松手误触发点击
            if (!dragCancelSent) {
                dragCancelSent = true
                val cancel = android.view.MotionEvent.obtain(ev).apply {
                    action = android.view.MotionEvent.ACTION_CANCEL
                }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        // 下拉 Pin：页面在顶部时向下拖动接管手势，松手前不再下发给内容
        if (pinPull?.onTouchEvent(ev) == true) {
            if (!pinCancelSent) {
                pinCancelSent = true
                val cancel = android.view.MotionEvent.obtain(ev).apply {
                    action = android.view.MotionEvent.ACTION_CANCEL
                }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) pinCancelSent = false
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) dragCancelSent = false
        return super.dispatchTouchEvent(ev)
    }

    private val tabWidth: Float
        get() = resources.displayMetrics.widthPixels / 3f

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCreationDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.topActionBar.bringToFront()

        // 状态栏占位：AppBar 内固定条，保证作品区/Tab 栏不顶进状态栏
        ViewCompat.setOnApplyWindowInsetsListener(binding.statusStrip) { v, insets ->
            v.layoutParams.height = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            v.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(binding.statusStrip)

        setupSectionScrollListeners()
        setupBackToTop()

        // 返回/更多按钮固定在吸顶操作栏，标题仅在封面完全滚出后显示
        binding.btnBack.setOnClickListener { finish() }
        binding.btnMore.setOnClickListener { showShareMenu() }
        setupTopActionBar()

        // 作品简介 / 操作说明：折叠展开（箭头旋转，默认展开）
        setupCollapse(binding.headerDescription, binding.contentDescription, binding.arrowDescription)
        setupCollapse(binding.headerInstruction, binding.contentInstruction, binding.arrowInstruction)

        // ===== 进入游玩（预留接口，后续接入作品游玩）：点击封面或播放按钮 =====
        val playListener = View.OnClickListener { openPlay() }
        binding.coverContainer.setOnClickListener(playListener)
        binding.ivCover.setOnClickListener(playListener)

        // 作者卡片整体可点击，进入作者主页
        val authorListener = View.OnClickListener { openAuthorHomepage() }
        binding.cvAvatarWrapper.setOnClickListener(authorListener)
        binding.tvAuthorName.setOnClickListener(authorListener)
        // binding.ivAuthorEnter.setOnClickListener(authorListener)

        setupTabs()
        setupCommentInput()
        setupComments()
        setupProjectSection()
        setupInteraction()

        // 读取 Intent
        creationOid = intent.getStringExtra(KEY_CREATION_OID)
        if (creationOid.isNullOrBlank()) {
            Toast.makeText(this, getString(R.string.detail_missing_work), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        // 先用卡片传入的封面立即渲染，避免白屏
        intent.getStringExtra(KEY_COVER_URL)?.takeIf { it.isNotBlank() }?.let {
            coverFromExtra = true
            creationCoverUrl = it
            Glide.with(binding.ivCover)
                .load(it)
                .placeholder(ThemePlaceholder.color(binding.ivCover.context, R.color.divider))
                .into(binding.ivCover)
        }

        fetchDetail(creationOid!!)
        setupPinPull()
    }

    private var topBarCollapsed = false

    /** 顶栏背景当前透明度（0~255），避免滚动时重复设置 */
    private var topBarBgAlpha = -1

    private fun setupTopActionBar() {
        binding.tvTopTitle.text = creationTitle
        binding.tvTopTitle.visibility = View.INVISIBLE
        // 顶栏背景初始全透明
        setTopBarBgAlpha(0f)
        binding.appBar.addOnOffsetChangedListener { _, verticalOffset ->
            // 下拉 Pin 只在封面未被滚出（AppBar 完全展开）时可触发
            appBarOffset = verticalOffset
            // 封面顶部与顶栏顶部对齐（容器负 margin 收进顶栏下方），可滚动距离 = 封面高度 - 顶栏高度
            val scrollRange = binding.appBar.totalScrollRange
            val collapsed = scrollRange > 0 && abs(verticalOffset) >= scrollRange
            if (collapsed != topBarCollapsed) {
                topBarCollapsed = collapsed
                binding.tvTopTitle.visibility = if (collapsed) View.VISIBLE else View.INVISIBLE
            }
            // 背景随封面滑出逐渐加深：Tab 栏吸附顶部（封面完全滑出）时达到完全不透明
            setTopBarBgAlpha(
                if (scrollRange > 0) {
                    abs(verticalOffset).toFloat() / scrollRange
                } else {
                    0f
                }
            )
        }
    }

    /** 顶栏背景透明度：0 = 全透明，1 = 完全不透明 */
    private fun setTopBarBgAlpha(fraction: Float) {
        val alpha = (fraction.coerceIn(0f, 1f) * 255).toInt()
        if (alpha == topBarBgAlpha) return
        topBarBgAlpha = alpha
        binding.topActionBar.background?.mutate()?.alpha = alpha
    }

    private fun updateTopTitle(title: String) {
        binding.tvTopTitle.text = title
    }

    /**
     * 右上角更多：底部弹窗提供复制/分享作品链接。
     * 链接形态 www.ccw.site/detail/{oid}（见 SiteLinkRouter），标题用作品名。
     */
    private fun showShareMenu() {
        val oid = creationOid?.takeIf { it.isNotBlank() } ?: return
        com.samable.ccw_mobile.utils.ShareHelper.showLinkActions(
            this,
            creationTitle.ifBlank { null },
            "https://www.ccw.site/detail/$oid"
        )
    }

    override fun onDestroy() {
        // 页面销毁时清掉待触发长按与进度动画：先置「非按下」再取消，
        // 避免 cancel() 触发的 onAnimationEnd 在销毁途中误投币
        donatePressActive = false
        donateLongPressMode = false
        donateLongPressRunnable?.let { binding.root.removeCallbacks(it) }
        donateLongPressRunnable = null
        donateProgressAnimator?.cancel()
        donateProgressAnimator = null
        emojiPanel?.release()
        super.onDestroy()
    }

    // ===================== Tab 切换 =====================

    private fun setupTabs() {
        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        // 默认选中"信息"
        selectTab(0)
    }

    private fun selectTab(index: Int, animate: Boolean = true) {
        // 切换方向：>0 向右切（新栏目从右侧进入），<0 向左切
        val direction = when {
            index > currentTabIndex -> 1f
            index < currentTabIndex -> -1f
            else -> 0f
        }
        currentTabIndex = index
        // 回到顶部按钮跟随当前 Tab 的滚动状态：切到未滚动的 Tab 时隐藏，
        // 避免上一个 Tab 留下的按钮残留在不该出现的界面上
        findViewById<View>(R.id.back_to_top).visibility =
            if (sections[index].scrollY > 0) View.VISIBLE else View.GONE
        tabs.forEachIndexed { i, tab ->
            tab.isSelected = (i == index)
            tab.paint.isFakeBoldText = (i == index)
        }
        sections.forEachIndexed { i, section ->
            if (i == index) {
                section.visibility = View.VISIBLE
                if (animate && direction != 0f) {
                    // 点击 Tab 切换：整个栏目页面平移进场 + 淡入
                    section.translationX = direction * dp(120)
                    section.alpha = 0.4f
                    section.animate().translationX(0f).alpha(1f)
                        .setDuration(220)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                } else {
                    section.translationX = 0f
                    section.alpha = 1f
                }
            } else {
                section.visibility = View.GONE
            }
        }

        // 首次切到评论 Tab 时懒加载第一页
        if (index == 1 && !commentsLoaded) {
            commentsLoaded = true
            loadComments(1)
        }

        // 首次切到工程 Tab 时懒加载（作者推荐/鸣谢/统计/迭代）
        if (index == 2 && !projectLoaded) {
            projectLoaded = true
            loadProjectData()
        }

        // 指示条宽度：XML 为 0dp 无 weight，必须显式设置宽度，否则首次进入不显示
        val indicatorWidth = indicatorWidth().toInt()
        val lp = binding.tabIndicator.layoutParams
        if (lp.width != indicatorWidth) {
            lp.width = indicatorWidth
            binding.tabIndicator.layoutParams = lp
        }
        binding.tabIndicator.animate()
            .translationX(index * indicatorWidth())
            .setDuration(200)
            .start()
        // 切 Tab 联动底部评论栏显隐（仅评论 Tab 显示）
        updateCommentBarVisibility()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    // ===================== 点赞 / 收藏 / 投币 =====================

    private fun setupInteraction() {
        binding.btnLike.setOnClickListener { onLikeClick() }
        binding.btnFavorite.setOnClickListener { onFavoriteClick() }
        setupDonateGesture()
        refreshLikeUi()
        refreshFavoriteUi()
        refreshDonateUi()
    }

    /** 点赞：接口无取消，已点赞时仅提示；成功后以服务器返回总数刷新 */
    private fun onLikeClick() {
        if (likeBusy) return
        val oid = creationOid ?: return
        if (!CreationInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        if (liked) {
            Toast.makeText(this, "已经点过赞啦", Toast.LENGTH_SHORT).show()
            return
        }
        likeBusy = true
        CreationInteractionManager.like(this, oid) { newCount ->
            likeBusy = false
            if (newCount != null) {
                liked = true
                // 服务器返回点赞总数；异常值（0）回退为本地 +1
                likeCount = if (newCount > 0) newCount else likeCount + 1
                refreshLikeUi(animate = true)
                Toast.makeText(this, "点赞成功", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "点赞失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 收藏 / 取消收藏：按当前状态取反，成功后本地增减计数 */
    private fun onFavoriteClick() {
        if (favoriteBusy) return
        val oid = creationOid ?: return
        if (!CreationInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        val target = !favorited
        favoriteBusy = true
        CreationInteractionManager.setFavorite(this, oid, target) { success ->
            favoriteBusy = false
            if (success) {
                favorited = target
                favoriteCount = if (target) favoriteCount + 1 else (favoriteCount - 1).coerceAtLeast(0)
                refreshFavoriteUi(animate = true)
                Toast.makeText(this, if (target) "收藏成功" else "已取消收藏", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "操作失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 刷新点赞外观：已赞为实心强调色，未赞为描边 */
    private fun refreshLikeUi(animate: Boolean = false) {
        binding.ivLikeIcon.setImageResource(if (liked) R.drawable.ic_like_filled else R.drawable.ic_like)
        binding.tvLikeCount.text = formatCount(likeCount)
        if (animate) bounce(binding.ivLikeIcon)
    }

    /** 刷新收藏外观：已收藏为实心强调色星标，未收藏为描边 */
    private fun refreshFavoriteUi(animate: Boolean = false) {
        binding.ivFavoriteIcon.setImageResource(
            if (favorited) R.drawable.ic_favorite_filled else R.drawable.ic_favorite
        )
        binding.tvFavoriteCount.text = formatCount(favoriteCount)
        if (animate) bounce(binding.ivFavoriteIcon)
    }

    /**
     * 投币手势：
     * - 单击（未达到长按阈值）投 1 枚金币；
     * - 长按（超过系统长按阈值）后，投币图标外环出现进度条，1.5 秒填满即投 10 枚；
     * - 长按期间未填满就松开、或手指滑出按钮范围，则取消且不投币，进度环复位。
     */
    private fun setupDonateGesture() {
        val btn = binding.btnDonate
        btn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (donateBusy) return@setOnTouchListener true
                    if (!CreationInteractionManager.isLoggedIn(this)) {
                        Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
                        return@setOnTouchListener true
                    }
                    beginDonatePress()
                    true
                }

                android.view.MotionEvent.ACTION_MOVE -> {
                    // 手指移出按钮范围视为放弃本次手势（取消待触发的长按或已开始的进度）
                    if (donatePressActive && !donateInsideButton(event)) endDonatePress()
                    true
                }

                android.view.MotionEvent.ACTION_UP -> {
                    // 仅当手势仍是「按下且未进入长按」时，抬起才判定为单击投 1 枚：
                    // 长按模式、已被移出取消、已长按投币完成的情况，pressActive 均已为 false/配合 mode 判定，抬起不再投币
                    val singleTap = donatePressActive && !donateLongPressMode
                    endDonatePress()
                    if (singleTap) performDonate(1)
                    true
                }

                android.view.MotionEvent.ACTION_CANCEL -> {
                    endDonatePress()
                    true
                }

                else -> true
            }
        }
    }

    /** 是否仍在按钮范围内（含少量外扩容差，避免手抖误取消） */
    private fun donateInsideButton(event: android.view.MotionEvent): Boolean {
        val v = binding.btnDonate
        val slop = (v.resources.displayMetrics.density * 24).toInt()
        val x = event.x
        val y = event.y
        return x >= -slop && x <= v.width + slop && y >= -slop && y <= v.height + slop
    }

    /** 手指按下：等待系统长按阈值，达到后才显示进度环（此前抬起算单击） */
    private fun beginDonatePress() {
        endDonatePress()
        donatePressActive = true
        val timeout = android.view.ViewConfiguration.getLongPressTimeout().toLong()
        val runnable = Runnable { startDonateProgress() }
        donateLongPressRunnable = runnable
        binding.root.postDelayed(runnable, timeout)
    }

    /** 长按达到阈值：显示外环进度条并从 0 动画到 1（1.5 秒），填满即投 10 枚 */
    private fun startDonateProgress() {
        if (!donatePressActive) return
        donateLongPressMode = true
        val ring = binding.donateProgressRing
        ring.visibility = View.VISIBLE
        ring.setProgress(0f)
        donateProgressAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = DONATE_LONG_PRESS_MS
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { ring.setProgress(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    // cancel() 同样会回调 onAnimationEnd，故用 donatePressActive 守卫：
                    // 只有未被 endDonatePress 提前结束（进度自然填满）时才投币
                    if (donatePressActive && donateLongPressMode) {
                        performDonate(10)
                    }
                    endDonatePress()
                }
            })
            start()
        }
    }

    /** 结束本次投币手势：移除待触发长按、停止并复位进度环（不投币） */
    private fun endDonatePress() {
        donatePressActive = false
        donateLongPressMode = false
        donateLongPressRunnable?.let { binding.root.removeCallbacks(it) }
        donateLongPressRunnable = null
        donateProgressAnimator?.cancel()
        donateProgressAnimator = null
        binding.donateProgressRing.reset()
        binding.donateProgressRing.visibility = View.INVISIBLE
    }

    private fun performDonate(bucks: Int) {
        val oid = creationOid ?: return
        if (donateBusy) return
        if (!CreationInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        donateBusy = true
        CreationInteractionManager.donate(this, oid, bucks) { success, msg ->
            donateBusy = false
            if (success) {
                donateCount += bucks
                refreshDonateUi(animate = true)
                Toast.makeText(this, "已投 $bucks 枚金币", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, msg?.takeIf { it.isNotBlank() } ?: "投币失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshDonateUi(animate: Boolean = false) {
        binding.tvDonateCount.text = formatCount(donateCount)
        if (animate) bounce(binding.ivDonateIcon)
    }

    /** 图标弹一下：放大回弹，反馈操作已生效 */
    private fun bounce(view: View) {
        view.animate().cancel()
        view.scaleX = 0.75f
        view.scaleY = 0.75f
        view.animate().scaleX(1f).scaleY(1f).setDuration(260)
            .setInterpolator(android.view.animation.OvershootInterpolator())
            .start()
    }

    // ===================== 下拉 Pin =====================

    /**
     * 下拉 Pin：详情页已在顶部时向下拖动手指，顶部滑出 Pin 指示器（未 Pin 显示 Pin 图标，
     * 已 Pin 显示取消 Pin 图标）；下拉距离达到阈值后指示器高亮，松手即完成 Pin / 取消 Pin。
     * Pin 结果保存在本机，首页「黄历/加入时间」下方的 Pin 小栏据此展示封面卡片。
     */
    private fun setupPinPull() {
        val oid = creationOid ?: return
        // 设置关闭 Pin 功能时不注册下拉手势，指示器保持隐藏
        if (!SettingsManager.isPinEnabled(this)) return
        pinned = PinnedWorksManager.isPinned(this, oid)
        refreshPinPullIcon()
        binding.tvPinPullHint.setText(
            if (pinned) R.string.detail_pin_unhint else R.string.detail_pin_hint
        )
        pinPull = PinPullController(binding.root, object : PinPullController.Callbacks {
            override fun canPull(): Boolean = isPageAtTop()

            override fun onPull(distance: Float, fraction: Float) =
                updatePinIndicator(distance, fraction)

            override fun onRelease(triggered: Boolean) = settlePinIndicator(triggered)
        })
    }

    /** 页面是否停在顶部：封面未滚出（AppBar 完全展开）且当前栏目的内容未滚动 */
    private fun isPageAtTop(): Boolean =
        appBarOffset == 0 && sections[currentTabIndex].scrollY <= 0

    /** 下拉跟手：指示器从顶部滑出，达阈值后转为强调色高亮 */
    private fun updatePinIndicator(distance: Float, fraction: Float) {
        val pill = binding.pinPullIndicator
        if (pill.visibility != View.VISIBLE) {
            pill.animate().cancel()
            pill.visibility = View.VISIBLE
        }
        val height = (pill.height.takeIf { it > 0 } ?: dp(72)).toFloat()
        val drop = distance.coerceAtMost(height + dp(24).toFloat())
        pill.translationY = -height + drop
        pill.alpha = (fraction * 2f).coerceIn(0f, 1f)
        setPinIndicatorReady(fraction >= 1f)
    }

    /** 指示器外观：未达阈值为描边表面色，已达阈值为强调色实心 + 轻微放大 */
    private fun setPinIndicatorReady(ready: Boolean) {
        if (pinReady == ready) return
        pinReady = ready
        val accent = ThemeManager.accentColor(this)
        binding.pinPullIndicator.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            if (ready) {
                setColor(accent)
            } else {
                setColor(ContextCompat.getColor(this@CreationDetailActivity, R.color.surface))
                setStroke(dp(1), ContextCompat.getColor(this@CreationDetailActivity, R.color.divider))
            }
        }
        val contentColor = if (ready) android.graphics.Color.WHITE
        else ContextCompat.getColor(this, R.color.icon_primary)
        binding.ivPinPullIcon.setColorFilter(contentColor)
        binding.tvPinPullHint.setTextColor(
            if (ready) android.graphics.Color.WHITE
            else ContextCompat.getColor(this, R.color.text_secondary)
        )
        binding.tvPinPullHint.setText(
            when {
                pinned && ready -> R.string.detail_pin_unready
                pinned -> R.string.detail_pin_unhint
                ready -> R.string.detail_pin_ready
                else -> R.string.detail_pin_hint
            }
        )
        binding.pinPullIndicator.animate().cancel()
        binding.pinPullIndicator.animate()
            .scaleX(if (ready) 1.06f else 1f)
            .scaleY(if (ready) 1.06f else 1f)
            .setDuration(140L)
            .start()
    }

    /** 松手结算：达到阈值则切换 Pin 状态，随后指示器缩回顶部 */
    private fun settlePinIndicator(triggered: Boolean) {
        val pill = binding.pinPullIndicator
        if (triggered) {
            togglePin()
            pill.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        }
        val height = (pill.height.takeIf { it > 0 } ?: dp(72)).toFloat()
        pill.animate().cancel()
        pill.animate()
            .translationY(-height)
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                pill.visibility = View.INVISIBLE
                pill.scaleX = 1f
                pill.scaleY = 1f
                // 复原描边外观，下次下拉从初始态开始
                setPinIndicatorReady(false)
            }
            .start()
    }

    /** Pin ⇄ 取消 Pin：写入/移除本机记录并同步图标与提示 */
    private fun togglePin() {
        val oid = creationOid?.takeIf { it.isNotBlank() } ?: return
        if (pinned) {
            PinnedWorksManager.unpin(this, oid)
            pinned = false
            Toast.makeText(this, R.string.detail_pin_undo, Toast.LENGTH_SHORT).show()
        } else {
            PinnedWorksManager.pin(this, oid, creationTitle, creationCoverUrl)
            pinned = true
            Toast.makeText(this, R.string.detail_pin_done, Toast.LENGTH_SHORT).show()
        }
        refreshPinPullIcon()
        binding.tvPinPullHint.setText(
            if (pinned) R.string.detail_pin_unhint else R.string.detail_pin_hint
        )
    }

    /** 指示器图标反映下拉后的动作：未 Pin → Pin 图标；已 Pin → 取消 Pin 图标 */
    private fun refreshPinPullIcon() {
        binding.ivPinPullIcon.setImageResource(
            if (pinned) R.drawable.ic_pin_off else R.drawable.ic_pin
        )
    }

    // ===================== 评论数据加载 =====================

    private fun setupComments() {
        commentsAdapter = CommentAdapter(
            commentsData,
            onCommenterClick = { comment ->
                val oid = comment.commenter?.accountOid?.takeIf { it.isNotBlank() }
                if (oid == null) return@CommentAdapter
                startActivity(Intent(this, HomepageActivity::class.java).putExtra(HomepageActivity.KEY_STUDENT_OID, oid))
            },
            onReplyClick = { target, rootParentId -> enterReplyMode(target, rootParentId) },
            onImageClick = { url -> startActivity(Intent(this, ImagePreviewActivity::class.java).putExtra(ImagePreviewActivity.EXTRA_URL, url)) }
        )
        binding.rvComments.layoutManager = LinearLayoutManager(this)
        binding.rvComments.adapter = commentsAdapter
    }

    /**
     * 加载一页评论。chainNext=true 表示本次由"用户即将看完全部已加载内容"触发：
     * 数据一到立刻续拉下一页，让列表始终保持约 1 页缓冲跑在用户滚动前面
     * （只链一层，缓冲耗尽前用户会再次贴底重新触发，不会后台拉全量）。
     */
    private fun loadComments(page: Int, chainNext: Boolean = false) {
        val oid = creationOid ?: return
        if (commentsLoading || !commentsHasMore) return
        commentsLoading = true

        thread {
            try {
                val offset = (page - 1) * 20
                // 服务端实际偏移 = offset + (page-1)*perPage，两参数会叠加，只传 offset 不传 page
                val url = "https://community-web.ccw.site/comment/page_by_topic?offset=$offset&perPage=20&sortField=createdAt&sortType=DESC"
                val jsonBody = """{"subjectOid": "$oid", "subjectType": "CREATION", "sectionTypes": ["COMMENT","REVIEW"]}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val result = gson.fromJson(json, CommentPageResponse::class.java)
                    val list = result.body?.data ?: emptyList()

                    runOnUiThread {
                        commentsLoading = false
                        if (list.isNotEmpty()) {
                            commentsPage = page
                            val totalPages = result.body?.totalPages ?: 0
                            commentsHasMore = if (totalPages > 0) page < totalPages else list.size >= 20
                            // 顶置评论（weight>0）由 Adapter 聚合到列表头部，普通评论追加到列表
                            commentsAdapter.setComments(list, page == 1)
                            binding.rvComments.visibility = View.VISIBLE
                            binding.commentsEmpty.visibility = View.GONE
                            result.body?.totalNum?.let {
                                binding.tvCommentCount.text = "共 $it 条评论"
                            }
                            // 链式预取：贴底触发的请求一返回就续拉下一页，数据始终跑在滚动前面
                            if (chainNext && commentsHasMore) loadComments(page + 1)
                        } else {
                            commentsHasMore = false
                            if (page == 1) {
                                binding.rvComments.visibility = View.GONE
                                binding.commentsEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    runOnUiThread { commentsLoading = false }
                }
            } catch (e: Exception) {
                Log.e("CreationDetail", "加载评论失败：${e.message}")
                runOnUiThread { commentsLoading = false }
            }
        }
    }

    // ===================== 发表评论/回复 =====================

    /** 进入回复模式：输入框提示回复对象，弹出键盘 */
    private fun enterReplyMode(target: Comment, rootParentId: Long?) {
        // 已输入的内容属于上一个回复对象的语境：切换了回复对象（如改点其它评论的回复）后作废清空
        val switchingTarget = replyTarget != null && replyTarget?.id != target.id
        replyTarget = target
        replyRootParentId = rootParentId
        if (switchingTarget) binding.etMessage.setText("")
        val targetName = target.commenter?.name ?: "匿名用户"
        binding.etMessage.hint = "回复 @$targetName："
        // 输入框上方提示回复对象与被回复内容（长内容单行截断，左侧 X 只取消回复、不清空已输入文本）
        ReplyInputBarHelper.setReplyTargetText(binding.tvReplyTarget, targetName, target.content)
        binding.replyTargetBox.visibility = View.VISIBLE
        updateCommentBarVisibility()
        binding.etMessage.requestFocus()
        binding.etMessage.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(binding.etMessage, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** 退出回复模式 */
    private fun exitReplyMode() {
        replyTarget = null
        replyRootParentId = null
        binding.etMessage.hint = "写下你的评论..."
        binding.replyTargetBox.visibility = View.GONE
    }

    /** 上传评论图片：成功后把 ![](url) 插到光标处，失败提示原因 */
    private fun uploadCommentImage(uri: Uri) {
        if (uploadingImage) return
        uploadingImage = true
        Toast.makeText(this, "图片上传中…", Toast.LENGTH_SHORT).show()
        CommentImageUploader.upload(
            this,
            uri,
            onSuccess = { url ->
                uploadingImage = false
                if (!isFinishing && !isDestroyed) {
                    // 先让输入框拿回焦点，再插图片语法（光标落点由 captureAnchor 的快照决定）
                    binding.etMessage.requestFocus()
                    CommentImageUploader.insertMarkdown(binding.etMessage, url)
                }
            },
            onError = { message ->
                uploadingImage = false
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this, "图片上传失败：$message", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun setupCommentInput() {
        binding.btnSend.setOnClickListener { submitComment() }
        // 表情面板：点输入栏内的表情按钮展开/收起，选中表情插入光标处
        emojiPanel = EmojiPanelHelper(this, binding.commentInputBar, binding.etMessage).also { it.attach() }
        // 图片：相册选图 → 上传到 m.ccw.site → 把 ![](url) 插到光标处（评论区渲染侧已支持）
        // 点按钮时先记住光标位置（相册会让输入框失焦），上传完按它决定插入点
        binding.btnAddImage.setOnClickListener {
            CommentImageUploader.captureAnchor(binding.etMessage)
            pickCommentImage.launch("image/*")
        }
        // 回复提示条左侧的 X：只取消回复对象，已输入文本保留（继续按普通评论发送）
        binding.btnClearReply.setOnClickListener {
            exitReplyMode()
            binding.etMessage.requestFocus()
        }
        // 工具栏「放大/缩小输入框」：切换聚焦状态下的输入区高度（约 3.5 行 / 15.5 行），未聚焦仍为单行
        ReplyInputBarHelper.attachSizeToggle(binding.btnInputSize, binding.etMessage, binding.replyInputContainer)
        // 「发送」随内容显隐：空输入时隐藏，工具栏保持紧凑
        ReplyInputBarHelper.attachSendVisibility(binding.etMessage, binding.btnSend)
        // 聚焦展开为多行输入（可换行），失焦收合回单行
        binding.etMessage.setOnFocusChangeListener { _, hasFocus ->
            ReplyInputBarHelper.onFocusChange(binding.etMessage, binding.replyInputContainer, hasFocus)
        }
        // 底部栏贴键盘上沿（edge-to-edge 下 adjustResize 不生效），收起时只保留导航栏高度
        ViewCompat.setOnApplyWindowInsetsListener(binding.commentInputBar) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(ime, nav))
            // 布局完成后再同步底部 padding 与回到顶部按钮位置（bar.height 此刻仍是旧值）
            v.post { updateContentBottomPadding() }
            // 键盘收起（点击栏外/系统返回收键盘）只收合输入区，不退出回复模式：
            // 回复对象与已输入内容保留，点新的评论才切换回复对象并清空内容，点 X 才整体取消
            insets
        }
        ViewCompat.requestApplyInsets(binding.commentInputBar)
        // 输入栏高度变化时同步回到顶部按钮位置。键盘收起、输入框展开/收合动画都会改变输入栏高度，
        // 仅靠 insets 回调里的 post 无法覆盖动画结束后的最终高度，按钮会停留在抬高的位置回不去。
        binding.commentInputBar.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) updateContentBottomPadding()
        }
        binding.commentInputBar.post { updateCommentBarVisibility() }
    }

    /** 底部评论栏显隐（带滑入/滑出动画）：仅评论 Tab 显示 */
    private fun updateCommentBarVisibility() {
        val shouldShow = currentTabIndex == 1
        if (shouldShow == (binding.commentInputBar.visibility == View.VISIBLE)) return
        // 输入栏整体隐藏时顺手收起表情面板，避免下次显示时残留展开状态
        if (!shouldShow) emojiPanel?.close()
        animateCommentBar(shouldShow)
    }

    /** 评论栏滑入（自下而上 + 淡入）/滑出（下沉 + 淡出，结束后隐藏并收起列表底部 padding） */
    private fun animateCommentBar(show: Boolean) {
        val bar = binding.commentInputBar
        bar.animate().cancel()
        // GONE 状态下 height 可能为 0（首次进入），退化用估计值保证仍有滑动感
        val slide = (if (bar.height > 0) bar.height else dp(60)).toFloat()
        if (show) {
            bar.visibility = View.VISIBLE
            bar.translationY = slide
            bar.alpha = 0f
            bar.animate().translationY(0f).alpha(1f)
                .setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { updateContentBottomPadding() }
                .start()
        } else {
            bar.animate().translationY(slide).alpha(0f)
                .setDuration(180)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction {
                    bar.visibility = View.GONE
                    bar.alpha = 1f
                    updateContentBottomPadding()
                }
                .start()
        }
    }

    /** 评论 Tab 滚动内容底部 padding：输入栏悬浮其上，补同等高度避免最后几条被遮挡 */
    private fun updateContentBottomPadding() {
        val content = binding.scrollComments.getChildAt(0) ?: return
        val bar = binding.commentInputBar
        val barPad = if (bar.visibility == View.VISIBLE) bar.height else 0
        if (content.paddingBottom != barPad) {
            content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, barPad)
        }
        // 位移加在外层容器上：触摸命中测试按视图自身 bounds+translation 计算，
        // 若只位移内部按钮，按钮浮出容器后父级不会把触摸派发给容器，按钮将无法点击
        findViewById<View>(R.id.back_to_top_container).translationY = -barPad.toFloat()
    }

    /**
     * 发表评论或回复：POST comment/create（带 a/b 签名）。
     * 负载结构取自网页端抓包：直接评论作品不带 replyToId；回复根评论只带 replyToId；
     * 回复"楼中楼"额外带根评论 parentId。topic.outline 为作品标题。
     */
    private fun submitComment() {
        // 图片必须独占一行：发送前把 ![](url) 前后补换行（服务端/渲染端都按行解析）
        val content = CommentImageUploader.normalizeImageBlocks(
            binding.etMessage.text?.toString().orEmpty()
        )
        if (content.isEmpty()) {
            Toast.makeText(this, "先写点什么吧", Toast.LENGTH_SHORT).show()
            return
        }
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        val myOid = CookieManager.getStudentOid(this) ?: CookieManager.getUid(this)
        if (myOid.isNullOrEmpty()) {
            Toast.makeText(this, "登录信息异常，请重新登录", Toast.LENGTH_SHORT).show()
            return
        }
        val oid = creationOid ?: return
        if (posting) return
        posting = true
        binding.btnSend.isEnabled = false

        val target = replyTarget
        val rootParentId = replyRootParentId
        val myName = CookieManager.getProfileName(this) ?: ""
        val myAvatar = CookieManager.getProfileAvatar(this) ?: ""

        val payload = com.google.gson.JsonObject().apply {
            add("commenter", com.google.gson.JsonObject().apply {
                addProperty("accountOid", myOid)
                addProperty("accountType", "STUDENT")
                addProperty("avatar", myAvatar)
            })
            addProperty("content", content)
            if (target != null) {
                addProperty("replyToId", target.id)
                if (rootParentId != null && rootParentId != target.id) {
                    addProperty("parentId", rootParentId)
                }
            }
            addProperty("sectionType", "COMMENT")
            add("topic", com.google.gson.JsonObject().apply {
                addProperty("outline", creationTitle)
                addProperty("subjectType", "CREATION")
                addProperty("subjectOid", oid)
            })
        }
        val jsonBody = gson.toJson(payload)

        thread {
            try {
                val cookie = "token=$token"
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/comment/create")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                val result = json?.let { runCatching { gson.fromJson(it, CommentCreateResponse::class.java) }.getOrNull() }

                runOnUiThread {
                    posting = false
                    binding.btnSend.isEnabled = true
                    if (response.isSuccessful && result?.code == "200" && result.body != null) {
                        val body = result.body
                        binding.etMessage.setText("")
                        if (target != null) {
                            // 回复：插入到根评论的回复列表，无需整页刷新
                            val mine = Comment(
                                id = body.id,
                                content = body.content,
                                createdAt = body.createdAt,
                                topicId = body.topicId,
                                // 带上 parentId/replyToId/receiver，Adapter 据此判断是否渲染"回复 @xxx："
                                parentId = rootParentId ?: target.id,
                                replyToId = target.id,
                                receiver = target.commenter,
                                commenter = Commenter(accountOid = myOid, name = myName, avatar = myAvatar)
                            )
                            commentsAdapter.appendReply(rootParentId ?: target.id, mine)
                            exitReplyMode()
                            Toast.makeText(this, "回复成功", Toast.LENGTH_SHORT).show()
                        } else {
                            // 直接评论作品：列表按时间倒序，重新拉第一页把新评论置顶
                            exitReplyMode()
                            commentsHasMore = true
                            commentsPage = 1
                            loadComments(1)
                            Toast.makeText(this, "评论成功", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this,
                            "发送失败：${result?.msg ?: "HTTP ${response.code}"}",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("CreationDetail", "发表评论失败：${e.message}")
                runOnUiThread {
                    posting = false
                    binding.btnSend.isEnabled = true
                    Toast.makeText(this, "发送失败：网络错误", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ===================== 工程数据加载 =====================

    private fun setupProjectSection() {
        // 迭代详情
        versionsAdapter = VersionAdapter()
        binding.rvVersions.layoutManager = LinearLayoutManager(this)
        binding.rvVersions.adapter = versionsAdapter

        // 两个模块折叠/展开（作者推荐/特别鸣谢已隐藏）
        setupCollapse(binding.headerStats, binding.contentStats, binding.arrowStats)
        setupCollapse(binding.headerVersions, binding.contentVersions, binding.arrowVersions)
    }

    /** 通用折叠/展开：点击 header 以高度动画切换内容 + 箭头旋转（展开朝下） */
    private fun setupCollapse(header: View, content: View, arrow: ImageView) {
        header.setOnClickListener {
            com.samable.ccw_mobile.utils.CollapseAnimator.toggle(content, arrow)
        }
        // 默认展开
        content.visibility = View.VISIBLE
        arrow.rotation = 90f
    }

    /** 各 Tab 独立滚动容器：滚动事件统一走这里（加载更多 + 回到顶部按钮显隐） */
    private fun setupSectionScrollListeners() {
        sections.forEachIndexed { index, section ->
            section.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                setupAutoLoadMore(scrollY, oldScrollY)
                findViewById<View>(R.id.back_to_top).visibility =
                    if (scrollY > 0) View.VISIBLE else View.GONE
            }
        }
    }

    /** 回到顶部按钮 / 点击顶部栏：滚回当前 Tab 顶部，并避让导航栏 */
    private fun setupBackToTop() {
        val btn = findViewById<View>(R.id.back_to_top)
        btn.visibility = View.GONE
        btn.setOnClickListener { scrollToTop() }
        // 顶部栏空白处点击同样回顶；栏内返回/更多等子按钮各自消费点击，不受影响
        findViewById<View>(R.id.top_action_bar)?.setOnClickListener { scrollToTop() }
        ViewCompat.setOnApplyWindowInsetsListener(btn) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            (v.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = bottom + dp(8)
            v.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(btn)
    }

    /** 滚回当前 Tab 的顶部：顶部栏与回到顶部按钮共用 */
    private fun scrollToTop() {
        sections[currentTabIndex].smoothScrollTo(0, 0)
    }

    /** 当前 Tab 的滚动容器接近底部时提前加载下一页（预取，不必滑到底）：评论 / 迭代 */
    private fun setupAutoLoadMore(scrollY: Int, oldScrollY: Int) {
        // 仅向下滚动触发，避免内容不足一屏或回滚时连环加载
        if (scrollY <= oldScrollY) return
        val scrollView = sections[currentTabIndex]
        val content = scrollView.getChildAt(0) ?: return
        // 预取：距底部还剩不到两屏就开始拉下一页，用户滑到底前数据已就绪
        if (scrollY + scrollView.height < content.height - scrollView.height * 2) return

        // 评论 Tab 可见 → 加载下一页评论（贴底触发，续链预取）
        if (binding.sectionComments.visibility == View.VISIBLE) {
            loadComments(commentsPage + 1, chainNext = true)
        }
        // 工程 Tab 可见且迭代模块展开 → 加载下一页迭代
        if (binding.sectionProject.visibility == View.VISIBLE &&
            binding.contentVersions.visibility == View.VISIBLE
        ) {
            loadReleasePage(versionsPage + 1)
        }
    }

    /** 首次切到工程 Tab 时懒加载：拉取迭代详情（作者推荐/特别鸣谢暂缓实现） */
    private fun loadProjectData() {
        if (projectLoading) return
        projectLoading = true
        loadReleasePage(1)
    }

    // ========== ② 迭代详情（creation_release/page） + ③ 工程统计（code_profiling/detail） ==========

    /** 迭代列表：分页加载；第 1 页渲染总次数 + 用最新版本（submittedAt DESC 第一条）的 oid 取工程统计，后续页追加 */
    private fun loadReleasePage(page: Int) {
        val oid = creationOid ?: return
        if (versionsLoading || !versionsHasMore) return
        versionsLoading = true

        thread {
            try {
                val url = "https://community-web.ccw.site/creation_release/page?page=$page&perPage=20&sortField=submittedAt&sortType=DESC"
                val jsonBody = """{"creationOid": "$oid", "page": $page, "perPage": 20, "sortType": "DESC", "sortField": "submittedAt", "withProfiling": true}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val body = gson.fromJson(json, CreationReleasePageResponse::class.java).body
                    val list = body?.data.orEmpty()
                    runOnUiThread {
                        versionsLoading = false
                        if (list.isNotEmpty()) {
                            versionsPage = page
                            val totalPages = body?.totalPages ?: 0
                            versionsHasMore = if (totalPages > 0) page < totalPages else list.size >= 20
                            binding.tvVersionsCount.text = "共 ${body?.totalNum ?: 0} 次迭代"
                            binding.tvVersionsEmpty.visibility = View.GONE
                            if (page == 1) {
                                versionsAdapter.submitData(list)
                                // 用最新版本拉工程统计（依赖其 extensions + releaseOid）
                                val latest = list.first()
                                // 顺手校准版本号右侧的 MoDeck 标签（与「使用的拓展」同一份 extensions）
                                updateModeckTag(latest.extensions.orEmpty())
                                val releaseOid = latest.oid?.takeIf { it.isNotBlank() }
                                if (releaseOid != null) {
                                    loadCodeProfiling(oid, releaseOid, latest.extensions.orEmpty())
                                } else {
                                    renderExtensions(latest.extensions.orEmpty())
                                }
                            } else {
                                versionsAdapter.addData(list)
                            }
                        } else {
                            versionsHasMore = false
                            if (page == 1) {
                                binding.tvVersionsEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    runOnUiThread { versionsLoading = false }
                }
            } catch (e: Exception) {
                Log.e("CreationDetail", "加载迭代详情失败：${e.message}", e)
                runOnUiThread { versionsLoading = false }
            }
        }
    }

    /** 工程统计：code_profiling/detail（工程大小/音频/造型 + 代码数量） */
    private fun loadCodeProfiling(oid: String, releaseOid: String, extensions: List<String>) {
        thread {
            try {
                val url = "https://community-web.ccw.site/creation_release/code_profiling/detail"
                val jsonBody = """{"creationOid": "$oid", "creationReleaseOid": "$releaseOid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val profiling = gson.fromJson(json, CodeProfilingResponse::class.java).body?.profiling
                    if (profiling != null) {
                        runOnUiThread { bindProfiling(profiling, extensions) }
                    }
                } else {
                    Log.e("CreationDetail", "工程统计请求失败：HTTP ${response.code}")
                }
            } catch (e: Exception) {
                Log.e("CreationDetail", "加载工程统计失败：${e.message}", e)
            }
        }
    }

    private fun bindProfiling(p: CodeProfiling, extensions: List<String>) {
        // 代码数量直接显示原始数字，不做 w/k 缩写
        binding.tvCodeTotal.text = p.count.toString()
        binding.tvCodeValid.text = p.validBlockCount.toString()
        binding.tvCodeBlock.text = p.hatBlockCount.toString()
        binding.tvSizeProject.text = formatSize(p.projectSize)
        binding.tvSizeAudio.text = formatSize(p.audioSize)
        binding.tvSizeCostume.text = formatSize(p.costumeSize)
        renderExtensions(extensions)
    }

    /**
     * MoDeck 标签数据：与「工程 > 使用的拓展」同源（creation_release/page 最新迭代的
     * extensions），命中 modeck 就在版本号右侧显示 MoDeck 标签；请求失败保持隐藏，
     * 用户打开工程栏加载迭代列表时会再用同一数据校准。
     */
    private fun fetchModeckTag() {
        val oid = creationOid ?: return
        thread {
            try {
                val url = "https://community-web.ccw.site/creation_release/page?page=1&perPage=1&sortField=submittedAt&sortType=DESC"
                val jsonBody = """{"creationOid": "$oid", "page": 1, "perPage": 1, "sortType": "DESC", "sortField": "submittedAt", "withProfiling": true}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                val latest = if (response.isSuccessful && json != null) {
                    gson.fromJson(json, CreationReleasePageResponse::class.java).body?.data?.firstOrNull()
                } else null
                runOnUiThread { updateModeckTag(latest?.extensions.orEmpty()) }
            } catch (e: Exception) {
                Log.e("CreationDetail", "查询 MoDeck 拓展失败：${e.message}")
            }
        }
    }

    /** 版本号右侧 MoDeck 标签显隐：extensions 含 modeck（忽略大小写）时显示 */
    private fun updateModeckTag(extensions: List<String>) {
        binding.tvModeckTag.visibility =
            if (extensions.any { it.equals("modeck", ignoreCase = true) }) View.VISIBLE else View.GONE
    }

    /**
     * 拓展标签：单行横向滚动（复用 bg_tag 卡牌样式）。
     * 扩展广场（未经 CCW 审核）的拓展名字前加圆形感叹号，点击弹出风险信息悬浮卡片；
     * 官方内置拓展接口查无记录，不显示感叹号。
     */
    private fun renderExtensions(extensions: List<String>) {
        binding.llExtensions.removeAllViews()
        dismissExtensionRiskPopup()
        val token = ++extensionsRenderToken
        val list = extensions.filter { it.isNotBlank() }
        if (list.isEmpty()) {
            binding.tvExtensionsEmpty.visibility = View.VISIBLE
            return
        }
        binding.tvExtensionsEmpty.visibility = View.GONE
        val items = mutableListOf<ExtensionChipItem>()
        list.forEachIndexed { index, ext ->
            val chip = LinearLayout(this)
            chip.orientation = LinearLayout.HORIZONTAL
            chip.gravity = Gravity.CENTER_VERTICAL
            chip.setBackgroundResource(R.drawable.bg_tag)
            val hPad = dp(8)
            val vPad = dp(3)
            chip.setPadding(hPad, vPad, hPad, vPad)

            val label = TextView(this)
            label.text = ext
            label.setTextColor(ThemeManager.accentColor(this))
            label.textSize = 13f
            chip.addView(label)

            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.marginEnd = dp(8)
            chip.layoutParams = lp
            binding.llExtensions.addView(chip)

            val item = ExtensionChipItem(index, chip)
            items.add(item)

            // 信息按 eid 缓存 24 小时：命中缓存立即回调，过期后重新请求
            ExtensionRiskManager.load(this, ext) { info ->
                if (token != extensionsRenderToken) return@load
                item.resolved = true
                item.info = info
                if (info != null && (chip.childCount == 0 || chip.getChildAt(0) !is ImageView)) {
                    val icon = ImageView(this)
                    icon.setImageResource(R.drawable.ic_ext_unreviewed)
                    val iconLp = LinearLayout.LayoutParams(dp(16), dp(16))
                    iconLp.marginEnd = dp(4)
                    icon.layoutParams = iconLp
                    chip.addView(icon, 0)
                }
                if (info != null) {
                    (chip.getChildAt(0) as? ImageView)?.setColorFilter(extensionWarningColor(info))
                    chip.setOnClickListener { showExtensionRiskPopup(chip, info) }
                }
                reorderExtensionChips(items)
            }
        }
    }

    /**
     * 重排拓展胶囊：未经 CCW 审核（带感叹号）的排前面，官方内置排后面；
     * 组内保持原有顺序；结果尚未返回的暂时居中，避免先跳到官方组再跳回。
     */
    private fun reorderExtensionChips(items: List<ExtensionChipItem>) {
        val sorted = items.sortedWith(
            compareBy<ExtensionChipItem> {
                when {
                    it.resolved && it.info != null -> 0
                    !it.resolved -> 1
                    else -> 2
                }
            }.thenBy { it.index }
        )
        val current = (0 until binding.llExtensions.childCount).map { binding.llExtensions.getChildAt(it) }
        if (current == sorted.map { it.chip }) return
        binding.llExtensions.removeAllViews()
        sorted.forEach { binding.llExtensions.addView(it.chip) }
    }

    /** 感叹号颜色：>4 绿、3~4 黄、<3 红，无评分/0 分灰 */
    private fun extensionWarningColor(info: ExtensionRiskInfo): Int {
        if (info.reviewCount <= 0 || info.averageRating <= 0.0) {
            return ContextCompat.getColor(this, R.color.text_secondary)
        }
        return when {
            info.averageRating > 4.0 -> ContextCompat.getColor(this, R.color.main_green)
            info.averageRating >= 3.0 -> ContextCompat.getColor(this, R.color.ext_risk_yellow)
            else -> ContextCompat.getColor(this, R.color.accent_danger)
        }
    }

    private fun dismissExtensionRiskPopup() {
        extensionRiskPopup?.dismiss()
        extensionRiskPopup = null
    }

    /** 点击感叹号后展示的悬浮卡片：版本、名称、作者、评分、风险标签、精选评价 */
    private fun showExtensionRiskPopup(anchor: View, info: ExtensionRiskInfo) {
        dismissExtensionRiskPopup()
        val card = layoutInflater.inflate(R.layout.popup_extension_risk, null)
        val tvVersion = card.findViewById<TextView>(R.id.tv_ext_version)
        val tvName = card.findViewById<TextView>(R.id.tv_ext_name)
        val tvPublisher = card.findViewById<TextView>(R.id.tv_ext_publisher)
        val rbRating = card.findViewById<RatingBar>(R.id.rb_ext_rating)
        val tvRating = card.findViewById<TextView>(R.id.tv_ext_rating)
        val llTags = card.findViewById<LinearLayout>(R.id.ll_ext_tags)
        val svReview = card.findViewById<ScrollView>(R.id.sv_ext_review)
        val tvReview = card.findViewById<TextView>(R.id.tv_ext_review)
        val tvReviewer = card.findViewById<TextView>(R.id.tv_ext_reviewer)
        // 「点击查看详情」暂隐藏
        card.findViewById<TextView>(R.id.tv_ext_detail).visibility = View.GONE

        if (info.version.isBlank()) {
            tvVersion.visibility = View.GONE
        } else {
            tvVersion.visibility = View.VISIBLE
            tvVersion.text = "V ${info.version}"
        }
        tvName.text = info.name
        if (info.publisherName.isBlank()) {
            tvPublisher.visibility = View.GONE
        } else {
            tvPublisher.visibility = View.VISIBLE
            tvPublisher.text = "@${info.publisherName}"
        }
        val starFilled = ContextCompat.getColor(this, R.color.accent_orange)
        val starEmpty = ContextCompat.getColor(this, R.color.text_secondary)
        rbRating.progressTintList = ColorStateList.valueOf(starFilled)
        rbRating.secondaryProgressTintList = ColorStateList.valueOf(starFilled)
        rbRating.progressBackgroundTintList = ColorStateList.valueOf(starEmpty)
        if (info.reviewCount > 0) {
            rbRating.rating = info.averageRating.toFloat().coerceIn(0f, 5f)
            tvRating.text = String.format(Locale.US, "%.1f (%d 人评分)", info.averageRating, info.reviewCount)
        } else {
            rbRating.rating = 0f
            tvRating.text = "暂无评分"
        }

        llTags.removeAllViews()
        info.tags.forEach { tag -> llTags.addView(buildExtensionTagView(tag)) }
        llTags.visibility = if (info.tags.isEmpty()) View.GONE else View.VISIBLE

        if (info.reviewText.isBlank()) {
            svReview.visibility = View.GONE
        } else {
            svReview.visibility = View.VISIBLE
            tvReview.text = info.reviewText
        }
        if (info.reviewerName.isBlank()) {
            tvReviewer.visibility = View.GONE
        } else {
            tvReviewer.visibility = View.VISIBLE
            tvReviewer.text = "——${info.reviewerName}"
        }

        val popupWidth = dp(280)
        val popup = PopupWindow(
            card,
            popupWidth,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        )
        popup.isOutsideTouchable = true
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.elevation = dp(8).toFloat()

        // 先测量高度，默认显示在胶囊上方；顶部空间不足时改到下方
        val widthSpec = View.MeasureSpec.makeMeasureSpec(popupWidth, View.MeasureSpec.EXACTLY)
        val heightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        card.measure(widthSpec, heightSpec)
        // 评价超过 3 行时限制可视高度，按住评价区域循环上下滚动
        if (info.reviewText.isNotBlank()) {
            val maxReviewHeight = tvReview.lineHeight * 3 + dp(4)
            if (tvReview.height > maxReviewHeight) {
                val svLp = svReview.layoutParams
                svLp.height = maxReviewHeight
                svReview.layoutParams = svLp
                card.measure(widthSpec, heightSpec)
                setupExtensionReviewHoldScroll(svReview, tvReview, popup)
            }
        }
        val popupHeight = card.measuredHeight
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val screenWidth = resources.displayMetrics.widthPixels
        val x = loc[0].coerceAtMost(screenWidth - popupWidth - dp(12)).coerceAtLeast(dp(12))
        var y = loc[1] - popupHeight - dp(6)
        if (y < dp(48)) y = loc[1] + anchor.height + dp(6)

        extensionRiskPopup = popup
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
    }

    /** 长评价按住时在可视区域内循环上下滚动；松手停止并回到顶部 */
    private fun setupExtensionReviewHoldScroll(scroll: ScrollView, content: TextView, popup: PopupWindow) {
        val step = resources.displayMetrics.density * 0.5f
        var pos = 0f
        var dir = 1
        val runnable = object : Runnable {
            override fun run() {
                val max = (content.height - scroll.height).coerceAtLeast(0)
                if (max <= 0) return
                pos += dir * step
                if (pos >= max) {
                    pos = max.toFloat()
                    dir = -1
                } else if (pos <= 0f) {
                    pos = 0f
                    dir = 1
                }
                scroll.scrollTo(0, pos.roundToInt())
                scroll.postDelayed(this, 16L)
            }
        }
        scroll.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    scroll.removeCallbacks(runnable)
                    scroll.scrollTo(0, 0)
                    pos = 0f
                    dir = 1
                    scroll.post(runnable)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    scroll.removeCallbacks(runnable)
                    scroll.scrollTo(0, 0)
                    true
                }
                else -> true
            }
        }
        popup.setOnDismissListener { scroll.removeCallbacks(runnable) }
    }

    /** 悬浮卡片内的评价标签胶囊：安全绿、危险红，其余风险类橙色 */
    private fun buildExtensionTagView(tag: ExtensionReviewTag): TextView {
        val view = TextView(this)
        view.text = "${tag.tag} (${tag.count})"
        view.textSize = 11f
        val (bgRes, colorRes) = when (tag.tag) {
            "安全" -> R.drawable.bg_ext_tag_safe to R.color.main_green
            "危险" -> R.drawable.bg_ext_tag_danger to R.color.accent_danger
            else -> R.drawable.bg_ext_tag_warn to R.color.accent_orange
        }
        view.setBackgroundResource(bgRes)
        view.setTextColor(ContextCompat.getColor(this, colorRes))
        view.setPadding(dp(7), dp(1), dp(7), dp(1))
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        )
        lp.marginEnd = dp(6)
        view.layoutParams = lp
        return view
    }

    /** 字节数转可读大小（B/KB/MB） */
    private fun formatSize(sizeStr: String): String {
        val bytes = sizeStr.toLongOrNull() ?: 0L
        return when {
            bytes >= 1_048_576 -> "${decimal(bytes / 1_048_576.0)}MB"
            bytes >= 1024 -> "${decimal(bytes / 1024.0)}KB"
            else -> "$bytes B"
        }
    }

    // ===================== 游玩时长 =====================

    /**
     * 游玩时长展示：读本地统计（分钟），0 不显示；不足 1 小时显示「<1小时」，
     * 足 1 小时显示 x.x 小时（一位小数）。开关见 设置-外观-显示游玩时长。
     */
    private fun bindPlaytime() {
        val group = binding.groupPlaytime
        val oid = creationOid
        if (!SettingsManager.isShowPlaytimeEnabled(this) || oid.isNullOrBlank()) {
            group.visibility = View.GONE
            return
        }
        thread {
            val minutes = PlaytimeManager.getMinutes(this, oid)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (minutes <= 0) {
                    group.visibility = View.GONE
                    return@runOnUiThread
                }
                binding.tvPlaytime.text = if (minutes < 60) {
                    getString(R.string.detail_playtime_under_hour)
                } else {
                    getString(R.string.detail_playtime_hours, minutes / 60.0)
                }
                group.visibility = View.VISIBLE
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从试玩页返回时刷新游玩时长（bindDetail 不会因返回前台而重跑）
        bindPlaytime()
        // 从自定义按键编辑页返回时刷新预览
        bindCustomKeys()
    }

    /**
     * 信息 Tab 的自定义按键卡片：预览该作品的自定义键位（如有），点击进入编辑页。
     * 作品标题/封面在点击时才读取，详情数据晚于 onResume 回来也能带上。
     */
    private fun bindCustomKeys() {
        val oid = creationOid?.takeIf { it.isNotBlank() } ?: return
        val layout = CustomKeyStore.get(this, oid)
        binding.customKeyPreview.inputEnabled = false
        binding.customKeyPreview.setItems(layout?.items.orEmpty())
        val hasKeys = layout != null && layout.items.isNotEmpty()
        binding.tvCustomKeysPreviewEmpty.visibility = if (hasKeys) View.GONE else View.VISIBLE
        binding.tvCustomKeysState.text = when {
            layout == null || layout.items.isEmpty() -> getString(R.string.custom_keys_not_set)
            !layout.enabled -> getString(R.string.custom_keys_item_count, layout.items.size) + " · " + getString(R.string.custom_keys_disabled)
            else -> getString(R.string.custom_keys_item_count, layout.items.size) + " · " + getString(R.string.custom_keys_enabled)
        }
        // 启用且有按键时状态用强调色，和自定义按键页里的状态点保持一致
        val keysActive = layout != null && layout.items.isNotEmpty() && layout.enabled
        binding.tvCustomKeysState.setTextColor(
            if (keysActive) ThemeManager.accentColor(this)
            else ContextCompat.getColor(this, R.color.text_secondary)
        )
        binding.cardCustomKeys.setOnClickListener {
            startActivity(CustomKeyEditorActivity.intent(this, oid, creationTitle, creationCoverUrl))
        }
    }

    // ===================== 详情数据加载 =====================
    private fun fetchDetail(oid: String) {
        val token = CookieManager.getToken(this) ?: ""
        thread {
            try {
                val url = "https://community-web.ccw.site/creation/detail"
                val jsonBody = """{"oid": "$oid", "accessKey": ""}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val detail = gson.fromJson(json, CreationDetailResponse::class.java).body
                    if (detail != null) {
                        runOnUiThread {
                            if (isFinishing || isDestroyed) return@runOnUiThread
                            bindDetail(detail)
                        }
                    }
                } else {
                    Log.e("CreationDetail", "加载失败：HTTP ${response.code}")
                }
            } catch (e: Exception) {
                Log.e("CreationDetail", "加载作品详情失败：${e.message}", e)
            }
        }
    }

    private fun bindDetail(detail: CreationDetail) {
        // 作品标题（同时作为 comment/create 的 topic.outline）
        creationTitle = detail.title ?: ""
        binding.tvTitle.text = detail.title?.takeIf { it.isNotBlank() } ?: "无标题"
        updateTopTitle(creationTitle)

        // 封面兜底：从链接卡片等不带 coverUrl extra 的入口进入时，用详情数据里的封面字段加载
        if (!coverFromExtra) {
            val coverUrl = detail.featuredCoverLink
                ?: detail.latestCoverLink
                ?: detail.creationRelease?.coverLink
            if (!coverUrl.isNullOrEmpty()) {
                creationCoverUrl = coverUrl
                Glide.with(binding.ivCover)
                    .load(coverUrl)
                    .placeholder(ThemePlaceholder.color(binding.ivCover.context, R.color.divider))
                    .into(binding.ivCover)
            }
        }

        // 已 Pin 的作品：详情数据回来后回写标题/封面，避免「Pin 时详情还没加载完、首页卡片没有封面」
        if (pinned) {
            PinnedWorksManager.updateMeta(this, detail.oid, creationTitle, creationCoverUrl)
        }

        // 浏览量
        binding.tvViews.text = formatCount(detail.viewCount)

        // 更新日期
        binding.tvUpdated.text = formatDate(detail.updatedAt)

        // 游玩时长（本地统计）
        bindPlaytime()

        // 作者
        val student = detail.student
        if (student != null) {
            binding.tvAuthorName.text = student.name?.takeIf { it.isNotBlank() } ?: "未知作者"
            authorOid = student.oid
            if (!student.avatar.isNullOrEmpty()) {
                Glide.with(binding.ivAuthorAvatar)
                    .load(student.avatar)
                    .placeholder(ThemePlaceholder.drawable(binding.ivAuthorAvatar.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(binding.ivAuthorAvatar)
            }
        } else {
            binding.tvAuthorName.text = "未知作者"
        }

        // 点赞 / 收藏 / 改编数
        likeCount = detail.likeCount
        favoriteCount = detail.favoriteCount
        // 未开源作品（sourceOpenLevel == PRIVATE）：改编入口图标换成带斜杠的禁用样式，数字显示"未开源"
        val closedSource = detail.sourceOpenLevel == "PRIVATE"
        binding.tvRemix.text = if (closedSource) "未开源" else formatCount(detail.remixedCount)
        binding.ivRemixIcon.setImageResource(
            if (closedSource) R.drawable.ic_fork_off else R.drawable.ic_fork
        )
        refreshLikeUi()
        refreshFavoriteUi()
        // 投币总数（公开榜单接口；失败时保留 0，已投过币的用户也能借此识别）
        CreationInteractionManager.fetchDonateStatus(this, detail.oid) { total, _, success ->
            if (success) {
                donateCount = total
                refreshDonateUi()
            }
        }
        // 登录后查询当前用户是否已点赞/已收藏（未登录保持未互动外观）
        if (CreationInteractionManager.isLoggedIn(this)) {
            CreationInteractionManager.fetchStatus(this, detail.oid) { isLiked, isFavorited ->
                liked = isLiked
                favorited = isFavorited
                refreshLikeUi()
                refreshFavoriteUi()
            }
        }

        // 作品简介（Markdown 渲染，与个人主页简介 renderIntro 一致）
        val description = detail.description?.takeIf { it.isNotBlank() }
        binding.tvDescription.text = if (description.isNullOrBlank()) {
            getString(R.string.detail_no_description)
        } else {
            renderMarkdown(description, binding.tvDescription)
        }

        // 操作说明（Markdown 渲染，与个人主页简介 renderIntro 一致）+ 版本号
        val release = detail.creationRelease
        val instruction = release?.operatingInstruction?.takeIf { it.isNotBlank() }
        binding.tvInstruction.text = if (instruction.isNullOrBlank()) {
            getString(R.string.detail_no_instruction)
        } else {
            renderMarkdown(instruction, binding.tvInstruction)
        }
        binding.tvVersion.text = release?.customVersion?.takeIf { it.isNotBlank() }
            ?.let { "V$it" }
            ?: "V1.0"
        // 版本号右侧 MoDeck 标签：与工程栏「使用的拓展」同源，后台查最新迭代的 extensions
        fetchModeckTag()

        // 协作作者（teamMemberRespList 为全部作者，剔除与主作者重复的条目）
        renderTeamMembers(detail.teamMemberRespList)
    }

    /** 协作作者：与主创同层级横向排在主创右侧（头像居左，右上昵称、右下角色标签），可横向滑动；点击进成员主页 */
    private fun renderTeamMembers(members: List<CreationTeamMember>?) {
        val list = members.orEmpty()
            .sortedBy { it.priority }
            .filter { it.userOid.isNullOrBlank() || it.userOid != authorOid }
        binding.llTeamMembers.removeAllCollaboratorChips()
        if (list.isEmpty()) return
        val density = resources.displayMetrics.density

        list.forEach { member ->
            val chip = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (12 * density).toInt() }
            }

            // 圆形头像（与主创同尺寸）
            val avatarWrapper = androidx.cardview.widget.CardView(this).apply {
                radius = 20 * density
                cardElevation = 0f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.surface))
                layoutParams = LinearLayout.LayoutParams(
                    (40 * density).toInt(), (40 * density).toInt()
                )
            }
            val iv = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.bg_avatar_placeholder)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            Glide.with(this)
                .load(member.avatar)
                .placeholder(ThemePlaceholder.drawable(this, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(iv)
            avatarWrapper.addView(iv)

            // 右侧：昵称在上，角色标签在下
            val textColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = (8 * density).toInt() }
            }
            val nameTv = TextView(this).apply {
                text = member.name?.takeIf { it.isNotBlank() } ?: "未知用户"
                setTextColor(ContextCompat.getColor(context, R.color.text_primary))
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            }
            val roleTv = TextView(this).apply {
                text = roleLabel(member.role)
                setTextColor(ThemeManager.accentColor(context))
                textSize = 10f
                setBackgroundResource(R.drawable.bg_tag)
                setPadding((5 * density).toInt(), (1 * density).toInt(), (5 * density).toInt(), (1 * density).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (2 * density).toInt()
                }
            }
            textColumn.addView(nameTv)
            textColumn.addView(roleTv)

            chip.addView(avatarWrapper)
            chip.addView(textColumn)
            chip.setOnClickListener {
                val oid = member.userOid
                if (!oid.isNullOrBlank()) openHomepage(oid)
            }
            binding.llTeamMembers.addView(chip)
        }
    }

    private fun android.widget.LinearLayout.removeAllCollaboratorChips() {
        // ll_team_members 的第一个子项是 XML 里的主创块，只清除其后动态添加的协作作者块
        while (childCount > 1) removeViewAt(childCount - 1)
    }
    /** 协作角色文案：常见值映射为中文，未知值原样显示 */
    private fun roleLabel(role: String?): String {
        if (role.isNullOrBlank()) return "成员"
        return when (role.uppercase()) {
            "ALL" -> "全能"
            "PLAN" -> "策划"
            "CODE", "CODING" -> "程序"
            "ART" -> "美术"
            "MUSIC", "AUDIO" -> "音频"
            "STORY", "SCRIPT" -> "剧本"
            "TEST" -> "测试"
            else -> role
        }
    }

    // ===================== 跳转 =====================

    /** 进入作品游玩：用 WebView 加载 https://www.ccw.site/player/{oid}（带登录 Cookie） */
    private fun openPlay() {
        val oid = creationOid ?: return
        if (oid.isBlank()) return
        startActivity(Intent(this, CreationPlayActivity::class.java)
            .putExtra(KEY_CREATION_OID, oid))
    }

    private fun openAuthorHomepage() {
        val oid = authorOid ?: return
        if (oid.isBlank()) return
        startActivity(Intent(this, HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, oid))
    }

    /** 打开他人主页（作者卡片 / 评论用户） */
    private fun openHomepage(oid: String) {
        if (oid.isBlank()) return
        startActivity(Intent(this, HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, oid))
    }

    // ===================== 工具 =====================

    /**
     * Markdown 渲染：复用 MarkdownRenderer（Markdown → 安全 HTML → Spanned）
     * 支持图片语法 ![alt](url) 查看大图，以及 [文本](链接) 可点击（站内跳原生页/站外浏览器）
     */
    private fun renderMarkdown(text: String, target: TextView): Spanned =
        MarkdownRenderer.renderHtml(
            MarkdownRenderer.markdownToHtml(text),
            target,
            onImageClick = { url ->
                startActivity(
                    Intent(this, ImagePreviewActivity::class.java)
                        .putExtra(ImagePreviewActivity.EXTRA_URL, url)
                )
            },
            onLinkClick = { url -> SiteLinkRouter.openOrBrowser(this, url) }
        )

    private fun formatCount(count: Int): String {
        return when {
            count >= 1_000_000 -> "${decimal(count / 1_000_000.0)}m"
            count >= 10_000 -> "${decimal(count / 10_000.0)}w"
            count >= 1_000 -> "${decimal(count / 1_000.0)}k"
            else -> count.toString()
        }
    }

    /** 一位小数，.0 省略 */
    private fun decimal(value: Double): String {
        val rounded = Math.round(value * 10) / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }

    private fun formatDate(timestamp: Long): String {
        if (timestamp <= 0) return "--"
        return SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()).format(Date(timestamp))
    }
}
