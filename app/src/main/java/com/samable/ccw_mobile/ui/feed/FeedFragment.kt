package com.samable.ccw_mobile.ui.feed

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.viewpager2.widget.ViewPager2
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ScrollToTopFragment
import com.samable.ccw_mobile.model.AggregatedFeedBody
import com.samable.ccw_mobile.model.FeedGroup
import com.samable.ccw_mobile.model.FeedItem
import com.samable.ccw_mobile.model.KcPost
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.article.ImagePreviewActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.login.LoginActivity
import com.samable.ccw_mobile.utils.AbSigner
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.KukeChatApi
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * 动态页（Twitter / X 版式）：顶部等宽双栏 Tab（左关注 / 右推荐）+ 短圆条指示条，
 * 点 Tab 或左右滑动切换；关注栏下方再挂一排筛选胶囊。
 * 默认栏目按登录态决定：未登录停在关注栏，已登录停在推荐栏（用户手动切换后不再自动跳转）。
 *
 * 时间线由两个来源合并（与网页端 KukeChat 动态页一致）：
 * - CCW 官方动态：POST spread_feed/aggregated/list（Cookie + a/b 签名，cursor 游标分页）；
 *   响应 body = { items:[分组], hasMore, nextCursor }，分组里已含协作作品参与者与同日多版本；
 *   接口不可用时退回 spread_feed/list，客户端包一层分组兜底。
 * - KukeChat 动态：chat-api.kuke.ink/api/v1（不是 CCW 接口），签 X-Kuke-Proof 头 + Bearer token：
 *     关注栏 → GET /posts/feed?scope=friends（好友 + 自己）
 *     推荐栏 → GET /posts/feed?scope=square（所有人公开动态）
 *   游标是 before_id（最小帖子 id，倒序翻页，置顶帖不参与游标）。
 *
 * 页面状态：首屏骨架 → 数据 / 空态 / 失败态；下拉刷新（两栏独立）；
 * 触底分页（两个来源各自判断是否还有下一页）；筛选在本地重建；未登录 KukeChat 时列表顶部插登录卡。
 */
class FeedFragment : Fragment(), ScrollToTopFragment {

    private lateinit var viewPager: ViewPager2
    private lateinit var tabFollowing: TextView
    private lateinit var tabRecommend: TextView
    private lateinit var tabIndicator: View

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 内页序：0=关注（左，关注的人），1=推荐（右，所有人） */
    private val pageFollowing = 0
    private val pageRecommend = 1

    /** 当前内页：默认按登录态决定（未登录看关注，已登录看推荐） */
    private var currentTab = pageFollowing

    /** 用户是否手动切换过栏目：手动选过之后，登录态没变化时不再自动把默认页拉走 */
    private var userPickedTab = false

    /** 上一次看到的 KukeChat 登录态：登录/掉登录切换时重置手动选栏标记，回到按登录态决定的默认栏 */
    private var lastKnownKcLogin = false

    /** 每个栏目的独立状态：各自的适配器、两个来源的游标与加载状态 */
    private class FeedTabState(val adapter: FeedAdapter, val recommend: Boolean) {
        var isLoading = false
        var refreshing = false
        var loadedOnce = false
        var hintText: String? = null
        var hintAction = HintAction.NONE
        /** 关注栏当前筛选 */
        var filter = FeedAdapter.Filter.ALL
        /** 筛选后内容不足时自动续拉的次数，防止无限请求 */
        var chain = 0

        // CCW 聚合接口
        var ccwCursor: String? = null
        var ccwHasMore = false
        var ccwLoadedOnce = false

        // KukeChat
        var kcBefore: Long? = null
        var kcHasMore = false
        var kcLoadedOnce = false
        /** 关注栏的 KukeChat 流：false=CCW 关注列表（/ccw/feed），true=KukeChat 互关好友（scope=friends） */
        var kcFromFriends = false
    }

    private enum class HintAction { NONE, RETRY, LOGIN_CCW, LOGIN_KC, SWITCH_RECOMMEND }

    private lateinit var tabStates: Array<FeedTabState>

    private var backToTopController: BackToTopController? = null
    private val pageRecyclerViews = arrayOfNulls<RecyclerView>(2)
    private val pageRefreshLayouts = arrayOfNulls<SwipeRefreshLayout>(2)

    /** 每页自己的空态视图（位于各自 ViewPager 页面内，随页面滑动，不遮挡横向手势） */
    private val pageEmptyBoxes = arrayOfNulls<View>(2)
    private val pageEmptyHints = arrayOfNulls<TextView>(2)
    private val pageEmptyActions = arrayOfNulls<TextView>(2)

    /** KukeChat 登录结果：登录成功后把两个栏目的 KukeChat 部分重新拉一遍 */
    private val kcLoginLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || !isAdded || view == null) return@registerForActivityResult
        val logged = KukeChatApi.isLoggedIn(requireContext())
        if (logged != lastKnownKcLogin) {
            userPickedTab = false
            lastKnownKcLogin = logged
        }
        syncDefaultTab()
        tabStates.forEach { it.adapter.setKcLoginPrompt(false) }
        refreshFeed(pageFollowing)
        refreshFeed(pageRecommend)
    }

    override fun scrollToTop() {
        if (!isAdded || view == null) return
        pageRecyclerViews.getOrNull(currentTab)?.smoothScrollToPosition(0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_feed, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        tabFollowing = view.findViewById(R.id.tab_following)
        tabRecommend = view.findViewById(R.id.tab_recommend)
        tabIndicator = view.findViewById(R.id.feed_tab_indicator)

        lastKnownKcLogin = KukeChatApi.isLoggedIn(requireContext())
        currentTab = defaultTab()
        tabStates = arrayOf(
            FeedTabState(newFeedAdapter(pageFollowing), recommend = false),
            FeedTabState(newFeedAdapter(pageRecommend), recommend = true)
        )

        tabFollowing.setOnClickListener { selectTab(pageFollowing) }
        tabRecommend.setOnClickListener { selectTab(pageRecommend) }

        setupFeedPager()
        updateTabStyle()

        loadFeed(pageRecommend, isRefresh = true)
        loadFeed(pageFollowing, isRefresh = true)
    }

    /** 未登录 KukeChat 默认看关注栏；已登录 KukeChat 默认看推荐栏 */
    private fun defaultTab(): Int =
        if (isAdded && KukeChatApi.isLoggedIn(requireContext())) pageRecommend else pageFollowing

    /** 按当前登录态把默认栏目同步到界面（用户手动切过栏目后不干预） */
    private fun syncDefaultTab() {
        if (!isAdded || view == null || userPickedTab) return
        val target = defaultTab()
        if (currentTab == target) return
        currentTab = target
        viewPager.setCurrentItem(target, false)
        updateTabStyle()
        updateEmptyHints()
        pageRecyclerViews.getOrNull(target)?.let { attachBackToTop(it) }
        tabIndicator.post { moveIndicator(target.toFloat()) }
    }

    override fun onDestroyView() {
        // 视图销毁后后台线程可能还有结果回来：这里断掉视图引用，避免刷新落到已销毁的列表上
        backToTopController?.detach()
        backToTopController = null
        if (::tabStates.isInitialized) {
            tabStates.forEachIndexed { index, state ->
                pageRecyclerViews.getOrNull(index)?.let { state.adapter.detachRecyclerView(it) }
            }
        }
        pageRecyclerViews.fill(null)
        pageRefreshLayouts.fill(null)
        pageEmptyBoxes.fill(null)
        pageEmptyHints.fill(null)
        pageEmptyActions.fill(null)
        super.onDestroyView()
    }

    override fun onResume() {
        super.onResume()
        if (!isAdded || view == null) return
        // 页面真正可见时（含刚切到动态页、登录/登出/掉登录返回）按最新 KukeChat 登录态校正默认栏目
        val kcLogged = KukeChatApi.isLoggedIn(requireContext())
        if (kcLogged != lastKnownKcLogin) {
            // 登录态发生了切换（含未登录→自动续登、已登录→失效清掉）：重新按默认栏目定位
            userPickedTab = false
            lastKnownKcLogin = kcLogged
        }
        syncDefaultTab()
        // 首次失败（冷启动网络未就绪）、刚登录 CCW / KukeChat 回来时，把还没成功拉到的那部分补载一次
        val ccwLogged = !CookieManager.getStudentOid(requireContext()).isNullOrEmpty()
        tabStates.forEachIndexed { index, state ->
            if (state.isLoading) return@forEachIndexed
            val needCcw = index == pageFollowing && ccwLogged && !state.ccwLoadedOnce
            val needKc = kcLogged && !state.kcLoadedOnce
            if (needCcw || needKc) refreshFeed(index)
        }
        // 本地 token 可能已经过期（掉登录）：后台校验，失效时用保存的密码自动续登或清掉登录态
        validateSessionAsync()
    }

    /** 是否正在后台校验登录态，避免重复请求 */
    private var sessionSyncing = false

    /**
     * 后台校验 KukeChat 登录态：
     * - 有本地 token：调 `me()` 校验，401 时 `me()` 内部会清掉会话；
     * - 会话失效或本来就没有会话：用保存的账号密码自动重新登录（手动退出会清掉保存的密码）；
     * - 网络异常不误判成掉登录；token 发生变化时刷新两栏并回到按登录态决定的默认栏目。
     */
    private fun validateSessionAsync() {
        if (sessionSyncing || !isAdded) return
        sessionSyncing = true
        val appContext = requireContext().applicationContext
        val tokenBefore = KukeChatApi.token(appContext)

        thread {
            try {
                if (tokenBefore != null) {
                    KukeChatApi.me(appContext)
                }
                if (!KukeChatApi.isLoggedIn(appContext)) {
                    KukeChatApi.reloginWithSavedCredentials(appContext)
                }
            } catch (t: Throwable) {
                Log.w("Feed", "校验 KukeChat 登录态失败：${t.message}")
            } finally {
                sessionSyncing = false
            }

            val tokenAfter = KukeChatApi.token(appContext)
            if (tokenBefore == tokenAfter) return@thread
            val act = activity ?: return@thread
            act.runOnUiThread {
                if (!isAdded || view == null) return@runOnUiThread
                val logged = tokenAfter != null
                if (logged != lastKnownKcLogin) {
                    userPickedTab = false
                    lastKnownKcLogin = logged
                }
                syncDefaultTab()
                // 登录态变了：两栏按最新状态重新加载或回到登录空态
                refreshFeed(pageFollowing)
                refreshFeed(pageRecommend)
            }
        }
    }

    private fun newFeedAdapter(tabIndex: Int) = FeedAdapter(
        onAvatarClick = { oid -> if (oid.isNotBlank()) openHomepage(oid) },
        onCardClick = { oid, coverUrl -> openCreationDetail(oid, coverUrl) },
        onArticleClick = { articleOid -> openArticleDetail(articleOid) },
        onKcAuthorClick = { oid -> if (oid.isNotBlank()) openHomepage(oid) },
        onKcImageClick = { url -> openImage(url) },
        onKcComments = { post -> openKcComments(tabIndex, post) },
        onKcCreationClick = { oid -> openCreationDetail(oid, "") },
        onKcLogin = { openKcLogin() },
        onKcRepost = { post -> showKcRepost(post) }
    ).apply {
        onFooterRetry = { loadFeed(tabIndex, isRefresh = false) }
        onKcLike = { post -> handleKcLike(tabIndex, post) }
    }

    // ===================== Tab 栏 =====================

    private fun selectTab(index: Int) {
        if (currentTab == index) {
            pageRecyclerViews.getOrNull(index)?.smoothScrollToPosition(0)
            return
        }
        userPickedTab = true
        currentTab = index
        updateTabStyle()
        viewPager.currentItem = index
    }

    private fun updateTabStyle() {
        if (!isAdded || view == null) return
        val following = currentTab == pageFollowing
        tabFollowing.setTextColor(ContextCompat.getColor(requireContext(), if (following) R.color.text_primary else R.color.feed_text_muted))
        tabFollowing.setTypeface(null, if (following) Typeface.BOLD else Typeface.NORMAL)
        tabRecommend.setTextColor(ContextCompat.getColor(requireContext(), if (following) R.color.feed_text_muted else R.color.text_primary))
        tabRecommend.setTypeface(null, if (following) Typeface.NORMAL else Typeface.BOLD)
    }

    // ===================== 内容区（ViewPager2 双页面） =====================

    private class FeedPageHolder(view: View) : RecyclerView.ViewHolder(view) {
        val refresh: SwipeRefreshLayout = view.findViewById(R.id.srl_feed_page)
        val rv: RecyclerView = view.findViewById<RecyclerView>(R.id.rv_feed_page).apply {
            layoutManager = LinearLayoutManager(view.context)
        }
        val emptyBox: View = view.findViewById(R.id.empty_feed_box)
        val emptyHint: TextView = view.findViewById(R.id.empty_feed_hint)
        val emptyAction: TextView = view.findViewById(R.id.empty_feed_action)
        /** 绑定的栏目序（0=关注，1=推荐）；回收时 bindingAdapterPosition 可能已失效，单独记一份 */
        var boundTab: Int = RecyclerView.NO_POSITION
    }

    private inner class FeedPagerAdapter : RecyclerView.Adapter<FeedPageHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FeedPageHolder {
            val holder = FeedPageHolder(layoutInflater.inflate(R.layout.item_feed_page, parent, false))
            holder.refresh.setColorSchemeColors(ContextCompat.getColor(parent.context, R.color.accent_teal))
            holder.rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    val position = holder.bindingAdapterPosition
                    if (position == RecyclerView.NO_POSITION) return
                    val state = tabStates[position]
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val total = state.adapter.itemCount
                    if (total <= 0) return
                    val more = state.ccwHasMore || state.kcHasMore
                    if (!state.isLoading && more && lm.findLastVisibleItemPosition() >= total - 3) {
                        // 底部状态行会触发 notifyItemInserted，不能同步在滚动回调里执行
                        recyclerView.post {
                            if (!state.isLoading && (state.ccwHasMore || state.kcHasMore)) {
                                loadFeed(position, isRefresh = false)
                            }
                        }
                    }
                }
            })
            holder.refresh.setOnRefreshListener {
                val position = holder.bindingAdapterPosition
                if (position != RecyclerView.NO_POSITION) refreshFeed(position)
            }
            return holder
        }

        override fun getItemCount() = tabStates.size

        override fun onBindViewHolder(holder: FeedPageHolder, position: Int) {
            val state = tabStates[position]
            holder.rv.adapter = state.adapter
            holder.boundTab = position
            // 让适配器知道自己的宿主，布局中收到的 notify 可以自动推迟，避免直接闪退
            state.adapter.attachRecyclerView(holder.rv)
            pageRecyclerViews[position] = holder.rv
            pageRefreshLayouts[position] = holder.refresh
            pageEmptyBoxes[position] = holder.emptyBox
            pageEmptyHints[position] = holder.emptyHint
            pageEmptyActions[position] = holder.emptyAction
            applyEmptyState(position)
            holder.refresh.isRefreshing = state.refreshing
            if (position == currentTab) attachBackToTop(holder.rv)
        }

        override fun onViewRecycled(holder: FeedPageHolder) {
            val position = holder.boundTab
            if (position != RecyclerView.NO_POSITION) {
                tabStates.getOrNull(position)?.adapter?.detachRecyclerView(holder.rv)
                if (pageRecyclerViews.getOrNull(position) === holder.rv) pageRecyclerViews[position] = null
                if (pageRefreshLayouts.getOrNull(position) === holder.refresh) pageRefreshLayouts[position] = null
                if (pageEmptyBoxes.getOrNull(position) === holder.emptyBox) pageEmptyBoxes[position] = null
                if (pageEmptyHints.getOrNull(position) === holder.emptyHint) pageEmptyHints[position] = null
                if (pageEmptyActions.getOrNull(position) === holder.emptyAction) pageEmptyActions[position] = null
            }
            holder.boundTab = RecyclerView.NO_POSITION
            super.onViewRecycled(holder)
        }
    }

    private fun setupFeedPager() {
        viewPager = view?.findViewById(R.id.feed_pager) ?: return
        viewPager.adapter = FeedPagerAdapter()
        viewPager.offscreenPageLimit = tabStates.size
        // 默认栏目按登录态决定，初始定位不带动画
        viewPager.setCurrentItem(currentTab, false)
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                super.onPageScrolled(position, positionOffset, positionOffsetPixels)
                moveIndicator(position + positionOffset)
            }

            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                if (currentTab != position) {
                    currentTab = position
                    userPickedTab = true
                    updateTabStyle()
                }
                pageRecyclerViews.getOrNull(position)?.let { rv -> rv?.let { attachBackToTop(it) } }
                updateEmptyHints()
            }
        })
        tabIndicator.post { moveIndicator(currentTab.toFloat()) }
        tabFollowing.doOnLayout { moveIndicator(currentTab.toFloat()) }
        viewPager.post { pageRecyclerViews.getOrNull(currentTab)?.let { rv -> rv?.let { attachBackToTop(it) } } }
    }

    private fun moveIndicator(position: Float) {
        if (!isAdded || view == null) return
        // 左侧是关注、右侧是推荐
        val tabs = arrayOf(tabFollowing, tabRecommend)
        val index = position.toInt().coerceIn(0, tabs.lastIndex)
        val next = (index + 1).coerceAtMost(tabs.lastIndex)
        val fraction = (position - index).coerceIn(0f, 1f)
        val from = tabs[index]
        val to = tabs[next]
        if (from.width == 0) return
        val x = from.left + (to.left - from.left) * fraction
        val widthPx = from.width + (to.width - from.width) * fraction

        val lp = tabIndicator.layoutParams
        val w = widthPx.toInt().coerceAtLeast(1)
        if (lp.width != w) {
            lp.width = w
            tabIndicator.layoutParams = lp
        }
        tabIndicator.translationX = x
    }

    private fun attachBackToTop(rv: RecyclerView) {
        val button = view?.findViewById<View>(R.id.back_to_top) ?: return
        backToTopController?.detach()
        backToTopController = BackToTopController.attach(rv, button)
    }

    // ===================== 跳转 / 登录 =====================

    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(
            Intent(requireContext(), HomepageActivity::class.java)
                .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid)
        )
    }

    private fun openCreationDetail(oid: String, coverUrl: String) {
        if (oid.isBlank()) return
        startActivity(
            Intent(requireContext(), CreationDetailActivity::class.java)
                .putExtra(CreationDetailActivity.KEY_CREATION_OID, oid)
                .putExtra(CreationDetailActivity.KEY_COVER_URL, coverUrl)
        )
    }

    private fun openArticleDetail(articleOid: String) {
        if (articleOid.isBlank()) return
        startActivity(
            Intent(requireContext(), ArticleDetailActivity::class.java)
                .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, articleOid)
        )
    }

    private fun openImage(url: String) {
        if (url.isBlank()) return
        startActivity(
            Intent(requireContext(), ImagePreviewActivity::class.java)
                .putExtra(ImagePreviewActivity.EXTRA_URL, url)
        )
    }

    private fun openKcLogin() {
        kcLoginLauncher.launch(Intent(requireContext(), KukeChatLoginActivity::class.java))
    }

    private fun openKcComments(tabIndex: Int, post: KcPost) {
        val state = tabStates.getOrNull(tabIndex) ?: return
        val current = state.adapter.kcPost(post.id) ?: post
        KukeChatCommentsSheet(requireContext(), current) { count ->
            val latest = state.adapter.kcPost(current.id) ?: current
            state.adapter.updateKcPost(latest.copy(commentCount = count))
        }.show()
    }

    /** 转发：底部弹层预览原文 + 可选评论，确认后 POST /posts（repost_of_id） */
    private fun showKcRepost(post: KcPost) {
        if (!isAdded) return
        if (!KukeChatApi.isLoggedIn(requireContext())) {
            openKcLogin()
            return
        }
        KukeChatRepostSheet(requireContext(), post) {
            if (isAdded) refreshFeed(currentTab)
        }.show()
    }

    /** 点赞：先本地翻转，再请求 KukeChat，失败回滚 */
    private fun handleKcLike(tabIndex: Int, updated: KcPost) {
        if (!isAdded) return
        if (!KukeChatApi.isLoggedIn(requireContext())) {
            openKcLogin()
            return
        }
        val state = tabStates.getOrNull(tabIndex) ?: return
        val previous = state.adapter.kcPost(updated.id) ?: return
        state.adapter.updateKcPost(updated)

        val appContext = requireContext().applicationContext
        thread {
            try {
                val result = KukeChatApi.toggleLike(appContext, updated.id)
                activity?.runOnUiThread {
                    state.adapter.updateKcPost(updated.copy(likedByMe = result.liked, likeCount = result.likeCount))
                }
            } catch (e: Exception) {
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    state.adapter.updateKcPost(previous)
                    if (e is KukeChatApi.ApiException && e.status == 401) {
                        state.adapter.setKcLoginPrompt(true)
                        Toast.makeText(requireContext(), "KukeChat 登录已失效", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(requireContext(), "点赞失败，请稍后再试", Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    // ===================== 空态 / 失败态 =====================

    private fun updateEmptyHints() {
        if (!isAdded || view == null) return
        for (index in tabStates.indices) applyEmptyState(index)
    }

    /** 把某一栏的 hint 状态同步到它自己页面内的空态视图上（各页各一份，互不串页） */
    private fun applyEmptyState(tabIndex: Int) {
        if (!isAdded) return
        val state = tabStates.getOrNull(tabIndex) ?: return
        val box = pageEmptyBoxes.getOrNull(tabIndex) ?: return
        val hint = pageEmptyHints.getOrNull(tabIndex) ?: return
        val action = pageEmptyActions.getOrNull(tabIndex) ?: return
        val text = state.hintText
        if (text == null) {
            box.visibility = View.GONE
            return
        }
        box.visibility = View.VISIBLE
        hint.text = text

        when (state.hintAction) {
            HintAction.RETRY -> {
                action.visibility = View.VISIBLE
                action.text = "重新加载"
                action.setOnClickListener { refreshFeed(tabIndex) }
            }
            HintAction.LOGIN_CCW -> {
                action.visibility = View.VISIBLE
                action.text = "登录 CCW"
                action.setOnClickListener {
                    startActivity(Intent(requireContext(), LoginActivity::class.java))
                }
            }
            HintAction.LOGIN_KC -> {
                action.visibility = View.VISIBLE
                action.text = "登录 KukeChat"
                action.setOnClickListener { openKcLogin() }
            }
            HintAction.SWITCH_RECOMMEND -> {
                action.visibility = View.VISIBLE
                action.text = "去推荐看看"
                action.setOnClickListener { selectTab(pageRecommend) }
            }
            HintAction.NONE -> action.visibility = View.GONE
        }
    }

    private fun loadFeed(tabIndex: Int, isRefresh: Boolean) {
        val state = tabStates[tabIndex]
        if (state.isLoading) return
        if (tabIndex == pageRecommend) loadSquare(tabIndex, isRefresh) else loadFollowing(tabIndex, isRefresh)
    }

    private fun refreshFeed(tabIndex: Int) {
        val state = tabStates[tabIndex]
        if (state.isLoading) {
            state.refreshing = false
            pageRefreshLayouts.getOrNull(tabIndex)?.isRefreshing = false
            return
        }
        state.refreshing = true
        state.chain = 0
        loadFeed(tabIndex, isRefresh = true)
    }

    private fun beginLoading(tabIndex: Int, isRefresh: Boolean) {
        val state = tabStates[tabIndex]
        state.isLoading = true
        state.hintText = null
        state.hintAction = HintAction.NONE
        if (state.adapter.dataCount == 0 && !state.loadedOnce) {
            state.adapter.setSkeleton(true)
        } else if (!isRefresh) {
            state.adapter.setFooter(FeedAdapter.FooterState.LOADING)
        }
        if (currentTab == tabIndex) updateEmptyHints()
    }

    /** 半页结果：两个来源各自可能成功 / 失败 / 未登录未请求，用 null 区分 */
    private class LoadResult(
        val ccw: List<FeedGroup>?,
        val ccwMore: Boolean,
        val ccwCursor: String?,
        val kc: List<KcPost>?,
        val kcMore: Boolean,
        val kcBefore: Long?
    )

    /**
     * 请求收尾：分别写入两个来源、更新底部状态与空态、结束刷新。
     */
    private fun finishLoad(tabIndex: Int, isRefresh: Boolean, result: LoadResult?, error: String? = null) {
        val state = tabStates[tabIndex]
        var chained = false

        if (result != null && isAdded && view != null) {
            val before = state.adapter.dataCount
            val kcLogged = KukeChatApi.isLoggedIn(requireContext())

            // 下拉刷新会整体替换两个来源（内部都是整表刷新），合并成一次通知即可；
            // 翻页追加走局部插入，不合并，避免丢掉插入动画和滚动位置
            if (isRefresh) state.adapter.beginBatch()
            try {
                result.ccw?.let {
                    if (isRefresh) state.adapter.submitCcw(it) else state.adapter.addData(newGroups = it)
                    state.ccwCursor = result.ccwCursor
                    state.ccwHasMore = result.ccwMore
                    state.ccwLoadedOnce = true
                }
                result.kc?.let {
                    if (isRefresh) state.adapter.submitKc(it) else state.adapter.addData(newKc = it)
                    state.kcBefore = result.kcBefore
                    state.kcHasMore = result.kcMore
                    state.kcLoadedOnce = true
                }
                // 只有在「已经能看到别的内容」时才插登录卡，避免和整页空态重复
                state.adapter.setKcLoginPrompt(tabIndex == pageFollowing && !kcLogged && state.adapter.dataCount > 0)
                state.loadedOnce = true

                val after = state.adapter.dataCount
                val hasMore = state.ccwHasMore || state.kcHasMore
                if (after > before) state.chain = 0

                // 筛选状态下这一页可能全是别的类型：还有下一页就继续拉，最多连续 5 次
                if (!isRefresh && state.filter != FeedAdapter.Filter.ALL &&
                    after == before && hasMore && state.chain < 5
                ) {
                    state.chain++
                    chained = true
                }

                if (after == 0 && !chained) {
                    if (error != null) {
                        state.hintText = "加载失败：$error"
                        state.hintAction = HintAction.RETRY
                    } else {
                        state.hintText = emptyTextFor(tabIndex)
                        state.hintAction = emptyActionFor(tabIndex)
                    }
                }
                state.adapter.setFooter(
                    when {
                        after == 0 || chained -> FeedAdapter.FooterState.NONE
                        hasMore -> FeedAdapter.FooterState.NONE
                        else -> FeedAdapter.FooterState.NO_MORE
                    }
                )
            } finally {
                if (isRefresh) state.adapter.endBatch()
            }
        } else {
            state.adapter.setSkeleton(false)
            if (state.adapter.dataCount == 0) {
                val kcLogged = isAdded && KukeChatApi.isLoggedIn(requireContext())
                val ccwLogged = isAdded && !CookieManager.getStudentOid(requireContext()).isNullOrEmpty()
                if (!kcLogged && (tabIndex == pageRecommend || !ccwLogged)) {
                    // 失败原因是 KukeChat 没登录 / token 失效：直接给登录入口，比「重试」有用
                    state.hintText = "登录 KukeChat 查看动态"
                    state.hintAction = HintAction.LOGIN_KC
                } else {
                    state.hintText = if (error != null) "加载失败：$error" else "加载失败，请重试"
                    state.hintAction = HintAction.RETRY
                }
            } else if (isRefresh) {
                if (isAdded) Toast.makeText(requireContext(), "刷新失败，请稍后再试", Toast.LENGTH_SHORT).show()
            } else {
                state.adapter.setFooter(FeedAdapter.FooterState.ERROR)
            }
            // 失败时阻止停在底部反复自动请求，点「重试」可重新发起
            state.ccwHasMore = false
            state.kcHasMore = false
        }

        state.isLoading = false
        state.refreshing = false
        pageRefreshLayouts.getOrNull(tabIndex)?.isRefreshing = false
        if (currentTab == tabIndex) updateEmptyHints()

        if (chained) {
            val rv = pageRecyclerViews.getOrNull(tabIndex)
            if (rv != null) rv.post { loadFeed(tabIndex, isRefresh = false) } else loadFeed(tabIndex, false)
        }
    }

    private fun emptyTextFor(tabIndex: Int): String {
        val state = tabStates[tabIndex]
        val kcLogged = isAdded && KukeChatApi.isLoggedIn(requireContext())
        val ccwLogged = isAdded && !CookieManager.getStudentOid(requireContext()).isNullOrEmpty()
        if (tabIndex == pageRecommend) {
            return if (!kcLogged) "登录 KukeChat 查看所有人的动态" else "KukeChat 广场还没有公开动态"
        }
        if (!kcLogged) return "登录 KukeChat，看关注的人的动态"
        if (!ccwLogged) return "登录 CCW，把关注动态一起并进来"
        return when (state.filter) {
            FeedAdapter.Filter.ALL -> "关注一些创作者，他们的动态会出现在这里"
            FeedAdapter.Filter.WORKS -> "关注的创作者最近没有作品动态"
            FeedAdapter.Filter.POSTS -> "关注的创作者最近没有发文章"
            FeedAdapter.Filter.LIKES -> "关注的创作者最近没有点赞或分享"
            FeedAdapter.Filter.FOLLOWS -> "关注的创作者最近没有新的关注"
            FeedAdapter.Filter.KUKECHAT -> "关注的人最近没有发 KukeChat 动态"
        }
    }

    private fun emptyActionFor(tabIndex: Int): HintAction {
        val kcLogged = isAdded && KukeChatApi.isLoggedIn(requireContext())
        val ccwLogged = isAdded && !CookieManager.getStudentOid(requireContext()).isNullOrEmpty()
        if (!kcLogged) return HintAction.LOGIN_KC
        if (!ccwLogged) return if (tabIndex == pageFollowing) HintAction.LOGIN_CCW else HintAction.NONE
        // 关注流空着时给个去处，比干看着强
        return if (tabIndex == pageFollowing) HintAction.SWITCH_RECOMMEND else HintAction.NONE
    }

    // ===================== 关注栏：CCW 聚合 + 我关注的人的 KukeChat 动态 =====================

    /** CCW 关注列表缓存（oid），换账号后按 studentOid 失效 */
    @Volatile
    private var ccwFollowOids: List<String>? = null
    private var ccwFollowOwner: String? = null

    /**
     * 取「我在 CCW 关注的人」的 oid 列表（POST /student/following/page）。
     * KukeChat 的 /ccw/feed 就是靠这份列表把「关注」流拼出来的；服务端 perPage 上限 20，按 20 翻页。
     */
    private fun fetchFollowingOids(cookie: String?, studentOid: String?): List<String> {
        if (cookie == null || studentOid.isNullOrBlank()) return emptyList()
        ccwFollowOids?.let { if (ccwFollowOwner == studentOid) return it }

        val out = ArrayList<String>()
        var page = 1
        while (page <= 10) {
            val body = postCcw(
                "/student/following/page?page=$page&perPage=20&sortType=DESC",
                mapOf("studentOid" to studentOid),
                cookie
            ) ?: break
            if (!body.isJsonObject) break
            val obj = body.asJsonObject
            val data = obj.getAsJsonArray("data") ?: break
            data.forEach { item ->
                val oid = item.takeIf { it.isJsonObject }
                    ?.asJsonObject?.get("followingOid")
                    ?.takeIf { it.isJsonPrimitive }?.asString
                if (!oid.isNullOrBlank() && oid !in out) out.add(oid)
            }
            val totalPages = obj.get("totalPages")?.takeIf { it.isJsonPrimitive }?.asInt ?: 1
            if (data.size() == 0 || page >= totalPages) break
            page++
        }
        ccwFollowOids = out
        ccwFollowOwner = studentOid
        return out
    }

    private fun loadFollowing(tabIndex: Int, isRefresh: Boolean) {
        val state = tabStates[tabIndex]
        if (state.isLoading) return

        val ccwLogged = !CookieManager.getStudentOid(requireContext()).isNullOrEmpty()
        val kcLogged = KukeChatApi.isLoggedIn(requireContext())
        if (!ccwLogged && !kcLogged) {
            state.hintText = "登录 KukeChat，看关注的人的动态"
            state.hintAction = HintAction.LOGIN_KC
            state.refreshing = false
            pageRefreshLayouts.getOrNull(tabIndex)?.isRefreshing = false
            if (currentTab == tabIndex) updateEmptyHints()
            return
        }

        // 后台线程不能碰 requireContext()，主线程先取好 Cookie 与游标
        val cookie: String? = if (ccwLogged) CookieManager.getCookieString(requireContext()) else null
        val studentOid = if (ccwLogged) CookieManager.getStudentOid(requireContext()) else null
        val appContext = requireContext().applicationContext
        val ccwCursor = if (isRefresh) null else state.ccwCursor
        val kcBefore = if (isRefresh) null else state.kcBefore
        // 线程里不再读 state，先把「这次要不要拉」定下来
        val ccwShouldLoad = ccwLogged && (isRefresh || state.ccwHasMore || ccwCursor == null)
        val kcShouldLoad = kcLogged && (isRefresh || state.kcHasMore || kcBefore == null)
        beginLoading(tabIndex, isRefresh)

        thread {
            var ccwGroups: List<FeedGroup>? = null
            var ccwMore = false
            var ccwNext: String? = null
            var kcPosts: List<KcPost>? = null
            var kcMore = false
            var kcBeforeNext: Long? = null
            var error: String? = null

            try {
                if (ccwShouldLoad) {
                    val payload = mutableMapOf<String, Any>()
                    ccwCursor?.let { payload["cursor"] = it }
                    val bodyEl = postCcw("/spread_feed/aggregated/list", payload, cookie)
                    if (bodyEl != null && bodyEl.isJsonObject) {
                        val body = gson.fromJson(bodyEl, AggregatedFeedBody::class.java)
                        ccwGroups = body.items ?: emptyList()
                        ccwMore = body.hasMore
                        ccwNext = body.nextCursor
                    }

                    // 聚合接口不可用（服务端灰度 / 老版本）时退回旧接口，客户端按分组包一层
                    if (ccwGroups == null) {
                        val legacy = mutableMapOf<String, Any>("num" to 20)
                        studentOid?.let { legacy["studentOid"] = it }
                        ccwCursor?.let { legacy["lastFeedId"] = it }
                        val legacyBody = postCcw("/spread_feed/list", legacy, cookie)
                        if (legacyBody != null && legacyBody.isJsonArray) {
                            val type = object : TypeToken<List<FeedItem>>() {}.type
                            val list: List<FeedItem> = gson.fromJson(legacyBody, type)
                            ccwGroups = list.mapIndexed { index, item ->
                                FeedGroup(groupId = item.feedId ?: "legacy-$index", feed = item)
                            }
                            ccwMore = list.size >= 20
                            ccwNext = list.lastOrNull()?.feedId
                        }
                    }

                    // hasMore 但游标没前进：当作到底，避免停在底部反复请求同一页
                    if (ccwMore && (ccwNext == null || ccwNext == ccwCursor)) ccwMore = false
                }

                if (kcShouldLoad) {
                    // 关注栏只放「我关注的人」：走 /ccw/feed（CCW 关注列表 → KukeChat 动态），
                    // 和网页端「关注」那一档一致；没登录 CCW / 一个都没关注时退回 KukeChat 互关好友流。
                    val oids = if (ccwLogged) fetchFollowingOids(cookie, studentOid) else emptyList()
                    val useFriends = state.kcFromFriends || oids.isEmpty()
                    var list: List<KcPost>? = null
                    var lastError: Exception? = null
                    try {
                        list = if (useFriends) {
                            KukeChatApi.feedFriends(appContext, kcBefore, 20)
                        } else {
                            KukeChatApi.feedByCcw(appContext, oids, kcBefore, 20)
                        }
                    } catch (e: Exception) {
                        lastError = e
                        Log.e("Feed", "KukeChat 关注流失败：${e.message}")
                        if (e is KukeChatApi.ApiException && e.status == 401) KukeChatApi.logout(appContext)
                    }
                    // 关注的人最近都没发：第一页再用互关好友兜一层，仍为空就交给空态
                    if (!useFriends && list.isNullOrEmpty() && kcBefore == null) {
                        val alt = runCatching { KukeChatApi.feedFriends(appContext, null, 20) }.getOrNull()
                        if (!alt.isNullOrEmpty()) {
                            list = alt
                            lastError = null
                            state.kcFromFriends = true
                        }
                    }
                    if (list != null) {
                        kcPosts = list
                        kcMore = list.size >= 20
                        val ids = list.filter { it.pinnedAt == null }.map { it.id }
                        kcBeforeNext = ids.minOrNull() ?: kcBefore
                        if (kcBeforeNext == kcBefore) kcMore = false
                    } else {
                        error = lastError?.message ?: "KukeChat 动态加载失败"
                    }
                }
            } catch (t: Throwable) {
                Log.e("Feed", "关注栏加载异常：${t.message}")
                if (error == null) error = t.message ?: "加载失败"
            } finally {
                val result = if (ccwGroups == null && kcPosts == null) {
                    null
                } else {
                    LoadResult(
                        ccw = ccwGroups,
                        ccwMore = ccwMore,
                        ccwCursor = ccwNext,
                        kc = kcPosts,
                        kcMore = kcMore,
                        kcBefore = kcBeforeNext
                    )
                }
                val act = activity
                if (act == null) {
                    state.isLoading = false
                    state.refreshing = false
                } else {
                    act.runOnUiThread { finishLoad(tabIndex, isRefresh, result, error) }
                }
            }
        }
    }

    /** 统一走社区接口：JSON 体 + Cookie + a/b 签名头，返回 body 元素；失败返回 null */
    private fun postCcw(path: String, payload: Map<String, Any>, cookie: String?): JsonElement? {
        return try {
            val jsonBody = gson.toJson(payload)
            // 社区接口需要 a/b 签名头（规则见 AbSigner），cookie 必须与业务请求完全一致
            val (a, b) = AbSigner.sign(jsonBody, cookie)
            val builder = Request.Builder()
                .url("https://community-web.ccw.site$path")
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
            cookie?.let { builder.addHeader("Cookie", it) }
            if (a.isNotEmpty()) {
                builder.addHeader("a", a)
                builder.addHeader("b", b)
            }
            client.newCall(builder.build()).execute().use { response ->
                val json = response.body?.string() ?: return null
                if (!response.isSuccessful) return null
                val root = runCatching { JsonParser.parseString(json).asJsonObject }.getOrNull() ?: return null
                val status = root.get("status")?.takeIf { !it.isJsonNull }?.asInt ?: 200
                if (status != 200) return null
                root.get("body")?.takeIf { !it.isJsonNull }
            }
        } catch (e: Exception) {
            Log.e("Feed", "CCW 请求失败 $path：${e.message}")
            null
        }
    }

    // ===================== 推荐栏：KukeChat 广场 =====================

    private fun loadSquare(tabIndex: Int, isRefresh: Boolean) {
        val state = tabStates[tabIndex]
        if (state.isLoading) return

        if (!KukeChatApi.isLoggedIn(requireContext())) {
            state.hintText = "登录 KukeChat 查看所有人的动态"
            state.hintAction = HintAction.LOGIN_KC
            state.refreshing = false
            pageRefreshLayouts.getOrNull(tabIndex)?.isRefreshing = false
            if (currentTab == tabIndex) updateEmptyHints()
            return
        }

        val appContext = requireContext().applicationContext
        val kcBefore = if (isRefresh) null else state.kcBefore
        beginLoading(tabIndex, isRefresh)

        thread {
            var posts: List<KcPost>? = null
            var more = false
            var beforeNext: Long? = null
            var error: String? = null
            try {
                val list = KukeChatApi.feedSquare(appContext, kcBefore, 20)
                posts = list
                more = list.size >= 20
                val ids = list.filter { it.pinnedAt == null }.map { it.id }
                beforeNext = ids.minOrNull() ?: kcBefore
                if (beforeNext == kcBefore) more = false
            } catch (e: Exception) {
                Log.e("Feed", "加载 KukeChat 广场失败：${e.message}")
                error = e.message ?: "加载失败"
                if (e is KukeChatApi.ApiException && e.status == 401) KukeChatApi.logout(appContext)
            } finally {
                val result = if (posts == null) null else LoadResult(
                    ccw = null,
                    ccwMore = false,
                    ccwCursor = null,
                    kc = posts,
                    kcMore = more,
                    kcBefore = beforeNext
                )
                val act = activity
                if (act == null) {
                    state.isLoading = false
                    state.refreshing = false
                } else {
                    act.runOnUiThread { finishLoad(tabIndex, isRefresh, result, error) }
                }
            }
        }
    }
}
