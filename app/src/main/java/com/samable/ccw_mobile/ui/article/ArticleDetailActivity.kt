package com.samable.ccw_mobile.ui.article

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.google.android.material.appbar.AppBarLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityArticleDetailBinding
import com.samable.ccw_mobile.model.Comment
import com.samable.ccw_mobile.model.CommentCreateResponse
import com.samable.ccw_mobile.model.Commenter
import com.samable.ccw_mobile.model.CommentPageResponse
import com.samable.ccw_mobile.ui.comment.CommentAdapter
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.utils.AbSigner
import com.samable.ccw_mobile.utils.CommentImageUploader
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.DragTabController
import com.samable.ccw_mobile.utils.EmojiPanelHelper
import com.samable.ccw_mobile.utils.PostInteractionManager
import com.samable.ccw_mobile.utils.ReplyInputBarHelper
import com.samable.ccw_mobile.utils.DraftArticleRenderer
import com.samable.ccw_mobile.utils.MarkdownRenderer
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * 文章详情页
 *
 * 流程：
 * 1. post/search（community-web.ccw.site）用 oid/slug 查文章元数据（得到 slug、title、纯文本正文）
 * 2. 用 slug 请求 learn.ccw.site/article/{slug} 直出的 HTML，
 *    解析最后一个 <script> 内 Next.js payload 中的 article 对象（含 Draft.js 完整正文）
 * 3. 页面解析失败时降级显示 post/search 返回的纯文本正文
 *
 * 标题下方为 Tab 栏（正文 / 评论），支持点击与左右拖拽切换；
 * 评论区照搬作品详情页模式（page_by_topic 分页 + comment/create 发表/回复，subjectType=POST）。
 */
class ArticleDetailActivity : BaseActivity() {

    // 封面沉浸式布局，insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var binding: ActivityArticleDetailBinding

    /** 返回键拦截：正文视频浮层播放中，返回键先关闭浮层 */
    private var inlineVideoBackCallback: OnBackPressedCallback? = null

    /** 正文视频原地内嵌播放器：点击卡片后在页面根布局上叠播放浮层，不跳播放页 */
    private val inlineVideoPlayer by lazy {
        InlineVideoPlayer(this, binding.coordinator, binding.tvBody) { showing ->
            inlineVideoBackCallback?.isEnabled = showing
        }
    }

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
        const val KEY_ARTICLE_OID = "articleOid"
        private const val TAG = "ArticleDetail"
        private const val UA =
            "Mozilla/5.0 (Linux; Android 10) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36"

        /** 投币长按时长：外环进度满即投 10 枚 */
        private const val DONATE_LONG_PRESS_MS = 1500L

        private val gson = Gson()
        private val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    private var articleOid: String? = null

    /** Activity 销毁后丢弃所有 UI 回调 */
    private var destroyed = false

    /** 评论接口使用的文章 oid（接口只认 24 位 oid，不认 slug；从文章数据里解析） */
    private var subjectOid: String? = null

    /** 文章 slug（uuid）：comment/create 的 ext.slug 取自抓包即文章 slug */
    private var articleSlug: String = ""

    /** 正文 WebView 渲染器（设置开启且首次渲染正文时创建） */
    private var articleBodyWebView: ArticleBodyWebView? = null

    /** WebView 初始化失败过：后续正文直接走原生渲染，不再反复尝试 */
    private var webViewSetupFailed = false

    /** 文章标题：comment/create 的 topic.outline */
    private var articleTitle: String = ""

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

    // ===================== Tab（正文 / 评论） =====================
    private val tabs: List<TextView> by lazy {
        listOf(binding.tabBody, binding.tabComments)
    }

    /** 各 Tab 的独立滚动容器：切换只做可见性/位移，滚动位置由各自容器天然记忆 */
    private val sections: List<NestedScrollView> by lazy {
        listOf(binding.scrollBody, binding.scrollComments)
    }

    /** 当前选中栏目，供左右滑动切换 */
    private var currentTabIndex = 0

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false

    /** 拖拽接管后是否已向子视图发过 CANCEL */
    private var dragCancelSent = false

    // 手势驱动的左右拖拽切换（正文 / 评论）；纵向滚动占优的手势不触发
    private val tabSwipe by lazy {
        DragTabController(
            binding.root,
            object : DragTabController.Callbacks {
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

    /**
     * 右上角更多：底部弹窗提供复制/分享文章链接。
     * 链接形态 learn.ccw.site/article/{slug}（与网页端一致）；slug 未解析出时退回 oid，
     * 详情页对两种入参都能打开（见 post/search 加载流程）。
     */
    private fun showShareMenu() {
        val slugOrOid = articleSlug.takeIf { it.isNotBlank() }
            ?: subjectOid?.takeIf { it.isNotBlank() }
            ?: articleOid?.takeIf { it.isNotBlank() }
            ?: return
        com.samable.ccw_mobile.utils.ShareHelper.showLinkActions(
            this,
            articleTitle.ifBlank { null },
            "https://learn.ccw.site/article/$slugOrOid"
        )
    }

    private var topBarCollapsed = false

    /** 顶栏背景当前透明度（0~255），避免滚动时重复设置 */
    private var topBarBgAlpha = -1

    private fun setupTopActionBar() {
        binding.tvTopTitle.visibility = View.INVISIBLE
        // 顶栏背景初始全透明
        setTopBarBgAlpha(0f)
        binding.appBar.addOnOffsetChangedListener { _, verticalOffset ->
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

    private lateinit var commentsAdapter: CommentAdapter
    private val commentsData = mutableListOf<Comment>()
    private var commentsPage = 1
    private var commentsHasMore = true
    private var commentsLoading = false
    private var commentsLoaded = false

    // ===================== 发表评论/回复 =====================

    /** 正在回复的评论；null 表示直接评论文章 */
    private var replyTarget: Comment? = null

    /**
     * 被回复对象所在根评论的 id：回复"楼中楼"时负载需带根评论 parentId；
     * null 表示回复的是根评论本身（负载只带 replyToId）
     */
    private var replyRootParentId: Long? = null
    private var posting = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityArticleDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.topActionBar.bringToFront()
        moveBodyInteractionCardToFixedHost()

        articleOid = intent.getStringExtra(KEY_ARTICLE_OID) ?: ""
        // 入参本身可能是 24 位 oid，可直接作为评论接口的 subjectOid
        if (articleOid?.matches(Regex("^[0-9a-fA-F]{24}$")) == true) {
            subjectOid = articleOid
        }

        binding.ivBack.setOnClickListener { finish() }
        binding.ivMore.setOnClickListener { showShareMenu() }
        setupTopActionBar()

        // 状态栏占位：固定条，保证封面/Tab 栏不顶进状态栏
        ViewCompat.setOnApplyWindowInsetsListener(binding.statusStrip) { v, insets ->
            v.layoutParams.height = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            v.requestLayout()
            insets
        }
        ViewCompat.requestApplyInsets(binding.statusStrip)

        setupTabs()
        setupCommentInput()
        setupComments()
        setupSectionScrollListeners()
        setupBackToTop()
        setupInteraction()

        // 正文视频浮层播放中：返回键先关闭浮层，再走页面默认返回
        inlineVideoBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                inlineVideoPlayer.hide()
            }
        }.also { onBackPressedDispatcher.addCallback(this, it) }

        showLoading()
        loadArticle()
    }

    override fun onPause() {
        inlineVideoPlayer.pause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        inlineVideoPlayer.resume()
    }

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
        if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) dragCancelSent = false
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        destroyed = true
        inlineVideoPlayer.hide()
        articleBodyWebView?.destroy()
        articleBodyWebView = null
        emojiPanel?.release()
        // 清掉待触发的长按回调与进度动画：先置「非按下」再取消，
        // 避免 cancel() 触发的 onAnimationEnd 在销毁途中误投币
        donatePressActive = false
        donateLongPressMode = false
        donateLongPressRunnable?.let { binding.root.removeCallbacks(it) }
        donateLongPressRunnable = null
        donateProgressAnimator?.cancel()
        donateProgressAnimator = null
        super.onDestroy()
    }

    // ===================== Tab 切换 =====================

    /** 将正文互动卡片移到页面底部宿主，使其不随正文滚动。 */
    private fun moveBodyInteractionCardToFixedHost() {
        val bodyContent = binding.scrollBody.getChildAt(0) as? ViewGroup ?: return
        val card = bodyContent.getChildAt(0) ?: return
        val host = findViewById<ViewGroup>(R.id.body_interaction_host) ?: return
        bodyContent.removeView(card)
        host.addView(card)
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val bottomPadding = card.height + dp(12)
            if (bodyContent.paddingBottom != bottomPadding) {
                bodyContent.setPadding(
                    bodyContent.paddingLeft,
                    bodyContent.paddingTop,
                    bodyContent.paddingRight,
                    bottomPadding
                )
            }
            updateBackToTopPosition()
        }
        card.post {
            val bottomPadding = card.height + dp(12)
            bodyContent.setPadding(
                bodyContent.paddingLeft,
                bodyContent.paddingTop,
                bodyContent.paddingRight,
                bottomPadding
            )
            updateBackToTopPosition()
        }
    }

    private fun updateBackToTopPosition() {
        if (currentTabIndex != 0) return
        val container = findViewById<View>(R.id.back_to_top_container)
        val host = findViewById<View>(R.id.body_interaction_host)
        val hostHeight = if (host.visibility == View.VISIBLE) host.height + dp(24) else 0
        container.translationY = -hostHeight.toFloat()
    }

    private fun setupTabs() {
        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        // 默认选中"正文"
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
        findViewById<View>(R.id.body_interaction_host).visibility =
            if (index == 0) View.VISIBLE else View.GONE
        updateBackToTopPosition()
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

        // 首次切到评论 Tab 时懒加载第一页（文章数据未就绪时等 showArticle 回调补触发）
        if (index == 1 && !commentsLoaded) {
            loadComments(1)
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

    /** 指示器单格宽度 = (屏幕宽度 - 左右边距32dp) / 2 */
    private fun indicatorWidth(): Float =
        (resources.displayMetrics.widthPixels - dp(32)) / 2f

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

    // ===================== 点赞 / 收藏 / 投币 =====================

    private fun setupInteraction() {
        binding.btnPostLike.setOnClickListener { onPostLikeClick() }
        binding.btnPostFavorite.setOnClickListener { onPostFavoriteClick() }
        setupPostDonateGesture()
        refreshPostLikeUi()
        refreshPostFavoriteUi()
        refreshPostDonateUi()
    }

    /** 文章数据就绪后刷新计数，并（登录后）查询互动状态 */
    private fun bindInteractionForArticle(oid: String?, likeTotal: Int?, favoriteTotal: Int?) {
        // 计数优先用 post/search 摘要里已带的 likeCount；收藏数走 post/favorite/stats 异步补齐
        likeTotal?.let { if (likeCount == 0) { likeCount = it; refreshPostLikeUi() } }
        val id = oid ?: return
        // 公开计数接口更准（含最新值），拉取后覆盖
        PostInteractionManager.fetchCounts(this, id) { like, favorite, donate ->
            like?.let { likeCount = it; refreshPostLikeUi() }
            favorite?.let { favoriteCount = it; refreshPostFavoriteUi() }
            donate?.let { donateCount = it; refreshPostDonateUi() }
        }
        if (PostInteractionManager.isLoggedIn(this)) {
            PostInteractionManager.fetchStatus(this, id) { isLiked, isFavorited, _, success ->
                // 仅在检测成功时应用：失败时保留当前状态，避免把已赞/已藏刷新成未互动
                if (!success) return@fetchStatus
                liked = isLiked
                favorited = isFavorited
                refreshPostLikeUi()
                refreshPostFavoriteUi()
            }
        }
    }

    /** 点赞：接口无取消，已赞时仅提示 */
    private fun onPostLikeClick() {
        if (likeBusy) return
        val oid = subjectOid ?: return
        if (!PostInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        if (liked) {
            Toast.makeText(this, R.string.toast_already_liked, Toast.LENGTH_SHORT).show()
            return
        }
        likeBusy = true
        PostInteractionManager.like(this, oid) { success ->
            likeBusy = false
            if (success) {
                liked = true
                likeCount += 1
                refreshPostLikeUi(animate = true)
                Toast.makeText(this, "点赞成功", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "点赞失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 收藏 / 取消收藏：按当前状态取反，成功后本地增减计数 */
    private fun onPostFavoriteClick() {
        if (favoriteBusy) return
        val oid = subjectOid ?: return
        if (!PostInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        val target = !favorited
        favoriteBusy = true
        PostInteractionManager.setFavorite(this, oid, target) { success ->
            favoriteBusy = false
            if (success) {
                favorited = target
                favoriteCount = if (target) favoriteCount + 1 else (favoriteCount - 1).coerceAtLeast(0)
                refreshPostFavoriteUi(animate = true)
                Toast.makeText(this, if (target) "收藏成功" else "已取消收藏", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, "操作失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * 投币手势：
     * - 单击（未达到长按阈值）投 1 枚金币；
     * - 长按（超过系统长按阈值）后，投币图标外环出现进度条，1.5 秒填满即投 10 枚；
     * - 长按期间未填满就松开、或手指滑出按钮范围，则取消且不投币，进度环复位。
     */
    private fun setupPostDonateGesture() {
        val btn = binding.btnPostDonate
        btn.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (donateBusy) return@setOnTouchListener true
                    if (!PostInteractionManager.isLoggedIn(this)) {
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
                    // 仅「按下且未进入长按」时抬起算单击投 1 枚；长按/已取消则不再投币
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
        val v = binding.btnPostDonate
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
                    // cancel() 同样会回调 onAnimationEnd，用 donatePressActive 守卫：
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
        val oid = subjectOid ?: return
        if (donateBusy) return
        if (!PostInteractionManager.isLoggedIn(this)) {
            Toast.makeText(this, R.string.toast_login_required, Toast.LENGTH_SHORT).show()
            return
        }
        donateBusy = true
        PostInteractionManager.donate(this, oid, bucks) { success, msg ->
            donateBusy = false
            if (success) {
                donateCount += bucks
                refreshPostDonateUi(animate = true)
                Toast.makeText(this, "已投 $bucks 枚金币", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this, msg?.takeIf { it.isNotBlank() } ?: "投币失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshPostLikeUi(animate: Boolean = false) {
        binding.ivPostLikeIcon.setImageResource(if (liked) R.drawable.ic_like_filled else R.drawable.ic_like)
        binding.tvPostLikeCount.text = formatCount(likeCount)
        if (animate) bounce(binding.ivPostLikeIcon)
    }

    private fun refreshPostFavoriteUi(animate: Boolean = false) {
        binding.ivPostFavoriteIcon.setImageResource(
            if (favorited) R.drawable.ic_favorite_filled else R.drawable.ic_favorite
        )
        binding.tvPostFavoriteCount.text = formatCount(favoriteCount)
        if (animate) bounce(binding.ivPostFavoriteIcon)
    }

    private fun refreshPostDonateUi(animate: Boolean = false) {
        binding.tvPostDonateCount.text = formatCount(donateCount)
        if (animate) bounce(binding.ivPostDonateIcon)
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
            onImageClick = { url -> openImagePreview(url) }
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
        val oid = subjectOid ?: return
        if (commentsLoading || !commentsHasMore) return
        // commentsLoaded 只作为"首页是否已加载"的懒加载闩（切 Tab 时调用方据此决定是否拉第 1 页），
        // 不能拦截 page>1 的加载更多，否则滑到底永远不触发下一页
        if (page == 1) commentsLoaded = true
        commentsLoading = true

        thread {
            try {
                val offset = (page - 1) * 20
                // 服务端的实际偏移 = offset + (page-1)*perPage，两个参数会叠加：
                // 若同时传 offset=(page-1)*20 和 page，第 2 页会被跳到 offset=40 而返回空数据，
                // 表现为"滑到底加载不出下一页"。因此只传 offset，不传 page
                val url = "https://community-web.ccw.site/comment/page_by_topic?offset=$offset&perPage=20&sortField=createdAt&sortType=DESC"
                val jsonBody = """{"subjectOid": "$oid", "subjectType": "POST", "sectionType": "COMMENT"}""".trimIndent()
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

                    onUi {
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
                    onUi { commentsLoading = false; commentsLoaded = false }
                }
            } catch (e: Exception) {
                Log.e(TAG, "加载评论失败：${e.message}")
                onUi { commentsLoading = false; commentsLoaded = false }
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
        binding.commentInputBar.addOnLayoutChangeListener { v, _, top, _, bottom, _, oldTop, _, oldBottom ->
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
        if (currentTabIndex == 1) {
            findViewById<View>(R.id.back_to_top_container).translationY = -barPad.toFloat()
        } else {
            updateBackToTopPosition()
        }
    }

    /**
     * 发表评论或回复：POST comment/create（带 a/b 签名）。
     * 负载结构取自网页端抓包（subjectType=POST）：直接评论文章不带 replyToId；
     * 回复根评论只带 replyToId；回复"楼中楼"额外带根评论 parentId。topic.outline 为文章标题。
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
        val oid = subjectOid
        if (oid.isNullOrEmpty()) {
            Toast.makeText(this, "文章信息加载中，请稍后再试", Toast.LENGTH_SHORT).show()
            return
        }
        if (posting) return
        posting = true
        binding.btnSend.isEnabled = false

        val target = replyTarget
        val rootParentId = replyRootParentId
        val myName = CookieManager.getProfileName(this) ?: ""
        val myAvatar = CookieManager.getProfileAvatar(this) ?: ""

        val payload = JsonObject().apply {
            add("commenter", JsonObject().apply {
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
            // 文章评论负载与作品不同：文章 slug 必须嵌在 topic.ext 内。
            // 若把它放在顶层 ext（{ext:{slug}}）服务端会判为非法负载并返回内部错误，导致评论/回复全部失败。
            add("topic", JsonObject().apply {
                addProperty("outline", articleTitle)
                addProperty("subjectType", "POST")
                addProperty("subjectOid", oid)
                if (articleSlug.isNotBlank()) {
                    add("ext", JsonObject().apply {
                        addProperty("slug", articleSlug)
                    })
                }
            })
        }
        val jsonBody = gson.toJson(payload)

        thread {
            try {
                val cookie = "token=$token"
                val (a, b) = AbSigner.sign(jsonBody, cookie)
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

                onUi {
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
                            // 直接评论文章：列表按时间倒序，重新拉第一页把新评论置顶
                            exitReplyMode()
                            commentsHasMore = true
                            commentsPage = 1
                            commentsLoaded = false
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
                Log.e(TAG, "发表评论失败：${e.message}")
                onUi {
                    posting = false
                    binding.btnSend.isEnabled = true
                    Toast.makeText(this, "发送失败：网络错误", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // ===================== 滚动辅助 =====================

    /** 各 Tab 独立滚动容器：滚动事件统一走这里（评论加载更多 + 回到顶部按钮显隐） */
    private fun setupSectionScrollListeners() {
        sections.forEachIndexed { index, section ->
            section.setOnScrollChangeListener { _, _, scrollY, _, oldScrollY ->
                setupAutoLoadMore(scrollY, oldScrollY)
                findViewById<View>(R.id.back_to_top).visibility =
                    if (scrollY > 0) View.VISIBLE else View.GONE
            }
            if (index == 1) {
                // 评论内容不足一屏时列表不可滚动，上面的滚动监听永远不会触发，加载更多就会失效；
                // 每次布局完成后检查：不可滚动且还有下一页就继续拉取（与个人主页留言板同款补偿）
                section.getChildAt(0)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    if (currentTabIndex == 1 && section.visibility == View.VISIBLE) {
                        fillCommentsIfShort()
                    }
                }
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

    /** 当前 Tab 的滚动容器接近底部时提前加载下一页评论（预取，不必滑到底） */
    private fun setupAutoLoadMore(scrollY: Int, oldScrollY: Int) {
        // 仅向下滚动触发，避免内容不足一屏或回滚时连环加载
        if (scrollY <= oldScrollY) return
        // 只有评论 Tab 才续拉评论；sectionComments 自身从未切换过可见性（切换的是外层 scrollComments），不能用它判断
        if (currentTabIndex != 1) return
        val scrollView = sections[currentTabIndex]
        val content = scrollView.getChildAt(0) ?: return
        // 预取：距底部还剩不到两屏就开始拉下一页，用户滑到底前数据已就绪
        if (scrollY + scrollView.height < content.height - scrollView.height * 2) return
        loadComments(commentsPage + 1, chainNext = true)
    }

    /**
     * 评论内容不足一屏时继续加载下一页：scroll_comments 开了 fillViewport，
     * 不足一屏时 child.height == scrollView.height（相等，不可滚动），
     * 可滚动时 child.height 更高（由滚动监听接管，不再走这里）。
     */
    private fun fillCommentsIfShort() {
        // 首页评论还没拉到（含加载失败被复位的情形）时不允许直接续拉第 2 页
        if (!commentsLoaded) return
        val scrollView = sections[1]
        val child = scrollView.getChildAt(0) ?: return
        if (child.height > scrollView.height) return
        loadComments(commentsPage + 1, chainNext = true)
    }

    // ===================== 网络与解析 =====================

    private fun loadArticle() {
        val raw = articleOid?.trim().orEmpty()
        if (raw.isEmpty()) {
            showError(getString(R.string.article_load_failed, "缺少文章 ID"))
            return
        }
        thread {
            try {
                // 入参可能是 oid（24 位 hex），也可能是 learn 页面路径里的 slug（UUID）。
                // post/search 的 oids 只认 oid，所以先尝试当 oid 查摘要（顺带拿到 slug 与兜底元数据）；
                // 查不到时把入参本身当作 slug 直接抓页面。
                val summary = queryArticleSummary(raw)
                val slug = safeString(summary?.get("slug"))
                    ?.takeIf { it.isNotBlank() }
                    ?: raw
                // 评论负载 ext.slug：文章 slug（uuid 形态）。post/search 未命中时入参本身就可能是 slug
                articleSlug = slug.takeIf { it.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) } ?: ""
                val pageArticle = fetchPageArticleWithRetry(slug)

                when {
                    // 优先用页面 Draft.js 正文
                    pageArticle != null -> onUi { showArticle(pageArticle, summary) }
                    // 页面抓取失败但摘要查询成功：降级为 summary 纯文本
                    summary != null -> onUi { showArticleFallback(summary) }
                    else -> onUi { showError(getString(R.string.article_load_failed, "文章不存在或已下架")) }
                }
            } catch (e: Exception) {
                Log.e(TAG, "加载文章失败", e)
                onUi { showError(getString(R.string.article_load_failed, e.message ?: "未知错误")) }
            }
        }
    }

    /** community-web.ccw.site/post/search，返回第一条文章数据或 null */
    private fun queryArticleSummary(id: String): JsonObject? {
        val url = "https://community-web.ccw.site/post/search?sortType=DESC"
        val body = """{"oids": ${gson.toJson(listOf(id))}}"""
        val request = Request.Builder()
            .url(url)
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val json = response.body?.string() ?: return null
            return try {
                val root = gson.fromJson(json, JsonObject::class.java)
                root.getAsJsonObject("body")
                    ?.getAsJsonArray("data")
                    ?.firstOrNull()
                    ?.takeIf { it.isJsonObject }
                    ?.asJsonObject
            } catch (e: Exception) {
                Log.e(TAG, "解析 post/search 失败", e)
                null
            }
        }
    }

    /**
     * 页面抓取失败时重试一次再放弃：learn 页面偶发首次返回的 HTML 不含正文数据
     * （SSR 未就绪/网关抖动），重试通常能拿到完整页面；这是「第一次进详情页渲染不出文章」
     * 的兜底。pageArticle 解析失败会降级为 summary 纯文本，体验差，值得多花一次请求。
     */
    private fun fetchPageArticleWithRetry(slug: String): JsonObject? {
        fetchPageArticle(slug)?.let { return it }
        try {
            Thread.sleep(800)
        } catch (_: InterruptedException) {
            // 线程被中断（页面销毁）也不再重试
        }
        return fetchPageArticle(slug)
    }

    /** learn.ccw.site/article/{slug} 页面里的 article 对象；解析失败返回 null */
    private fun fetchPageArticle(slug: String): JsonObject? {
        val encoded = URLEncoder.encode(slug, "UTF-8").replace("+", "%20")
        val request = Request.Builder()
            .url("https://learn.ccw.site/article/$encoded")
            .header("User-Agent", UA)
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val html = response.body?.string() ?: return null
            return ArticlePageParser.extractArticle(html)
        }
    }

    // ===================== UI 状态 =====================

    /** 主线程执行 UI 回调：包一层兜底，渲染异常不再导致崩溃 */
    private fun onUi(block: () -> Unit) {
        if (destroyed) return
        runOnUiThread {
            if (destroyed) return@runOnUiThread
            try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "UI 渲染异常（已捕获）", e)
                showError(getString(R.string.article_load_failed, "渲染失败"))
            }
        }
    }

    private fun showLoading() {
        binding.progressBar.visibility = View.VISIBLE
        binding.tvError.visibility = View.GONE
        binding.coordinator.visibility = View.GONE
    }

    private fun showError(message: String) {
        binding.progressBar.visibility = View.GONE
        binding.tvError.visibility = View.VISIBLE
        binding.tvError.text = message
        binding.coordinator.visibility = View.GONE
    }

    /** summary 可能为 null（直接以 slug 打开、post/search 未命中时） */
    private fun showArticle(article: JsonObject, summary: JsonObject?) {
        binding.progressBar.visibility = View.GONE
        binding.tvError.visibility = View.GONE
        binding.coordinator.visibility = View.VISIBLE

        articleTitle = safeString(article.get("title"))
            ?.trim().orEmpty().ifBlank {
                safeString(summary?.get("title"))?.trim().orEmpty().ifBlank { "无标题" }
            }
        binding.tvTitle.text = articleTitle
        updateTopTitle(articleTitle)
        // 评论接口只认 oid：从文章数据里取；入参本来可能是 slug，这里以数据为准
        resolveSubjectOid(article.get("oid") ?: summary?.get("oid"))

        bindCover(article, summary)
        bindMeta(article, summary)
        bindInteractionForArticle(subjectOid, safeInt(summary?.get("likeCount")), null)

        // 正文：Draft.js raw JSON → 安全 HTML → Spanned（图片 + 可点击链接 + 作品/用户卡片）
        renderArticleBody(extractRawContent(article))

        // 数据就绪前用户已切到评论 Tab：此刻补触发首次加载
        if (currentTabIndex == 1 && !commentsLoaded) {
            loadComments(1)
        }
    }

    /**
     * 渲染文章正文。
     *
     * 正文里可能有作品卡片 / 用户卡片：卡片高度依赖拉取到的内容（封面、标题行数），
     * 所以先正常渲染（label 顶一下），数据到位后再整体重排一次，并保持阅读位置，
     * 避免卡片在首帧被按占位高度裁切。
     */
    private fun renderArticleBody(rawContent: String?) {
        // 设置「文章 > webview 渲染内容」开启时优先用 WebView 渲染正文；
        // 渲染器不可用（系统 WebView 异常）或正文为空时回落到原生渲染
        if (SettingsManager.isArticleWebViewRenderEnabled(this) && renderBodyWithWebView(rawContent)) {
            return
        }
        showNativeBody()
        val html = DraftArticleRenderer.toHtml(rawContent)
        if (html.isBlank()) {
            binding.tvBody.text = getString(R.string.article_empty_body)
            return
        }
        bindBodyHtml(html)

        val cards = DraftArticleRenderer.collectCards(rawContent)
        if (cards.isEmpty()) return
        ArticleCards.prefetch(this, cards.map { ArticleCards.Ref(it.kind, it.oid, it.label) }) { changed ->
            if (!changed || destroyed) return@prefetch
            val scrolled = binding.scrollBody.scrollY
            bindBodyHtml(html)
            if (scrolled > 0) {
                binding.scrollBody.post { binding.scrollBody.scrollTo(0, scrolled) }
            }
        }
    }

    /** 正文改由 WebView 渲染；返回 false 表示渲染器不可用，调用方回落原生渲染 */
    private fun renderBodyWithWebView(rawContent: String?): Boolean {
        if (rawContent.isNullOrBlank()) return false
        val renderer = bodyWebView() ?: return false
        binding.tvBody.visibility = View.GONE
        binding.webBody.visibility = View.VISIBLE
        renderer.render(rawContent)

        // 卡片（作品 / 用户）数据到位后重渲染一次，与原生渲染的预取策略一致
        val cards = DraftArticleRenderer.collectCards(rawContent)
        if (cards.isEmpty()) return true
        ArticleCards.prefetch(this, cards.map { ArticleCards.Ref(it.kind, it.oid, it.label) }) { changed ->
            if (!changed || destroyed) return@prefetch
            // 卡片补全后整体重渲染，尽量保持当前阅读位置
            val scrolled = binding.scrollBody.scrollY
            renderer.render(rawContent)
            if (scrolled > 0) {
                binding.scrollBody.post { binding.scrollBody.scrollTo(0, scrolled) }
            }
        }
        return true
    }

    /** 正文回到原生 TextView 渲染（WebView 隐藏） */
    private fun showNativeBody() {
        binding.tvBody.visibility = View.VISIBLE
        binding.webBody.visibility = View.GONE
    }

    /** 正文 WebView 渲染器（首次用到时才创建；创建失败返回 null） */
    private fun bodyWebView(): ArticleBodyWebView? {
        articleBodyWebView?.let { return if (it.isAvailable) it else null }
        if (webViewSetupFailed) return null
        val created = try {
            ArticleBodyWebView(this, binding.webBody, object : ArticleBodyWebView.Listener {
                override fun onOpenImage(url: String) = openImagePreview(url)

                override fun onOpenVideo(url: String, title: String) {
                    startActivity(
                        Intent(this@ArticleDetailActivity, VideoPlayerActivity::class.java)
                            .putExtra(VideoPlayerActivity.EXTRA_URL, url)
                    )
                }

                override fun onOpenCard(kind: String, oid: String) = openCardTarget(kind, oid)
            })
        } catch (e: Exception) {
            Log.e(TAG, "正文 WebView 创建失败，回落原生渲染", e)
            null
        }
        if (created == null || !created.isAvailable) {
            webViewSetupFailed = true
            return null
        }
        articleBodyWebView = created
        return created
    }

    /** HTML → Spanned 并写入正文控件 */
    private fun bindBodyHtml(html: String) {
        binding.tvBody.text = MarkdownRenderer.renderHtml(
            html,
            binding.tvBody,
            clickable = true,
            onImageClick = ::openImagePreview,
            onLinkClick = { url -> SiteLinkRouter.openOrBrowser(this, url) },
            onVideoClick = { url, title, anchorProvider -> inlineVideoPlayer.show(url, title, anchorProvider) },
            onCardClick = ::openCardTarget,
            // 独占一行的链接渲染成通栏卡片，与编辑页实时预览一致
            standaloneLinkCards = true
        )
    }

    /** 正文里的作品/用户卡片点击跳转：作品 → 作品详情页，用户 → 用户主页 */
    private fun openCardTarget(kind: String, oid: String) {
        if (oid.isBlank()) return
        val intent = if (kind == ArticleCards.WORK) {
            Intent(this, com.samable.ccw_mobile.ui.creation.CreationDetailActivity::class.java)
                .putExtra(com.samable.ccw_mobile.ui.creation.CreationDetailActivity.KEY_CREATION_OID, oid)
        } else {
            Intent(this, HomepageActivity::class.java)
                .putExtra(HomepageActivity.KEY_STUDENT_OID, oid)
        }
        startActivity(intent)
    }

    /** 页面解析失败时的兜底：summary 里的纯文本正文（按行拆分展示） */
    private fun showArticleFallback(summary: JsonObject) {
        binding.progressBar.visibility = View.GONE
        binding.tvError.visibility = View.GONE
        binding.coordinator.visibility = View.VISIBLE

        articleTitle = safeString(summary.get("title"))
            ?.trim().orEmpty().ifBlank { "无标题" }
        binding.tvTitle.text = articleTitle
        updateTopTitle(articleTitle)
        resolveSubjectOid(summary.get("oid"))
        bindCover(summary, null)
        bindMeta(summary, null)
        bindInteractionForArticle(subjectOid, safeInt(summary.get("likeCount")), null)

        val plainText = safeString(summary.get("content"))?.trim().orEmpty()
        // 兜底正文是纯文本，直接走原生渲染（WebView 渲染器只负责正式正文）
        showNativeBody()
        if (plainText.isBlank()) {
            binding.tvBody.text = getString(R.string.article_empty_body)
        } else {
            // 纯文本 → 按行转 <p> 段落安全渲染
            val html = plainText.split("\n")
                .joinToString("") { line -> "<p>${line.trim()}</p>" }
            binding.tvBody.text = MarkdownRenderer.renderHtml(html, binding.tvBody, onImageClick = { openImagePreview(it) })
        }

        if (currentTabIndex == 1 && !commentsLoaded) {
            loadComments(1)
        }
    }

    /** 评论接口 subjectOid：优先文章数据里的 oid（须为 24 位 hex） */
    private fun resolveSubjectOid(element: JsonElement?) {
        val oid = safeString(element)?.trim().orEmpty()
        if (oid.matches(Regex("^[0-9a-fA-F]{24}$"))) {
            subjectOid = oid
        }
    }

    private fun openImagePreview(url: String) {
        startActivity(Intent(this, ImagePreviewActivity::class.java).putExtra(ImagePreviewActivity.EXTRA_URL, url))
    }

    /** 绑定文章封面；页面数据优先，post/search 摘要作为回退。 */
    private fun bindCover(primary: JsonObject, fallback: JsonObject?) {
        val imageUrl = safeObject(primary, "featureImage")?.let { safeString(it.get("url")) }
            ?.takeIf { it.isNotBlank() }
            ?: fallback?.let { safeObject(it, "featureImage")?.let { image -> safeString(image.get("url")) } }
                ?.takeIf { it.isNotBlank() }

        Glide.with(binding.ivCover)
            .load(imageUrl)
            .placeholder(R.drawable.article_default_cover)
            .error(R.drawable.article_default_cover)
            .into(binding.ivCover)
    }

    /** 填充元信息：作者 + 带图标的日期/浏览/评论（样式参考作品详情页） */
    private fun bindMeta(primary: JsonObject, fallback: JsonObject?) {
        val authorName = safeObject(primary, "author")?.get("name")?.takeIf { it.isJsonPrimitive }?.asString
            ?.takeIf { it.isNotBlank() }
            ?: fallback?.let { safeObject(it, "author")?.get("name")?.takeIf { el -> el.isJsonPrimitive }?.asString }
            ?: "匿名作者"
        val authorAvatar = safeObject(primary, "author")?.get("avatar")?.takeIf { it.isJsonPrimitive }?.asString
            ?.takeIf { it.isNotBlank() }
            ?: fallback?.let { safeObject(it, "author")?.get("avatar")?.takeIf { el -> el.isJsonPrimitive }?.asString }
                ?.takeIf { it.isNotBlank() }
        val authorOid = safeObject(primary, "author")?.get("oid")?.takeIf { it.isJsonPrimitive }?.asString
            ?.takeIf { it.isNotBlank() }
            ?: fallback?.let { safeObject(it, "author")?.get("oid")?.takeIf { el -> el.isJsonPrimitive }?.asString }
                ?.takeIf { it.isNotBlank() }
            ?: safeString(primary.get("authorOid"))?.takeIf { it.isNotBlank() }
            ?: safeString(fallback?.get("authorOid"))?.takeIf { it.isNotBlank() }
        val timeMillis = parseTimeMillis(
            primary.get("publishedAt") ?: primary.get("createdAt")
        ) ?: fallback?.let { parseTimeMillis(it.get("publishedAt") ?: it.get("createdAt")) } ?: 0L
        val date = if (timeMillis > 0) {
            SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(timeMillis))
        } else null
        val viewCount = safeInt(primary.get("pageView"))
            ?: fallback?.let { safeInt(it.get("viewCount")) } ?: 0
        val commentCount = safeInt(primary.get("commentCount"))
            ?: fallback?.let { safeInt(it.get("commentCount")) } ?: 0

        binding.tvAuthor.text = authorName
        Glide.with(binding.ivAuthorAvatar)
            .load(authorAvatar)
            .placeholder(R.drawable.bg_avatar_placeholder)
            .error(R.drawable.bg_avatar_placeholder)
            .circleCrop()
            .into(binding.ivAuthorAvatar)
        // 点击作者头像 / 昵称 → 作者个人主页（无作者 oid 时不可点）
        val openAuthorListener = authorOid?.let { oid ->
            View.OnClickListener {
                startActivity(
                    Intent(this, HomepageActivity::class.java)
                        .putExtra(HomepageActivity.KEY_STUDENT_OID, oid)
                )
            }
        }
        binding.tvAuthor.setOnClickListener(openAuthorListener)
        binding.ivAuthorAvatar.setOnClickListener(openAuthorListener)

        if (date != null) {
            binding.tvDate.text = date
            binding.ivIconDate.visibility = View.VISIBLE
            binding.tvDate.visibility = View.VISIBLE
        } else {
            binding.ivIconDate.visibility = View.GONE
            binding.tvDate.visibility = View.GONE
        }

        if (viewCount > 0) {
            binding.tvViews.text = formatCount(viewCount)
            binding.ivIconViews.visibility = View.VISIBLE
            binding.tvViews.visibility = View.VISIBLE
        } else {
            binding.ivIconViews.visibility = View.GONE
            binding.tvViews.visibility = View.GONE
        }

        if (commentCount > 0) {
            binding.tvComments.text = formatCount(commentCount)
            binding.ivIconComments.visibility = View.VISIBLE
            binding.tvComments.visibility = View.VISIBLE
        } else {
            binding.ivIconComments.visibility = View.GONE
            binding.tvComments.visibility = View.GONE
        }
    }

    // ===================== 安全访问器 =====================

    /** 安全读取字符串：仅当是原始 JSON 值才返回，否则 null（不会抛异常） */
    private fun safeString(element: JsonElement?): String? =
        element?.takeIf { it.isJsonPrimitive }?.asString

    /** 安全读取 Int：兼容数字/字符串数字，解析失败返回 null */
    private fun safeInt(element: JsonElement?): Int? {
        if (element == null || !element.isJsonPrimitive) return null
        return try {
            when {
                element.asJsonPrimitive.isNumber -> element.asInt
                else -> element.asString.trim().toDoubleOrNull()?.toInt()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 安全读取 Long：兼容数字/字符串数字，解析失败返回 null */
    private fun safeLong(element: JsonElement?): Long? {
        if (element == null || !element.isJsonPrimitive) return null
        return try {
            when {
                element.asJsonPrimitive.isNumber -> element.asLong
                else -> element.asString.trim().toDoubleOrNull()?.toLong()
            }
        } catch (_: Exception) {
            null
        }
    }

    /** 安全读取嵌套对象：仅当是 JSON 对象才返回，否则 null */
    private fun safeObject(obj: JsonObject, key: String): JsonObject? =
        obj.get(key)?.takeIf { it.isJsonObject }?.asJsonObject

    /**
     * 兼容多种时间戳格式，统一返回 epoch millis（解析失败返回 null）：
     * - 毫秒数字（如 1690000000000）
     * - 字符串数字（如 "1690000000000"）
     * - 秒级数字（如 1690000000）
     * - 日期字符串（如 "2023-07-22 12:34:56" / "2023-07-22T12:34:56" / "2023-07-22"）
     */
    private fun parseTimeMillis(element: JsonElement?): Long? {
        // 1. 尝试数字 / 字符串数字 → epoch millis（10 位秒级自动转 13 位毫秒）
        val raw = safeLong(element) ?: safeString(element)?.trim()?.toLongOrNull()
        if (raw != null) {
            val millis = if (raw in 1_000_000_000L..9_999_999_999L) raw * 1000L else raw
            if (millis > 0) return millis
        }

        // 2. 日期字符串：尝试常见格式
        val text = safeString(element)?.trim() ?: return null
        val formats = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy/MM/dd HH:mm:ss",
            "yyyy-MM-dd"
        )
        for (format in formats) {
            try {
                return SimpleDateFormat(format, Locale.getDefault()).parse(text)?.time
            } catch (_: Exception) {
                // 尝试下一个格式
            }
        }
        return null
    }

    /**
     * 提取正文原始 JSON 字符串：
     * - content 是字符串 → 原样返回
     * - content 是 JSON 对象（Draft 原始结构）→ 序列化回字符串返回
     * - 其它 → null
     */
    private fun extractRawContent(article: JsonObject): String? {
        val content = article.get("content") ?: return null
        return when {
            content.isJsonPrimitive -> content.asString
            content.isJsonObject || content.isJsonArray -> gson.toJson(content)
            else -> null
        }
    }

    private fun formatCount(count: Int): String = when {
        count >= 10000 -> String.format(Locale.getDefault(), "%.1fw", count / 10000.0)
        count >= 1000 -> String.format(Locale.getDefault(), "%.1fk", count / 1000.0)
        else -> count.toString()
    }
}
