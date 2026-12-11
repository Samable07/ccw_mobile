package com.samable.ccw_mobile.ui.creation

import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityCreationCenterBinding
import com.samable.ccw_mobile.databinding.ItemRankingRowBinding
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.creation.dashboard.DashboardApi
import com.samable.ccw_mobile.ui.creation.dashboard.DistributionData
import com.samable.ccw_mobile.ui.creation.dashboard.DetailRow
import com.samable.ccw_mobile.ui.creation.dashboard.DashboardFormat
import com.samable.ccw_mobile.ui.creation.dashboard.MetricCardView
import com.samable.ccw_mobile.ui.creation.dashboard.MetricType
import com.samable.ccw_mobile.ui.creation.dashboard.MyCreation
import com.samable.ccw_mobile.ui.creation.dashboard.OverviewStats
import com.samable.ccw_mobile.ui.creation.dashboard.TimePeriod
import com.samable.ccw_mobile.ui.creation.dashboard.TimelineSample
import com.samable.ccw_mobile.ui.creation.dashboard.TrendPoint
import com.samable.ccw_mobile.ui.widget.BottomSheetChooser
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.DragTabController
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemeManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * 创作中心 · 数据看板。
 *
 * 两个栏目：总览数据（全部作品合计）与作品数据（单个作品，可切换作品）。
 * 数据来源（全部需要登录态，见 [DashboardApi]）：
 *  - 概览卡片   /dashboard/user/overview 或 /dashboard/creation/overview
 *  - 按天曲线   /dashboard/user/metrics 或 /dashboard/creation/metrics
 *  - 明细排行   /dashboard/user/metrics/detail
 *  - 分布数据   /dashboard/creation/metrics/distribution
 *  - 作品列表   /creation/own/page
 *
 * 后端是 T+1 统计（每天早 7 点更新前一日），所以页面底部有相应提示。
 * 请求串行跑在单条后台线程上：AbSigner 每个请求还要先取两次签名材料，
 * 并发发反而更容易被网关限速；界面在结果回来后一次性刷新。
 */
class CreationCenterActivity : BaseActivity() {

    private enum class Tab { OVERALL, CREATION }

    private lateinit var binding: ActivityCreationCenterBinding

    private var tab = Tab.OVERALL
    private var period = TimePeriod.LAST_30_DAYS
    private var metric = MetricType.PLAY_COUNT

    /** 每张指标卡绑定一个指标，切换时只换折线图与排行，不重建布局 */
    private val overallCards = mutableMapOf<MetricType, MetricCardView>()
    private val creationCards = mutableMapOf<MetricType, MetricCardView>()

    private var creations: List<MyCreation> = emptyList()
    private var picked: MyCreation? = null

    private var overallStats: OverviewStats? = null
    private var overallTimeline: List<TimelineSample> = emptyList()
    private var overallDetail: List<DetailRow> = emptyList()

    private var creationStats: OverviewStats? = null
    private var creationTimeline: List<TimelineSample> = emptyList()
    private var creationDistribution: DistributionData? = null

    /** 已加载过的（周期 [+ 作品]）标记，命中就不重复请求 */
    private var overallLoadedKey: String? = null
    private var creationLoadedKey: String? = null

    private var loading = false

    /** 上次渲染时的「股票涨跌外观」开关状态，用于从设置页返回后判断是否需要换色 */
    private var stockColorOn = false

    private val dateFormat = SimpleDateFormat("MM/dd", Locale.getDefault())
    private val accent by lazy { ThemeManager.accentColor(this) }

    private val density get() = resources.displayMetrics.density

    private fun dp(value: Int) = (value * density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCreationCenterBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        buildPeriodChips()
        buildCardGrid(binding.gridOverall, MetricType.OVERALL_ORDER, overallCards)
        buildCardGrid(binding.gridCreation, MetricType.CREATION_ORDER, creationCards)

        binding.tabOverall.setOnClickListener { selectTab(Tab.OVERALL) }
        binding.tabCreation.setOnClickListener { selectTab(Tab.CREATION) }
        binding.btnPickCreation.setOnClickListener { pickCreation() }

        applyTabTextStyles()
        binding.segTrack.post { moveIndicator(tab.ordinal.toFloat(), animate = false) }
        stockColorOn = SettingsManager.isStockColorEnabled(this)
        bindOverallCards()
        bindCreationCards()

        if (loginStateMissing()) {
            showState(getString(R.string.cc_login_required), withProgress = false)
            return
        }
        loadOverall()
    }

    /**
     * 从「设置 > 外观」返回时，红涨绿跌 K 线开关可能被改过。
     * 这里只按缓存重画卡片与曲线，不重新发请求。
     */
    override fun onResume() {
        super.onResume()
        val on = SettingsManager.isStockColorEnabled(this)
        if (on == stockColorOn) return
        stockColorOn = on
        if (overallStats != null) {
            bindOverallCards()
            renderOverallTrend()
        }
        if (creationStats != null) {
            bindCreationCards()
            renderCreationTrend()
        }
    }

    // ===================== 登录态 =====================

    private fun token(): String? = CookieManager.getToken(this)?.takeIf { it.isNotEmpty() }

    private fun studentOid(): String? {
        // 登录时保存的 cookie-user-id 是 24 位 oid，缺失时从 token 尾部取
        val cookieOid = CookieManager.getCookieUserId(this)
        if (cookieOid != null && cookieOid.length == 24 && cookieOid.matches(Regex("[0-9a-f]{24}"))) {
            return cookieOid
        }
        return CookieManager.getStudentOid(this)
    }

    private fun loginStateMissing() = token() == null || studentOid() == null

    // ===================== 顶部分段控件与周期 =====================

    private fun selectTab(target: Tab, animate: Boolean = true) {
        val direction = when {
            target.ordinal > tab.ordinal -> 1f
            target.ordinal < tab.ordinal -> -1f
            else -> 0f
        }
        tab = target
        applyTabTextStyles()
        sections.forEachIndexed { i, section ->
            if (i == tab.ordinal) {
                section.visibility = View.VISIBLE
                if (animate && direction != 0f) {
                    // 点击 Tab 切换：栏目页面平移进场 + 淡入（个人主页同款）
                    section.translationX = direction * dp(120)
                    section.alpha = 0.4f
                    section.animate().translationX(0f).alpha(1f).setDuration(220)
                        .setInterpolator(DecelerateInterpolator()).start()
                } else {
                    section.translationX = 0f
                    section.alpha = 1f
                }
            } else {
                section.visibility = View.GONE
            }
        }
        moveIndicator(tab.ordinal.toFloat(), animate)
        if (loginStateMissing()) {
            showState(getString(R.string.cc_login_required), withProgress = false)
            return
        }
        if (tab == Tab.OVERALL) loadOverall() else loadCreation()
    }

    /** 栏目容器（顺序与 Tab 枚举一致）：拖拽时前后两页同时可见、横向位移 */
    private val sections: List<View> by lazy {
        listOf(binding.containerOverall, binding.containerCreation)
    }

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中 / 是否已向子视图发过 CANCEL
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false
    private var dragCancelSent = false

    // 手势驱动的左右拖拽切换（总览数据 / 作品数据），与个人主页同一套 DragTabController
    private val tabSwipe by lazy {
        DragTabController(
            binding.root,
            object : DragTabController.Callbacks {
                override fun onDragStart(direction: Int): Boolean {
                    if (dragSettling) return false
                    // 往右拖（direction>0）切换到左边栏目，往左拖切换到右边栏目（与 ViewPager 一致）
                    val target = tab.ordinal - direction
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
                    val cur = sections[tab.ordinal]
                    val tgt = sections[dragTargetIndex]
                    // 前后两页实时跟手：当前页随手指移出，目标页同速补位
                    cur.translationX = dx
                    tgt.translationX = if (dx > 0) dx - screenWidth else dx + screenWidth
                    moveIndicator(tab.ordinal - dragDirection * abs(dx) / screenWidth, animate = false)
                }

                override fun onDragSettle(direction: Int, switchOver: Boolean) {
                    settleDrag(direction, switchOver)
                }
            }
        )
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val handled = tabSwipe.onTouchEvent(ev, resources.displayMetrics.widthPixels)
        if (handled) {
            // 拖拽接管：向子视图补发 CANCEL——清除按压态、停止滚动，避免松手误触发点击
            if (!dragCancelSent) {
                dragCancelSent = true
                val cancel = MotionEvent.obtain(ev).apply {
                    action = MotionEvent.ACTION_CANCEL
                }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
            return true
        }
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) dragCancelSent = false
        return super.dispatchTouchEvent(ev)
    }

    /** 拖拽松手结算：达到阈值完成切换，否则整体回弹取消（个人主页同款） */
    private fun settleDrag(direction: Int, switchOver: Boolean) {
        val cur = sections[tab.ordinal]
        val tgt = sections[dragTargetIndex]
        val w = resources.displayMetrics.widthPixels.toFloat()
        val duration = if (switchOver) 160L else 220L
        dragSettling = true
        moveIndicator(
            if (switchOver) dragTargetIndex.toFloat() else tab.ordinal.toFloat(),
            animate = true
        )
        if (switchOver) {
            // 当前页沿拖动方向飞出屏幕，目标页补位到中间
            cur.animate().translationX(direction * w).setDuration(duration)
                .setInterpolator(DecelerateInterpolator()).start()
            tgt.animate().translationX(0f).setDuration(duration)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    cur.visibility = View.GONE
                    dragSettling = false
                    selectTab(Tab.entries[dragTargetIndex], animate = false)
                }.start()
        } else {
            // 未达阈值：两页平滑回弹，目标页弹回屏幕外侧，取消切换
            cur.animate().translationX(0f).setDuration(duration)
                .setInterpolator(DecelerateInterpolator()).start()
            tgt.animate().translationX(if (direction > 0) -w else w).setDuration(duration)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction { tgt.visibility = View.GONE }
                .start()
            dragSettling = false
        }
    }

    /**
     * 指示条：position 为小数 Tab 格位（拖拽中实时调用），x 与宽度按相邻两个 Tab
     * 实测宽插值；点击切换时走 animate。
     */
    private fun moveIndicator(position: Float, animate: Boolean) {
        val tabs = listOf(binding.tabOverall, binding.tabCreation)
        val index = position.toInt().coerceIn(0, tabs.lastIndex)
        val next = (index + 1).coerceAtMost(tabs.lastIndex)
        val fraction = (position - index).coerceIn(0f, 1f)
        val from = tabs[index]
        val to = tabs[next]
        val x = from.x + (to.x - from.x) * fraction
        val width = from.width + (to.width - from.width) * fraction

        val lp = binding.tabIndicator.layoutParams
        val w = width.toInt().coerceAtLeast(1)
        if (lp.width != w) {
            lp.width = w
            binding.tabIndicator.layoutParams = lp
        }
        if (animate) {
            binding.tabIndicator.animate().translationX(x).setDuration(220).start()
        } else {
            binding.tabIndicator.animate().cancel()
            binding.tabIndicator.translationX = x
        }
    }

    private fun applyTabTextStyles() {
        val overall = tab == Tab.OVERALL
        binding.tabOverall.setTextColor(
            getColor(if (overall) R.color.text_primary else R.color.text_secondary)
        )
        binding.tabCreation.setTextColor(
            getColor(if (!overall) R.color.text_primary else R.color.text_secondary)
        )
        binding.tabOverall.setTypeface(null, if (overall) Typeface.BOLD else Typeface.NORMAL)
        binding.tabCreation.setTypeface(null, if (!overall) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun buildPeriodChips() {
        binding.chipRow.removeAllViews()
        val periods = TimePeriod.entries
        periods.forEachIndexed { index, item ->
            val chip = TextView(this).apply {
                text = getString(item.labelRes)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                gravity = Gravity.CENTER
                // 横向内边距不能省：wrap_content 胶囊全靠它撑出文字两侧的呼吸空间
                setPadding(dp(13), 0, dp(13), 0)
                isSelected = item == period
                isClickable = true
                isFocusable = true
                setOnClickListener { selectPeriod(item) }
            }
            applyPeriodChipVisual(chip, chip.isSelected)
            val params = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28)
            )
            if (index < periods.lastIndex) params.marginEnd = dp(8)
            binding.chipRow.addView(chip, params)
        }
    }

    /**
     * 周期 chip 视觉：选中 = 强调色 12% 淡底 + 强调色字（编辑页 chip 同款），
     * 未选中 = 次级表面 + 次级字。背景里的强调色随主题配色变，所以代码里画。
     */
    private fun applyPeriodChipVisual(chip: TextView, selected: Boolean) {
        val chipAccent = ThemeManager.accentColor(this)
        chip.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(
                if (selected) (chipAccent and 0x00FFFFFF) or (0x1F shl 24)
                else ContextCompat.getColor(this@CreationCenterActivity, R.color.surface_raised)
            )
        }
        chip.setTextColor(
            if (selected) chipAccent
            else ContextCompat.getColor(this@CreationCenterActivity, R.color.text_secondary)
        )
        chip.setTypeface(null, if (selected) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun selectPeriod(target: TimePeriod) {
        if (period == target) return
        period = target
        for (index in 0 until binding.chipRow.childCount) {
            val selected = TimePeriod.entries.getOrNull(index) == target
            val chip = binding.chipRow.getChildAt(index) as TextView
            chip.isSelected = selected
            applyPeriodChipVisual(chip, selected)
        }
        // 周期变了，两个栏目的缓存都作废
        overallLoadedKey = null
        creationLoadedKey = null
        if (loginStateMissing()) return
        if (tab == Tab.OVERALL) loadOverall() else loadCreation()
    }

    // ===================== 指标卡 =====================

    /** 每行 3 张，卡片等宽；末行不足 3 张时补透明占位，避免剩下的卡片被拉宽 */
    private fun buildCardGrid(
        container: LinearLayout,
        order: List<MetricType>,
        target: MutableMap<MetricType, MetricCardView>
    ) {
        container.removeAllViews()
        target.clear()
        order.chunked(3).forEachIndexed { rowIndex, rowMetrics ->
            // 卡片高度交给内容决定（见 MetricCardView.minimumHeight），
            // 同一行里高度略有差异时按中线对齐，避免带「万」的卡片把文字裁掉
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val rowParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            if (rowIndex > 0) rowParams.topMargin = dp(10)
            container.addView(row, rowParams)

            rowMetrics.forEachIndexed { column, type ->
                val card = MetricCardView(this).apply {
                    setOnClickListener { selectMetric(type) }
                }
                val params = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                )
                if (column > 0) params.marginStart = dp(10)
                row.addView(card, params)
                target[type] = card
            }
            repeat(3 - rowMetrics.size) {
                val spacer = View(this)
                val params = LinearLayout.LayoutParams(0, dp(88), 1f)
                params.marginStart = dp(10)
                row.addView(spacer, params)
            }
        }
    }

    private fun bindOverallCards() {
        overallCards.forEach { (type, card) ->
            card.bind(type, overallStats?.valueOf(type), overallStats?.growthOf(type), type == metric)
        }
    }

    private fun bindCreationCards() {
        val stats = creationStats
        creationCards.forEach { (type, card) ->
            // 团队作品没有金币收入，整张卡隐藏
            val hidden = type == MetricType.INCOME && picked?.isTeamwork == true
            card.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
            card.bind(type, stats?.valueOf(type), stats?.growthOf(type), type == metric)
        }
    }

    private fun selectMetric(target: MetricType) {
        if (metric == target) return
        metric = target
        if (tab == Tab.OVERALL) {
            bindOverallCards()
            renderOverallTrend()
            // 明细按指标聚合，需要重新请求
            loadOverallDetail()
        } else {
            bindCreationCards()
            renderCreationTrend()
        }
    }

    // ===================== 数据加载 =====================

    private fun loadOverall() {
        val token = token() ?: return
        if (loading) return
        val key = period.value
        if (overallLoadedKey == key && overallStats != null) {
            showContent()
            renderOverall()
            return
        }
        loading = true
        // 已有旧数据时保留画面继续可看，新数据回来后直接替换；仅首屏无数据才显示加载态
        if (overallStats == null) showState(null, withProgress = true)
        thread {
            try {
                val stats = DashboardApi.overview(token, period)
                val timeline = DashboardApi.timeline(token, period)
                val detail = DashboardApi.detail(token, period, metric)
                runOnUiThread {
                    loading = false
                    overallStats = stats
                    overallTimeline = timeline
                    overallDetail = detail
                    overallLoadedKey = key
                    renderOverall()
                    showContent()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    loading = false
                    // 失败时旧数据仍在屏上：只弹提示，不清空画面
                    if (overallStats != null) {
                        Toast.makeText(
                            this@CreationCenterActivity,
                            e.message ?: getString(R.string.cc_load_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        showState(e.message ?: getString(R.string.cc_load_failed), withProgress = false)
                    }
                }
            }
        }
    }

    /** 只刷新排行（切换指标时用），失败保留旧数据、不打断页面 */
    private fun loadOverallDetail() {
        val token = token() ?: return
        val type = metric
        thread {
            val rows = runCatching { DashboardApi.detail(token, period, type) }.getOrNull()
            runOnUiThread {
                if (rows != null) {
                    overallDetail = rows
                    renderOverallRanking()
                }
            }
        }
    }

    private fun loadCreation() {
        val token = token() ?: return
        val studentOid = studentOid() ?: return
        if (loading) return
        val current = picked
        val key = period.value + "|" + (current?.oid ?: "")
        if (creationLoadedKey == key && creationStatsReady()) {
            showContent()
            renderCreation()
            return
        }
        loading = true
        // 同 loadOverall：已有旧数据时保留画面，仅首屏无数据才显示加载态
        if (!creationStatsReady()) showState(null, withProgress = true)
        thread {
            try {
                // 作品下拉列表只在第一次进来 / 手动刷新后拉取
                if (creations.isEmpty()) {
                    creations = DashboardApi.myCreations(token, studentOid)
                    if (picked == null) picked = creations.firstOrNull()
                }
                val target = picked
                if (target == null) {
                    runOnUiThread {
                        loading = false
                        showState(getString(R.string.cc_empty), withProgress = false)
                    }
                    return@thread
                }
                val stats = DashboardApi.creationOverview(token, period, target.oid)
                val timeline = DashboardApi.creationTimeline(token, period, target.oid)
                val distribution = DashboardApi.creationDistribution(token, period, target.oid)
                runOnUiThread {
                    loading = false
                    creationStats = stats
                    creationTimeline = timeline
                    creationDistribution = distribution
                    creationLoadedKey = period.value + "|" + target.oid
                    // 团队作品没有收入卡，选中收入时回落到试玩次数
                    if (target.isTeamwork && metric == MetricType.INCOME) metric = MetricType.PLAY_COUNT
                    renderCreation()
                    showContent()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    loading = false
                    // 失败时旧数据仍在屏上：只弹提示，不清空画面
                    if (creationStatsReady()) {
                        Toast.makeText(
                            this@CreationCenterActivity,
                            e.message ?: getString(R.string.cc_load_failed),
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        showState(e.message ?: getString(R.string.cc_load_failed), withProgress = false)
                    }
                }
            }
        }
    }

    private fun creationStatsReady() = creationStats != null && picked != null

    private fun pickCreation() {
        if (creations.isEmpty()) {
            if (!loading) loadCreation()
            return
        }
        val labels = creations.map { it.title.ifBlank { getString(R.string.cc_untitled_creation) } }
        val checked = creations.indexOfFirst { it.oid == picked?.oid }
        BottomSheetChooser.show(this, getString(R.string.cc_pick_creation), labels, checked) { index ->
            val target = creations.getOrNull(index) ?: return@show
            if (target.oid == picked?.oid) return@show
            picked = target
            creationLoadedKey = null
            creationStats = null
            creationTimeline = emptyList()
            creationDistribution = null
            renderCreation()
            loadCreation()
        }
    }

    // ===================== 渲染 =====================

    private fun renderOverall() {
        bindOverallCards()
        renderOverallTrend()
        renderOverallRanking()
    }

    /**
     * 图表右上角的「单位 · 曲线范围」。
     *
     * 曲线接口不提供单日序列，「昨天」实际取的是近 7 天数据（网页端同样如此），
     * 所以这里把真实的曲线范围带上，切换周期时能看出图上画的是哪一段。
     */
    private fun chartUnitText(): String = getString(
        R.string.cc_chart_unit_period,
        getString(metric.unitRes),
        getString(period.timelinePeriod.labelRes)
    )

    /**
     * K 线一根蜡烛覆盖的天数。
     *
     * 90 天按 7 天一根聚合：接口的 90 天不含今天，从最早一天起每 7 天切一段，
     * 90 = 12×7 + 6，所以前面是 12 根整周蜡烛，最后一根含最近的 6 天。
     * 其余周期一天一根（30 天宽度足够，逐日蜡烛反而更有信息量）。
     */
    private fun candleGroupDays(): Int =
        if (period == TimePeriod.LAST_90_DAYS) 7 else 1

    private fun renderOverallTrend() {
        binding.tvOverallTrendTitle.text =
            getString(R.string.cc_section_trend) + " · " + getString(metric.labelRes)
        binding.tvOverallTrendUnit.text = chartUnitText()

        val points = overallTimeline.map {
            TrendPoint(dateFormat.format(Date(it.timestamp)), it.valueOf(metric))
        }
        val hasData = points.isNotEmpty()
        binding.chartOverall.visibility = if (hasData) View.VISIBLE else View.GONE
        binding.tvOverallTrendEmpty.visibility = if (hasData) View.GONE else View.VISIBLE
        binding.chartOverall.setStockMode(stockColorOn, candleGroupDays())
        if (hasData) binding.chartOverall.setData(points, getString(metric.unitRes))
    }

    private fun renderOverallRanking() {
        // 排行是按当前指标聚合的，切指标时这张表也要跟着换标题
        binding.tvOverallRankLabel.text = getString(metric.labelRes)
        val list = binding.listRanking
        list.removeAllViews()
        val rows = overallDetail.take(MAX_RANKING_ROWS)
        binding.tvRankingEmpty.visibility = if (rows.isEmpty()) View.VISIBLE else View.GONE
        rows.forEachIndexed { index, row -> list.addView(buildRankingRow(index, row)) }
    }

    private fun buildRankingRow(index: Int, row: DetailRow): View {
        val item = ItemRankingRowBinding.inflate(LayoutInflater.from(this), binding.listRanking, false)
        item.tvRank.text = (index + 1).toString()
        // 前两名名次用强调色小字（去奖牌化，安静地突出头部）
        item.tvRank.setTextColor(if (index < 2) accent else item.tvRank.currentTextColor)
        item.tvTitle.text = when {
            row.isOther -> getString(R.string.cc_other_income)
            row.title.isBlank() -> getString(R.string.cc_untitled_creation)
            else -> row.title
        }
        item.tvValue.text = DashboardFormat.compact(row.value)
        item.tvPercent.text = DashboardFormat.percent(row.proportion)

        // 占比条：两段按权重分宽度，用圆角矩形画出「进度」
        val track = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(ContextCompat.getColor(this@CreationCenterActivity, R.color.surface_raised))
        }
        item.barTrack.background = track
        val fill = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor(accent)
        }
        item.barFill.background = fill

        val proportion = row.proportion.coerceIn(0f, 1f)
        item.barFill.layoutParams = (item.barFill.layoutParams as LinearLayout.LayoutParams).apply {
            weight = proportion.coerceAtLeast(MIN_BAR_WEIGHT)
        }
        item.barRest.layoutParams = (item.barRest.layoutParams as LinearLayout.LayoutParams).apply {
            weight = (1f - proportion).coerceAtLeast(0f)
        }

        if (!row.isOther) {
            item.root.setOnClickListener {
                startActivity(
                    Intent(this, CreationDetailActivity::class.java)
                        .putExtra(CreationDetailActivity.KEY_CREATION_OID, row.oid)
                )
            }
        }
        return item.root
    }

    private fun renderCreation() {
        binding.tvPickTitle.text = picked?.title?.takeIf { it.isNotBlank() }
            ?: getString(if (picked == null) R.string.cc_pick_creation else R.string.cc_untitled_creation)
        bindCreationCards()
        renderCreationTrend()
        renderDistribution()
    }

    private fun renderCreationTrend() {
        binding.tvCreationTrendTitle.text =
            getString(R.string.cc_section_trend) + " · " + getString(metric.labelRes)
        binding.tvCreationTrendUnit.text = chartUnitText()

        val points = creationTimeline.map {
            TrendPoint(dateFormat.format(Date(it.timestamp)), it.valueOf(metric))
        }
        val hasData = points.isNotEmpty()
        binding.chartCreation.visibility = if (hasData) View.VISIBLE else View.GONE
        binding.tvCreationTrendEmpty.visibility = if (hasData) View.GONE else View.VISIBLE
        binding.chartCreation.setStockMode(stockColorOn, candleGroupDays())
        if (hasData) binding.chartCreation.setData(points, getString(metric.unitRes))
    }

    private fun renderDistribution() {
        val data = creationDistribution
        val playCount = data?.playCount.orEmpty()
        val playTime = data?.playTime.orEmpty()
        val empty = playCount.isEmpty() && playTime.isEmpty()
        binding.tvDistributionEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        binding.barPlayCount.visibility = if (playCount.isEmpty()) View.GONE else View.VISIBLE
        binding.barPlayTime.visibility = if (playTime.isEmpty()) View.GONE else View.VISIBLE
        binding.barPlayCount.setData(playCount, getString(R.string.cc_unit_person))
        binding.barPlayTime.setData(playTime, getString(R.string.cc_unit_person))
    }

    // ===================== 状态 =====================

    /** [message] 为 null 时只显示转圈（加载中） */
    private fun showState(message: String?, withProgress: Boolean) {
        binding.stateBox.visibility = View.VISIBLE
        binding.progress.visibility = if (withProgress) View.VISIBLE else View.GONE
        binding.tvState.visibility = if (message == null) View.GONE else View.VISIBLE
        binding.tvState.text = message.orEmpty()
        binding.scrollContent.visibility = View.GONE
    }

    private fun showContent() {
        binding.stateBox.visibility = View.GONE
        binding.scrollContent.visibility = View.VISIBLE
    }

    private companion object {
        private const val MAX_RANKING_ROWS = 8
        /** 占比为 0 的作品也要留一条可见的细线 */
        private const val MIN_BAR_WEIGHT = 0.02f
    }
}
