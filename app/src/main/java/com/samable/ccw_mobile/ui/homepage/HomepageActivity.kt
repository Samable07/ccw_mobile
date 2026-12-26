package com.samable.ccw_mobile.ui.homepage

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Spanned
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.google.android.material.appbar.AppBarLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityHomepageBinding
import com.samable.ccw_mobile.model.ApprovalListResponse
import com.samable.ccw_mobile.model.ApprovalTagRelation
import com.samable.ccw_mobile.model.Comment
import com.samable.ccw_mobile.model.CommentCreateResponse
import com.samable.ccw_mobile.model.Commenter
import com.samable.ccw_mobile.model.CommentPageResponse
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.ArticleSearchResponse
import com.samable.ccw_mobile.model.SearchResponse
import com.samable.ccw_mobile.model.StudentDetailResponse
import com.samable.ccw_mobile.model.StudentProfileResponse
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.comment.CommentAdapter
import com.samable.ccw_mobile.ui.article.ImagePreviewActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.follow.FollowListActivity
import com.samable.ccw_mobile.ui.search.ArticleAdapter
import com.samable.ccw_mobile.utils.BadgeHelper
import com.samable.ccw_mobile.utils.CommentImageUploader
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.EmojiPanelHelper
import com.samable.ccw_mobile.utils.MarkdownRenderer
import com.samable.ccw_mobile.utils.ReplyInputBarHelper
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.ThemePlaceholder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * 个人主页（当前为自己主页）
 * 数据：优先渲染 CookieManager 缓存，再后台拉取 /students/profile + creation/student/detail 刷新
 */
class HomepageActivity : BaseActivity() {

    // 封面沉浸式布局，返回/更多按钮的 insets 由本页自行处理
    override val insetTopByBase = false

    private lateinit var binding: ActivityHomepageBinding

    /** 留言输入栏的表情面板（setupCommentInput 中创建） */
    private var emojiPanel: EmojiPanelHelper? = null

    /** 「图片」按钮：相册选图后上传，把 ![](url) 作为文本插入留言内容 */
    private val pickCommentImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let { uploadCommentImage(it) }
        }

    /** 图片上传中：避免连点重复上传 */
    private var uploadingImage = false

    companion object {
        const val KEY_STUDENT_OID = "studentOid"

        /** 可选：打开时直接选中的 Tab 下标（默认 0 = 留言） */
        const val KEY_INIT_TAB = "initTab"

        /** 收藏 Tab 的下标（留言/作品/文章/收藏），供首页收藏栏「查看更多」直达 */
        const val INIT_TAB_FAVORITES = 3
    }

    /** 当前展示的用户 oid；为空表示查看自己的主页 */
    private var viewStudentOid: String? = null

    /** 主页展示的徽章（仅佩戴中 adorned=true） */
    private var homeBadges: List<ApprovalTagRelation> = emptyList()

    /** 主页「加入时间 / 最近活跃日期」文案，未获取到时为 null */
    private var joinDateText: String? = null
    private var lastActiveDateText: String? = null

    /** 当前展示的背景图地址（用于「更多 → 保存背景图」），未加载到远程图时为空 */
    private var currentCoverUrl: String? = null

    // ===== 关注状态 =====
    /** 当前关注状态（仅他人主页使用） */
    private var followStatus = com.samable.ccw_mobile.utils.FollowManager.UNFOLLOWED

    /** 关注/取关请求进行中，防连点 */
    private var followToggling = false

    /** 当前展示的粉丝数（关注/取关成功后联动 +1/-1） */
    private var followerCount = 0

    /** 设置简介文本（折叠状态不受影响，由折叠控件自行管理） */
    private fun setBio(text: CharSequence) {
        binding.tvBio.text = text
    }

    /** 通用折叠/展开：点击 header 以高度动画切换内容 + 箭头旋转（展开朝下，与工程栏一致） */
    private fun setupCollapse(header: View, content: View, arrow: ImageView) {
        header.setOnClickListener {
            com.samable.ccw_mobile.utils.CollapseAnimator.toggle(content, arrow)
        }
        // 默认展开
        content.visibility = View.VISIBLE
        arrow.rotation = 90f
    }

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val tabs: List<TextView> by lazy {
        listOf(binding.tabMessage, binding.tabWorks, binding.tabArticles, binding.tabFavorites)
    }

    /**
     * 各 Tab 的独立滚动容器：切换只做可见性/位移，滚动位置由各自容器天然记忆，
     * 头部与 Tab 栏固定不参与滚动。
     */
    private val sections: List<androidx.core.widget.NestedScrollView> by lazy {
        listOf(binding.scrollMessage, binding.scrollWorks, binding.scrollArticles, binding.scrollFavorites)
    }

    private val tabWidth: Float
        get() = resources.displayMetrics.widthPixels / 4f

    // 手势驱动的左右拖拽切换（留言 / 作品 / 文章 / 收藏）；横向滚动区域（勋章行等）不触发
    private val tabSwipe by lazy {
        com.samable.ccw_mobile.utils.DragTabController(
            binding.root,
            object : com.samable.ccw_mobile.utils.DragTabController.Callbacks {
                override fun onDragStart(direction: Int): Boolean {
                    if (dragSettling) return false
                    // 往右拖（direction>0）切换到左边栏目，往左拖切换到右边栏目（与 ViewPager 一致）
                    val target = currentTabIndex - direction
                    if (target < 0 || target >= sections.size) return false
                    dragTargetIndex = target
                    dragDirection = direction
                    // 目标栏目从拖入方向的外侧就位，与当前栏目同时可见
                    val w = resources.displayMetrics.widthPixels.toFloat()
                    sections[target].visibility = android.view.View.VISIBLE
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

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false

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
                .translationX(to * tabWidth)
                .setDuration(duration).start()
            tgt.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    cur.visibility = android.view.View.GONE
                    dragSettling = false
                    selectTab(to, animate = false)
                }.start()
        } else {
            // 未达阈值：两页平滑回弹，目标页弹回屏幕外侧，指示器归位，取消切换
            cur.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            tgt.animate().translationX(if (direction > 0) -w else w).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { tgt.visibility = android.view.View.GONE }
                .start()
            binding.tabIndicator.animate()
                .translationX(currentTabIndex * tabWidth)
                .setDuration(duration).start()
            dragSettling = false
        }
    }

    /** 指示器跟手（拖拽中实时调用，position 可为小数格位） */
    private fun setIndicatorPosition(position: Float) {
        val lp = binding.tabIndicator.layoutParams
        val width = tabWidth.toInt()
        if (lp.width != width) {
            lp.width = width
            binding.tabIndicator.layoutParams = lp
        }
        binding.tabIndicator.animate().cancel()
        binding.tabIndicator.translationX = position * tabWidth
    }

    /** 拖拽接管后是否已向子视图发过 CANCEL */
    private var dragCancelSent = false

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 留言输入栏已聚焦时点击栏外区域：取消聚焦并收起键盘，消费整段手势——
        // 否则这次点击落到留言/评论上会立刻触发回复重新聚焦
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

    override fun onResume() {
        super.onResume()
        // 从设置页返回时实时同步「隐藏用户勋章」开关
        renderHomeBadges()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHomepageBinding.inflate(layoutInflater)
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

        // 返回/更多按钮固定在吸顶操作栏，标题仅在头部完全滚出后显示
        binding.btnBack.setOnClickListener { finish() }
        binding.btnMore.setOnClickListener { showShareMenu() }
        setupTopActionBar()
        binding.btnEditProfile.setOnClickListener { Toast.makeText(this, "编辑资料开发中", Toast.LENGTH_SHORT).show() }

        // 个人简介：折叠/展开（与工程栏折叠模块一致，默认展开）
        setupCollapse(binding.headerBio, binding.contentBio, binding.arrowBio)

        setupTabs()

        // 支持外部直达指定 Tab（如首页收藏栏「查看更多」直达收藏）
        val initTab = intent.getIntExtra(KEY_INIT_TAB, 0)
        if (initTab != 0) selectTab(initTab.coerceIn(0, tabs.lastIndex))

        // 无 extra 为本人主页，有 extra 为他人主页（/students/profile 支持任意 oid）
        viewStudentOid = intent.getStringExtra(KEY_STUDENT_OID)?.takeIf { it.isNotBlank() }
        if (viewStudentOid == null) {
            // 自己的主页：先用缓存立即渲染，再后台刷新
            applyCachedProfile()
            fetchProfile(null, cacheResult = true)
            fetchStudentDetail(CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        } else {
            // 他人主页：先显示加载中，避免闪现"未登录"
            binding.tvNickname.text = "加载中…"
            binding.tvSignature.text = "加载中…"
            setBio("加载中…")
            fetchProfile(viewStudentOid, cacheResult = false)
            fetchStudentDetail(viewStudentOid)
        }
        // 徽章（佩戴中）按当前用户拉取
        fetchStudentBadges(viewStudentOid)

        // 关注按钮：仅他人主页显示
        binding.btnFollow.visibility = if (viewStudentOid == null) View.GONE else View.VISIBLE
        binding.btnFollow.setOnClickListener { toggleFollow() }

        // 粉丝统计：点击进入关注 / 粉丝列表（默认粉丝 Tab）
        binding.statFollowContainer.setOnClickListener {
            val oid = viewStudentOid
                ?: CookieManager.getStudentOid(this)
                ?: CookieManager.getUid(this)
            if (oid.isNullOrBlank()) {
                Toast.makeText(this, "请先登录", Toast.LENGTH_SHORT).show()
            } else {
                startActivity(
                    Intent(this, FollowListActivity::class.java)
                        .putExtra(FollowListActivity.KEY_STUDENT_OID, oid)
                        .putExtra(FollowListActivity.KEY_INIT_TAB, FollowListActivity.TAB_FOLLOWER)
                )
            }
        }

        // 作品列表（自己与他人共用）
        setupWorks()
        loadWorks(1)

        // 评论列表（自己与他人共用）
        setupComments()
        setupCommentInput()
        loadComments(1)

        // 文章列表（自己与他人共用）
        setupArticles()
        loadArticles(1)

        // 收藏列表（自己与他人共用）
        setupFavorites()
        loadFavorites(1)
    }

    /**
     * 右上角更多：底部弹窗提供复制/分享主页链接，以及保存当前背景图。
     * 链接形态 www.ccw.site/student/{oid}；oid 取浏览目标（无 extra 时是自己，
     * 与 fetchProfile 的取值逻辑一致）。
     */
    private fun showShareMenu() {
        val oid = viewStudentOid
            ?: CookieManager.getStudentOid(this)
            ?: CookieManager.getUid(this)
            ?: return
        // 背景图地址来自 /students/profile；尚未拿到时选项仍保留，点击后提示稍后重试
        val extraActions = listOf(
            getString(R.string.menu_save_background) to {
                val coverUrl = currentCoverUrl
                if (coverUrl.isNullOrBlank()) {
                    Toast.makeText(this, R.string.image_loading_wait, Toast.LENGTH_SHORT).show()
                } else {
                    saveCoverImage(coverUrl)
                }
            }
        )
        com.samable.ccw_mobile.utils.ShareHelper.showLinkActions(
            this,
            binding.tvNickname.text?.toString()?.takeIf { it.isNotBlank() && it != "加载中…" },
            "https://www.ccw.site/student/$oid",
            extraActions
        )
    }

    /** API 28 及以下写公共 Pictures 目录需要存储权限，授权后再保存 */
    private val requestWriteStorage =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val url = pendingCoverUrl
            pendingCoverUrl = null
            if (granted && url != null) {
                saveCoverImageNow(url)
            } else if (!granted) {
                Toast.makeText(this, R.string.image_save_failed, Toast.LENGTH_SHORT).show()
            }
        }

    /** 等待存储权限授权的背景图地址 */
    private var pendingCoverUrl: String? = null

    /** 保存当前背景图到本地相册 */
    private fun saveCoverImage(url: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingCoverUrl = url
            requestWriteStorage.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            return
        }
        saveCoverImageNow(url)
    }

    private fun saveCoverImageNow(url: String) {
        Toast.makeText(this, R.string.image_saving, Toast.LENGTH_SHORT).show()
        com.samable.ccw_mobile.utils.ImageSaver.saveFromUrl(this, url) { success ->
            Toast.makeText(
                this,
                if (success) R.string.image_saved else R.string.image_save_failed,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private var topBarCollapsed = false

    /** 顶栏背景当前透明度（0~255），避免滚动时重复设置 */
    private var topBarBgAlpha = -1

    private fun setupTopActionBar() {
        binding.tvTopTitle.visibility = View.INVISIBLE
        // 顶栏背景初始全透明
        setTopBarBgAlpha(0f)
        binding.appBar.addOnOffsetChangedListener { _, verticalOffset ->
            // 头部顶部与顶栏顶部对齐（容器负 margin 收进顶栏下方），可滚动距离 = 头部高度 - 顶栏高度
            val scrollRange = binding.appBar.totalScrollRange
            val collapsed = scrollRange > 0 && abs(verticalOffset) >= scrollRange
            if (collapsed != topBarCollapsed) {
                topBarCollapsed = collapsed
                binding.tvTopTitle.visibility = if (collapsed) View.VISIBLE else View.INVISIBLE
            }
            // 背景随头部滑出逐渐加深：Tab 栏吸附顶部（头部完全滑出）时达到完全不透明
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


    /** 关注/取关：UNFOLLOWED → 关注，其余 → 取关；成功后联动粉丝数 */
    private fun toggleFollow() {
        val targetOid = viewStudentOid
        if (targetOid.isNullOrEmpty() || followToggling) return
        followToggling = true
        binding.btnFollow.isEnabled = false

        val oldStatus = followStatus
        com.samable.ccw_mobile.utils.FollowManager.toggle(this, targetOid, oldStatus) { newStatus ->
            followToggling = false
            binding.btnFollow.isEnabled = true
            if (newStatus == null) {
                Toast.makeText(this, "操作失败，请检查网络或登录状态", Toast.LENGTH_SHORT).show()
                return@toggle
            }
            followStatus = newStatus
            com.samable.ccw_mobile.utils.FollowManager.applyToButton(binding.btnFollow, newStatus)
            // 粉丝数联动
            val delta = when {
                oldStatus == com.samable.ccw_mobile.utils.FollowManager.UNFOLLOWED &&
                        newStatus != com.samable.ccw_mobile.utils.FollowManager.UNFOLLOWED -> 1
                oldStatus != com.samable.ccw_mobile.utils.FollowManager.UNFOLLOWED &&
                        newStatus == com.samable.ccw_mobile.utils.FollowManager.UNFOLLOWED -> -1
                else -> 0
            }
            if (delta != 0) {
                followerCount += delta
                binding.statFollowValue.text = followerCount.toString()
            }
        }
    }

    // ===================== Tab 切换 =====================

    private fun setupTabs() {
        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        // 默认选中"留言"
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
                section.visibility = android.view.View.VISIBLE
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
                section.visibility = android.view.View.GONE
            }
        }
        val lp = binding.tabIndicator.layoutParams
        lp.width = tabWidth.toInt()
        binding.tabIndicator.layoutParams = lp
        binding.tabIndicator.animate()
            .translationX(index * tabWidth)
            .setDuration(200)
            .start()
        // 切 Tab 联动底部评论栏显隐（仅留言 Tab 显示）
        updateCommentBarVisibility()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    // ===================== 数据加载 =====================

    private fun applyCachedProfile() {
        val context = this
        val avatar = CookieManager.getProfileAvatar(context)
        val name = CookieManager.getProfileName(context)
        val cover = CookieManager.getProfileCover(context)

        if (!avatar.isNullOrEmpty()) {
            Glide.with(binding.ivAvatar)
                .load(avatar)
                .placeholder(ThemePlaceholder.drawable(binding.ivAvatar.context, R.drawable.bg_avatar_placeholder))
                .circleCrop()
                .into(binding.ivAvatar)
        }
        if (!name.isNullOrEmpty()) {
            binding.tvNickname.text = name
            updateTopTitle(name)
        }
        if (!cover.isNullOrEmpty()) {
            currentCoverUrl = cover
            Glide.with(binding.ivCover)
                .load(cover)
                .placeholder(R.drawable.polina_kondrashova_unsplash)
                .centerCrop()
                .into(binding.ivCover)
        }
    }

    /**
     * POST /students/profile —— 头像/昵称/bio/背景图/评论数
     * @param studentOid 目标用户 oid；null 表示自己（从 Cookie 取）
     * @param cacheResult 是否回写本地缓存（仅自己主页回写，避免污染）
     */
    private fun fetchProfile(studentOid: String?, cacheResult: Boolean) {
        val token = CookieManager.getToken(this) ?: return
        val oid = studentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty()) return

        thread {
            try {
                val url = "https://community-web.ccw.site/students/profile"
                val jsonBody = """{"studentOid": "$oid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val profile = gson.fromJson(json, StudentProfileResponse::class.java).body
                    if (profile != null) {
                        val avatar = profile.avatar
                        val name = profile.name
                        val bio = profile.bio
                        val cover = profile.memberArchive?.homepageCover

                        // 仅自己主页回写缓存
                        if (cacheResult) {
                            CookieManager.saveProfile(this, avatar, name, profile.studentNumber, cover)
                        }

                        runOnUiThread {
                            if (!avatar.isNullOrEmpty()) {
                                Glide.with(binding.ivAvatar)
                                    .load(avatar)
                                    .placeholder(ThemePlaceholder.drawable(binding.ivAvatar.context, R.drawable.bg_avatar_placeholder))
                                    .circleCrop()
                                    .into(binding.ivAvatar)
                            }
                            name?.takeIf { it.isNotBlank() }?.let {
                                binding.tvNickname.text = it
                                updateTopTitle(it)
                            }
                            // 签名：bio（空则显示默认文字）
                            binding.tvSignature.text =
                                bio?.takeIf { it.isNotBlank() } ?: "这个人很懒，什么都没写~"
                            // 简介：selfIntroduction（空则回退 bio，再空则默认）；支持 Markdown/HTML，禁止脚本
                            val intro = profile.extraInfo?.selfIntroduction
                                ?.takeIf { it.isNotBlank() }
                                ?: bio
                            setBio(if (intro.isNullOrBlank()) {
                                "这个人很懒，什么都没写~"
                            } else {
                                renderIntro(intro)
                            })
                            if (!cover.isNullOrEmpty()) {
                                currentCoverUrl = cover
                                Glide.with(binding.ivCover)
                                    .load(cover)
                                    .placeholder(R.drawable.polina_kondrashova_unsplash)
                                    .centerCrop()
                                    .into(binding.ivCover)
                            }
                            // 留言板评论数（显示在"留言板"文字后面）
                            profile.commentCount?.let {
                                binding.tvMessageCount.text = "共 $it 条留言"
                            }
                            // 加入时间（按 studentCreatedDays 倒推日期）与最近活跃日期
                            joinDateText = profile.studentCreatedDays
                                ?.takeIf { it >= 0 }
                                ?.let { formatJoinDate(it) }
                            lastActiveDateText = profile.lastLoginAt
                                ?.takeIf { it > 0 }
                                ?.let { formatDate(it) }
                            renderProfileMeta()
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载个人资料失败：${e.message}")
            }
        }
    }

    /** POST creation/student/detail —— 作品数/粉丝数/获赞数/头像框 */
    private fun fetchStudentDetail(studentOid: String?) {
        val token = CookieManager.getToken(this) ?: return
        if (studentOid.isNullOrEmpty()) return

        thread {
            try {
                val url = "https://community-web.ccw.site/creation/student/detail"
                val jsonBody = """{"studentOid": "$studentOid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=$token")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val detail = gson.fromJson(json, StudentDetailResponse::class.java).body
                    if (detail != null) {
                        runOnUiThread {
                            binding.statWorkValue.text = detail.creationCount.toString()
                            followerCount = detail.followerCount
                            binding.statFollowValue.text = detail.followerCount.toString()
                            binding.statLikeValue.text = detail.likeCount.toString()
                            binding.statFavoriteValue.text = detail.favoriteCount.toString()
                            // 头像框
                            if (!detail.virtualValue.isNullOrEmpty()) {
                                binding.ivAvatarFrame.visibility = android.view.View.VISIBLE
                                Glide.with(binding.ivAvatarFrame)
                                    .load(detail.virtualValue)
                                    .into(binding.ivAvatarFrame)
                            }
                            // 关注按钮状态（自己的主页隐藏）
                            followStatus = com.samable.ccw_mobile.utils.FollowManager
                                .applyFetchedStatus(detail.oid, detail.followingStatus, detail.isSelf)
                            if (detail.isSelf || viewStudentOid == null) {
                                binding.btnFollow.visibility = View.GONE
                            } else {
                                binding.btnFollow.visibility = View.VISIBLE
                                com.samable.ccw_mobile.utils.FollowManager
                                    .applyToButton(binding.btnFollow, followStatus)
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载用户详情失败：${e.message}")
            }
        }
    }

    /**
     * POST /approval/list —— 拉取该用户已获得的全部徽章（adorned 区分是否佩戴）。
     * 设置页「隐藏用户勋章」开启时不在主页显示。
     */
    private fun fetchStudentBadges(studentOid: String?) {
        val oid = studentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty()) return

        thread {
            try {
                val url = "https://community-web.ccw.site/approval/list"
                val jsonBody = """{"objectId": "$oid", "objectType": "STUDENT"}""".trimIndent()
                val builder = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                CookieManager.getToken(this)?.let { builder.addHeader("Cookie", "token=$it") }

                val response = client.newCall(builder.build()).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val list = gson.fromJson(json, ApprovalListResponse::class.java).body.orEmpty()
                    val earned = list.filter { !it.approvalIconLink.isNullOrBlank() }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        homeBadges = earned
                        renderHomeBadges()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载用户勋章失败：${e.message}")
            }
        }
    }

    /** 渲染昵称下方的全部勋章：未佩戴（adorned=false）以 50% 透明度显示；设置隐藏或无勋章时隐藏整行 */
    private fun renderHomeBadges() {
        val container = binding.llBadges
        container.removeAllViews()

        val badges = if (SettingsManager.isUserBadgesHidden(this)) {
            emptyList()
        } else {
            homeBadges.filter { !it.approvalIconLink.isNullOrBlank() }
        }
        if (badges.isEmpty()) {
            binding.hsvHomeBadges.visibility = View.GONE
            return
        }
        binding.hsvHomeBadges.visibility = View.VISIBLE

        // 勋章高度与评论区昵称行一致（固定 18sp）
        val badgeHeight = android.util.TypedValue.applyDimension(
            android.util.TypedValue.COMPLEX_UNIT_SP,
            18f,
            resources.displayMetrics
        ).toInt()
        if (badgeHeight <= 0) return

        val density = resources.displayMetrics.density
        badges.forEach { rel ->
            val url = rel.approvalIconLink?.takeIf { it.isNotBlank() } ?: return@forEach
            val name = rel.approvalTagName?.takeIf { it.isNotBlank() }
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    badgeHeight
                ).apply {
                    marginEnd = (4 * density).toInt()
                }
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                // 未佩戴勋章：透明度 70%（alpha 0.3），比已佩戴的更淡
                alpha = if (rel.adorned) 1f else 0.3f
                contentDescription = name ?: "用户勋章"
                setOnClickListener { v ->
                    BadgeHelper.showBadgePreview(v, rel)
                }
            }
            Glide.with(this)
                .load(url)
                .fitCenter()
                .into(iv)
            container.addView(iv)
        }
    }

    /** 渲染「加入时间 / 最近活跃日期」一行，缺失时隐藏 */
    private fun renderProfileMeta() {
        val parts = mutableListOf<String>()
        joinDateText?.let { parts.add("加入时间 $it") }
        lastActiveDateText?.let { parts.add("最近活跃 $it") }
        if (parts.isEmpty()) {
            binding.tvProfileMeta.visibility = View.GONE
        } else {
            binding.tvProfileMeta.visibility = View.VISIBLE
            binding.tvProfileMeta.text = parts.joinToString("  ·  ")
        }
    }

    private fun formatDate(millis: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(java.util.Date(millis))

    /** studentCreatedDays（加入天数）倒推得到加入日期 */
    private fun formatJoinDate(days: Int): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -days)
        return SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(cal.time)
    }

    // ===================== 作品列表 =====================

    private lateinit var worksAdapter: WorkAdapter
    private val worksData = mutableListOf<CreationSimple>()
    private var worksPage = 1
    private var worksHasMore = true
    private var worksLoading = false

    private fun setupWorks() {
        worksAdapter = WorkAdapter(worksData) { item -> openCreationDetail(item) }
        binding.rvWorks.layoutManager = GridLayoutManager(this, 2)
        binding.rvWorks.adapter = worksAdapter

        // 滚动到底部加载更多（由各 Tab 独立滚动容器的滚动回调驱动）
    }

    /** 外层滚动接近底部时提前按当前 Tab 分流加载（预取）：留言→评论，作品→作品，文章→文章，收藏→收藏 */
    private fun maybeLoadMore(scrollY: Int) {
        val scrollView = sections[currentTabIndex]
        val child = scrollView.getChildAt(0) ?: return
        // 预取：距底部还剩不到两屏就开始拉下一页，用户滑到底前数据已就绪
        if (scrollY + scrollView.height >= child.height - scrollView.height * 2) {
            when (currentTabIndex) {
                // 留言：贴底触发，续链预取
                0 -> loadComments(commentsPage + 1, chainNext = true)
                1 -> loadWorks(worksPage + 1)
                2 -> loadArticles(articlesPage + 1)
                3 -> loadFavorites(favoritesPage + 1)
            }
        }
    }

    // ===================== 收藏列表 =====================

    private lateinit var favoritesAdapter: WorkAdapter
    private val favoritesData = mutableListOf<CreationSimple>()
    private var favoritesPage = 1
    private var favoritesHasMore = true
    private var favoritesLoading = false

    private fun setupFavorites() {
        // 复用作品栏的通用作品卡片；收藏的作品带作者行，点击作者进入其主页
        favoritesAdapter = WorkAdapter(
            favoritesData,
            showAuthor = true,
            onAuthorClick = { item ->
                val oid = item.student?.oid
                if (!oid.isNullOrBlank()) {
                    startActivity(Intent(this, HomepageActivity::class.java)
                        .putExtra(HomepageActivity.KEY_STUDENT_OID, oid))
                }
            }
        ) { item -> openCreationDetail(item) }
        binding.rvFavorites.layoutManager = GridLayoutManager(this, 2)
        binding.rvFavorites.adapter = favoritesAdapter
    }

    /** POST creation_favorite/page —— 拉取该用户收藏的作品（每页 12 条） */
    private fun loadFavorites(page: Int) {
        val oid = viewStudentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty() || favoritesLoading || !favoritesHasMore) return
        favoritesLoading = true

        thread {
            try {
                val url = "https://community-web.ccw.site/creation_favorite/page?page=$page&perPage=12&sortType=DESC"
                val jsonBody = """{"perPage": 12, "page": $page, "studentOid": "$oid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    // 收藏条目可能是作品对象本身，也可能包在 creation 字段里，两种都兼容
                    val type = object : TypeToken<SearchResponse<com.google.gson.JsonObject>>() {}.type
                    val result: SearchResponse<com.google.gson.JsonObject> = gson.fromJson(json, type)
                    val list = result.body?.data.orEmpty().mapNotNull { el ->
                        val obj = if (el?.has("oid") == true) el
                        else el?.getAsJsonObject("creation")?.takeIf { it.has("oid") }
                        obj?.let { gson.fromJson(it, CreationSimple::class.java) }
                    }

                    runOnUiThread {
                        favoritesLoading = false
                        if (list.isNotEmpty()) {
                            favoritesPage = page
                            val totalPages = result.body?.totalPages ?: 0
                            favoritesHasMore = if (totalPages > 0) page < totalPages else list.size >= 12
                            if (page == 1) {
                                favoritesData.clear()
                                favoritesData.addAll(list)
                                favoritesAdapter.notifyDataSetChanged()
                            } else {
                                val start = favoritesData.size
                                favoritesData.addAll(list)
                                favoritesAdapter.notifyItemRangeInserted(start, list.size)
                            }
                            binding.rvFavorites.visibility = View.VISIBLE
                            binding.favoritesEmpty.visibility = View.GONE
                        } else {
                            favoritesHasMore = false
                            if (page == 1) {
                                binding.rvFavorites.visibility = View.GONE
                                binding.favoritesEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    runOnUiThread { favoritesLoading = false }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载收藏失败：${e.message}")
                runOnUiThread { favoritesLoading = false }
            }
        }
    }

    // ===================== 文章列表 =====================

    private lateinit var articlesAdapter: ArticleAdapter
    private var articlesPage = 1
    private var articlesHasMore = true
    private var articlesLoading = false

    private fun setupArticles() {
        // 复用搜索页的通用文章卡片；头像/作者即主页主人，无需跳转
        articlesAdapter = ArticleAdapter(
            onItemClick = { oid ->
                if (oid.isNotBlank()) {
                    startActivity(Intent(this, ArticleDetailActivity::class.java)
                        .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, oid))
                }
            },
            onAvatarClick = { _ -> },
            onMentalHelpClick = { }
        )
        binding.rvArticles.layoutManager = LinearLayoutManager(this)
        binding.rvArticles.adapter = articlesAdapter
    }

    /** POST post/page —— 拉取该用户已发布的公开文章（每页 12 条） */
    private fun loadArticles(page: Int) {
        val oid = viewStudentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty() || articlesLoading || !articlesHasMore) return
        articlesLoading = true

        thread {
            try {
                val url = "https://community-web.ccw.site/post/page?page=$page&perPage=12&sortField=reviewedAt&sortType=DESC"
                val jsonBody = """{"statuses": ["PUBLISHED"], "visibility": "PUBLIC", "authorOid": "$oid"}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val type = object : TypeToken<ArticleSearchResponse>() {}.type
                    val result: ArticleSearchResponse = gson.fromJson(json, type)
                    val list = result.body?.data ?: emptyList()

                    runOnUiThread {
                        articlesLoading = false
                        if (list.isNotEmpty()) {
                            articlesPage = page
                            val totalPages = result.body?.totalPages ?: 0
                            articlesHasMore = if (totalPages > 0) page < totalPages else list.size >= 12
                            if (page == 1) {
                                articlesAdapter.submitData(list)
                            } else {
                                articlesAdapter.addData(list)
                            }
                            binding.rvArticles.visibility = View.VISIBLE
                            binding.articlesEmpty.visibility = View.GONE
                        } else {
                            articlesHasMore = false
                            if (page == 1) {
                                binding.rvArticles.visibility = View.GONE
                                binding.articlesEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    runOnUiThread { articlesLoading = false }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载文章失败：${e.message}")
                runOnUiThread { articlesLoading = false }
            }
        }
    }

    private fun loadWorks(page: Int) {
        val oid = viewStudentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty() || worksLoading || !worksHasMore) return
        worksLoading = true

        thread {
            try {
                val url = "https://community-web.ccw.site/creation/page_by_student?page=$page&perPage=8&sortType=DESC"
                val jsonBody = """{"perPage": 8, "page": $page, "studentOids": ["$oid"]}""".trimIndent()
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=${CookieManager.getToken(this) ?: ""}")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val type = object : TypeToken<SearchResponse<CreationSimple>>() {}.type
                    val result: SearchResponse<CreationSimple> = gson.fromJson(json, type)
                    val list = result.body?.data ?: emptyList()

                    runOnUiThread {
                        worksLoading = false
                        if (list.isNotEmpty()) {
                            worksPage = page
                            val totalPages = result.body?.totalPages ?: 0
                            worksHasMore = if (totalPages > 0) page < totalPages else list.size >= 8
                            if (page == 1) {
                                worksData.clear()
                                worksData.addAll(list)
                                worksAdapter.notifyDataSetChanged()
                            } else {
                                val start = worksData.size
                                worksData.addAll(list)
                                worksAdapter.notifyItemRangeInserted(start, list.size)
                            }
                            binding.rvWorks.visibility = View.VISIBLE
                            binding.worksEmpty.visibility = View.GONE
                        } else {
                            worksHasMore = false
                            if (page == 1) {
                                binding.rvWorks.visibility = View.GONE
                                binding.worksEmpty.visibility = View.VISIBLE
                            }
                        }
                    }
                } else {
                    runOnUiThread { worksLoading = false }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "加载作品失败：${e.message}")
                runOnUiThread { worksLoading = false }
            }
        }
    }

    /** 打开作品详情页 */
    private fun openCreationDetail(item: CreationSimple) {
        val oid = item.oid
        if (oid.isBlank()) return
        val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
            item.featuredCoverLink
        } else {
            item.latestCoverLink ?: ""
        }
        startActivity(Intent(this, CreationDetailActivity::class.java)
            .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
            .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl))
    }

    /** 作品列表适配器（复用 item_work_card；showAuthor=true 时保留作者行，用于收藏栏） */
    private class WorkAdapter(
        private val data: MutableList<CreationSimple>,
        private val showAuthor: Boolean = false,
        private val onAuthorClick: ((CreationSimple) -> Unit)? = null,
        private val onItemClick: (CreationSimple) -> Unit
    ) :
        RecyclerView.Adapter<WorkAdapter.ViewHolder>() {

        class ViewHolder(view: View, showAuthor: Boolean) : RecyclerView.ViewHolder(view) {
            val cover: ImageView = view.findViewById(R.id.iv_cover)
            val title: TextView = view.findViewById(R.id.tv_title)
            val views: TextView = view.findViewById(R.id.tv_views)
            val likes: TextView = view.findViewById(R.id.tv_likes)
            val comments: TextView = view.findViewById(R.id.tv_comments)
            val featured: ImageView = view.findViewById(R.id.iv_featured)
            val avatar: ImageView = view.findViewById(R.id.iv_avatar)
            val author: TextView = view.findViewById(R.id.tv_author)

            init {
                if (!showAuthor) {
                    // 隐藏作者行后，给统计行补底部间距，避免贴底
                    view.findViewById<View>(R.id.cv_avatar_wrapper).visibility = View.GONE
                    view.findViewById<View>(R.id.tv_author).visibility = View.GONE
                    val stats = view.findViewById<View>(R.id.ll_stats)
                    (stats.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin =
                        (20 * view.resources.displayMetrics.density).toInt()
                }
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_work_card, parent, false)
            return ViewHolder(view, showAuthor)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = data[position]

            // 点击卡片进入作品详情页
            holder.itemView.setOnClickListener { onItemClick(item) }

            holder.title.text = item.title ?: "无标题"
            holder.views.text = formatCount(item.viewCount)
            holder.likes.text = formatCount(item.likeCount)
            holder.comments.text = formatCount(item.commentCount)
            holder.featured.visibility =
                if (item.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(holder.itemView.context)) View.VISIBLE else View.GONE

            if (showAuthor) {
                val authorOid = item.student?.oid
                if (authorOid.isNullOrBlank()) {
                    holder.avatar.setImageResource(R.drawable.bg_avatar_placeholder)
                    holder.author.text = "未知作者"
                } else {
                    holder.author.text = item.student?.name ?: "未知作者"
                    Glide.with(holder.itemView.context)
                        .load(item.student?.avatar)
                        .placeholder(ThemePlaceholder.drawable(holder.itemView.context, R.drawable.bg_avatar_placeholder))
                        .circleCrop()
                        .into(holder.avatar)
                    val authorListener = View.OnClickListener { onAuthorClick?.invoke(item) }
                    holder.avatar.setOnClickListener(authorListener)
                    holder.author.setOnClickListener(authorListener)
                }
            }

            val coverUrl = if (!item.featuredCoverLink.isNullOrEmpty()) {
                item.featuredCoverLink
            } else {
                item.latestCoverLink ?: ""
            }
            Glide.with(holder.itemView.context)
                .load(coverUrl)
                .placeholder(ThemePlaceholder.color(holder.itemView.context, R.color.divider))
                .into(holder.cover)
        }

        override fun getItemCount(): Int = data.size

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
    }

    // ===================== 评论列表 =====================

    private lateinit var commentsAdapter: CommentAdapter
    private val commentsData = mutableListOf<Comment>()
    private var commentsPage = 1
    /** 留言列表预取提前量：距末尾不足该条数就拉下一页 */
    private val COMMENT_PREFETCH_ITEMS = 6
    private var commentsHasMore = true
    private var commentsLoading = false

    /** 当前激活的 Tab：0=留言 1=作品 2=文章 3=收藏 */
    private var currentTabIndex = 0

    private fun setupComments() {
        commentsAdapter = CommentAdapter(
            commentsData,
            onCommenterClick = { comment ->
                val oid = comment.commenter?.accountOid?.takeIf { it.isNotBlank() }
                // 评论者就是当前查看的主页 owner，无需跳转
                if (oid == null || oid == viewStudentOid) return@CommentAdapter
                startActivity(
                    Intent(this, HomepageActivity::class.java)
                        .putExtra(HomepageActivity.KEY_STUDENT_OID, oid)
                )
            },
            onReplyClick = { target, rootParentId -> enterReplyMode(target, rootParentId) },
            onImageClick = { url -> startActivity(Intent(this, ImagePreviewActivity::class.java).putExtra(ImagePreviewActivity.EXTRA_URL, url)) }
        )
        binding.rvComments.layoutManager = LinearLayoutManager(this)
        binding.rvComments.adapter = commentsAdapter

        // 接近列表末尾时提前加载下一页（预取，仅在列表真实向下滚动时触发，避免不足一屏时连环加载）
        binding.rvComments.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // dy <= 0：非向下滚动（包括列表不足一屏、无法滚动时 dy 恒为 0）不触发
                if (dy <= 0) return
                val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                val totalCount = layoutManager.itemCount
                if (totalCount <= 0) return
                // 距末尾不足 6 条就提前拉下一页（贴底触发，续链预取），不必滚到最底部
                val lastVisible = layoutManager.findLastVisibleItemPosition()
                if (lastVisible >= totalCount - 1 - COMMENT_PREFETCH_ITEMS) {
                    loadComments(commentsPage + 1, chainNext = true)
                }
            }
        })
    }

    /**
     * 加载一页留言。chainNext=true 表示本次由"用户即将看完全部已加载内容"触发：
     * 数据一到立刻续拉下一页，让列表始终保持约 1 页缓冲跑在用户滚动前面
     * （只链一层，缓冲耗尽前用户会再次贴底重新触发，不会后台拉全量）。
     */
    private fun loadComments(page: Int, chainNext: Boolean = false) {
        val oid = viewStudentOid ?: (CookieManager.getStudentOid(this) ?: CookieManager.getUid(this))
        if (oid.isNullOrEmpty() || commentsLoading || !commentsHasMore) return
        commentsLoading = true

        thread {
            try {
                val offset = (page - 1) * 20
                // 服务端实际偏移 = offset + (page-1)*perPage，两参数会叠加，只传 offset 不传 page
                val url = "https://community-web.ccw.site/comment/page_by_topic?offset=$offset&perPage=20&sortField=createdAt&sortType=DESC"
                val jsonBody = """{"subjectOid": "$oid", "subjectType": "PROFILE", "sectionType": "COMMENT"}""".trimIndent()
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
                                binding.tvMessageCount.text = "共 $it 条留言"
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
                android.util.Log.e("Homepage", "加载评论失败：${e.message}")
                runOnUiThread { commentsLoading = false }
            }
        }
    }

    // ===================== 发表留言/回复 =====================

    /** 正在回复的评论；null 表示直接留言 */
    private var replyTarget: Comment? = null

    /**
     * 被回复对象所在根评论的 id：回复"评论的回复"时负载需带根评论 parentId；
     * null 表示回复的是根评论本身（负载只带 replyToId）
     */
    private var replyRootParentId: Long? = null
    private var posting = false

    /** 各 Tab 独立滚动容器：滚动事件统一走这里（加载更多 + 回到顶部按钮显隐） */
    private fun setupSectionScrollListeners() {
        sections.forEachIndexed { index, section ->
            section.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                maybeLoadMore(scrollY)
                findViewById<View>(R.id.back_to_top).visibility =
                    if (scrollY > 0) View.VISIBLE else View.GONE
            }
            // 内容不足一屏时列表不可滚动，上面的滚动监听永远不会触发，加载更多就会失效
            // （作品栏每页 8 条，两列四行常不满一屏，导致只能显示第一页）。
            // 每次布局完成后检查：不可滚动且还有下一页就继续拉取
            section.getChildAt(0)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                if (currentTabIndex == index && section.visibility == View.VISIBLE) {
                    fillViewportIfShort()
                }
            }
        }
    }

    /**
     * 内容不足一屏时继续加载下一页：fillViewport 会把内容拉伸到与视口同高，
     * 不足一屏时 child.height == scrollView.height（相等，不可滚动），
     * 可滚动时 child.height 更高（由滚动监听接管，不再走这里）。
     */
    private fun fillViewportIfShort() {
        val scrollView = sections[currentTabIndex]
        val child = scrollView.getChildAt(0) ?: return
        if (child.height > scrollView.height) return
        when (currentTabIndex) {
            // 留言：贴底触发，续链预取
            0 -> loadComments(commentsPage + 1, chainNext = true)
            1 -> loadWorks(worksPage + 1)
            2 -> loadArticles(articlesPage + 1)
            3 -> loadFavorites(favoritesPage + 1)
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
        binding.etMessage.hint = "写下你的留言..."
        binding.replyTargetBox.visibility = View.GONE
    }

    /** 上传留言图片：成功后把 ![](url) 插到光标处，失败提示原因 */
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
        // 回复提示条左侧的 X：只取消回复对象，已输入文本保留（继续按普通留言发送）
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
        // 底部栏贴键盘上沿：键盘弹出时用 IME insets 抬高（edge-to-edge 下 adjustResize 不生效），
        // 收起时只保留导航栏高度；同步刷新列表底部 padding 防止内容被输入栏遮挡
        ViewCompat.setOnApplyWindowInsetsListener(binding.commentInputBar) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(ime, nav))
            // 布局完成后再同步：bar.height 此刻仍是旧值，立即读取会把回到顶部按钮
            // 按键盘收起前的高度错误上移并卡在屏幕中间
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
        // 首次布局完成后按当前 Tab 决定显隐
        binding.commentInputBar.post { updateCommentBarVisibility() }
    }

    /** 底部评论栏显隐（带滑入/滑出动画）：留言 Tab（即评论区界面）显示，其余 Tab 隐藏 */
    private fun updateCommentBarVisibility() {
        val shouldShow = currentTabIndex == 0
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

    /**
     * 留言 Tab 滚动内容底部 padding：评论输入栏悬浮其上，补同等高度避免最后几条被遮挡；
     * 回到顶部按钮随输入栏同步上移。
     */
    private fun updateContentBottomPadding() {
        val content = binding.scrollMessage.getChildAt(0) ?: return
        val bar = binding.commentInputBar
        val barPad = if (bar.visibility == View.VISIBLE) bar.height else 0
        if (content.paddingBottom != barPad) {
            content.setPadding(
                content.paddingLeft, content.paddingTop, content.paddingRight, barPad
            )
        }
        // 回到顶部按钮抬到评论输入栏上方，留 8dp 间隙避免贴住栏顶
        // （位移加在外层容器上，保证按钮浮出容器后触摸仍能命中，见 CreationDetailActivity 同注释）
        findViewById<View>(R.id.back_to_top_container).translationY = -(barPad + dp(8)).toFloat()
    }

    /** 发表留言或回复：POST comment/create（带 a/b 签名） */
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
            Toast.makeText(this, "请先登录", Toast.LENGTH_SHORT).show()
            return
        }
        val myOid = CookieManager.getStudentOid(this) ?: CookieManager.getUid(this)
        if (myOid.isNullOrEmpty()) {
            Toast.makeText(this, "登录信息异常，请重新登录", Toast.LENGTH_SHORT).show()
            return
        }
        if (posting) return
        posting = true
        binding.btnSend.isEnabled = false

        val target = replyTarget
        val rootParentId = replyRootParentId
        val myName = CookieManager.getProfileName(this) ?: ""
        val myAvatar = CookieManager.getProfileAvatar(this) ?: ""
        val targetOid = viewStudentOid ?: myOid

        // 负载结构取自网页端抓包：直接留言与回复的 commenter 字段名不同，照抄保持兼容；
        // 回复"评论的回复"时额外带根评论 parentId（replyToId 仍是被回复那条的 id）
        val payload = com.google.gson.JsonObject().apply {
            add("commenter", com.google.gson.JsonObject().apply {
                if (target == null) {
                    addProperty("oid", myOid)
                    addProperty("name", myName)
                } else {
                    addProperty("accountOid", myOid)
                    addProperty("accountType", "STUDENT")
                }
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
                addProperty("outline", "-TxT-")
                addProperty("subjectType", "PROFILE")
                addProperty("subjectOid", targetOid)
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
                        val mine = Comment(
                            id = body.id,
                            content = body.content,
                            createdAt = body.createdAt,
                            topicId = body.topicId,
                            // 带上 parentId/replyToId/receiver，Adapter 据此判断是否渲染"回复 @xxx："
                            parentId = rootParentId ?: target?.id,
                            replyToId = target?.id,
                            receiver = target?.commenter,
                            commenter = Commenter(accountOid = myOid, name = myName, avatar = myAvatar)
                        )
                        binding.etMessage.setText("")
                        if (target != null) {
                            // 回复：插入到根评论的回复列表，无需整页刷新
                            commentsAdapter.appendReply(rootParentId ?: target.id, mine)
                            exitReplyMode()
                            Toast.makeText(this, "回复成功", Toast.LENGTH_SHORT).show()
                        } else {
                            // 直接留言：列表按时间倒序，重新拉第一页把新留言置顶
                            exitReplyMode()
                            refreshComments()
                            Toast.makeText(this, "留言成功", Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this,
                            "发送失败：${result?.msg ?: "HTTP ${response.code}"}",
                            Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.e("Homepage", "发表留言失败：${e.message}")
                runOnUiThread {
                    posting = false
                    binding.btnSend.isEnabled = true
                    Toast.makeText(this, "发送失败：网络错误", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** 发表留言后刷新列表：重置分页状态再拉第一页（绕开 commentsHasMore 已翻到底的限制） */
    private fun refreshComments() {
        commentsHasMore = true
        commentsPage = 1
        loadComments(1)
    }

    // ===================== 工具 =====================

    /**
     * 个人简介渲染：复用 MarkdownRenderer（Markdown → 安全 HTML → Spanned）
     * 支持图片语法 ![alt](url) 查看大图，以及 [文本](链接) 可点击（站内跳原生页/站外浏览器）
     */
    private fun renderIntro(text: String): Spanned =
        MarkdownRenderer.renderHtml(
            MarkdownRenderer.markdownToHtml(text),
            binding.tvBio,
            onImageClick = { url ->
                startActivity(
                    Intent(this, ImagePreviewActivity::class.java)
                        .putExtra(ImagePreviewActivity.EXTRA_URL, url)
                )
            },
            onLinkClick = { url -> SiteLinkRouter.openOrBrowser(this, url) }
        )

    override fun onDestroy() {
        emojiPanel?.release()
        super.onDestroy()
    }
}
