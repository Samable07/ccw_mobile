package com.samable.ccw_mobile.ui.playtime

import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.databinding.ActivityPlaytimeBinding
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.online.OnlineWorksApi
import com.samable.ccw_mobile.utils.PlaytimeManager
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 游玩时长页：读取 PlaytimeManager 的按天记录，聚合出每个作品的总时长与
 * 两周内时长，列表展示（封面 + 名称 + 两项时长），支持按总时长/两周内时长排序；
 * 作品名称与封面按 oid 批量拉取，离线或作品已删除时展示占位。
 */
class PlaytimeActivity : BaseActivity() {

    /** 排序依据：总时长 / 两周内时长（均降序） */
    private enum class SortMode { TOTAL, RECENT }

    private lateinit var binding: ActivityPlaytimeBinding
    private lateinit var adapter: PlaytimeAdapter

    private var sortMode = SortMode.TOTAL
    private var rows: List<PlaytimeRow> = emptyList()

    // 柱状图分页数据：0 页 = 今天 … 6 天前，每 +1 往前翻一周
    private var chartPage = 0
    private var chartMaxPage = 0
    private var chartRanked: List<PlaytimeRow> = emptyList()
    private var chartDayMinutes: Map<String, Map<Int, Int>> = emptyMap()
    private var chartTodayStart = 0L

    private val dayMillis = 86_400_000L

    /** 记录键日期解析：兼容补零/不补零/带时间后缀等历史格式（parse 会忽略尾部无法解析的文本） */
    private val dayParsers = arrayOf(
        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { isLenient = false },
        SimpleDateFormat("yyyy/M/d", Locale.US).apply { isLenient = false }
    )
    private val dayLabelFormat = SimpleDateFormat("MM-dd", Locale.getDefault())

    /** 周区间标签的日期格式（如「10月19日」「Oct 19」，随系统语言） */
    private val rangeDayFormat = SimpleDateFormat(
        android.text.format.DateFormat.getBestDateTimePattern(Locale.getDefault(), "MMMd"),
        Locale.getDefault()
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityPlaytimeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnBack.setOnClickListener { finish() }

        adapter = PlaytimeAdapter(
            formatDuration = ::formatDuration,
            onItemClick = { row ->
                startActivity(
                    Intent(this, CreationDetailActivity::class.java)
                        .putExtra(CreationDetailActivity.KEY_CREATION_OID, row.oid)
                        .putExtra(CreationDetailActivity.KEY_COVER_URL, row.coverUrl)
                )
            }
        )
        binding.rvPlaytime.adapter = adapter

        binding.segTotal.setOnClickListener { switchSort(SortMode.TOTAL) }
        binding.segRecent.setOnClickListener { switchSort(SortMode.RECENT) }
        binding.btnChartPrev.setOnClickListener { switchChartPage(chartPage + 1) }
        binding.btnChartNext.setOnClickListener { switchChartPage(chartPage - 1) }

        load()
    }

    /** 读取本地统计并拉取作品信息（网络部分允许失败），完成后按当前排序展示 */
    private fun load() {
        binding.progress.visibility = View.VISIBLE
        binding.emptyState.visibility = View.GONE
        binding.rvPlaytime.visibility = View.GONE
        thread {
            val todayStart = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis

            val allByDay = PlaytimeManager.getAllByDay(this)
            // 每个作品按「几天前」（0=今天）聚合的分钟数，供柱状图按周分页取数；
            // 日期键解析失败的天无法归属，不计入图表与「两周内」，但保留在总时长里
            val dayMinutes = HashMap<String, HashMap<Int, Int>>()
            var maxDaysAgo = 0
            var loaded = allByDay.map { (oid, days) ->
                val perDay = HashMap<Int, Int>()
                var total = 0
                var recent = 0
                days.forEach { (key, minutes) ->
                    if (minutes <= 0) return@forEach
                    total += minutes
                    val dayStart = dayStartOf(key) ?: return@forEach
                    val daysAgo = Math.round((todayStart - dayStart).toDouble() / dayMillis).toInt()
                    if (daysAgo <= 13) recent += minutes
                    val slot = daysAgo.coerceAtLeast(0)
                    perDay[slot] = (perDay[slot] ?: 0) + minutes
                    if (slot > maxDaysAgo) maxDaysAgo = slot
                }
                dayMinutes[oid] = perDay
                PlaytimeRow(
                    oid = oid,
                    title = getString(R.string.playtime_unknown_work),
                    coverUrl = null,
                    totalMinutes = total,
                    recentMinutes = recent
                )
            }.filter { it.totalMinutes > 0 }

            if (loaded.isNotEmpty()) {
                try {
                    val byOid = OnlineWorksApi.fetchCreationsByOids(loaded.map { it.oid })
                        .associateBy { it.oid }
                    loaded = loaded.map { row ->
                        byOid[row.oid]?.let { info ->
                            row.copy(
                                title = info.title ?: getString(R.string.common_unknown_title),
                                coverUrl = info.featuredCoverLink
                                    ?: info.latestCoverLink
                                    ?: info.releaseCoverLink
                            )
                        } ?: row
                    }
                } catch (_: Exception) {
                    // 离线/接口失败：保留「未知作品」占位，时长统计不受影响
                }
            }

            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                binding.progress.visibility = View.GONE
                chartRanked = loaded
                chartDayMinutes = dayMinutes
                chartTodayStart = todayStart
                chartMaxPage = maxDaysAgo / 7
                chartPage = 0
                renderChart()
                binding.tvSummaryTotal.text = formatDuration(loaded.sumOf { it.totalMinutes })
                binding.tvSummaryRecent.text = formatDuration(loaded.sumOf { it.recentMinutes })
                rows = loaded
                if (rows.isEmpty()) {
                    binding.emptyState.visibility = View.VISIBLE
                } else {
                    binding.rvPlaytime.visibility = View.VISIBLE
                    applySort()
                }
            }
        }
    }

    /** 记录键 → 当天 0 点的毫秒；多种历史格式逐一尝试，全部失败返回 null */
    private fun dayStartOf(key: String): Long? {
        for (parser in dayParsers) {
            val date = parser.parse(key, java.text.ParsePosition(0)) ?: continue
            return Calendar.getInstance().apply {
                time = date
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
        return null
    }

    private fun switchSort(mode: SortMode) {
        if (mode == sortMode) return
        sortMode = mode
        renderSortSegment()
        applySort()
    }

    /** 翻页越界直接忽略；翻页只重绘图表，不重读数据 */
    private fun switchChartPage(page: Int) {
        if (page !in 0..chartMaxPage || page == chartPage) return
        chartPage = page
        renderChart()
    }

    /**
     * 顶部柱状图：横轴为 7 个自然日的一页（第 0 页 = 今天 … 6 天前，每翻一页
     * 往前推 7 天），柱高为当天总时长，分块为各作品当天时长占比；没有记录的
     * 天画矮桩占位。颜色按作品累计时长排名从调色板循环分配，各天/各页之间
     * 保持同一作品同色（排名缺失时按 oid 稳定兜底）；横轴左旧右新，今天/昨天
     * 直接用文字标注，其余天标「MM-DD」。同时刷新周区间标签与翻页按钮可用态。
     */
    private fun renderChart() {
        val palette = intArrayOf(
            ContextCompat.getColor(this, R.color.accent_teal),
            ContextCompat.getColor(this, R.color.accent_blue),
            ContextCompat.getColor(this, R.color.accent_purple),
            ContextCompat.getColor(this, R.color.accent_orange),
            ContextCompat.getColor(this, R.color.chart_pink),
            ContextCompat.getColor(this, R.color.chart_cyan)
        )
        val ranked = chartRanked.sortedByDescending { it.totalMinutes }
        val colorByOid = ranked.mapIndexed { index, row -> row.oid to palette[index % palette.size] }.toMap()
        val fallbackColor: (String) -> Int = { oid ->
            palette[((oid.hashCode() % palette.size) + palette.size) % palette.size]
        }

        val firstSlot = chartPage * 7
        val bars = (firstSlot + 6 downTo firstSlot).map { slot ->
            val label = when (slot) {
                0 -> getString(R.string.playtime_chart_today)
                1 -> getString(R.string.playtime_chart_yesterday)
                else -> dayLabelFormat.format(java.util.Date(chartTodayStart - slot * dayMillis))
            }
            val segments = ranked.mapNotNull { row ->
                val minutes = chartDayMinutes[row.oid]?.get(slot) ?: 0
                if (minutes <= 0) null
                else PlaytimeBarSegment(
                    color = colorByOid[row.oid] ?: fallbackColor(row.oid),
                    minutes = minutes,
                    workTitle = row.title,
                    durationText = formatDuration(minutes)
                )
            }
            PlaytimeDayBar(label, segments)
        }
        binding.chart.setData(bars)

        binding.tvChartRange.text =
            rangeDayFormat.format(java.util.Date(chartTodayStart - (firstSlot + 6) * dayMillis)) +
                " – " +
                rangeDayFormat.format(java.util.Date(chartTodayStart - firstSlot * dayMillis))

        val canGoOlder = chartPage < chartMaxPage
        binding.btnChartPrev.isEnabled = canGoOlder
        binding.btnChartPrev.alpha = if (canGoOlder) 1f else 0.3f
        val canGoNewer = chartPage > 0
        binding.btnChartNext.isEnabled = canGoNewer
        binding.btnChartNext.alpha = if (canGoNewer) 1f else 0.3f
    }

    /** 分段控件选中态：选中项白底滑块 + 加粗主色，未选中次色 */
    private fun renderSortSegment() {
        styleSegment(binding.segTotal, sortMode == SortMode.TOTAL)
        styleSegment(binding.segRecent, sortMode == SortMode.RECENT)
    }

    private fun styleSegment(view: TextView, selected: Boolean) {
        view.setBackgroundResource(if (selected) R.drawable.bg_playtime_seg_selected else 0)
        view.setTextColor(getColor(if (selected) R.color.text_primary else R.color.text_secondary))
        view.typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** 主指标降序，次指标降序，最后按名称稳定排序 */
    private fun applySort() {
        val sorted = when (sortMode) {
            SortMode.TOTAL -> rows.sortedWith(
                compareByDescending<PlaytimeRow> { it.totalMinutes }
                    .thenByDescending { it.recentMinutes }
                    .thenBy { it.title }
            )
            SortMode.RECENT -> rows.sortedWith(
                compareByDescending<PlaytimeRow> { it.recentMinutes }
                    .thenByDescending { it.totalMinutes }
                    .thenBy { it.title }
            )
        }
        adapter.submit(sorted)
    }

    /** 不足 1 小时按分钟展示，否则 x.x 小时（与作品详情页口径一致） */
    private fun formatDuration(minutes: Int): String =
        if (minutes < 60) getString(R.string.playtime_minutes, minutes)
        else getString(R.string.playtime_hours, minutes / 60.0)
}
