package com.samable.ccw_mobile.ui.article

import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.text.Html
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.Article
import com.samable.ccw_mobile.model.ArticleAuthor
import com.samable.ccw_mobile.model.ArticleFeatureImage
import com.samable.ccw_mobile.model.ArticleSearchResponse
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.login.LoginActivity
import com.samable.ccw_mobile.ui.search.SearchActivity
import com.samable.ccw_mobile.ui.search.ArticleAdapter
import com.samable.ccw_mobile.ScrollToTopFragment
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.utils.CommunityApi
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.TabIndicatorHelper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * 创作者学院（文章页）
 *
 * 结构：AppBarLayout（banner + Tab 栏）+ ViewPager2（三个内容区）。
 * - 垂直滚动：banner 先滑出视野，Tab 栏到顶吸附固定，之后滚动只发生在内容区内部；
 *   反向滚动时 Tab 解除吸附、banner 完整露出（偏移量由 AppBarLayout 全局统一管理）。
 * - 水平滑动：相邻内容区同时可见并跟手联动（ViewPager2，速度达标即翻页）。
 * - 各内容区持有独立的 RecyclerView 与加载状态，互不共享滚动位置。
 */
class ArticleFragment : Fragment(), ScrollToTopFragment {

    private lateinit var rvArticleList: RecyclerView
    private lateinit var dotContainer: LinearLayout
    private lateinit var tabFeatured: TextView
    private lateinit var tabLatest: TextView
    private lateinit var tabFavorites: TextView
    private lateinit var indicator: View
    private lateinit var viewPager: ViewPager2

    private var articleList = listOf<Article>()
    private var currentPosition = 0
    private val handler = Handler(Looper.getMainLooper())
    private var autoScrollRunnable: Runnable? = null
    private var isFirstScroll = true

    /**
     * 内层翻页序：0=精选内容，1=最新发布，2=我的收藏。
     * 通过页内左右滑动或点击 Tab 切换；
     * 栏目（首页/文章/动态/我的）之间的切换已改为底部导航点击，边界滑动不再切栏目。
     */
    private val pageFeatured = 0
    private val pageLatest = 1
    private val pageFavorites = 2

    /** 当前内页：取值 pageFeatured / pageLatest / pageFavorites */
    private var currentTab = pageFeatured

    /** 每个栏目的独立内容区：各自的列表适配器、页码与加载状态（浏览进度互不影响） */
    private class FeedTabState(val adapter: ArticleAdapter) {
        var page = 1
        var hasMore = true
        var loading = false
    }

    private lateinit var tabStates: Array<FeedTabState>

    companion object {
        /** 文章发布/编辑功能总开关：置 false 可再次隐藏入口（同时把布局里 iv_add 设为 gone） */
        const val ARTICLE_EDIT_ENABLED = true

        /** 我的收藏：与网页端一致的分页大小（/post/favorite/personal） */
        private const val FAVORITE_PER_PAGE = 12
    }

    // banner 首屏加载状态：栏目保活时 onViewCreated 只跑一次，失败需在 onResume 补载
    private var bannerLoading = false
    private var bannerLoaded = false

    private val gson = GsonBuilder().setLenient().create()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 重复点击底部「文章」时由 MainActivity 调用：展开折叠头部并滚当前内页 */
    override fun scrollToTop() {
        if (!isAdded || view == null) return
        // 文章页有随滚动折叠的 AppBarLayout，回顶需同时把 banner / Tab 栏展开
        view?.findViewById<com.google.android.material.appbar.AppBarLayout>(R.id.appbar)
            ?.setExpanded(true, true)
        pageRecyclerViews.getOrNull(currentTab)?.smoothScrollToPosition(0)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.fragment_article, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        rvArticleList = view.findViewById(R.id.rv_article_list)
        dotContainer = view.findViewById(R.id.dot_container)
        tabFeatured = view.findViewById(R.id.tab_featured)
        tabLatest = view.findViewById(R.id.tab_latest)
        tabFavorites = view.findViewById(R.id.tab_favorites)
        indicator = view.findViewById(R.id.indicator)
        viewPager = view.findViewById(R.id.vp_article_feed)
        val ivSearch = view.findViewById<ImageView>(R.id.iv_search)

        ivSearch.setOnClickListener {
            val intent = Intent(requireContext(), SearchActivity::class.java)
            intent.putExtra("default_tab", 1)
            startActivity(intent)
        }

        // 发布文章：未登录先去登录，已登录进入「我的文章」列表页。
        // 热更新版本暂时隐藏入口（功能不完善），置 ARTICLE_EDIT_ENABLED = true 并恢复布局中
        // iv_add 的 visibility 即可重新开放。
        if (ARTICLE_EDIT_ENABLED) {
            view.findViewById<ImageView>(R.id.iv_add).setOnClickListener {
                if (CookieManager.isLoggedIn(requireContext())) {
                    startActivity(Intent(requireContext(), ArticleListActivity::class.java))
                } else {
                    startActivity(Intent(requireContext(), LoginActivity::class.java))
                    Toast.makeText(requireContext(), "请先登录", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // 三个栏目各自的内容区与状态
        tabStates = arrayOf(
            FeedTabState(newFeedAdapter()),
            FeedTabState(newFeedAdapter()),
            FeedTabState(newFeedAdapter())
        )

        setupTabBar()
        setupFeedPager()
        setupRecyclerView()
        loadArticles()
        loadFeedArticles(pageFeatured, true)
        loadFeedArticles(pageLatest, true)
        loadFeedArticles(pageFavorites, true)
    }

    private fun newFeedAdapter() = ArticleAdapter(
        onItemClick = { articleOid -> openArticleDetail(articleOid) },
        onAvatarClick = { oid -> openHomepage(oid) },
        onMentalHelpClick = { /* 文章信息流不显示关怀卡片，无需处理 */ }
    )

    private fun setupTabBar() {
        tabFeatured.setOnClickListener { selectTab(pageFeatured) }
        tabLatest.setOnClickListener { selectTab(pageLatest) }
        tabFavorites.setOnClickListener { selectTab(pageFavorites) }
    }

    override fun onResume() {
        super.onResume()
        if (!isAdded || view == null) return
        // 兜底：深/浅色模式切换后返回时重刷 Tab 选中态，
        // 避免任何重建时序问题导致文字沿用旧模式的颜色（夜间下显示为浅色版的近黑色）
        updateTabStyle()
        // 「我的收藏」在未登录时不请求；登录回来回到本页时补载一次
        val favState = tabStates.getOrNull(pageFavorites)
        if (favState != null && !favState.loading && !favState.hasMore &&
            favState.adapter.itemCount == 0 && CookieManager.isLoggedIn(requireContext())
        ) {
            loadFeedArticles(pageFavorites, true)
        }
        retryInitialLoads()
    }

    /** 首屏加载失败（冷启动网络未就绪等）或结果被丢弃时，回到本页自动补载；成功过的不重复请求 */
    private fun retryInitialLoads() {
        tabStates.forEachIndexed { index, state ->
            if (!state.loading && state.hasMore && state.adapter.itemCount == 0) {
                loadFeedArticles(index, isRefresh = true)
            }
        }
        if (!bannerLoaded && !bannerLoading) loadArticles()
    }

    /** 点击 Tab / 滑动翻页统一走这里 */
    private fun selectTab(index: Int, fromSwipe: Boolean = false) {
        if (currentTab == index) return
        currentTab = index
        updateTabStyle()
        if (!fromSwipe) viewPager.currentItem = index
    }

    /** 仅更新 Tab 文字选中态；指示条位置由 ViewPager2 的 onPageScrolled 驱动，随页跟手 */
    private fun updateTabStyle() {
        listOf(tabFeatured, tabLatest, tabFavorites).forEachIndexed { index, tab ->
            val selected = index == currentTab
            tab.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (selected) R.color.text_primary else R.color.text_secondary
                )
            )
            tab.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
    }

    /** 指示条跟随小数页位（0=精选，1=最新，2=我的收藏），滑动过程中相邻两栏同时可见并联动 */
    private fun applyIndicator(fraction: Float) {
        TabIndicatorHelper.apply(listOf(tabFeatured, tabLatest, tabFavorites), indicator, fraction)
    }

    // ===================== 内容区（ViewPager2 双页面） =====================

    private class FeedPageHolder(view: View) : RecyclerView.ViewHolder(view) {
        val rv: RecyclerView = view.findViewById<RecyclerView>(R.id.rv_article_feed).apply {
            layoutManager = LinearLayoutManager(view.context)
        }
    }

    /** 两个内容区页面：各自独立的 RecyclerView 滚动容器 */
    private inner class FeedPagerAdapter : RecyclerView.Adapter<FeedPageHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): FeedPageHolder =
            FeedPageHolder(layoutInflater.inflate(R.layout.item_article_feed_page, parent, false))

        override fun getItemCount() = tabStates.size

        override fun onBindViewHolder(holder: FeedPageHolder, position: Int) {
            val state = tabStates[position]
            holder.rv.adapter = state.adapter
            holder.rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (dy <= 0) return
                    val lm = recyclerView.layoutManager as? LinearLayoutManager ?: return
                    val last = lm.findLastVisibleItemPosition()
                    val total = state.adapter.itemCount
                    if (total > 0 && last >= total - 3 && !state.loading && state.hasMore) {
                        loadFeedArticles(position, false)
                    }
                }
            })
            // 记录各页 RecyclerView；回到顶部按钮全局只有一个，只绑当前可见页
            pageRecyclerViews[position] = holder.rv
            if (position == currentTab) attachBackToTop(holder.rv)
        }
    }

    /** 回到顶部按钮同一时刻只挂一个内容区：切页时先解绑再绑到新的页 */
    private var backToTopController: BackToTopController? = null
    private val pageRecyclerViews = arrayOfNulls<RecyclerView>(3)

    private fun attachBackToTop(rv: RecyclerView) {
        val button = view?.findViewById<View>(R.id.back_to_top) ?: return
        backToTopController?.detach()
        backToTopController = BackToTopController.attach(rv, button)
    }

    private fun setupFeedPager() {
        viewPager.adapter = FeedPagerAdapter()
        viewPager.offscreenPageLimit = tabStates.size // 两页同时保活，滚动进度互不丢失
        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                super.onPageScrolled(position, positionOffset, positionOffsetPixels)
                // 拖动/回弹过程中指示条跟手滑动
                applyIndicator(position + positionOffset)
            }

            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                // 滑动翻页时同步 Tab 栏选中态
                if (currentTab != position) {
                    currentTab = position
                    updateTabStyle()
                }
                // 回到顶部按钮跟随当前可见页
                pageRecyclerViews.getOrNull(position)?.let { rv ->
                    rv?.let { attachBackToTop(it) }
                }
            }
        })
        updateTabStyle()
        // 指示条初始定位必须在整棵视图树布局完成后执行（详见 SearchActivity 同类说明）
        tabFeatured.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            indicator.post { applyIndicator(currentTab.toFloat()) }
        }
        indicator.post { applyIndicator(currentTab.toFloat()) }
    }

    // ===================== 信息流加载（按栏目独立） =====================

    private fun loadFeedArticles(tabIndex: Int, isRefresh: Boolean) {
        // 我的收藏走独立的鉴权接口（/post/favorite/personal）
        if (tabIndex == pageFavorites) {
            loadFavoriteArticles(tabStates[tabIndex], isRefresh)
            return
        }
        val state = tabStates[tabIndex]
        if (state.loading) return
        state.loading = true

        if (isRefresh) {
            state.page = 1
            state.hasMore = true
        }
        val pageToLoad = state.page

        thread {
            try {
                val url = "https://community-web.ccw.site/post/search?page=$pageToLoad&perPage=20&sortField=publishedAt&sortType=DESC"

                val jsonMap = mutableMapOf<String, Any>()
                jsonMap["page"] = pageToLoad
                jsonMap["perPage"] = 20
                jsonMap["sortType"] = "DESC"
                jsonMap["sortField"] = "publishedAt"
                if (tabIndex == 0) {
                    jsonMap["rank"] = "EXCELLENT"
                }

                val jsonBody = gson.toJson(jsonMap)
                Log.d("Article", "请求体：$jsonBody")

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    try {
                        val type = object : TypeToken<ArticleSearchResponse>() {}.type
                        val result: ArticleSearchResponse = gson.fromJson(json, type)

                        activity?.runOnUiThread {
                            // 结果被丢弃：重置加载态，回到本页时可补载
                            if (!isAdded || view == null) {
                                state.loading = false
                                return@runOnUiThread
                            }

                            state.loading = false
                            val dataList = result.body?.data
                            if (dataList != null && dataList.isNotEmpty()) {
                                // 关键：请求成功后推进页码，否则每次「加载更多」都会重复拉第 1 页，
                                // 造成信息流里同一批文章反复出现。
                                state.page = pageToLoad + 1
                                state.hasMore = dataList.size >= 20
                                if (isRefresh) {
                                    state.adapter.submitData(dataList)
                                } else {
                                    state.adapter.addData(dataList)
                                }
                            } else {
                                state.hasMore = false
                                if (isRefresh) {
                                    state.adapter.clearData()
                                    if (tabIndex == currentTab) {
                                        Toast.makeText(requireContext(), "暂无内容", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        } ?: run {
                            state.loading = false
                        }
                    } catch (e: Exception) {
                        Log.e("Article", "解析错误：${e.message}")
                        activity?.runOnUiThread {
                            if (!isAdded || view == null) {
                                state.loading = false
                                return@runOnUiThread
                            }

                            state.loading = false
                            if (isRefresh) state.adapter.clearData()
                        } ?: run {
                            state.loading = false
                        }
                    }
                } else {
                    activity?.runOnUiThread {
                        if (!isAdded || view == null) {
                            state.loading = false
                            return@runOnUiThread
                        }

                        state.loading = false
                        if (isRefresh) state.adapter.clearData()
                    } ?: run {
                        state.loading = false
                    }
                }
            } catch (e: Exception) {
                Log.e("Article", "网络错误：${e.message}")
                activity?.runOnUiThread {
                    if (!isAdded || view == null) {
                        state.loading = false
                        return@runOnUiThread
                    }

                    state.loading = false
                    if (isRefresh) state.adapter.clearData()
                } ?: run {
                    state.loading = false
                }
            }
        }
    }

    // ===================== 我的收藏（/post/favorite/personal） =====================

    /**
     * 我的收藏：POST /post/favorite/personal?page=N&perPage=12&sortField=updated_at&sortType=DESC，
     * body 仅 {studentOid}；需登录态（token Cookie + a/b 签名，与 /post/page 同走 CommunityApi）。
     * 未登录时不请求，列表区展示登录引导；空列表展示占位文案。
     */
    private fun loadFavoriteArticles(state: FeedTabState, isRefresh: Boolean) {
        if (state.loading) return
        if (!isAdded || view == null) return

        val token = CookieManager.getToken(requireContext())
        if (token.isNullOrEmpty()) {
            state.hasMore = false
            state.adapter.emptyHintText = getString(R.string.article_favorites_login_hint)
            state.adapter.clearData()
            return
        }
        val studentOid = CookieManager.getCookieUserId(requireContext())
            ?: CookieManager.getStudentOid(requireContext())
        if (studentOid.isNullOrEmpty()) {
            state.hasMore = false
            state.adapter.clearData()
            return
        }

        state.loading = true
        if (isRefresh) {
            state.page = 1
            state.hasMore = true
        }
        val pageToLoad = state.page

        thread {
            var result: List<Article>? = null
            try {
                val url = "https://community-web.ccw.site/post/favorite/personal" +
                        "?page=$pageToLoad&perPage=$FAVORITE_PER_PAGE&sortField=updated_at&sortType=DESC"
                val payload = JSONObject().apply { put("studentOid", studentOid) }
                val body = CommunityApi.signedPost(token, url, payload, "加载收藏文章")
                val list = mutableListOf<Article>()
                val data = body.optJSONArray("data")
                if (data != null) {
                    for (i in 0 until data.length()) {
                        parseFavoriteArticle(data.optJSONObject(i) ?: continue)?.let { list.add(it) }
                    }
                }
                result = list
            } catch (e: Exception) {
                Log.e("Article", "加载收藏文章失败：${e.message}")
            }
            activity?.runOnUiThread {
                if (!isAdded || view == null) {
                    state.loading = false
                    return@runOnUiThread
                }
                state.loading = false
                val list = result ?: run {
                    // 请求失败：保持静默（与其他 tab 一致），回到本页时可补载
                    if (isRefresh) {
                        state.hasMore = true
                        state.adapter.clearData()
                    }
                    return@runOnUiThread
                }
                if (list.isNotEmpty()) {
                    state.page = pageToLoad + 1
                    state.hasMore = list.size >= FAVORITE_PER_PAGE
                    state.adapter.emptyHintText = null
                    if (isRefresh) {
                        state.adapter.submitData(list)
                    } else {
                        state.adapter.addData(list)
                    }
                } else {
                    state.hasMore = false
                    if (isRefresh) {
                        state.adapter.emptyHintText = getString(R.string.article_favorites_empty)
                        state.adapter.clearData()
                    }
                }
            }
        }
    }

    /** 收藏列表项 → Article：手工解析以容忍字段缺失（复用 ArticleAdapter 的卡片展示） */
    private fun parseFavoriteArticle(item: JSONObject): Article? {
        val oid = optStr(item, "oid") ?: return null
        val author = item.optJSONObject("author")?.let {
            ArticleAuthor(
                optStr(it, "oid") ?: "",
                optStr(it, "name") ?: "",
                optStr(it, "avatar")
            )
        }
        val featureImage = item.optJSONObject("featureImage")?.let {
            ArticleFeatureImage(optStr(it, "url"), optStr(it, "alt"), optStr(it, "caption"))
        }
        val tags = item.optJSONArray("tags")?.let { arr ->
            (0 until arr.length()).mapNotNull { optStr(arr, it) }
        }
        return Article(
            oid = oid,
            title = optStr(item, "title") ?: "",
            content = optStr(item, "content"),
            excerpt = optStr(item, "excerpt"),
            viewCount = item.optInt("viewCount"),
            likeCount = item.optInt("likeCount"),
            commentCount = item.optInt("commentCount"),
            author = author,
            authorOid = optStr(item, "authorOid") ?: author?.oid ?: "",
            featureImage = featureImage,
            tags = tags,
            createdAt = item.optLong("createdAt"),
            publishedAt = item.optLong("publishedAt"),
            updatedAt = item.optLong("updatedAt"),
            status = optStr(item, "status") ?: "",
            visibility = optStr(item, "visibility") ?: "",
            rank = optStr(item, "rank")
        )
    }

    private fun optStr(o: JSONObject, key: String): String? =
        o.optString(key, "").takeIf { it.isNotEmpty() && it != "null" }

    private fun optStr(arr: org.json.JSONArray, index: Int): String? =
        arr.optString(index, "").takeIf { it.isNotEmpty() && it != "null" }

    // ===================== banner 轮播 =====================

    private fun setupRecyclerView() {
        val layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        rvArticleList.layoutManager = layoutManager

        rvArticleList.addItemDecoration(object : RecyclerView.ItemDecoration() {
            override fun getItemOffsets(
                outRect: android.graphics.Rect,
                view: View,
                parent: RecyclerView,
                state: RecyclerView.State
            ) {
                val position = parent.getChildAdapterPosition(view)
                if (position != RecyclerView.NO_POSITION && position < (parent.adapter?.itemCount ?: 0) - 1) {
                    outRect.right = -20
                }
            }
        })

        val snapHelper = PagerSnapHelper()
        snapHelper.attachToRecyclerView(rvArticleList)

        rvArticleList.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                super.onScrolled(recyclerView, dx, dy)
                if (isFirstScroll) {
                    isFirstScroll = false
                    updateCardsVisibility(recyclerView)
                } else {
                    updateCardsVisibility(recyclerView)
                }
            }

            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    // 不能用 findFirstVisibleItemPosition：相邻 banner 常有残边露在屏幕边缘
                    // （负 overlap + 半屏预览），手动滑动后第一张仍"可见"会让指示点停在旧位置。
                    // 这里取最接近屏幕中心的卡片——即 PagerSnapHelper 实际吸附的那张。
                    val position = findCenterPosition(recyclerView)
                    if (position != RecyclerView.NO_POSITION) {
                        currentPosition = position
                        updateDots(position)
                        resetAutoScroll()
                    }
                    updateCardsVisibility(recyclerView)
                }
            }
        })
    }

    /** 当前页 = 中心点最接近 RecyclerView 中心的可见卡片（与 PagerSnapHelper 的吸附结果一致） */
    private fun findCenterPosition(recyclerView: RecyclerView): Int {
        val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return RecyclerView.NO_POSITION
        val first = layoutManager.findFirstVisibleItemPosition()
        val last = layoutManager.findLastVisibleItemPosition()
        if (first == RecyclerView.NO_POSITION || last == RecyclerView.NO_POSITION) {
            return RecyclerView.NO_POSITION
        }
        val recyclerViewCenter = recyclerView.width / 2f
        var closest = RecyclerView.NO_POSITION
        var closestDistance = Float.MAX_VALUE
        for (i in first..last) {
            val view = layoutManager.findViewByPosition(i) ?: continue
            val distance = Math.abs((view.left + view.right) / 2f - recyclerViewCenter)
            if (distance < closestDistance) {
                closestDistance = distance
                closest = i
            }
        }
        return closest
    }

    private fun updateCardsVisibility(recyclerView: RecyclerView) {
        val layoutManager = recyclerView.layoutManager as? LinearLayoutManager ?: return
        val firstVisible = layoutManager.findFirstVisibleItemPosition()
        val lastVisible = layoutManager.findLastVisibleItemPosition()
        if (firstVisible == RecyclerView.NO_POSITION) return

        val recyclerViewCenter = recyclerView.width / 2f
        for (i in firstVisible..lastVisible) {
            val view = layoutManager.findViewByPosition(i) ?: continue
            val cardCenter = (view.left + view.right) / 2f
            val distance = Math.abs(cardCenter - recyclerViewCenter)
            val maxDistance = recyclerView.width * 0.5f
            val normalizedDistance = Math.min(distance / maxDistance, 1f)

            view.alpha = 0.4f + 0.6f * (1f - normalizedDistance)
            view.scaleX = 0.88f + 0.12f * (1f - normalizedDistance)
            view.scaleY = 0.88f + 0.12f * (1f - normalizedDistance)
            view.elevation = 8f * (1f - normalizedDistance)
        }
    }

    private fun loadArticles() {
        if (bannerLoading) return
        bannerLoading = true
        thread {
            try {
                val url1 = "https://community-web.ccw.site/subject_area/group/detail"
                val jsonBody1 = """{"subjectAreaId": 510}""".trimIndent()
                val request1 = Request.Builder()
                    .url(url1)
                    .post(jsonBody1.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .build()
                val response1 = client.newCall(request1).execute()
                val json1 = response1.body?.string()
                if (response1.isSuccessful && json1 != null) {
                    val articleOids = extractArticleOids(json1)
                    if (articleOids.isNotEmpty()) {
                        // bannerLoading 由 fetchArticleDetails 完成时复位
                        fetchArticleDetails(articleOids)
                    } else {
                        bannerLoading = false
                    }
                } else {
                    bannerLoading = false
                }
            } catch (e: Exception) {
                Log.e("Article", "加载文章失败：${e.message}", e)
                bannerLoading = false
            }
        }
    }

    private fun extractArticleOids(json: String): List<String> {
        val oidList = mutableListOf<String>()
        try {
            val jsonObject = gson.fromJson(json, JsonObject::class.java)
            val body = jsonObject.getAsJsonObject("body")
            val modules = body?.getAsJsonArray("modules")
            if (modules != null) {
                for (module in modules) {
                    val moduleObj = module.asJsonObject
                    val components = moduleObj.getAsJsonArray("components")
                    if (components != null) {
                        for (component in components) {
                            val componentObj = component.asJsonObject
                            val type = componentObj.get("type")?.asString
                            if (type == "CreatorCollegeArticle") {
                                val data = componentObj.getAsJsonObject("data")
                                val oids = data?.getAsJsonArray("articleOids")
                                if (oids != null) {
                                    for (oid in oids) oidList.add(oid.asString)
                                }
                            }
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e("Article", "解析 articleOids 失败：${e.message}", e)
        }
        return oidList
    }

    private fun fetchArticleDetails(articleOids: List<String>) {
        thread {
            try {
                val url = "https://community-web.ccw.site/post/search?sortType=DESC"
                val jsonMap = mapOf("oids" to articleOids)
                val jsonBody = gson.toJson(jsonMap)
                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .build()
                val response = client.newCall(request).execute()
                val json = response.body?.string()
                if (response.isSuccessful && json != null) {
                    val type = object : TypeToken<ArticleSearchResponse>() {}.type
                    val result: ArticleSearchResponse = gson.fromJson(json, type)
                    val dataList = result.body?.data ?: emptyList()
                    activity?.runOnUiThread {
                        // 结果被丢弃时 bannerLoaded 保持 false，回到本页可补载
                        if (!isAdded || view == null) return@runOnUiThread
                        bannerLoaded = true
                        if (dataList.isNotEmpty()) {
                            articleList = dataList
                            setupAdapter()
                            setupDots()
                            updateDots(0)
                            startAutoScroll()
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("Article", "获取文章详情失败：${e.message}")
            } finally {
                bannerLoading = false
            }
        }
    }

    private fun setupAdapter() {
        val adapter = ArticlePagerAdapter(
            articleList,
            onItemClick = { position: Int ->
                currentPosition = position
                updateDots(position)
                resetAutoScroll()
                // 点击轮播卡片打开文章详情
                val article = articleList.getOrNull(position)
                if (article != null) openArticleDetail(article.oid)
            },
            onAvatarClick = { oid -> openHomepage(oid) }
        )
        rvArticleList.adapter = adapter
        rvArticleList.post {
            rvArticleList.scrollToPosition(articleList.size - 1)
            rvArticleList.post { rvArticleList.smoothScrollToPosition(0) }
        }
    }

    private fun setupDots() {
        if (!isAdded || view == null || !::dotContainer.isInitialized) return

        val context = context ?: return
        dotContainer.removeAllViews()
        for (i in articleList.indices) {
            val dot = View(context)
            val size = 12
            val params = LinearLayout.LayoutParams(size, size)
            params.setMargins(8, 0, 8, 0)
            dot.layoutParams = params
            dot.background = ContextCompat.getDrawable(
                context,
                if (i == 0) R.drawable.dot_selected else R.drawable.dot_unselected
            )
            dotContainer.addView(dot)
        }
    }

    private fun updateDots(position: Int) {
        if (!isAdded || view == null || !::dotContainer.isInitialized) return

        val context = context ?: return
        for (i in 0 until dotContainer.childCount) {
            val dot = dotContainer.getChildAt(i)
            dot.background = ContextCompat.getDrawable(
                context,
                if (i == position) R.drawable.dot_selected else R.drawable.dot_unselected
            )
        }
    }

    private fun startAutoScroll() {
        stopAutoScroll()
        autoScrollRunnable = Runnable {
            if (articleList.isNotEmpty()) {
                val nextPosition = (currentPosition + 1) % articleList.size
                rvArticleList.smoothScrollToPosition(nextPosition)
                currentPosition = nextPosition
                updateDots(nextPosition)
                handler.postDelayed(autoScrollRunnable!!, 3000)
            }
        }
        handler.postDelayed(autoScrollRunnable!!, 3000)
    }

    private fun stopAutoScroll() {
        autoScrollRunnable?.let { handler.removeCallbacks(it) }
        autoScrollRunnable = null
    }

    private fun resetAutoScroll() {
        stopAutoScroll()
        startAutoScroll()
    }

    /** 跳转个人主页 */
    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(Intent(requireContext(), HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid))
    }

    /** 跳转文章详情页 */
    private fun openArticleDetail(articleOid: String) {
        if (articleOid.isBlank()) return
        startActivity(Intent(requireContext(), ArticleDetailActivity::class.java)
            .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, articleOid))
    }

    private fun Int.dpToPx(): Int = (this * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        super.onDestroyView()
        stopAutoScroll()
    }
}

class ArticlePagerAdapter(
    private val data: List<Article>,
    private val onItemClick: (Int) -> Unit,
    private val onAvatarClick: (String) -> Unit
) : RecyclerView.Adapter<ArticlePagerAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivFeatureImage: ImageView = view.findViewById(R.id.iv_feature_image)
        val tvTitle: TextView = view.findViewById(R.id.tv_title)
        val tvExcerpt: TextView = view.findViewById(R.id.tv_excerpt)
        val tvAuthor: TextView = view.findViewById(R.id.tv_author)
        val ivAvatar: ImageView = view.findViewById(R.id.iv_avatar)
        val tvReadMore: TextView = view.findViewById(R.id.tv_read_more)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_article_preview, parent, false)
        return ViewHolder(view)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val article = data[position]
        holder.tvTitle.text = article.title
        // 摘要与信息流卡片同逻辑：content 优先、回退 excerpt，去标签后截断
        val rawExcerpt = (article.content ?: article.excerpt ?: "")
            .replace("<em>", "")
            .replace("</em>", "")
        if (rawExcerpt.isBlank()) {
            holder.tvExcerpt.visibility = View.GONE
        } else {
            holder.tvExcerpt.visibility = View.VISIBLE
            val excerptText = rawExcerpt.take(80) + if (rawExcerpt.length > 80) "..." else ""
            holder.tvExcerpt.text = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                Html.fromHtml(excerptText, Html.FROM_HTML_MODE_LEGACY)
            } else {
                @Suppress("DEPRECATION")
                Html.fromHtml(excerptText)
            }
        }
        holder.tvAuthor.text = article.author?.name
        Glide.with(holder.ivFeatureImage)
            .load(article.featureImage?.url)
            .centerCrop()
            .into(holder.ivFeatureImage)
        Glide.with(holder.ivAvatar)
            .load(article.author?.avatar)
            .circleCrop()
            .into(holder.ivAvatar)

        holder.itemView.setOnClickListener { onItemClick(position) }
        holder.ivAvatar.setOnClickListener { onAvatarClick(article.authorOid) }
    }

    override fun getItemCount() = data.size
}
