package com.samable.ccw_mobile.ui.search

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.*
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.BackToTopController
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.TabIndicatorHelper
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.*
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import kotlin.concurrent.thread
import java.text.SimpleDateFormat
import java.util.*


class SearchActivity : BaseActivity() {

    companion object {
        /** 首页“查看更多精选”跳转：预置作品筛选为 精选/全部/最近7天/默认排序 */
        const val EXTRA_PRESET_EXCELLENT_FILTERS = "preset_excellent_filters"
    }

    // insets 由本页自行处理
    override val insetTopByBase = false

    // UI 组件
    private lateinit var searchPager: ViewPager2
    private lateinit var progressBar: ProgressBar
    private lateinit var searchInput: EditText
    private lateinit var tabWork: TextView
    private lateinit var tabArticle: TextView
    private lateinit var tabUser: TextView
    private lateinit var tabIndicator: View
    private lateinit var ivFilter: ImageView
    private lateinit var filterContainer: LinearLayout
    private lateinit var filterWorkOptions: LinearLayout
    private lateinit var filterArticleOptions: LinearLayout

    private val mentalHelpUrl = "https://www.ccw.site/student/5cdbeed3b73fd835074af536"

    /** 从 search_keywords.json 加载关键词映射 */
    private val keywordsMap: Map<String, List<String>> by lazy {
        try {
            val inputStream = resources.openRawResource(R.raw.search_keywords)
            val json = inputStream.bufferedReader().use { it.readText() }
            val type = object : TypeToken<Map<String, List<String>>>() {}.type
            gson.fromJson(json, type)
        } catch (e: Exception) {
            Log.e("Search", "加载关键词文件失败：${e.message}")
            emptyMap()
        }
    }

    /** 当前搜索关键词匹配到的卡片类型，null 表示不匹配 */
    private val matchedCardKey: String?
        get() {
            if (currentKeyword.isEmpty()) return null
            return keywordsMap.entries.firstOrNull { (_, keywords) ->
                keywords.any { currentKeyword.contains(it) }
            }?.key
        }

    // 适配器
    private var adapter: SearchAdapter? = null
    private var articleAdapter: ArticleAdapter? = null
    private var userAdapter: UserAdapter? = null

    // 数据
    private val gson = Gson()
    private var currentKeyword = ""

    /** 三个栏目的索引：0=作品 1=文章 2=用户（与 default_tab 取值一致） */
    private var currentTabIndex = 0

    /** 每个栏目独立的分页状态（三页各自加载、互不影响） */
    private val tabPage = IntArray(3) { 1 }
    private val tabHasMore = BooleanArray(3) { true }
    private val tabLoading = BooleanArray(3) { false }
    private val tabInitialized = BooleanArray(3) { false }

    /** 各页的 RecyclerView 引用（ViewPager2 页面），用于回顶按钮与分页监听 */
    private val pageRecyclerViews = arrayOfNulls<RecyclerView>(3)
    private var backToTopController: BackToTopController? = null

    // 筛选参数：按栏目分开存放，避免串用
    private val workFilterParams = mutableMapOf<String, Any>()
    private val articleFilterParams = mutableMapOf<String, Any>()
    private var filterVisible = false
    private var filterHeightAnimator: ValueAnimator? = null

    private val tabs: List<TextView> by lazy { listOf(tabWork, tabArticle, tabUser) }

    // 筛选状态
    private var selectedWorkRank = "不限"
    private var selectedWorkType = "全部"
    private var selectedWorkTime = "所有时间"
    private var selectedWorkSort = "默认排序"
    private var selectedArticleTime = "所有时间"
    private var selectedArticleSort = "默认排序"

    // 筛选芯片组
    private lateinit var workRankChips: List<TextView>
    private lateinit var workTypeChips: List<TextView>
    private lateinit var workTimeChips: List<TextView>
    private lateinit var workSortChips: List<TextView>
    private lateinit var articleTimeChips: List<TextView>
    private lateinit var articleSortChips: List<TextView>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_search)

        // 顶部返回按钮 + 状态栏避让
        val ivBack = findViewById<ImageView>(R.id.iv_back)
        ivBack.setOnClickListener { finish() }
        val searchInput = findViewById<EditText>(R.id.search_input)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(ivBack) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars()).top
            (v.layoutParams as ConstraintLayout.LayoutParams).topMargin = 16 + top
            (searchInput.layoutParams as ConstraintLayout.LayoutParams).topMargin = 16 + top
            v.requestLayout()
            searchInput.requestLayout()
            insets
        }

        initViews()
        setupPager()
        setupSearchListener()
        setupTabListener()
        setupFilterListeners()

        // 获取默认 Tab 参数：0=作品, 1=文章, 2=用户
        val defaultTab = intent.getIntExtra("default_tab", 0).coerceIn(0, 2)
        currentTabIndex = defaultTab
        if (intent.getBooleanExtra(EXTRA_PRESET_EXCELLENT_FILTERS, false)) {
            presetExcellentFilters()
        }
        searchPager.setCurrentItem(defaultTab, false)
        applyTabUi(defaultTab)
        ensureTabLoaded(defaultTab)
        setupIndicatorSync()
    }

    /** 预置作品筛选：精选 / 全部 / 最近7天 / 默认排序（芯片选中态同步），并触发一次作品加载 */
    private fun presetExcellentFilters() {
        selectedWorkRank = "精选"
        selectedWorkType = "全部"
        selectedWorkTime = "最近7天"
        selectedWorkSort = "默认排序"
        selectChip(workRankChips, "精选")
        selectChip(workTypeChips, "全部")
        selectChip(workTimeChips, "最近7天")
        selectChip(workSortChips, "默认排序")
        applyWorkFilter()
    }

    /** 按文案选中一组芯片中的某一项 */
    private fun selectChip(chips: List<TextView>, value: String) {
        chips.forEach { it.isSelected = it.text.toString() == value }
    }

    /**
     * 指示条初始定位与尺寸同步。
     * 必须在整棵视图树布局完成后（post 到消息队列）再读取各 Tab 宽度——
     * 若用 View.doOnLayout，回调发生在单个 View 的布局阶段，兄弟 Tab 宽度可能仍为 0，
     * 会导致指示条停在屏幕左边缘，直到首次滑动才恢复。
     */
    private fun setupIndicatorSync() {
        tabWork.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            tabIndicator.post { syncIndicator() }
        }
        tabIndicator.post { syncIndicator() }
    }

    private fun syncIndicator() {
        if (tabs.any { it.width <= 0 }) return
        TabIndicatorHelper.apply(tabs, tabIndicator, currentTabIndex.toFloat())
    }

    private fun initViews() {
        ivFilter = findViewById(R.id.iv_filter)
        searchPager = findViewById(R.id.search_pager)
        progressBar = findViewById(R.id.progress_bar)
        searchInput = findViewById(R.id.search_input)
        tabWork = findViewById(R.id.tab_work)
        tabArticle = findViewById(R.id.tab_article)
        tabUser = findViewById(R.id.tab_user)
        tabIndicator = findViewById(R.id.tab_indicator)
        filterContainer = findViewById(R.id.filter_container)
        filterWorkOptions = findViewById(R.id.filter_work_options)
        filterArticleOptions = findViewById(R.id.filter_article_options)

        // 初始化芯片组
        workRankChips = listOf(
            findViewById(R.id.filter_work_rank_all),
            findViewById(R.id.filter_work_rank_excellent)
        )
        workTypeChips = listOf(
            findViewById(R.id.filter_work_type_all),
            findViewById(R.id.filter_work_type_original),
            findViewById(R.id.filter_work_type_remixed),
            findViewById(R.id.filter_work_type_reposted)
        )
        workTimeChips = listOf(
            findViewById(R.id.filter_work_time_all),
            findViewById(R.id.filter_work_time_7days)
        )
        workSortChips = listOf(
            findViewById(R.id.filter_work_sort_default),
            findViewById(R.id.filter_work_sort_newest),
            findViewById(R.id.filter_work_sort_most_liked),
            findViewById(R.id.filter_work_sort_most_remixed)
        )
        articleTimeChips = listOf(
            findViewById(R.id.filter_article_time_all),
            findViewById(R.id.filter_article_time_7days)
        )
        articleSortChips = listOf(
            findViewById(R.id.filter_article_sort_default),
            findViewById(R.id.filter_article_sort_newest),
            findViewById(R.id.filter_article_sort_most_liked),
            findViewById(R.id.filter_article_sort_most_commented)
        )

        // 默认选中
        workRankChips.first().isSelected = true
        workTypeChips.first().isSelected = true
        workTimeChips.first().isSelected = true
        workSortChips.first().isSelected = true
        articleTimeChips.first().isSelected = true
        articleSortChips.first().isSelected = true
    }

    // ===================== 内容区（ViewPager2 三页面） =====================

    private class SearchPageHolder(view: View) : RecyclerView.ViewHolder(view) {
        val rv: RecyclerView = view.findViewById(R.id.rv_search_page)
    }

    /** 三个栏目各自一页：每页独立 RecyclerView，左右滑动切换并跟手联动 */
    private inner class SearchPagerAdapter : RecyclerView.Adapter<SearchPageHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SearchPageHolder =
            SearchPageHolder(
                LayoutInflater.from(parent.context)
                    .inflate(R.layout.item_search_page, parent, false)
            )

        override fun getItemCount() = 3

        override fun onBindViewHolder(holder: SearchPageHolder, position: Int) {
            val rv = holder.rv
            // 复用 holder 时清掉旧监听，避免重复触发分页
            rv.clearOnScrollListeners()
            rv.layoutManager = layoutManagerFor(position)
            rv.adapter = adapterFor(position)
            rv.addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    super.onScrolled(recyclerView, dx, dy)
                    if (tabLoading[position] || !tabHasMore[position]) return
                    val lm = recyclerView.layoutManager ?: return
                    val total = lm.itemCount
                    val lastVisible = when (lm) {
                        is GridLayoutManager -> lm.findLastCompletelyVisibleItemPosition()
                        is LinearLayoutManager -> lm.findLastCompletelyVisibleItemPosition()
                        else -> return
                    }
                    if (total > 0 && lastVisible >= total - 3) {
                        loadTab(position, isRefresh = false)
                    }
                }
            })
            pageRecyclerViews[position] = rv
            if (position == currentTabIndex) attachBackToTop(rv)
        }
    }

    private fun adapterFor(index: Int): RecyclerView.Adapter<*>? = when (index) {
        0 -> adapter
        1 -> articleAdapter
        else -> userAdapter
    }

    private fun layoutManagerFor(index: Int): RecyclerView.LayoutManager = when (index) {
        // 作品用 GridLayout（关怀卡片跨两列）
        0 -> createWorkGridLayoutManager()
        else -> LinearLayoutManager(this)
    }

    private fun setupPager() {
        val workAdapter = SearchAdapter(
            onItemClick = { item -> openCreationDetail(item) },
            onAvatarClick = { oid -> openHomepage(oid) },
            onMentalHelpClick = { openMentalHelpPage() }
        )
        val articleAdapter = ArticleAdapter(
            onItemClick = { articleOid -> openArticleDetail(articleOid) },
            onAvatarClick = { oid -> openHomepage(oid) },
            onMentalHelpClick = { openMentalHelpPage() }
        )
        val userAdapter = UserAdapter(
            onItemClick = { /* TODO: 点击用户跳转 */ },
            onAvatarClick = { oid -> openHomepage(oid) },
            onMentalHelpClick = { openMentalHelpPage() }
        )

        this.adapter = workAdapter
        this.articleAdapter = articleAdapter
        this.userAdapter = userAdapter

        searchPager.adapter = SearchPagerAdapter()
        searchPager.offscreenPageLimit = 2 // 三页同时保活，各自记住滚动进度

        searchPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                super.onPageScrolled(position, positionOffset, positionOffsetPixels)
                // 滑动/回弹过程中指示条跟手
                if (tabs.all { it.width > 0 }) {
                    TabIndicatorHelper.apply(tabs, tabIndicator, position + positionOffset)
                }
            }

            override fun onPageSelected(position: Int) {
                super.onPageSelected(position)
                currentTabIndex = position
                applyTabUi(position)
                ensureTabLoaded(position)
                pageRecyclerViews.getOrNull(position)?.let { attachBackToTop(it) }
            }
        })
    }

    private fun attachBackToTop(rv: RecyclerView) {
        val button = findViewById<View>(R.id.back_to_top) ?: return
        backToTopController?.detach()
        backToTopController = BackToTopController.attach(rv, button)
    }

    private fun createWorkGridLayoutManager(): GridLayoutManager {
        val gridLayoutManager = GridLayoutManager(this, 2)
        gridLayoutManager.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                // 关怀卡片和空提示都跨两列全宽
                return if (adapter?.isMentalHealthCardPosition(position) == true ||
                    adapter?.isEmptyHintPosition(position) == true) 2 else 1
            }
        }
        return gridLayoutManager
    }

    // ===================== Tab 切换 =====================

    private fun setupTabListener() {
        tabs.forEachIndexed { index, tab ->
            tab.setOnClickListener {
                if (currentTabIndex == index) return@setOnClickListener
                // 点击切换：交给 ViewPager2 平滑滚动，指示条随之跟手
                searchPager.setCurrentItem(index, true)
            }
        }
    }

    /** Tab 选中态与筛选栏形态：点击时即时生效，滑动落页时兜底同步 */
    private fun applyTabUi(index: Int) {
        tabs.forEachIndexed { i, tab ->
            tab.setTextColor(getColor(if (i == index) R.color.text_primary else R.color.text_secondary))
            tab.setTypeface(null, if (i == index) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
        }
        // 切栏立即收起筛选面板：滑动/平滑滚动过程中做逐帧 requestLayout 的高度动画，
        // 会与分页滚动互相干扰，导致卡片抖动
        collapseFilterInstantly()
        updateFilterOptionsVisibility(index)
        ivFilter.visibility = if (index == 2) View.GONE else View.VISIBLE
        updateLoadingUi(index)
    }

    private fun updateFilterOptionsVisibility(index: Int) {
        filterWorkOptions.visibility = if (index == 0) View.VISIBLE else View.GONE
        filterArticleOptions.visibility = if (index == 1) View.VISIBLE else View.GONE
    }

    /** 首次进入某栏目时才发起加载 */
    private fun ensureTabLoaded(index: Int) {
        if (!tabInitialized[index]) loadTab(index, isRefresh = true)
    }

    private fun loadTab(index: Int, isRefresh: Boolean) {
        when (index) {
            0 -> loadCreations(page = if (isRefresh) 1 else tabPage[0] + 1, isRefresh = isRefresh)
            1 -> loadArticles(page = if (isRefresh) 1 else tabPage[1] + 1, isRefresh = isRefresh)
            else -> loadUsers(page = if (isRefresh) 1 else tabPage[2] + 1, isRefresh = isRefresh)
        }
    }

    private fun setEmptyHintText(index: Int, text: String?) {
        when (index) {
            0 -> adapter?.emptyHintText = text
            1 -> articleAdapter?.emptyHintText = text
            else -> userAdapter?.emptyHintText = text
        }
    }

    private fun updateLoadingUi(index: Int) {
        if (index != currentTabIndex) return
        progressBar.visibility = if (tabLoading[index]) View.VISIBLE else View.GONE
    }

    // ===================== 筛选器 =====================

    private fun setupFilterListeners() {
        ivFilter.setOnClickListener {
            setFilterVisible(!filterVisible)
            updateFilterOptionsVisibility(currentTabIndex)
        }

        setupWorkFilterChips()
        setupArticleFilterChips()
    }

    /** 展开/收起筛选面板（高度展开/收起动画，面板占位随之变化，下方内容同步移动；先快后慢） */
    private fun setFilterVisible(visible: Boolean) {
        filterVisible = visible
        filterHeightAnimator?.cancel()
        filterHeightAnimator = null
        val ease = DecelerateInterpolator(1.5f)

        if (visible) {
            val target = measuredPanelHeight()
            if (target <= 0) {
                // 布局尚未完成（父容器宽度未知），直接显示兜底
                filterContainer.visibility = View.VISIBLE
                return
            }
            val from = filterContainer.height.coerceIn(0, target)
            filterContainer.visibility = View.VISIBLE
            filterContainer.layoutParams.height = from
            filterHeightAnimator = ValueAnimator.ofInt(from, target).apply {
                duration = 220L
                interpolator = ease
                addUpdateListener {
                    filterContainer.layoutParams.height = it.animatedValue as Int
                    filterContainer.requestLayout()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) { canceled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (canceled) return
                        // 高度交还给 wrap_content，面板内容变化时自适应
                        filterContainer.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        filterContainer.requestLayout()
                        filterContainer.alpha = 1f
                    }
                })
                start()
            }
            filterContainer.animate().alpha(1f).setDuration(220L).setInterpolator(ease).start()
        } else {
            if (filterContainer.visibility == View.GONE && filterContainer.height <= 0) return
            val from = if (filterContainer.height > 0) filterContainer.height else measuredPanelHeight()
            filterContainer.visibility = View.VISIBLE
            filterContainer.layoutParams.height = from
            filterHeightAnimator = ValueAnimator.ofInt(from, 0).apply {
                duration = 200L
                interpolator = ease
                addUpdateListener {
                    filterContainer.layoutParams.height = it.animatedValue as Int
                    filterContainer.requestLayout()
                }
                addListener(object : AnimatorListenerAdapter() {
                    private var canceled = false
                    override fun onAnimationCancel(animation: Animator) { canceled = true }
                    override fun onAnimationEnd(animation: Animator) {
                        if (canceled) return
                        filterContainer.visibility = View.GONE
                        filterContainer.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
                        filterContainer.requestLayout()
                        filterContainer.alpha = 1f
                    }
                })
                start()
            }
            filterContainer.animate().alpha(0f).setDuration(200L).setInterpolator(ease).start()
        }
    }

    /** 立即收起筛选面板（不做动画）：取消进行中的动画并复位状态 */
    private fun collapseFilterInstantly() {
        filterVisible = false
        filterHeightAnimator?.cancel()
        filterHeightAnimator = null
        filterContainer.visibility = View.GONE
        if (filterContainer.layoutParams.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            filterContainer.layoutParams.height = ViewGroup.LayoutParams.WRAP_CONTENT
            filterContainer.requestLayout()
        }
        filterContainer.alpha = 1f
    }

    /** 测量筛选面板展开后的目标高度（面板处于 GONE 时不参与布局，需手动 measure） */
    private fun measuredPanelHeight(): Int {
        val parent = filterContainer.parent as? View ?: return 0
        if (parent.width <= 0) return 0
        val widthSpec = View.MeasureSpec.makeMeasureSpec(parent.width, View.MeasureSpec.EXACTLY)
        filterContainer.measure(widthSpec, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        return filterContainer.measuredHeight
    }

    private fun setupWorkFilterChips() {
        // 精选
        workRankChips.forEach { chip ->
            chip.setOnClickListener {
                selectedWorkRank = chip.text.toString()
                updateChipSelection(workRankChips, chip)
                applyWorkFilter()
            }
        }

        // 原创性
        workTypeChips.forEach { chip ->
            chip.setOnClickListener {
                selectedWorkType = chip.text.toString()
                updateChipSelection(workTypeChips, chip)
                applyWorkFilter()
            }
        }

        // 更新时间
        workTimeChips.forEach { chip ->
            chip.setOnClickListener {
                selectedWorkTime = chip.text.toString()
                updateChipSelection(workTimeChips, chip)
                applyWorkFilter()
            }
        }

        // 排序
        workSortChips.forEach { chip ->
            chip.setOnClickListener {
                selectedWorkSort = chip.text.toString()
                updateChipSelection(workSortChips, chip)
                applyWorkFilter()
            }
        }
    }

    private fun setupArticleFilterChips() {
        // 更新时间
        articleTimeChips.forEach { chip ->
            chip.setOnClickListener {
                selectedArticleTime = chip.text.toString()
                updateChipSelection(articleTimeChips, chip)
                applyArticleFilter()
            }
        }

        // 排序
        articleSortChips.forEach { chip ->
            chip.setOnClickListener {
                selectedArticleSort = chip.text.toString()
                updateChipSelection(articleSortChips, chip)
                applyArticleFilter()
            }
        }
    }

    private fun updateChipSelection(chips: List<TextView>, selected: TextView) {
        chips.forEach { it.isSelected = it == selected }
    }

    private fun applyWorkFilter() {
        workFilterParams.clear()
        if (selectedWorkRank == "精选") {
            workFilterParams["ranks"] = listOf("EXCELLENT")
        }
        when (selectedWorkType) {
            "原创" -> workFilterParams["types"] = listOf("ORIGINAL")
            "改编" -> workFilterParams["types"] = listOf("REMIXED")
            "转载" -> workFilterParams["types"] = listOf("REPOSTED")
        }
        if (selectedWorkTime == "最近7天") {
            workFilterParams["lastPassedAfter"] = getDate7DaysAgo()
        }
        when (selectedWorkSort) {
            "最新发布" -> {
                workFilterParams["sortField"] = "lastPassedAt"
                workFilterParams["sortType"] = "DESC"
            }
            "最多点赞" -> {
                workFilterParams["sortField"] = "likeCount"
                workFilterParams["sortType"] = "DESC"
            }
            "最多被改编" -> {
                workFilterParams["sortField"] = "remixedCount"
                workFilterParams["sortType"] = "DESC"
                workFilterParams["sourceOpenLevel"] = "PUBLIC"
            }
        }
        loadCreations(page = 1, isRefresh = true)
    }

    private fun applyArticleFilter() {
        articleFilterParams.clear()
        if (selectedArticleTime == "最近7天") {
            articleFilterParams["publishedAfter"] = getDate7DaysAgo()
        }
        when (selectedArticleSort) {
            "最多浏览" -> {
                articleFilterParams["sortField"] = "viewCount"
                articleFilterParams["sortType"] = "DESC"
            }
            "最多点赞" -> {
                articleFilterParams["sortField"] = "likeCount"
                articleFilterParams["sortType"] = "DESC"
            }
            "最多评论" -> {
                articleFilterParams["sortField"] = "commentCount"
                articleFilterParams["sortType"] = "DESC"
            }
        }
        loadArticles(page = 1, isRefresh = true)
    }

    private fun getDate7DaysAgo(): String {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -7)
        return SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(cal.time)
    }

    // ===================== 初始化 =====================

    /** 跳转个人主页 */
    private fun openHomepage(studentOid: String) {
        if (studentOid.isBlank()) return
        startActivity(Intent(this, HomepageActivity::class.java)
            .putExtra(HomepageActivity.KEY_STUDENT_OID, studentOid))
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

    /** 打开文章详情页 */
    private fun openArticleDetail(articleOid: String) {
        if (articleOid.isBlank()) return
        startActivity(Intent(this, ArticleDetailActivity::class.java)
            .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, articleOid))
    }

    private fun openMentalHelpPage() {
        // 站内链接走原生页，站外走浏览器
        SiteLinkRouter.openOrBrowser(this, mentalHelpUrl)
    }

    /** 粘贴支持链接并已跳转时，跳过本次搜索词触发的重新加载 */
    private var skipReloadAfterPasteJump = false

    /** 短链解析请求序号：新的粘贴或输入变化后丢弃过期的解析结果 */
    private var shortLinkResolveToken = 0

    /**
     * 粘贴短链后后台解析服务端 302，目标链接受支持则直接跳转对应的原生页；
     * 解析失败或目标不受支持时，再按普通搜索词加载。
     */
    private fun resolvePastedShortLink(shortUrl: String) {
        val token = ++shortLinkResolveToken
        // 先跳过短链文本本身触发的搜索，等解析结果回来再决定跳转还是搜索
        skipReloadAfterPasteJump = true
        thread {
            val target = SiteLinkRouter.resolveShortLink(shortUrl)
            runOnUiThread {
                if (token != shortLinkResolveToken || isFinishing || isDestroyed) return@runOnUiThread
                val currentText = searchInput.text?.toString().orEmpty()
                if (!currentText.contains(shortUrl)) return@runOnUiThread
                if (target != null && SiteLinkRouter.handle(this, target)) return@runOnUiThread
                // 不是可跳转的站内目标：按当前输入正常搜索
                currentKeyword = currentText.trim()
                updateMentalHealthCardVisibility()
                scrollToTop()
                loadTab(currentTabIndex, isRefresh = true)
            }
        }
    }

    private fun setupSearchListener() {
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                // 粘贴会一次性插入多个字符（逐字输入每次只有 1 个）：
                // 若粘贴内容含可解析的站内链接，直接跳对应原生页，不当作搜索词
                if (count > 1) {
                    val inserted = s?.subSequence(start, start + count)?.toString()
                    if (!inserted.isNullOrBlank() && SiteLinkRouter.handleText(this@SearchActivity, inserted)) {
                        skipReloadAfterPasteJump = true
                    } else {
                        val shortUrl = SiteLinkRouter.findShortLink(inserted)
                        if (shortUrl != null) {
                            resolvePastedShortLink(shortUrl)
                        }
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {
                if (skipReloadAfterPasteJump) {
                    skipReloadAfterPasteJump = false
                    return
                }
                // 普通输入变化：让在途的短链解析失效
                shortLinkResolveToken++
                currentKeyword = s.toString().trim()
                updateMentalHealthCardVisibility()
                // 关键词变化：当前栏目先回顶，再重置并重新加载（其它栏目按需在切到时加载）
                scrollToTop()
                loadTab(currentTabIndex, isRefresh = true)
            }
        })
    }

    /** 搜索词变化时把当前栏目列表滚回顶部（瞬时滚动，避免与新数据加载动画打架） */
    private fun scrollToTop() {
        pageRecyclerViews.getOrNull(currentTabIndex)?.scrollToPosition(0)
    }

    // ===================== 作品搜索 =====================

    private fun loadCreations(page: Int, isRefresh: Boolean) {
        val idx = 0
        if (tabLoading[idx]) return
        tabLoading[idx] = true

        if (isRefresh) {
            tabPage[idx] = 1
            tabHasMore[idx] = true
            setEmptyHintText(idx, null)
            updateLoadingUi(idx)
        }

        thread {
            try {
                val url = "https://community-web.ccw.site/creation/search/page?page=$page&sortType=DESC"

                val jsonMap = mutableMapOf<String, Any>()
                jsonMap["page"] = page
                jsonMap["forEveryone"] = true
                if (currentKeyword.isNotEmpty()) {
                    jsonMap["keyword"] = currentKeyword
                }
                jsonMap.putAll(workFilterParams)

                val jsonBody = gson.toJson(jsonMap)
                Log.d("Search", "作品请求体：$jsonBody")

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    try {
                        val type = object : TypeToken<SearchResponse<CreationSimple>>() {}.type
                        val result: SearchResponse<CreationSimple> = gson.fromJson(json, type)

                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)

                            val dataList = result.body?.data
                            if (dataList != null && dataList.isNotEmpty()) {
                                tabPage[idx] = page
                                tabHasMore[idx] = dataList.size >= 20
                                if (isRefresh) {
                                    adapter?.emptyHintText = null
                                    adapter?.submitData(dataList)
                                } else {
                                    adapter?.addData(dataList)
                                }
                            } else {
                                tabHasMore[idx] = false
                                if (isRefresh) {
                                    adapter?.submitData(emptyList())
                                    adapter?.emptyHintText =
                                        if (currentKeyword.isEmpty()) "暂无作品" else "未找到相关作品"
                                    adapter?.notifyDataSetChanged()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("Search", "作品解析错误：${e.message}")
                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)
                            if (isRefresh) showTabError(idx, "数据解析失败：${e.message}")
                        }
                    }
                } else {
                    runOnUiThread {
                        tabLoading[idx] = false
                        tabInitialized[idx] = true
                        updateLoadingUi(idx)
                        if (isRefresh) showTabError(idx, "请求失败：${response.code}")
                    }
                }
            } catch (e: Exception) {
                Log.e("Search", "作品网络错误：${e.message}")
                runOnUiThread {
                    tabLoading[idx] = false
                    tabInitialized[idx] = true
                    updateLoadingUi(idx)
                    if (isRefresh) showTabError(idx, "网络错误：${e.message}")
                }
            }
        }
    }

    // ===================== 文章搜索 =====================

    private fun loadArticles(page: Int, isRefresh: Boolean) {
        val idx = 1
        if (tabLoading[idx]) return
        tabLoading[idx] = true

        if (isRefresh) {
            tabPage[idx] = 1
            tabHasMore[idx] = true
            setEmptyHintText(idx, null)
            updateLoadingUi(idx)
        }

        thread {
            try {
                // 排序字段必须与请求体一致地写进 URL：服务端以 URL 查询参数为准，
                // 这里若写死 publishedAt，筛选里的「最多点赞/最多评论」就会被覆盖失效。
                val sortField = articleFilterParams["sortField"] as? String ?: "publishedAt"
                val url = "https://community-web.ccw.site/post/search?page=$page&perPage=20&sortField=$sortField&sortType=DESC"

                val jsonMap = mutableMapOf<String, Any>()
                jsonMap["page"] = page
                if (currentKeyword.isNotEmpty()) {
                    jsonMap["keyword"] = currentKeyword
                }
                jsonMap.putAll(articleFilterParams)

                val jsonBody = gson.toJson(jsonMap)
                Log.d("Search", "文章请求体：$jsonBody")

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()

                if (response.isSuccessful && json != null) {
                    try {
                        val type = object : TypeToken<ArticleSearchResponse>() {}.type
                        val result: ArticleSearchResponse = gson.fromJson(json, type)

                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)

                            val dataList = result.body?.data
                            if (dataList != null && dataList.isNotEmpty()) {
                                tabPage[idx] = page
                                tabHasMore[idx] = dataList.size >= 20
                                if (isRefresh) {
                                    articleAdapter?.emptyHintText = null
                                    articleAdapter?.submitData(dataList)
                                } else {
                                    articleAdapter?.addData(dataList)
                                }
                            } else {
                                tabHasMore[idx] = false
                                if (isRefresh) {
                                    articleAdapter?.submitData(emptyList())
                                    articleAdapter?.emptyHintText =
                                        if (currentKeyword.isEmpty()) "暂无文章" else "未找到相关文章"
                                    articleAdapter?.notifyDataSetChanged()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("Search", "文章解析错误：${e.message}")
                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)
                            if (isRefresh) showTabError(idx, "数据解析失败：${e.message}")
                        }
                    }
                } else {
                    runOnUiThread {
                        tabLoading[idx] = false
                        tabInitialized[idx] = true
                        updateLoadingUi(idx)
                        if (isRefresh) showTabError(idx, "请求失败：${response.code}")
                    }
                }
            } catch (e: Exception) {
                Log.e("Search", "文章网络错误：${e.message}")
                runOnUiThread {
                    tabLoading[idx] = false
                    tabInitialized[idx] = true
                    updateLoadingUi(idx)
                    if (isRefresh) showTabError(idx, "网络错误：${e.message}")
                }
            }
        }
    }

    // ===================== 用户搜索 =====================

    private fun loadUsers(page: Int, isRefresh: Boolean) {
        val idx = 2
        if (tabLoading[idx]) return
        tabLoading[idx] = true

        if (isRefresh) {
            tabPage[idx] = 1
            tabHasMore[idx] = true
            setEmptyHintText(idx, null)
            updateLoadingUi(idx)
        }

        thread {
            try {
                val url = "https://community-web.ccw.site/es_student/search?page=$page&sortType=DESC"

                val jsonMap = mutableMapOf<String, Any>()
                jsonMap["page"] = page
                if (currentKeyword.isNotEmpty()) {
                    jsonMap["keyword"] = currentKeyword
                }

                val jsonBody = gson.toJson(jsonMap)
                Log.d("Search", "用户请求体：$jsonBody")

                val client = OkHttpClient.Builder()
                    .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                    .build()

                val request = Request.Builder()
                    .url(url)
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", "token=JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536")
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                Log.d("Search", "搜索接口返回: $json")

                if (response.isSuccessful && json != null) {
                    try {
                        val type = object : TypeToken<UserSearchResponse>() {}.type
                        val result: UserSearchResponse = gson.fromJson(json, type)

                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)

                            val dataList = result.body?.data
                            if (dataList != null && dataList.isNotEmpty()) {
                                tabPage[idx] = page
                                tabHasMore[idx] = dataList.size >= 20
                                if (isRefresh) {
                                    userAdapter?.emptyHintText = null
                                    userAdapter?.submitData(dataList)
                                } else {
                                    userAdapter?.addData(dataList)
                                }
                            } else {
                                tabHasMore[idx] = false
                                if (isRefresh) {
                                    userAdapter?.submitData(emptyList())
                                    userAdapter?.emptyHintText =
                                        if (currentKeyword.isEmpty()) "暂无用户" else "未找到相关用户"
                                    userAdapter?.notifyDataSetChanged()
                                }
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("Search", "用户解析错误：${e.message}")
                        runOnUiThread {
                            tabLoading[idx] = false
                            tabInitialized[idx] = true
                            updateLoadingUi(idx)
                            if (isRefresh) showTabError(idx, "数据解析失败：${e.message}")
                        }
                    }
                } else {
                    runOnUiThread {
                        tabLoading[idx] = false
                        tabInitialized[idx] = true
                        updateLoadingUi(idx)
                        if (isRefresh) showTabError(idx, "请求失败：${response.code}")
                    }
                }
            } catch (e: Exception) {
                Log.e("Search", "用户网络错误：${e.message}")
                runOnUiThread {
                    tabLoading[idx] = false
                    tabInitialized[idx] = true
                    updateLoadingUi(idx)
                    if (isRefresh) showTabError(idx, "网络错误：${e.message}")
                }
            }
        }
    }

    /** 加载失败：把错误信息作为该栏目的空态展示，不打断其它栏目 */
    private fun showTabError(index: Int, text: String) {
        setEmptyHintText(index, text)
        when (index) {
            0 -> { adapter?.submitData(emptyList()); adapter?.notifyDataSetChanged() }
            1 -> { articleAdapter?.submitData(emptyList()); articleAdapter?.notifyDataSetChanged() }
            2 -> { userAdapter?.submitData(emptyList()); userAdapter?.notifyDataSetChanged() }
        }
    }

    /**
     * 检测当前关键词是否匹配任何卡片关键词，显示/隐藏列表首位的关怀卡片
     */
    private fun updateMentalHealthCardVisibility() {
        val isMatch = matchedCardKey != null
        adapter?.setMentalHealthCardVisible(isMatch)
        articleAdapter?.setMentalHealthCardVisible(isMatch)
        userAdapter?.setMentalHealthCardVisible(isMatch)
    }
}
