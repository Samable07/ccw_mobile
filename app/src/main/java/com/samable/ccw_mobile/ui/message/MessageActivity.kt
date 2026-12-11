package com.samable.ccw_mobile.ui.message

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.samable.ccw_mobile.ui.base.BaseActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityMessageBinding
import com.samable.ccw_mobile.model.NotificationItem
import com.samable.ccw_mobile.model.NotificationSummaryResponse
import com.samable.ccw_mobile.model.NotificationV3PageResponse
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.login.LoginActivity
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.utils.BadgeHelper
import com.samable.ccw_mobile.utils.CommentImageUploader
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.DragTabController
import com.samable.ccw_mobile.utils.EmojiPanelHelper
import com.samable.ccw_mobile.utils.ReplyInputBarHelper
import com.samable.ccw_mobile.utils.SettingsManager
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * 消息页：5 个消息类型 Tab（作品互动 / 回复我的 / 好友分享 / 系统通知 / 社区通知）
 * 数据来自 POST notification/v3/page（需登录 Cookie + a/b 签名，游标分页）。
 * 每个 Tab 独立列表与分页状态，支持手势拖拽双页同屏切换；拖拽时预加载目标栏目内容。
 */
class MessageActivity : BaseActivity() {

    // insets 由本页自行处理
    override val insetTopByBase = false

    private data class TabInfo(val group: String, val title: String)

    private val tabs = listOf(
        TabInfo("CONTENT_INTERACTION", "作品互动"),
        TabInfo("REPLY", "回复我的"),
        TabInfo("FRIEND_SHARE", "好友分享"),
        TabInfo("SYSTEM", "系统通知"),
        TabInfo("COMMUNITY", "社区通知")
    )

    private lateinit var binding: ActivityMessageBinding

    /** 回复输入栏的表情面板（setupReplyBar 中创建） */
    private var emojiPanel: EmojiPanelHelper? = null

    /** 「图片」按钮：相册选图后上传，把 ![](url) 作为文本插入回复内容 */
    private val pickReplyImage =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
            uri?.let { uploadReplyImage(it) }
        }

    /** 图片上传中：避免连点重复上传 */
    private var uploadingImage = false

    private var currentTab = -1

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 单个 Tab 的独立列表状态：数据、分页、加载标记互不干扰 */
    private inner class TabState(val index: Int, val adapter: MessageAdapter) {
        /** 游标分页：null 表示第一页，之后为上一页响应的 nextCursor */
        var cursor: String? = null
        var isLoading = false
        var hasMore = true
        var loadedOnce = false
        var seq = 0
        lateinit var recycler: RecyclerView
    }

    private lateinit var tabStates: List<TabState>

    // 回到顶部按钮同一时刻只绑定当前可见的消息列表。
    private var backToTopController: BackToTopController? = null

    /** 已访问并清零未读数的 Tab（本次会话内不再从服务端回填） */
    private val clearedTabs = mutableSetOf<Int>()

    // ===================== 回复消息 =====================

    /** 正在回复的评论 id（消息条目 triggeredById，即触发该通知的评论） */
    private var replyTargetId: Long? = null

    /** 正在回复的用户昵称（输入框提示用） */
    private var replyTargetName: String? = null

    /** 正在回复的消息条目（发送时取 topic 所需的 subject 信息） */
    private var replyTargetItem: NotificationItem? = null

    private var posting = false

    /** 上一次 insets 上报的键盘高度（-1 表示尚未收到过） */
    private var lastImeBottom = -1

    /** 单个栏目宽度：与 Tab 栏实际可用宽度（扣除左右边距）等分，未完成首帧布局时按屏宽估算 */
    private val tabWidth: Float
        get() {
            val measured = if (::binding.isInitialized) binding.tabBarContainer.width else 0
            return if (measured > 0) {
                measured / 5f
            } else {
                (resources.displayMetrics.widthPixels - dp(32)).coerceAtLeast(0) / 5f
            }
        }

    // ===================== 拖拽切换 =====================

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false

    /** 拖拽接管后是否已向子视图发过 CANCEL */
    private var dragCancelSent = false

    private val tabSwipe by lazy {
        DragTabController(
            binding.root,
            object : DragTabController.Callbacks {
                override fun onDragStart(direction: Int): Boolean {
                    if (dragSettling) return false
                    // 往右拖切换到左边栏目，往左拖切换到右边栏目（与 ViewPager 一致）
                    val target = currentTab - direction
                    if (target < 0 || target >= tabStates.size) return false
                    dragTargetIndex = target
                    dragDirection = direction
                    val w = resources.displayMetrics.widthPixels.toFloat()
                    val tgt = tabStates[target].recycler
                    tgt.visibility = View.VISIBLE
                    tgt.translationX = if (direction > 0) -w else w
                    // 预加载目标栏目内容：拖过去时数据已在路上/就绪
                    ensureLoaded(tabStates[target])
                    // 隐藏属于当前栏目的加载中/空态浮层，避免叠在目标页上
                    binding.tvEmpty.visibility = View.GONE
                    binding.progressBar.visibility = View.GONE
                    return true
                }

                override fun onDrag(dx: Float, screenWidth: Int) {
                    val cur = tabStates[currentTab].recycler
                    val tgt = tabStates[dragTargetIndex].recycler
                    // 前后两页实时跟手：当前页随手指移出，目标页同速补位
                    cur.translationX = dx
                    tgt.translationX = if (dx > 0) dx - screenWidth else dx + screenWidth
                    setIndicatorPosition(currentTab - dragDirection * abs(dx) / screenWidth)
                }

                override fun onDragSettle(direction: Int, switchOver: Boolean) {
                    settleDrag(direction, switchOver)
                }
            }
        )
    }

    /** 拖拽松手结算：达到阈值完成切换，否则整体回弹取消 */
    private fun settleDrag(direction: Int, switchOver: Boolean) {
        val cur = tabStates[currentTab].recycler
        val tgt = tabStates[dragTargetIndex].recycler
        val w = resources.displayMetrics.widthPixels.toFloat()
        val duration = if (switchOver) 160L else 220L
        dragSettling = true

        if (switchOver) {
            val to = dragTargetIndex
            // 当前页沿拖动方向飞出屏幕，目标页补位到中间
            cur.animate().translationX(direction * w).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            tgt.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction {
                    cur.visibility = View.GONE
                    dragSettling = false
                    selectTab(to, animate = false)
                }.start()
            binding.tabIndicator.animate()
                .translationX(to * tabWidth)
                .setDuration(duration).start()
        } else {
            // 未达阈值：两页平滑回弹，目标页弹回屏幕外侧，指示器归位，取消切换
            cur.animate().translationX(0f).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
            tgt.animate().translationX(if (direction > 0) -w else w).setDuration(duration)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { tgt.visibility = View.GONE }
                .start()
            binding.tabIndicator.animate()
                .translationX(currentTab * tabWidth)
                .setDuration(duration).start()
            dragSettling = false
        }
    }

    /** 指示器跟手（拖拽中实时调用，position 可为小数格位） */
    private fun setIndicatorPosition(position: Float) {
        applyIndicatorBounds()
        binding.tabIndicator.animate().cancel()
        binding.tabIndicator.translationX = position * tabWidth
    }

    /**
     * 让消息列表顶部延伸到 Tab 栏的中线：
     * - messages_container 上移 Tab 栏高度的一半（负 margin）；
     * - 5 个 RecyclerView 顶部内边距同步加高同样的量，保证初始位置首卡仍在 Tab 栏下方。
     * 卡片向上滚动时从 Tab 栏背后穿过，被不透明的胶囊背景挡住，在中线处被裁掉。
     * Tab 栏自身位置/形状不动（其 elevation=2dp 保证绘制在列表之上）。
     */
    private fun syncListUnderTabBar() {
        if (!::binding.isInitialized) return
        val half = binding.tabBar.height / 2
        val listLp = binding.messagesContainer.layoutParams as
            androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        if (listLp.topMargin != -half) {
            listLp.topMargin = -half
            binding.messagesContainer.layoutParams = listLp
        }
        val topPad = half + dp(8)
        listOf(
            binding.rvTabCreation, binding.rvTabReply, binding.rvTabShare,
            binding.rvTabSystem, binding.rvTabCommunity
        ).forEach { rv ->
            if (rv.paddingTop != topPad) {
                rv.setPadding(rv.paddingLeft, topPad, rv.paddingRight, rv.paddingBottom)
            }
        }
    }

    /** 让选中滑块与一个栏目等宽、与栏目行等高（首帧前容器还没有尺寸，布局完成后再校准） */
    private fun applyIndicatorBounds() {
        syncListUnderTabBar()
        val width = tabWidth.toInt()
        val height = binding.tabBar.height
        val lp = binding.tabIndicator.layoutParams
        if (lp.width == width && lp.height == height) return
        lp.width = width
        lp.height = height
        binding.tabIndicator.layoutParams = lp
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        // 回复栏已聚焦时点击栏外区域：取消聚焦并收起键盘，消费整段手势——
        // 否则这次点击落到消息上会立刻触发回复重新聚焦
        // 表情面板展开时点栏外区域：先收回面板（必须在下面的派发逻辑之前，
        // 否则点击栏外会被「取消聚焦」分支直接消费掉，面板留在展开状态）
        if (emojiPanel?.isOpen == true) {
            emojiPanel?.closeIfOutside(ev)
            // 面板内左右滑动切换表情分类（同时该区域的滑动已不触发页面切换，见 DragTabController）
            emojiPanel?.onPanelTouch(ev)
        }
        if (ReplyInputBarHelper.onDispatchTouch(binding.replyInputBar, binding.replyInputContainer, binding.etMessage, ev)) return true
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 登录校验：未登录则弹出登录界面
        if (!CookieManager.isLoggedIn(this)) {
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        binding = ActivityMessageBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // 状态栏避让
        ViewCompat.setOnApplyWindowInsetsListener(binding.ivBack) { v, insets ->
            val top = insets.getInsets(WindowInsetsCompat.Type.systemBars()).top
            (v.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams)
                .topMargin = 16 + top
            v.requestLayout()
            insets
        }

        binding.ivBack.setOnClickListener { finish() }

        setupReplyBar()
        setupRecyclerView()
        setupTabs()

        // 空态可点击重试（首次加载偶发失败时可点此恢复，无需切页）
        binding.tvEmpty.setOnClickListener {
            val state = tabStates.getOrNull(currentTab) ?: return@setOnClickListener
            if (state.adapter.itemCount == 0) {
                state.loadedOnce = false
                ensureLoaded(state)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        loadStats()
        applyMergeSetting()
    }

    /**
     * 重读「外观 > 合并通知」开关：仅「作品互动」Tab 启用合并，
     * 从设置页改完返回消息页即生效（无需重建页面）。
     */
    private fun applyMergeSetting() {
        if (!::tabStates.isInitialized) return
        val mergeOn = SettingsManager.isMergeNotificationsEnabled(this)
        tabStates.forEach { it.adapter.setMergeEnabled(it.index == 0 && mergeOn) }
    }

    /**
     * 消息页 5 个 Tab 的未读数徽标（POST notification/v3/summary，带 a/b 签名）
     * 分组：CONTENT_INTERACTION / REPLY / FRIEND_SHARE / SYSTEM / COMMUNITY；失败静默
     */
    private fun loadStats() {
        val token = CookieManager.getToken(this) ?: return
        thread {
            try {
                val cookie = "token=$token"
                val jsonBody = """{"includePreview": true}""".trimIndent()
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/notification/v3/summary")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val stats = gson.fromJson(json, NotificationSummaryResponse::class.java).body
                    if (stats != null) {
                        val unread = stats.groups?.associate { it.group to it.unreadCount } ?: emptyMap()
                        runOnUiThread {
                            // 已清零的类别不再回填，避免进入后红点又出现
                            BadgeHelper.setBadge(
                                binding.tvBadgeCreation,
                                if (0 in clearedTabs) 0 else unread["CONTENT_INTERACTION"] ?: 0
                            )
                            BadgeHelper.setBadge(
                                binding.tvBadgeReply,
                                if (1 in clearedTabs) 0 else unread["REPLY"] ?: 0
                            )
                            BadgeHelper.setBadge(
                                binding.tvBadgeShare,
                                if (2 in clearedTabs) 0 else unread["FRIEND_SHARE"] ?: 0
                            )
                            BadgeHelper.setBadge(
                                binding.tvBadgeSystem,
                                if (3 in clearedTabs) 0 else unread["SYSTEM"] ?: 0
                            )
                            BadgeHelper.setBadge(
                                binding.tvBadgeCommunity,
                                if (4 in clearedTabs) 0 else unread["COMMUNITY"] ?: 0
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("Message", "加载消息未读数失败：${e.message}")
            }
        }
    }

    // ===================== 列表 =====================

    private fun setupRecyclerView() {
        val onCreationClick: (String) -> Unit = { creationOid ->
            startActivity(
                Intent(this, CreationDetailActivity::class.java)
                    .putExtra(CreationDetailActivity.KEY_CREATION_OID, creationOid)
            )
        }
        val onArticleClick: (String) -> Unit = { articleOid ->
            startActivity(
                Intent(this, ArticleDetailActivity::class.java)
                    .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, articleOid)
            )
        }
        val onItemClick: (String) -> Unit = { senderOid ->
            startActivity(
                Intent(this, HomepageActivity::class.java)
                    .putExtra(HomepageActivity.KEY_STUDENT_OID, senderOid)
            )
        }

        tabStates = listOf(
            TabState(0, MessageAdapter(onCreationClick, onArticleClick, onItemClick)),
            // "回复我的"：点击消息文本弹出回复输入栏
            TabState(1, MessageAdapter(onCreationClick, onArticleClick, onItemClick, onReplyClick = { showReplyBar(it) })),
            TabState(2, MessageAdapter(onCreationClick, onArticleClick, onItemClick)),
            TabState(3, MessageAdapter(onCreationClick, onArticleClick, onItemClick)),
            TabState(4, MessageAdapter(onCreationClick, onArticleClick, onItemClick))
        )

        tabStates.forEach { state ->
            // 系统通知/社区通知 Tab（index 3/4）：所有条目头像统一显示喇叭图标
            state.adapter.isSystemTab = (state.index == 3 || state.index == 4)
            state.adapter.headerLabel = getString(
                if (state.index == 4) R.string.message_community_notification
                else R.string.message_system_notification
            )
            state.recycler = when (state.index) {
                0 -> binding.rvTabCreation
                1 -> binding.rvTabReply
                2 -> binding.rvTabShare
                3 -> binding.rvTabSystem
                else -> binding.rvTabCommunity
            }
            state.recycler.layoutManager = LinearLayoutManager(this)
            state.recycler.adapter = state.adapter

            // 滚动到底部加载下一页（按各自 Tab 的分页状态）
            state.recycler.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val total = lm.itemCount
                    if (total <= 0) return // 空列表/首帧布局时不触发分页
                    val lastVisible = lm.findLastVisibleItemPosition()
                    if (!state.isLoading && state.hasMore && lastVisible >= total - 3) {
                        loadMessages(state)
                    }
                }
            })

            if (state.index != 0) state.recycler.visibility = View.GONE
        }
    }

    // ===================== Tab 切换 =====================

    private fun setupTabs() {
        val tabViews = listOf(
            binding.tabCreation, binding.tabReply, binding.tabShare,
            binding.tabSystem, binding.tabCommunity
        )
        tabViews.forEachIndexed { index, tab ->
            tab.setOnClickListener { selectTab(index) }
        }
        // 栏目高度由内容决定，滑块需按实际布局尺寸校准（首帧后及尺寸变化时）
        binding.tabBarContainer.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) {
                applyIndicatorBounds()
                binding.tabIndicator.translationX = currentTab.coerceAtLeast(0) * tabWidth
            }
        }
        selectTab(0)
    }

    private fun selectTab(index: Int, animate: Boolean = true) {
        if (index == currentTab) return
        // 切换方向：>0 向右切（新栏目从右侧进入），<0 向左切
        val direction = when {
            index > currentTab -> 1f
            index < currentTab -> -1f
            else -> 0f
        }
        currentTab = index
        updateTabVisuals(index)
        backToTopController?.detach()
        backToTopController = null
        // 切换 Tab 时取消正在进行的回复，收起输入栏
        if (binding.replyInputBar.visibility == View.VISIBLE) cancelReply()

        tabStates.forEachIndexed { i, state ->
            if (i == index) {
                state.recycler.visibility = View.VISIBLE
                if (animate && direction != 0f) {
                    // 点击 Tab 切换：页面平移进场 + 淡入
                    state.recycler.translationX = direction * dp(120)
                    state.recycler.alpha = 0.4f
                    state.recycler.animate().translationX(0f).alpha(1f)
                        .setDuration(220)
                        .setInterpolator(android.view.animation.DecelerateInterpolator())
                        .start()
                } else {
                    state.recycler.translationX = 0f
                    state.recycler.alpha = 1f
                }
            } else {
                state.recycler.visibility = View.GONE
            }
        }

        tabStates.getOrNull(index)?.let { state ->
            state.recycler.visibility = View.VISIBLE
            backToTopController = BackToTopController.attach(
                state.recycler,
                findViewById(R.id.back_to_top)
            )
            backToTopController?.refresh()
        }

        applyIndicatorBounds()
        binding.tabIndicator.animate()
            .translationX(index * tabWidth)
            .setDuration(200)
            .start()

        // 进入该类别后，对应未读数清零（本地，本次会话内不回填）
        clearedTabs.add(index)
        when (index) {
            0 -> BadgeHelper.setBadge(binding.tvBadgeCreation, 0)
            1 -> BadgeHelper.setBadge(binding.tvBadgeReply, 0)
            2 -> BadgeHelper.setBadge(binding.tvBadgeShare, 0)
            3 -> BadgeHelper.setBadge(binding.tvBadgeSystem, 0)
            4 -> BadgeHelper.setBadge(binding.tvBadgeCommunity, 0)
        }

        // 数据按 Tab 缓存：加载过的不重复请求；没加载过现在拉取
        ensureLoaded(tabStates[index])
        updateEmptyState()
    }

    /** Tab 图标/文字选中态 */
    private fun updateTabVisuals(index: Int) {
        val tabViews = listOf(
            binding.tabCreation, binding.tabReply, binding.tabShare,
            binding.tabSystem, binding.tabCommunity
        )
        val icons = listOf(
            binding.ivTabCreation, binding.ivTabReply, binding.ivTabShare,
            binding.ivTabSystem, binding.ivTabCommunity
        )
        val labels = listOf(
            binding.tvTabCreation, binding.tvTabReply, binding.tvTabShare,
            binding.tvTabSystem, binding.tvTabCommunity
        )
        tabViews.forEachIndexed { i, tab ->
            tab.isSelected = (i == index)
            icons[i].isSelected = (i == index)
            labels[i].paint.isFakeBoldText = (i == index)
            labels[i].setTextColor(getColor(if (i == index) R.color.text_primary else R.color.text_secondary))
        }
    }

    /** 该 Tab 从未成功加载过时拉取第一页（拖拽预加载也走这里） */
    private fun ensureLoaded(state: TabState) {
        if (!state.loadedOnce && !state.isLoading) {
            state.loadedOnce = true
            loadMessages(state)
        }
    }

    // ===================== 数据加载 =====================

    /**
     * 加载消息列表（POST notification/v3/page，带 a/b 签名，游标分页）。
     * state.cursor == null 表示第一页，之后带上一页响应的 nextCursor；hasMore=false 表示没有更多。
     */
    private fun loadMessages(state: TabState) {
        if (state.isLoading) return
        state.isLoading = true
        val requestSeq = ++state.seq
        val isFirstPage = state.cursor == null
        if (isFirstPage && state.index == currentTab) {
            binding.progressBar.visibility = View.VISIBLE
            binding.tvEmpty.visibility = View.GONE
        }

        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            state.isLoading = false
            startActivity(Intent(this, LoginActivity::class.java))
            finish()
            return
        }

        val group = tabs[state.index].group

        thread {
            try {
                // 请求体与网页端一致：首页 cursor 为显式 null
                val cursorJson = state.cursor?.let { "\"$it\"" } ?: "null"
                val jsonBody = """{"group": "$group", "filter": "ALL", "cursor": $cursorJson, "pageSize": 20}""".trimIndent()
                val cookie = "token=$token"
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/notification/v3/page")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    val resp = gson.fromJson(json, NotificationV3PageResponse::class.java)
                    val list = resp.body?.items ?: emptyList()
                    val nextCursor = resp.body?.nextCursor
                    val hasMore = resp.body?.hasMore == true
                    val readToken = resp.body?.readToken

                    runOnUiThread {
                        // 过期响应（该 Tab 已发起新的加载）：完全忽略
                        if (requestSeq != state.seq) {
                            return@runOnUiThread
                        }
                        if (isFirstPage) {
                            state.adapter.submitData(list)
                        } else {
                            state.adapter.addData(list)
                        }
                        state.cursor = nextCursor
                        state.hasMore = hasMore
                        if (state.index == currentTab) {
                            binding.progressBar.visibility = View.GONE
                            updateEmptyState()
                        }
                        state.isLoading = false
                    }

                    // 与网页端一致：列表加载出来的条目即标记为已读（失败静默，不影响使用）
                    if (readToken != null && list.isNotEmpty()) {
                        markRead(cookie, group, readToken, list.mapNotNull { it.id }.take(50))
                    }
                } else {
                    runOnUiThread {
                        if (requestSeq != state.seq) {
                            return@runOnUiThread
                        }
                        if (isFirstPage) state.loadedOnce = false // 失败允许下次重试
                        if (state.index == currentTab) {
                            binding.progressBar.visibility = View.GONE
                            updateEmptyState()
                            Toast.makeText(this, "加载失败，请稍后重试", Toast.LENGTH_SHORT).show()
                        }
                        state.isLoading = false
                    }
                }
            } catch (e: Exception) {
                Log.e("Message", "加载消息失败：${e.message}")
                runOnUiThread {
                    if (requestSeq != state.seq) {
                        return@runOnUiThread
                    }
                    if (isFirstPage) state.loadedOnce = false
                    if (state.index == currentTab) {
                        binding.progressBar.visibility = View.GONE
                        updateEmptyState()
                    }
                    state.isLoading = false
                }
            }
        }
    }

    /**
     * 服务端标记已读（POST notification/v3/mark_read，带 a/b 签名，后台线程调用）。
     * 负载 {group, filter, readToken, ids:[≤50]}：readToken 来自对应页响应，约 10 分钟有效。
     */
    private fun markRead(cookie: String, group: String, readToken: String, ids: List<String>) {
        if (ids.isEmpty()) return
        try {
            val jsonBody = gson.toJson(com.google.gson.JsonObject().apply {
                addProperty("group", group)
                addProperty("filter", "ALL")
                addProperty("readToken", readToken)
                add("ids", gson.toJsonTree(ids))
            })
            val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
            val request = Request.Builder()
                .url("https://community-web.ccw.site/notification/v3/mark_read")
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .addHeader("Cookie", cookie)
                .addHeader("a", a)
                .addHeader("b", b)
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.e("Message", "标记已读失败：HTTP ${response.code}")
                }
            }
        } catch (e: Exception) {
            Log.e("Message", "标记已读失败：${e.message}")
        }
    }

    private fun updateEmptyState() {
        if (currentTab < 0) return
        val state = tabStates.getOrNull(currentTab) ?: return
        binding.tvEmpty.visibility =
            if (state.adapter.itemCount == 0) View.VISIBLE else View.GONE
    }

    // ===================== 回复消息 =====================

    /** 底部回复输入栏：发送/取消/键盘贴边/聚焦展开多行 */
    private fun setupReplyBar() {
        binding.btnSend.setOnClickListener { submitReply() }
        // 回复提示条左侧 X：取消回复并收起输入栏（消息页输入栏只在回复态出现）
        binding.btnClearReply.setOnClickListener { cancelReply() }
        // 图片：相册选图 → 上传到 m.ccw.site → 把 ![](url) 插到光标处
        // 点按钮时先记住光标位置（相册会让输入框失焦），上传完按它决定插入点
        binding.btnAddImage.setOnClickListener {
            CommentImageUploader.captureAnchor(binding.etMessage)
            pickReplyImage.launch("image/*")
        }
        // 工具栏「放大/缩小输入框」：切换聚焦状态下的输入区高度（约 3.5 行 / 15.5 行），未聚焦仍为单行
        ReplyInputBarHelper.attachSizeToggle(binding.btnInputSize, binding.etMessage, binding.replyInputContainer)
        // 「发送」随内容显隐：空输入时隐藏，工具栏只留表情/图片两个图标
        ReplyInputBarHelper.attachSendVisibility(binding.etMessage, binding.btnSend)
        // 表情面板：点输入栏内的表情按钮展开/收起，选中表情插入光标处
        emojiPanel = EmojiPanelHelper(this, binding.replyInputBar, binding.etMessage).also { it.attach() }
        // 聚焦展开为多行输入（可换行），失焦收合回单行
        binding.etMessage.setOnFocusChangeListener { _, hasFocus ->
            ReplyInputBarHelper.onFocusChange(binding.etMessage, binding.replyInputContainer, hasFocus)
        }
        // 输入栏贴键盘上沿（edge-to-edge 下 adjustResize 不生效），收起时只保留导航栏高度
        ViewCompat.setOnApplyWindowInsetsListener(binding.replyInputBar) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val nav = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            // 只避让键盘/导航栏本身的高度，不再额外加空隙：多补的 8dp 会在输入栏底部
            // 露出一条透明带（输入栏根布局背景为 @null），看起来就是栏与键盘之间的缝隙
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, maxOf(ime, nav))
            updateBackToTopPosition()
            insets
        }
        binding.replyInputBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateBackToTopPosition()
        }
        ViewCompat.requestApplyInsets(binding.replyInputBar)
    }

    /** 上传回复图片：成功后把 ![](url) 插到光标处，失败提示原因 */
    private fun uploadReplyImage(uri: Uri) {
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

    /** 点击消息文本：弹出回复输入栏并聚焦键盘 */
    private fun showReplyBar(item: NotificationItem) {
        replyTargetId = item.triggeredById?.toLongOrNull()
        replyTargetName = item.senderName?.takeIf { it.isNotBlank() }
            ?: item.senderInfo?.name?.takeIf { it.isNotBlank() }
        replyTargetItem = item
        val targetName = replyTargetName ?: "匿名用户"
        binding.etMessage.hint = "回复 @$targetName："
        // 输入框上方提示回复对象与被回复内容（与文章/作品/主页留言的输入栏一致）
        ReplyInputBarHelper.setReplyTargetText(binding.tvReplyTarget, targetName, item.comment)
        binding.replyTargetBox.visibility = View.VISIBLE
        if (binding.replyInputBar.visibility != View.VISIBLE) {
            binding.replyInputBar.visibility = View.VISIBLE
            updateBackToTopPosition()
            binding.replyInputBar.translationY = (if (binding.replyInputBar.height > 0) binding.replyInputBar.height else dp(60)).toFloat()
            binding.replyInputBar.alpha = 0f
            binding.replyInputBar.animate().translationY(0f).alpha(1f)
                .setDuration(220)
                .setInterpolator(android.view.animation.DecelerateInterpolator())
                .withEndAction { updateBackToTopPosition() }
                .start()
        }
        binding.etMessage.requestFocus()
        binding.etMessage.post {
            val imm = getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.showSoftInput(binding.etMessage, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    /** 收起软键盘 */
    private fun hideKeyboard() {
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE)
            as? android.view.inputmethod.InputMethodManager ?: return
        imm.hideSoftInputFromWindow(binding.etMessage.windowToken, 0)
    }

    /** 取消回复：取消输入框聚焦并收起键盘；消息页的输入栏随之隐藏 */
    private fun cancelReply() {
        emojiPanel?.close()
        binding.etMessage.clearFocus()
        hideKeyboard()
        replyTargetId = null
        replyTargetName = null
        replyTargetItem = null
        binding.etMessage.setText("")
        binding.etMessage.hint = "写下你的回复..."
        binding.replyTargetBox.visibility = View.GONE
        binding.tvReplyTarget.text = ""
        val bar = binding.replyInputBar
        bar.animate().cancel()
        bar.animate().translationY((if (bar.height > 0) bar.height else dp(60)).toFloat()).alpha(0f)
            .setDuration(180)
            .setInterpolator(android.view.animation.AccelerateInterpolator())
            .withEndAction {
                bar.visibility = View.GONE
                bar.alpha = 1f
                updateBackToTopPosition()
            }
            .start()
    }

    /**
     * 发送回复（带 a/b 签名），按消息类型分流：
     * CREATION/POST/PROFILE → comment/create（topic 取自消息条目）；
     * EXTENSION 等其它类型 → comment/reply（负载仅 content+replyToId，topic 由服务端解析）。
     */
    private fun submitReply() {
        // 图片必须独占一行：发送前把 ![](url) 前后补换行（服务端/渲染端都按行解析）
        val content = CommentImageUploader.normalizeImageBlocks(
            binding.etMessage.text?.toString().orEmpty()
        )
        if (content.isEmpty()) {
            Toast.makeText(this, "先写点什么吧", Toast.LENGTH_SHORT).show()
            return
        }
        val targetId = replyTargetId
        val item = replyTargetItem
        if (targetId == null || item == null) {
            Toast.makeText(this, "回复对象已失效", Toast.LENGTH_SHORT).show()
            cancelReply()
            return
        }
        val token = CookieManager.getToken(this) ?: return
        val myOid = CookieManager.getStudentOid(this) ?: CookieManager.getUid(this)
        if (myOid.isNullOrEmpty()) {
            Toast.makeText(this, "登录信息异常，请重新登录", Toast.LENGTH_SHORT).show()
            return
        }
        if (posting) return
        posting = true
        binding.btnSend.isEnabled = false

        val subjectType = item.subjectType?.takeIf { it.isNotBlank() }
            ?: item.content?.subjectType ?: "CREATION"
        val subjectOid = item.subjectOid?.takeIf { it.isNotBlank() }
            ?: item.content?.subjectOid ?: ""
        val outline = item.subjectOutline?.takeIf { it.isNotBlank() }
            ?: item.content?.subjectOutline
            // 个人主页留言无标题，抓包中 outline 固定为 "-TxT-"
            ?: "-TxT-"

        // 回复接口按消息类型分流：
        // - EXTENSION（拓展/插件评论）等 comment/create 不支持的消息类型走 comment/reply——
        //   负载只需 {content, replyToId}（replyToId 即消息条目的 triggeredById，为字符串），
        //   topic/parentId 由服务端根据 replyToId 自行解析，新增消息类型无需额外适配；
        // - CREATION / POST / PROFILE 维持 comment/create，topic 三要素取自消息条目。
        //   文章（POST）与作品不同：topic 内必须嵌 ext.slug（同 ArticleDetailActivity），
        //   否则服务端判非法负载，回复文章评论必然失败。
        val useLightReply = subjectType != "CREATION" && subjectType != "POST" && subjectType != "PROFILE"
        thread {
            var ok = false
            var errMsg: String? = null
            try {
                val replyUrl: String
                val jsonBody: String
                if (useLightReply) {
                    replyUrl = "https://community-web.ccw.site/comment/reply"
                    jsonBody = gson.toJson(com.google.gson.JsonObject().apply {
                        addProperty("content", content)
                        addProperty("replyToId", item.triggeredById ?: targetId.toString())
                    })
                } else {
                    replyUrl = "https://community-web.ccw.site/comment/create"
                    // 文章 slug：优先取条目自带（content.ext.slug），v3 也可从 url（/post/{slug}）提取；
                    // 仍缺失时用 subjectOid 查 post/search 补齐
                    var articleSlug = item.content?.ext?.slug?.takeIf { it.isNotBlank() }
                        ?: item.url?.takeIf { it.startsWith("/post/") }
                            ?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
                    if (subjectType == "POST" && articleSlug == null && subjectOid.isNotBlank()) {
                        articleSlug = fetchArticleSlug(subjectOid)
                    }
                    val payload = com.google.gson.JsonObject().apply {
                        add("commenter", com.google.gson.JsonObject().apply {
                            addProperty("accountOid", myOid)
                            addProperty("accountType", "STUDENT")
                            addProperty("avatar", CookieManager.getProfileAvatar(this@MessageActivity) ?: "")
                        })
                        addProperty("content", content)
                        addProperty("replyToId", targetId)
                        addProperty("sectionType", "COMMENT")
                        add("topic", com.google.gson.JsonObject().apply {
                            addProperty("outline", outline)
                            addProperty("subjectType", subjectType)
                            addProperty("subjectOid", subjectOid)
                            if (subjectType == "POST" && !articleSlug.isNullOrBlank()) {
                                add("ext", com.google.gson.JsonObject().apply {
                                    addProperty("slug", articleSlug)
                                })
                            }
                        })
                    }
                    jsonBody = gson.toJson(payload)
                }

                val cookie = "token=$token"
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url(replyUrl)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                client.newCall(request).execute().use { response ->
                    val json = response.body?.string()
                    val code = json?.let {
                        runCatching {
                            com.google.gson.JsonParser.parseString(it).asJsonObject
                                .get("code")?.takeIf { e -> !e.isJsonNull }?.asString
                        }.getOrNull()
                    }
                    ok = response.isSuccessful && (code == null || code == "200")
                    if (!ok) errMsg = code ?: "HTTP ${response.code}"
                }
            } catch (e: Exception) {
                Log.e("Message", "回复消息失败：${e.message}")
                errMsg = "网络错误"
            }
            runOnUiThread {
                posting = false
                binding.btnSend.isEnabled = true
                if (ok) {
                    Toast.makeText(this, "回复成功", Toast.LENGTH_SHORT).show()
                    cancelReply()
                } else {
                    Toast.makeText(this, "发送失败：${errMsg ?: "未知错误"}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** 回到顶部按钮避开底部回复栏，位移外层容器以保留完整触摸区域。 */
    private fun updateBackToTopPosition() {
        if (!::binding.isInitialized) return
        val container = findViewById<View>(R.id.back_to_top_container) ?: return
        val barHeight = if (binding.replyInputBar.visibility == View.VISIBLE) {
            binding.replyInputBar.height
        } else {
            0
        }
        container.translationY = -(barHeight + dp(8)).toFloat()
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()

    /**
     * post/search 用文章 oid 换 slug（后台线程调用）。
     * 文章评论的 comment/create 负载必须带 topic.ext.slug，消息条目未携带时在这里兜底。
     */
    private fun fetchArticleSlug(oid: String): String? {
        return try {
            val url = "https://community-web.ccw.site/post/search?sortType=DESC"
            val body = gson.toJson(com.google.gson.JsonObject().apply {
                add("oids", com.google.gson.JsonArray().apply { add(oid) })
            })
            val request = Request.Builder()
                .url(url)
                .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = response.body?.string() ?: return null
                com.google.gson.JsonParser.parseString(json).asJsonObject
                    .getAsJsonObject("body")
                    ?.getAsJsonArray("data")
                    ?.firstOrNull()
                    ?.takeIf { it.isJsonObject }
                    ?.asJsonObject
                    ?.get("slug")
                    ?.takeIf { it.isJsonPrimitive }
                    ?.asString
                    ?.takeIf { it.isNotBlank() }
            }
        } catch (e: Exception) {
            Log.e("Message", "查询文章 slug 失败：${e.message}")
            null
        }
    }

    override fun onDestroy() {
        emojiPanel?.release()
        super.onDestroy()
    }
}
