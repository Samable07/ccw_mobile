package com.samable.ccw_mobile.ui.article

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.samable.ccw_mobile.ui.widget.AppDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.base.BaseActivity
import com.samable.ccw_mobile.utils.CommunityApi
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.DragTabController
import com.samable.ccw_mobile.utils.ThemeManager
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.RelativeSizeSpan
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * 我的文章列表页：展示当前用户全部文章（草稿 + 已发布）。
 *
 * - 列表：POST /post/page?page=N&perPage=20&sortField=updatedAt&sortType=DESC，
 *   负载含 authorOid 与 statuses:["DRAFT","PUBLISHED"]，按更新时间倒序分页加载；
 * - 点击条目 → 进入编辑页（ArticleEditActivity 编辑模式，oid 由 Intent 传入）；
 * - 上线（草稿 → 已发布）：POST /post/publish；下线（已发布 → 草稿）：POST /post/recall；
 * - 删除：POST /post/delete（带确认对话框）；
 * - 创建文章：POST /post/create 创建空白文章，成功后直接进入编辑页。
 *
 * 以上写操作均经 CommunityApi 带 a/b 签名。
 */
class ArticleListActivity : BaseActivity() {

    private data class MyArticle(
        val oid: String,
        val title: String,
        val status: String,
        val updatedAt: Long
    )

    private companion object {
        /** 每页条数（接口分页参数） */
        const val PAGE_SIZE = 20

        /** 筛选后不足这么多条就继续补页，避免列表撑不满一屏、无法上拉加载 */
        const val MIN_ITEMS_ON_SCREEN = 8

        /** 自动补页的次数上限：防止数据异常时无限连拉 */
        const val MAX_AUTO_FILL_ROUNDS = 10
    }

    private lateinit var llEmpty: View
    private val articles = mutableListOf<MyArticle>()

    /** 三个筛选栏目各自一个 RecyclerView + 一个 Adapter（各自记忆滚动位置），叠放支持拖拽切换 */
    private lateinit var sections: List<RecyclerView>
    private val adapters = mutableListOf<MyArticleAdapter>()

    /** 状态筛选：全部 / 草稿 / 已发布（顺序与布局中的三个 Tab 一致） */
    private enum class ArticleFilter { ALL, DRAFT, PUBLISHED }

    private var filter = ArticleFilter.ALL
    private lateinit var filterTabs: List<TextView>

    /** 筛选后自动补页的轮数：避免网络异常或数据极少时无限连拉 */
    private var autoFillRounds = 0

    private var page = 1
    private var loading = false
    private var hasMore = true
    private var creating = false

    /** 上线/下线/删除操作进行中，防抖：忽略重复点击，避免服务端重复执行报错 */
    private var acting = false

    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_article_list)

        llEmpty = findViewById(R.id.ll_empty)
        sections = listOf(
            findViewById(R.id.rv_tab_all),
            findViewById(R.id.rv_tab_drafts),
            findViewById(R.id.rv_tab_published)
        )
        sections.forEachIndexed { index, rv ->
            val adapter = MyArticleAdapter()
            adapters.add(adapter)
            rv.layoutManager = LinearLayoutManager(this)
            rv.adapter = adapter
            rv.addOnScrollListener(prefetchListener)
        }

        findViewById<View>(R.id.iv_back).setOnClickListener { finish() }
        findViewById<View>(R.id.ll_create).setOnClickListener { createBlankArticle() }

        filterTabs = listOf(
            findViewById(R.id.tv_filter_all),
            findViewById(R.id.tv_filter_drafts),
            findViewById(R.id.tv_filter_published)
        )
        ArticleFilter.entries.forEachIndexed { index, item ->
            filterTabs[index].setOnClickListener { selectTab(item) }
        }
        applyTabTextStyles()
        val indicator = findViewById<View>(R.id.tab_indicator)
        indicator.post { moveIndicator(filter.ordinal.toFloat(), animate = false) }

        showTestNotice()

        loadArticles(true)
    }

    /** 提前一整页预取：滚到距末尾约一页就开始加载下一页（只对当前可见栏目生效） */
    private val prefetchListener = object : RecyclerView.OnScrollListener() {
        override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
            if (rv !== sections[filter.ordinal]) return
            if (dy <= 0 || loading || !hasMore) return
            val lm = rv.layoutManager as? LinearLayoutManager ?: return
            val visibleNow = adapters[filter.ordinal].visible
            if (lm.findLastVisibleItemPosition() >= visibleNow.size - PAGE_SIZE) {
                loadArticles(false)
            }
        }
    }

    // ===================== 状态筛选 =====================

    /** 点击 / 拖拽结算后的栏目切换：页面平移进场 + 淡入，指示条滑到目标 Tab */
    private fun selectTab(target: ArticleFilter, animate: Boolean = true) {
        val direction = when {
            target.ordinal > filter.ordinal -> 1f
            target.ordinal < filter.ordinal -> -1f
            else -> 0f
        }
        val prev = filter
        filter = target
        autoFillRounds = 0
        applyTabTextStyles()
        sections.forEachIndexed { i, section ->
            if (i == filter.ordinal) {
                section.visibility = View.VISIBLE
                if (animate && direction != 0f) {
                    section.translationX = direction * resources.displayMetrics.density * 120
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
        moveIndicator(filter.ordinal.toFloat(), animate)
        updateEmptyState()
        maybeFillMore()
    }

    // 拖拽切换状态：目标栏目索引 / 拖动方向 / 结算动画进行中 / 是否已向子视图发过 CANCEL
    private var dragTargetIndex = -1
    private var dragDirection = 0
    private var dragSettling = false
    private var dragCancelSent = false

    // 手势驱动的左右拖拽切换（全部 / 草稿 / 已发布），与个人主页 / 创作中心同一套机制
    private val tabSwipe by lazy {
        DragTabController(
            findViewById(android.R.id.content),
            object : DragTabController.Callbacks {
                override fun onDragStart(direction: Int): Boolean {
                    if (dragSettling) return false
                    val target = filter.ordinal - direction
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
                    val cur = sections[filter.ordinal]
                    val tgt = sections[dragTargetIndex]
                    // 前后两页实时跟手：当前页随手指移出，目标页同速补位
                    cur.translationX = dx
                    tgt.translationX = if (dx > 0) dx - screenWidth else dx + screenWidth
                    moveIndicator(
                        filter.ordinal - dragDirection * abs(dx) / screenWidth,
                        animate = false
                    )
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
        val cur = sections[filter.ordinal]
        val tgt = sections[dragTargetIndex]
        val w = resources.displayMetrics.widthPixels.toFloat()
        val duration = if (switchOver) 160L else 220L
        dragSettling = true
        moveIndicator(
            if (switchOver) dragTargetIndex.toFloat() else filter.ordinal.toFloat(),
            animate = true
        )
        if (switchOver) {
            cur.animate().translationX(direction * w).setDuration(duration)
                .setInterpolator(DecelerateInterpolator()).start()
            tgt.animate().translationX(0f).setDuration(duration)
                .setInterpolator(DecelerateInterpolator())
                .withEndAction {
                    cur.visibility = View.GONE
                    dragSettling = false
                    selectTab(ArticleFilter.entries[dragTargetIndex], animate = false)
                }.start()
        } else {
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
        val index = position.toInt().coerceIn(0, filterTabs.lastIndex)
        val next = (index + 1).coerceAtMost(filterTabs.lastIndex)
        val fraction = (position - index).coerceIn(0f, 1f)
        val from = filterTabs[index]
        val to = filterTabs[next]
        val x = from.x + (to.x - from.x) * fraction
        val width = from.width + (to.width - from.width) * fraction

        val indicator = findViewById<View>(R.id.tab_indicator)
        val lp = indicator.layoutParams
        val w = width.toInt().coerceAtLeast(1)
        if (lp.width != w) {
            lp.width = w
            indicator.layoutParams = lp
        }
        if (animate) {
            indicator.animate().translationX(x).setDuration(220).start()
        } else {
            indicator.animate().cancel()
            indicator.translationX = x
        }
    }

    private fun applyTabTextStyles() {
        filterTabs.forEachIndexed { index, tab ->
            val on = index == filter.ordinal
            tab.setTextColor(getColor(if (on) R.color.text_primary else R.color.text_secondary))
            tab.setTypeface(null, if (on) Typeface.BOLD else Typeface.NORMAL)
        }
    }

    /** 筛选 Tab 的数量角标（按已加载数据统计），随列表刷新同步更新 */
    private fun updateFilterCounts() {
        val draftCount = articles.count { it.status != "PUBLISHED" }
        val counts = intArrayOf(articles.size, draftCount, articles.size - draftCount)
        val labels = listOf(
            getString(R.string.article_filter_all),
            getString(R.string.article_filter_drafts),
            getString(R.string.article_filter_published)
        )
        filterTabs.forEachIndexed { index, tab ->
            val s = SpannableStringBuilder(labels[index])
            s.append(' ')
            val start = s.length
            s.append(counts[index].toString())
            s.setSpan(RelativeSizeSpan(0.8f), start, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            tab.text = s
        }
    }

    /** 按筛选条件刷新三个栏目的展示列表，并同步空状态与数量角标 */
    private fun rebuildVisible() {
        val lists = listOf(
            articles,
            articles.filter { it.status != "PUBLISHED" },
            articles.filter { it.status == "PUBLISHED" }
        )
        lists.forEachIndexed { i, data ->
            adapters[i].visible.clear()
            adapters[i].visible.addAll(data)
            adapters[i].notifyDataSetChanged()
        }
        updateFilterCounts()
        updateEmptyState()
        maybeFillMore()
    }

    private fun updateEmptyState() {
        val empty = adapters[filter.ordinal].visible.isEmpty()
        llEmpty.visibility = if (empty) View.VISIBLE else View.GONE
        sections[filter.ordinal].visibility = if (empty) View.GONE else View.VISIBLE
    }

    /**
     * 筛选会把已加载的条目变少，用户可能无法上拉触发分页：
     * 此时主动补下一页，直到撑满一屏或没有更多数据。
     */
    private fun maybeFillMore() {
        if (!hasMore || loading) return
        if (adapters[filter.ordinal].visible.size >= MIN_ITEMS_ON_SCREEN) return
        if (autoFillRounds >= MAX_AUTO_FILL_ROUNDS) return
        autoFillRounds++
        loadArticles(false)
    }

    /** 每次进入都提示：功能尚在测试，数据保存不作保证 */
    private fun showTestNotice() {
        AppDialog.Builder(this)
            .title(R.string.article_test_notice_title)
            .message(R.string.article_test_notice_message)
            .positive(R.string.article_test_notice_ok)
            .show()
    }

    /** 从编辑页返回后刷新（标题/状态可能已变），首次进页面不重复加载 */
    private var firstResume = true

    override fun onResume() {
        super.onResume()
        if (firstResume) {
            firstResume = false
            return
        }
        if (!loading) loadArticles(true)
    }

    // ===================== 列表加载 =====================

    private fun loadArticles(reset: Boolean) {
        if (loading) return
        val token = CookieManager.getToken(this)
        // authorOid 优先取登录时保存的 cookie-user-id（24 位 oid，网页端即用它过滤自己的文章）
        val authorOid = CookieManager.getCookieUserId(this)
            ?.takeIf { it.length == 24 && it.matches(Regex("[0-9a-f]{24}")) }
            ?: CookieManager.getStudentOid(this)
        if (token.isNullOrEmpty() || authorOid.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        loading = true
        if (reset) {
            page = 1
            hasMore = true
        }
        val pageToLoad = page
        thread {
            try {
                val url = "https://community-web.ccw.site/post/page?page=$pageToLoad&perPage=$PAGE_SIZE&sortField=updatedAt&sortType=DESC"
                val payload = JSONObject().apply {
                    put("page", "$pageToLoad")
                    put("perPage", "$PAGE_SIZE")
                    put("sortField", "updatedAt")
                    put("authorOid", authorOid)
                    put("sortType", "DESC")
                    put("statuses", JSONArray().apply {
                        put("DRAFT")
                        put("PUBLISHED")
                    })
                }
                val body = CommunityApi.signedPost(token, url, payload, "加载文章列表")
                val list = mutableListOf<MyArticle>()
                val data = body.optJSONArray("data")
                if (data != null) {
                    for (i in 0 until data.length()) {
                        val item = data.optJSONObject(i) ?: continue
                        val oid = item.optString("oid")
                        if (oid.isEmpty()) continue
                        list.add(
                            MyArticle(
                                oid = oid,
                                title = item.optString("title").takeIf { it.isNotEmpty() && it != "null" }
                                    ?: getString(R.string.article_no_title),
                                status = item.optString("status"),
                                updatedAt = item.optLong("updatedAt")
                            )
                        )
                    }
                }
                runOnUiThread {
                    loading = false
                    if (reset) articles.clear()
                    articles.addAll(list)
                    hasMore = list.size >= PAGE_SIZE
                    // 刷新时同样要推进页码，否则后续「加载更多」会重复拉第 1 页、列表出现重复条目
                    if (list.isNotEmpty()) page = pageToLoad + 1
                    autoFillRounds = 0
                    rebuildVisible()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    loading = false
                    toast(e.message ?: "加载失败")
                    updateEmptyState()
                }
            }
        }
    }

    private fun refresh() = loadArticles(true)

    // ===================== 操作 =====================

    private fun publishArticle(item: MyArticle) {
        actOnArticle(getString(R.string.article_publish)) {
            CommunityApi.signedPost(
                CookieManager.getToken(this)!!,
                "https://community-web.ccw.site/post/publish",
                JSONObject().apply { put("oid", item.oid) },
                "上线失败"
            )
        }
    }

    private fun recallArticle(item: MyArticle) {
        actOnArticle(getString(R.string.article_unpublish)) {
            CommunityApi.signedPost(
                CookieManager.getToken(this)!!,
                "https://community-web.ccw.site/post/recall",
                JSONObject().apply { put("oid", item.oid) },
                "下线失败"
            )
        }
    }

    private fun deleteArticle(item: MyArticle) {
        AppDialog.Builder(this)
            .title(R.string.article_delete_title)
            .message(getString(R.string.article_delete_message, item.title))
            .negative(R.string.cancel)
            .positive(R.string.article_delete) {
                actOnArticle(getString(R.string.article_delete)) {
                    CommunityApi.signedPost(
                        CookieManager.getToken(this)!!,
                        "https://community-web.ccw.site/post/delete",
                        JSONObject().apply { put("oid", item.oid) },
                        "删除失败"
                    )
                }
            }
            .show()
    }

    /** 写操作公共流程：后台线程执行 → 成功刷新列表，失败提示；执行期间忽略再次点击 */
    private fun actOnArticle(step: String, action: () -> Unit) {
        if (acting) return
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        acting = true
        thread {
            try {
                action()
                runOnUiThread { refresh() }
            } catch (e: Exception) {
                runOnUiThread { toast(e.message ?: "${step}失败") }
            } finally {
                runOnUiThread { acting = false }
            }
        }
    }

    private fun createBlankArticle() {
        if (creating) return
        val token = CookieManager.getToken(this)
        if (token.isNullOrEmpty()) {
            toast(getString(R.string.article_login_expired))
            return
        }
        creating = true
        thread {
            try {
                val body = CommunityApi.signedPost(
                    token,
                    "https://community-web.ccw.site/post/create",
                    JSONObject().apply {
                        put("title", "未命名")
                        put("tags", JSONArray().apply { put("自由讨论") })
                        put("draftContent", blankDraftContent())
                    },
                    "创建文章失败"
                )
                val oid = body.optString("oid")
                runOnUiThread {
                    creating = false
                    if (oid.isNotEmpty()) {
                        openEditor(oid)
                    } else {
                        toast("创建文章失败：响应缺少 oid")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    creating = false
                    toast(e.message ?: "创建文章失败")
                }
            }
        }
    }

    private fun blankDraftContent(): JSONObject = JSONObject().apply {
        put("blocks", JSONArray().apply {
            put(JSONObject().apply {
                put("key", "ccw")
                put("text", "")
                put("type", "unstyled")
                put("depth", 0)
                put("inlineStyleRanges", JSONArray())
                put("entityRanges", JSONArray())
                put("data", JSONObject())
            })
        })
        put("entityMap", JSONObject())
    }

    private fun openEditor(oid: String) {
        val intent = Intent(this, ArticleEditActivity::class.java)
        intent.putExtra(ArticleEditActivity.EXTRA_OID, oid)
        startActivity(intent)
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    /** 圆角纯色底：状态胶囊、文档角标、主操作按钮共用（颜色运行时取主题色，随配色切换） */
    private fun pillBg(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * resources.displayMetrics.density
        }

    // ===================== 列表适配器 =====================

    private inner class MyArticleAdapter : RecyclerView.Adapter<MyArticleViewHolder>() {
        /** 本栏目的展示条目（articles 按筛选后的子集），三个栏目各自一份 */
        val visible = mutableListOf<MyArticle>()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MyArticleViewHolder =
            MyArticleViewHolder(layoutInflater.inflate(R.layout.item_my_article, parent, false))

        override fun getItemCount(): Int = visible.size

        override fun onBindViewHolder(holder: MyArticleViewHolder, position: Int) {
            val item = visible[position]
            holder.tvTitle.text = item.title
            val accent = ThemeManager.accentColor(this@ArticleListActivity)
            val softAccent = Color.argb(0x1A, Color.red(accent), Color.green(accent), Color.blue(accent))
            val published = item.status == "PUBLISHED"

            // 状态胶囊：已发布用强调色淡底 + 强调色字，草稿用次级表面色 + 次级字
            holder.tvStatus.text = getString(
                if (published) R.string.article_published else R.string.article_draft
            )
            holder.tvStatus.setTextColor(if (published) accent else getColor(R.color.text_secondary))
            holder.tvStatus.background = pillBg(if (published) softAccent else getColor(R.color.surface_raised), 11)

            // 主操作：草稿 →「上线」强调色 12% 淡底胶囊；已发布 →「下线」次级灰无底色。
            // 每行只有一个视觉重的操作
            holder.btnPublishToggle.text = getString(
                if (published) R.string.article_unpublish else R.string.article_publish
            )
            if (published) {
                holder.btnPublishToggle.background = null
                holder.btnPublishToggle.setTextColor(getColor(R.color.text_secondary))
                holder.btnPublishToggle.setTypeface(null, Typeface.NORMAL)
            } else {
                holder.btnPublishToggle.background = pillBg(softAccent, 15)
                holder.btnPublishToggle.setTextColor(accent)
                holder.btnPublishToggle.setTypeface(null, Typeface.BOLD)
            }

            holder.tvTime.text = getString(R.string.article_updated_at, timeFormat.format(Date(item.updatedAt)))
            holder.itemView.setOnClickListener { openEditor(item.oid) }
            holder.btnPublishToggle.setOnClickListener {
                if (published) recallArticle(item) else publishArticle(item)
            }
            holder.btnDelete.setOnClickListener { deleteArticle(item) }
        }
    }

    private class MyArticleViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val tvTitle: TextView = view.findViewById(R.id.tv_title)
        val tvStatus: TextView = view.findViewById(R.id.tv_status)
        val tvTime: TextView = view.findViewById(R.id.tv_time)
        val btnPublishToggle: TextView = view.findViewById(R.id.btn_publish_toggle)
        val btnDelete: TextView = view.findViewById(R.id.btn_delete)
    }
}
