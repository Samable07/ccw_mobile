package com.samable.ccw_mobile.ui.feed

import android.app.Activity
import android.content.Intent
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.text.Spannable
import android.text.SpannableString
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.cardview.widget.CardView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.drawable.DrawableCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.RequestManager
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.FeedCreationContent
import com.samable.ccw_mobile.model.FeedGroup
import com.samable.ccw_mobile.model.FeedOwnerInfo
import com.samable.ccw_mobile.model.FeedPostContent
import com.samable.ccw_mobile.model.FeedStudentBaseInfo
import com.samable.ccw_mobile.model.KcCreation
import com.samable.ccw_mobile.model.KcPost
import com.samable.ccw_mobile.model.KcUser
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.FollowManager
import com.samable.ccw_mobile.utils.KukeChatApi
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.ThemePlaceholder
import java.util.Calendar

/**
 * 动态列表适配器：Twitter / X 行式列表，时间线由两部分合并而成：
 * - CCW 官方动态（`spread_feed/aggregated/list`，作品 / 文章 / 点赞 / 关注 / 精选）；
 * - KukeChat 动态（`chat-api.kuke.ink/api/v1/posts/feed`，正文 / 图片 / 转发 / 关联作品）。
 * 两者按时间倒序穿插，同一天内插「今天 / 昨天 / 9月3日 周三」分隔。
 *
 * CCW 卡片形态（对应脚本 renderFeedCard 的各分支）：
 * - 作品更新 / 新作品：协作作品叠放最多 3 位参与者头像，文案区分「我发布的」与「我参与的作品」，
 *   封面角标显示版本号 V2、协作标记；作品更新带「更新内容」小标题，同日多版本提示「同日多次更新」；
 * - 精选：「参与的作品被评为精选」，受「隐藏精选图标」设置约束；
 * - 文章：封面 + 标题 + #标签（最多 4 个）+ 精选文章角标；
 * - 点赞 / 分享：单条渲染成紧凑引用卡，多条渲染成封面墙（最多展开 8 条）；
 * - 关注：被关注的人渲染成带头像、作品/粉丝、关注按钮的人行（最多展开 8 位）。
 *
 * KukeChat 卡片：头像 + 昵称 + 「KukeChat」标签 + 动作/时间 + 正文 + 话题 +
 * 图片（1 张通栏、2 张两列、3-4 张 2x2，超出显示 +N）+ 转发引用 + 关联 CCW 作品 +
 * 点赞（可点）/ 评论（点开底部评论面板）。
 *
 * 聚合与分组：
 * - 同一天、同一类型、同一操作者的「点赞 / 分享 / 关注」合并成一行（key = 日期|类型|操作者）；
 * - KukeChat 每条独立成行。
 *
 * 列表状态：首屏骨架 [setSkeleton]、底部状态行 [setFooter]、追加分页 [addData] 局部插入、
 * 未登录 KukeChat 时的顶部登录卡 [setKcLoginPrompt]。
 */
class FeedAdapter(
    private val onAvatarClick: (String) -> Unit,
    private val onCardClick: (String, String) -> Unit,
    private val onArticleClick: (String) -> Unit,
    private val onKcAuthorClick: (String) -> Unit = {},
    private val onKcImageClick: (String) -> Unit = {},
    private val onKcComments: (KcPost) -> Unit = {},
    private val onKcCreationClick: (String) -> Unit = {},
    private val onKcLogin: () -> Unit = {},
    private val onKcRepost: ((KcPost) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** 动态页二级筛选，分类口径与网页端 FEED_FILTERS 一致（KUKECHAT 只筛 KukeChat） */
    enum class Filter(val label: String) {
        ALL("全部"),
        WORKS("作品"),
        POSTS("文章"),
        LIKES("赞与分享"),
        FOLLOWS("关注"),
        KUKECHAT("KukeChat");

        fun matches(type: String?): Boolean = when (this) {
            ALL -> true
            WORKS -> type in FeedAdapter.WORKS_TYPES
            POSTS -> type == "POST_PUBLISHED"
            LIKES -> type in FeedAdapter.LIKE_TYPES
            FOLLOWS -> type == "FOLLOWING" || type == "USER_RECOMMEND"
            KUKECHAT -> type == "KC_POST"
        }
    }

    companion object {
        private const val TYPE_DAY = 0
        private const val TYPE_POST = 1
        private const val TYPE_FOOTER = 2
        private const val TYPE_SKELETON = 3
        private const val TYPE_KC = 4
        private const val TYPE_KC_LOGIN = 5

        /** 首屏骨架行数 */
        private const val SKELETON_COUNT = 5

        /** 点赞封面墙 / 关注人行一次最多展开的条数，其余折叠成「还有 N 个」 */
        private const val EXPAND_LIMIT = 8

        /** 协作作品最多叠放的头像数量 */
        private const val MAX_STACKED_AVATARS = 3

        /** 顶部类型标签的淡色底透明度（约 14%） */
        private const val CHIP_TINT_ALPHA = 0x24

        private val WORKS_TYPES = setOf(
            "CREATION_ITERATED", "CREATION_PUBLISHED", "CREATION_RATED_AS_EXCELLENT",
            "CREATION_RATED_AS_POTENTIAL", "RECOMMEND_POTENTIAL"
        )
        private val LIKE_TYPES = setOf(
            "CREATION_LIKED", "POST_LIKED", "CREATION_SHARE",
            "ASSET_MARKET_LIKED", "ASSET_MARKET_SHARE"
        )
        private val AGGREGATABLE = setOf(
            "CREATION_LIKED", "POST_LIKED", "CREATION_SHARE", "FOLLOWING"
        )
    }

    /** 底部状态行 */
    enum class FooterState { NONE, LOADING, NO_MORE, ERROR }

    private sealed class Row {
        class Day(val label: String) : Row()
        class Card(val key: String, val groups: MutableList<FeedGroup>) : Row()
        class Kc(val post: KcPost) : Row()
        object KcLogin : Row()
    }

    private class Entry(val time: Long, val group: FeedGroup?, val post: KcPost?)

    /** CCW 动态（顺序可能被打乱，重建时统一按时间倒序） */
    private var groups: List<FeedGroup> = emptyList()

    /** KukeChat 动态 */
    private var kcPosts: List<KcPost> = emptyList()

    private var filter: Filter = Filter.ALL
    private var rows: List<Row> = emptyList()

    /** 已展开的合并行（key 与 [Row.Card.key] 一致） */
    private val expanded = HashSet<String>()

    private var footer: FooterState = FooterState.NONE
    private var skeleton = false

    /** 未登录 KukeChat 时在列表顶部插一张登录卡 */
    private var kcLoginPrompt = false

    var onFooterRetry: (() -> Unit)? = null

    /** 点赞（乐观更新已由适配器完成，外部负责发请求并回写结果） */
    var onKcLike: ((KcPost) -> Unit)? = null

    // ===================== 通知安全网 =====================

    /**
     * 挂载中的 RecyclerView。列表刷新 / 点赞回写都可能落在「RecyclerView 正在计算布局」
     * 的那一帧里，此时调用 notifyItemXxx 会抛 IllegalStateException 直接闪退。
     */
    private var hostRecycler: RecyclerView? = null

    /** 批量更新计数：>0 时所有 notify 只记脏，最后统一刷一次 */
    private var batchDepth = 0
    private var batchDirty = false

    fun attachRecyclerView(rv: RecyclerView) {
        hostRecycler = rv
    }

    fun detachRecyclerView(rv: RecyclerView) {
        if (hostRecycler === rv) hostRecycler = null
    }

    /** 一次数据变动里可能要改好几处（刷新 CCW、刷新 KukeChat、插登录卡、改底部行），合并成一次刷新避免状态错位 */
    fun beginBatch() {
        batchDepth++
    }

    fun endBatch() {
        if (batchDepth > 0) batchDepth--
        if (batchDepth > 0 || !batchDirty) return
        batchDirty = false
        val rv = hostRecycler
        if (rv != null && rv.isComputingLayout) rv.post { notifyDataSetChanged() } else notifyDataSetChanged()
    }

    private fun notifySafe(action: () -> Unit) {
        if (batchDepth > 0) {
            batchDirty = true
            return
        }
        val rv = hostRecycler
        if (rv != null && rv.isComputingLayout) {
            // 布局中不能增删行：推迟到下一帧整表刷新，位置一定对得上
            rv.post { notifyDataSetChanged() }
        } else {
            action()
        }
    }

    // ===================== 图片加载 =====================

    /**
     * Glide 入口：页面已销毁时退回 Application。
     * 直接 Glide.with(activity) 在 Activity 销毁后调用会抛
     * "You cannot start a load for a destroyed activity"，列表延迟 bind 时必崩。
     */
    private fun glide(view: View): RequestManager {
        val ctx = view.context
        val activity = findActivity(ctx)
        return if (activity != null && activity.isDestroyed) {
            Glide.with(ctx.applicationContext)
        } else {
            Glide.with(ctx)
        }
    }

    private fun findActivity(ctx: Context): Activity? {
        var current: Context? = ctx
        while (current != null) {
            if (current is Activity) return current
            current = (current as? ContextWrapper)?.baseContext
        }
        return null
    }

    /**
     * 按目标尺寸解码。首次 bind 时视图还没 measure，Glide 会按原图解码，
     * 刷几条大图就能把内存打爆（表现为「刷着刷着突然退出」）。
     */
    private fun loadInto(
        view: ImageView,
        url: String?,
        widthPx: Int,
        heightPx: Int,
        placeholder: Drawable? = null,
        circle: Boolean = false
    ) {
        var request = glide(view)
            .load(url)
            .override(widthPx.coerceAtLeast(1), heightPx.coerceAtLeast(1))
        if (placeholder != null) request = request.placeholder(placeholder)
        if (circle) request = request.circleCrop()
        request.into(view)
    }

    // ===================== 数据入口 =====================

    /** 刷新 CCW 部分（不动已加载的 KukeChat 部分） */
    fun submitCcw(newGroups: List<FeedGroup>) {
        groups = newGroups
        expanded.clear()
        skeleton = false
        rows = buildRows()
        notifySafe { notifyDataSetChanged() }
    }

    /** 刷新 KukeChat 部分（不动已加载的 CCW 部分） */
    fun submitKc(newKc: List<KcPost>) {
        kcPosts = newKc
        skeleton = false
        rows = buildRows()
        notifySafe { notifyDataSetChanged() }
    }

    fun kcPost(id: Long): KcPost? = kcPosts.firstOrNull { it.id == id }

    /** 追加一页：能局部插入就不整表重绑，滚动位置与展开态都不受影响 */
    fun addData(newGroups: List<FeedGroup> = emptyList(), newKc: List<KcPost> = emptyList()) {
        if (newGroups.isEmpty() && newKc.isEmpty()) return
        val old = rows
        val wasSkeleton = skeleton
        skeleton = false
        groups = mergeGroups(groups, newGroups)
        kcPosts = mergeKc(kcPosts, newKc)
        val next = buildRows()
        rows = next

        if (wasSkeleton || !hasSamePrefix(old, next)) {
            notifySafe { notifyDataSetChanged() }
            return
        }
        notifySafe {
            // 行数先变再发通知容易错位：这里按「旧行数」逐条比较，位置全部用旧索引
            old.forEachIndexed { index, row ->
                val after = next[index]
                if (row is Row.Card && after is Row.Card && row.groups.size != after.groups.size) {
                    notifyItemChanged(index)
                }
            }
            val added = next.size - old.size
            if (added > 0) notifyItemRangeInserted(old.size, added)
        }
    }

    /** 同一个 groupId 可能跨页重复出现（协作作品会不断并入新成员），按 groupId 去重合并 */
    private fun mergeGroups(old: List<FeedGroup>, added: List<FeedGroup>): List<FeedGroup> {
        if (added.isEmpty()) return old
        if (old.isEmpty()) return added
        val index = HashMap<String, Int>(old.size)
        old.forEachIndexed { i, g -> g.groupId?.let { index[it] = i } }
        val out = old.toMutableList()
        added.forEach { g ->
            val at = g.groupId?.let { index[it] }
            if (at == null) {
                out.add(g)
                g.groupId?.let { index[it] = out.size - 1 }
            } else {
                val exist = out[at]
                val sources = ((exist.sources ?: emptyList()) + (g.sources ?: emptyList()))
                    .distinctBy { it.feedId ?: it.ownerInfo?.oid }
                val releaseIds = ((exist.releaseIds ?: emptyList()) + (g.releaseIds ?: emptyList())).distinct()
                out[at] = exist.copy(sources = sources, releaseIds = releaseIds)
            }
        }
        return out
    }

    /** KukeChat 帖子按 id 去重（翻页时 pinned 帖可能重复出现） */
    private fun mergeKc(old: List<KcPost>, added: List<KcPost>): List<KcPost> {
        if (added.isEmpty()) return old
        if (old.isEmpty()) return added
        val seen = old.mapTo(HashSet()) { it.id }
        val out = old.toMutableList()
        added.forEach { if (seen.add(it.id)) out.add(it) }
        return out
    }

    fun clearData() {
        groups = emptyList()
        kcPosts = emptyList()
        expanded.clear()
        skeleton = false
        rows = emptyList()
        notifySafe { notifyDataSetChanged() }
    }

    /** 切换筛选：分类在客户端完成（与网页端一致），只重建行 */
    fun setFilter(value: Filter) {
        if (filter == value) return
        filter = value
        expanded.clear()
        rows = buildRows()
        notifySafe { notifyDataSetChanged() }
    }

    fun setSkeleton(visible: Boolean) {
        if (skeleton == visible) return
        skeleton = visible
        notifySafe { notifyDataSetChanged() }
    }

    fun setKcLoginPrompt(show: Boolean) {
        if (kcLoginPrompt == show) return
        kcLoginPrompt = show
        rows = buildRows()
        notifySafe { notifyDataSetChanged() }
    }

    /** 纯数据行数量（不含日期行 / 底部行 / 登录提示），用于判断「整页是否为空」 */
    val dataCount: Int get() = rows.count { it is Row.Card || it is Row.Kc }

    /** 某个筛选下已加载的条数，用于筛选胶囊上的计数 */
    fun countOf(value: Filter): Int {
        val ccw = groups.count { it.feed != null && value.matches(it.feed?.type) }
        val kc = if (value == Filter.ALL || value == Filter.KUKECHAT) kcPosts.size else 0
        return ccw + kc
    }

    /** 点赞 / 评论数变化后，原地更新对应行 */
    fun updateKcPost(post: KcPost) {
        val index = kcPosts.indexOfFirst { it.id == post.id }
        if (index < 0) return
        kcPosts = kcPosts.toMutableList().also { it[index] = post }
        val rowIndex = rows.indexOfFirst { it is Row.Kc && it.post.id == post.id }
        if (rowIndex < 0) return
        // rows 里存的是上一次 buildRows 的快照对象，只改 kcPosts 是不够的：
        // onBindViewHolder 绑的是 rows[position] 里的旧 KcPost，爱心和数字会一直是旧值，
        // 看起来就是「点了没反应」（服务端其实已经改成功）。
        rows = rows.toMutableList().also { it[rowIndex] = Row.Kc(post) }
        notifySafe {
            // 点赞回写可能紧跟在滚动 / 布局中，落地前再确认这一行还是那条帖子
            if (rowIndex < rows.size && rows[rowIndex] is Row.Kc) notifyItemChanged(rowIndex)
        }
    }

    /**
     * 底部状态行。行数变化时用「变更后的 itemCount」定位最后一行，
     * 避免与前面的 addData / submitXxx 通知混在一起时错位。
     */
    fun setFooter(state: FooterState) {
        if (footer == state) return
        val had = footer != FooterState.NONE
        footer = state
        if (skeleton) return
        val has = state != FooterState.NONE
        if (had == has) {
            // 加载中 / 没有更多 / 加载失败之间切换：行数不变，只重绑那一行
            if (has) notifySafe { notifyItemChanged(rows.size) }
            return
        }
        notifySafe {
            if (has) notifyItemInserted(rows.size) else notifyItemRemoved(rows.size)
        }
    }

    private fun hasSamePrefix(old: List<Row>, next: List<Row>): Boolean {
        if (next.size < old.size) return false
        old.forEachIndexed { index, row ->
            val same = when (val target = next[index]) {
                is Row.Day -> row is Row.Day && row.label == target.label
                is Row.Card -> row is Row.Card && row.key == target.key
                is Row.Kc -> row is Row.Kc && row.post.id == target.post.id
                is Row.KcLogin -> row is Row.KcLogin
            }
            if (!same) return false
        }
        return true
    }

    // ===================== 行构建 =====================

    private fun buildRows(): List<Row> {
        val out = ArrayList<Row>()
        if (kcLoginPrompt && (filter == Filter.ALL || filter == Filter.KUKECHAT)) {
            out.add(Row.KcLogin)
        }

        val entries = ArrayList<Entry>()
        groups.forEach { group ->
            val feed = group.feed ?: return@forEach
            if (!filter.matches(feed.type)) return@forEach
            entries.add(Entry(feed.feedTime, group, null))
        }
        if (filter == Filter.ALL || filter == Filter.KUKECHAT) {
            kcPosts.forEach { post ->
                entries.add(Entry(KukeChatApi.parseTime(post.createdAt), null, post))
            }
        }
        entries.sortByDescending { it.time }

        var currentDay: String? = null
        var buckets = HashMap<String, Row.Card>()

        entries.forEach { entry ->
            val time = entry.time
            val dayKey = dayKeyOf(time)
            if (dayKey != currentDay) {
                currentDay = dayKey
                buckets = HashMap()
                val label = dayLabel(time)
                if (label.isNotEmpty()) out.add(Row.Day(label))
            }

            val post = entry.post
            if (post != null) {
                out.add(Row.Kc(post))
                return@forEach
            }

            val group = entry.group ?: return@forEach
            val feed = group.feed ?: return@forEach
            val type = feed.type
            if (type != null && type in AGGREGATABLE) {
                val owner = feed.ownerId ?: feed.ownerInfo?.oid.orEmpty()
                val key = "$dayKey|$type|$owner"
                val exist = buckets[key]
                if (exist == null) {
                    val row = Row.Card(key, mutableListOf(group))
                    buckets[key] = row
                    out.add(row)
                } else {
                    exist.groups.add(group)
                }
            } else {
                out.add(Row.Card(group.groupId ?: "$dayKey-${out.size}", mutableListOf(group)))
            }
        }
        return out
    }

    private fun dayKeyOf(timestamp: Long): String {
        if (timestamp <= 0) return "unknown"
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        return "%04d%02d%02d".format(
            cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)
        )
    }

    private fun dayLabel(timestamp: Long): String {
        if (timestamp <= 0) return "更早"
        val days = Math.round((dayStart(System.currentTimeMillis()) - dayStart(timestamp)) / 86_400_000.0).toInt()
        if (days <= 0) return "今天"
        if (days == 1) return "昨天"
        val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
        val week = "日一二三四五六"[cal.get(Calendar.DAY_OF_WEEK) - 1]
        val sameYear = cal.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR)
        val prefix = if (sameYear) "" else "${cal.get(Calendar.YEAR)}年"
        return "$prefix${cal.get(Calendar.MONTH) + 1}月${cal.get(Calendar.DAY_OF_MONTH)}日 周$week"
    }

    private fun dayStart(timestamp: Long): Long = Calendar.getInstance().apply {
        timeInMillis = timestamp
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    // ===================== RecyclerView =====================

    override fun getItemCount(): Int =
        if (skeleton) SKELETON_COUNT else rows.size + if (footer == FooterState.NONE) 0 else 1

    override fun getItemViewType(position: Int): Int = when {
        skeleton -> TYPE_SKELETON
        position >= rows.size -> TYPE_FOOTER
        rows[position] is Row.Day -> TYPE_DAY
        rows[position] is Row.Kc -> TYPE_KC
        rows[position] is Row.KcLogin -> TYPE_KC_LOGIN
        else -> TYPE_POST
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_DAY -> DayHolder(inflater.inflate(R.layout.item_feed_day, parent, false))
            TYPE_FOOTER -> FooterHolder(inflater.inflate(R.layout.item_feed_footer, parent, false))
            TYPE_SKELETON -> SkeletonHolder(inflater.inflate(R.layout.item_feed_skeleton, parent, false))
            TYPE_KC -> KcHolder(inflater.inflate(R.layout.item_kc_post, parent, false))
            TYPE_KC_LOGIN -> KcLoginHolder(inflater.inflate(R.layout.item_kc_login, parent, false))
            else -> PostHolder(inflater.inflate(R.layout.item_feed, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is SkeletonHolder) {
            holder.pulse()
            return
        }
        if (position >= rows.size) {
            (holder as FooterHolder).bind(footer)
            return
        }
        when (val row = rows[position]) {
            is Row.Day -> (holder as DayHolder).bind(row.label)
            is Row.Card -> (holder as PostHolder).bind(row)
            is Row.Kc -> (holder as KcHolder).bind(row.post)
            is Row.KcLogin -> Unit
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        super.onViewRecycled(holder)
        (holder as? SkeletonHolder)?.stop()
    }

    private class SkeletonHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val animator = ObjectAnimator.ofFloat(view, View.ALPHA, 0.45f, 1f).apply {
            duration = 900L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
        }

        fun pulse() {
            if (!animator.isStarted) animator.start()
        }

        fun stop() {
            animator.cancel()
            itemView.alpha = 1f
        }
    }

    private class DayHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val label: TextView = view.findViewById(R.id.tv_feed_day)
        fun bind(text: String) {
            label.text = text
        }
    }

    private inner class FooterHolder(view: View) : RecyclerView.ViewHolder(view) {
        private val progress: ProgressBar = view.findViewById(R.id.pb_feed_footer)
        private val label: TextView = view.findViewById(R.id.tv_feed_footer)

        fun bind(state: FooterState) {
            progress.visibility = if (state == FooterState.LOADING) View.VISIBLE else View.GONE
            label.text = when (state) {
                FooterState.LOADING -> "加载中…"
                FooterState.NO_MORE -> "没有更多了"
                FooterState.ERROR -> "加载失败，点击重试"
                FooterState.NONE -> ""
            }
            itemView.setOnClickListener { if (footer == FooterState.ERROR) onFooterRetry?.invoke() }
        }
    }

    private inner class KcLoginHolder(view: View) : RecyclerView.ViewHolder(view) {
        init {
            view.findViewById<View>(R.id.btn_kc_login).setOnClickListener { onKcLogin() }
        }
    }

    // ===================== KukeChat 单条 =====================

    private inner class KcHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val avatar: ImageView = itemView.findViewById(R.id.iv_kc_avatar)
        private val name: TextView = itemView.findViewById(R.id.tv_kc_name)
        private val handle: TextView = itemView.findViewById(R.id.tv_kc_handle)
        private val sub: TextView = itemView.findViewById(R.id.tv_kc_sub)
        private val content: TextView = itemView.findViewById(R.id.tv_kc_content)
        private val images: LinearLayout = itemView.findViewById(R.id.ll_kc_images)
        private val repostBox: LinearLayout = itemView.findViewById(R.id.ll_kc_repost)
        private val creations: LinearLayout = itemView.findViewById(R.id.ll_kc_creations)
        private val likeBtn: TextView = itemView.findViewById(R.id.btn_kc_like)
        private val commentBtn: TextView = itemView.findViewById(R.id.btn_kc_comment)
        private val repostBtn: TextView = itemView.findViewById(R.id.btn_kc_repost)
        private val shareBtn: TextView = itemView.findViewById(R.id.btn_kc_share)

        private val density = itemView.resources.displayMetrics.density
        private val gap = dp(4)
        private val topicColor by lazy { ContextCompat.getColor(itemView.context, R.color.feed_accent) }
        private val hashtag = java.util.regex.Pattern.compile("#[\\p{L}\\p{N}_]+")
        private val imageRows = ArrayList<LinearLayout>()
        private val imageCells = ArrayList<View>()
        private val creationViews = ArrayList<View>()
        private var repostView: View? = null

        fun bind(post: KcPost) {
            val author = post.author
            loadInto(
                avatar,
                author?.displayAvatar,
                dp(40),
                dp(40),
                ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder),
                circle = true
            )

            name.text = author?.displayName ?: "KukeChat 用户"
            itemView.findViewById<ImageView>(R.id.iv_kc_verified).visibility =
                if (author?.verified == true) View.VISIBLE else View.GONE
            bindHandle(author)

            // 副标题：「发布了动态 · 6分钟前」
            val time = formatRelativeTime(KukeChatApi.parseTime(post.createdAt))
            val action = when {
                post.isRepost -> "转发了动态"
                post.isFriendsOnly -> "仅好友可见"
                else -> "发布了动态"
            }
            sub.text = if (time.isEmpty()) action else "$action · $time"

            val text = post.content?.trim().orEmpty()
            if (text.isEmpty()) {
                content.visibility = View.GONE
            } else {
                content.visibility = View.VISIBLE
                content.text = colorizeHashtags(text)
            }

            bindKcImages(post.imageUrls.orEmpty())
            bindRepost(post)
            bindCreations(post.ccwCreations.orEmpty())

            bindLike(post)
            commentBtn.text = if (post.commentCount > 0) formatCount(post.commentCount) else ""
            applyTint(commentBtn, R.drawable.ic_comment, R.color.feed_text_muted)
            commentBtn.setTextColor(ContextCompat.getColor(itemView.context, R.color.feed_text_muted))
            commentBtn.setOnClickListener { onKcComments(post) }

            applyTint(repostBtn, R.drawable.ic_repost, R.color.feed_text_muted)
            repostBtn.setTextColor(ContextCompat.getColor(itemView.context, R.color.feed_text_muted))
            repostBtn.setOnClickListener { onKcRepost?.invoke(post) }

            applyTint(shareBtn, R.drawable.ic_share_outline, R.color.feed_text_muted)
            shareBtn.setTextColor(ContextCompat.getColor(itemView.context, R.color.feed_text_muted))
            shareBtn.setOnClickListener { sharePost(post) }

            val ccwOid = author?.ccwStudentOid?.takeIf { it.isNotBlank() }
            avatar.setOnClickListener { ccwOid?.let(onAvatarClick) }
            itemView.setOnClickListener { onKcComments(post) }
        }

        /** 分享：把作者与正文拼成一段文字丢给系统分享面板 */
        private fun sharePost(post: KcPost) {
            val body = post.content?.trim().orEmpty()
            val text = buildString {
                if (body.isNotEmpty()) append(body).append("\n\n")
                append("—— 来自 KukeChat（").append(post.author?.displayName ?: "CCW 社区").append("）")
            }
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
            }
            try {
                itemView.context.startActivity(Intent.createChooser(intent, "分享动态"))
            } catch (_: Exception) {
                // 没有可用的分享目标时静默失败，不影响列表
            }
        }

        /**
         * 昵称右侧的 @handle（推特版式）：用 CCW 昵称（ccw_name）；
         * 没绑定 CCW 的退回 KukeChat 用户名，两者都没有就不显示。
         */
        private fun bindHandle(author: KcUser?) {
            val picked = author?.ccwName?.trim()?.takeIf { it.isNotEmpty() }
                ?: author?.username?.trim()?.takeIf { it.isNotEmpty() }
            handle.text = picked?.let { "@$it" }.orEmpty()
            handle.visibility = if (picked == null) View.GONE else View.VISIBLE
            // 没有 handle 时把昵称的宽度上限放宽，长昵称不被无谓截断
            name.maxWidth = dp(if (picked == null) 220 else 148)
        }

        /** 正文里的 #话题 使用 Twitter 链接蓝 */
        private fun colorizeHashtags(text: String): CharSequence {
            val spannable = SpannableString(text)
            val matcher = hashtag.matcher(text)
            while (matcher.find()) {
                spannable.setSpan(
                    ForegroundColorSpan(topicColor),
                    matcher.start(),
                    matcher.end(),
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            return spannable
        }

        /** 图片区域可用宽度：优先用实测宽度，还没测量时按「屏宽 - 两侧内边距 - 头像列」估算 */
        private fun mediaWidth(): Int {
            val measured = images.width
            if (measured > 0) return measured
            val screen = itemView.resources.displayMetrics.widthPixels
            // 卡片左右各 16dp + 头像 40dp + 头像与内容间距 12dp
            return (screen - dp(16 + 40 + 12 + 16)).coerceAtLeast(dp(120))
        }

        private fun bindKcImages(urls: List<String>) {
            // 复用前把上一批格子逐个从父容器上摘掉，再做清理：
            // removeAllViews() 只摘 images 的直接子 View，而 2x2/3 张版式里格子是挂在
            // 行容器里的，行被摘走后格子仍然指着旧的行容器，直接 addView 到 images
            // 就会抛 IllegalStateException: The specified child already has a parent。
            imageCells.forEach { cell ->
                val iv = cell.findViewById<ImageView>(R.id.iv_kc_image)
                if (iv != null) glide(iv).clear(iv)
                (cell.parent as? ViewGroup)?.removeView(cell)
            }
            images.removeAllViews()
            if (urls.isEmpty()) {
                images.visibility = View.GONE
                return
            }
            images.visibility = View.VISIBLE
            val shown = urls.take(4)
            val more = if (urls.size > 4) "+${urls.size - 4}" else null
            val fullWidth = mediaWidth()
            val halfWidth = ((fullWidth - gap) / 2).coerceAtLeast(1)

            if (shown.size == 1) {
                val cell = imageCell(0)
                bindImageCell(cell, shown[0], null, fullWidth, dp(200))
                images.addView(
                    cell,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(200))
                )
                return
            }

            // 3 张：第一张通栏，下面两张并排（比 2x2 留个空格子好看）
            if (shown.size == 3) {
                val big = imageCell(0)
                bindImageCell(big, shown[0], null, fullWidth, dp(160))
                images.addView(
                    big,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(160))
                )
                val second = imageRow(0)
                second.removeAllViews()
                for (i in 1..2) {
                    val cell = imageCell(i)
                    bindImageCell(cell, shown[i], if (i == 2) more else null, halfWidth, dp(112))
                    val lp = LinearLayout.LayoutParams(0, dp(112), 1f)
                    lp.marginEnd = if (i == 1) gap else 0
                    second.addView(cell, lp)
                }
                images.addView(
                    second,
                    LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = gap }
                )
                return
            }

            val cellHeight = if (shown.size == 2) 150 else 118
            shown.chunked(2).forEachIndexed { rowIndex, chunk ->
                val rowView = imageRow(rowIndex)
                rowView.removeAllViews()
                chunk.forEachIndexed { i, url ->
                    val cell = imageCell(rowIndex * 2 + i)
                    val isLast = rowIndex * 2 + i == shown.lastIndex
                    bindImageCell(cell, url, if (isLast) more else null, halfWidth, dp(cellHeight))
                    val lp = LinearLayout.LayoutParams(0, dp(cellHeight), 1f)
                    lp.marginEnd = if (i == 0) gap else 0
                    rowView.addView(cell, lp)
                }
                images.addView(rowView)
            }
        }

        private fun bindRepost(post: KcPost) {
            val ref = post.repostOf
            repostBox.removeAllViews()
            if (ref == null) {
                repostBox.visibility = View.GONE
                return
            }
            repostBox.visibility = View.VISIBLE
            val view = repostView ?: LayoutInflater.from(itemView.context)
                .inflate(R.layout.item_kc_repost, repostBox, false)
                .also { repostView = it }
            repostBox.addView(view)

            val avatarView: ImageView = view.findViewById(R.id.iv_kc_repost_avatar)
            val nameView: TextView = view.findViewById(R.id.tv_kc_repost_name)
            val handleView: TextView = view.findViewById(R.id.tv_kc_repost_handle)
            val timeView: TextView = view.findViewById(R.id.tv_kc_repost_time)
            val contentView: TextView = view.findViewById(R.id.tv_kc_repost_content)
            val imageRow: LinearLayout = view.findViewById(R.id.ll_kc_repost_images)

            loadInto(
                avatarView,
                ref.author?.displayAvatar,
                dp(22),
                dp(22),
                ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder),
                circle = true
            )

            nameView.text = ref.author?.displayName ?: "KukeChat 用户"
            // 与主卡片一致：名字右侧挂 CCW 昵称的 @handle
            val handleText = ref.author?.ccwName?.trim()?.takeIf { it.isNotEmpty() }
                ?: ref.author?.username?.trim()?.takeIf { it.isNotEmpty() }
            handleView.text = handleText?.let { "@$it" }.orEmpty()
            handleView.visibility = if (handleText == null) View.GONE else View.VISIBLE
            nameView.maxWidth = dp(if (handleText == null) 160 else 100)

            timeView.text = formatRelativeTime(KukeChatApi.parseTime(ref.createdAt))
            val text = ref.content?.trim().orEmpty()
            contentView.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
            contentView.text = if (text.isEmpty()) "" else colorizeHashtags(text)

            imageRow.removeAllViews()
            val urls = ref.imageUrls.orEmpty().take(3)
            imageRow.visibility = if (urls.isEmpty()) View.GONE else View.VISIBLE
            val repostCellWidth = ((mediaWidth() - gap * 2) / 3).coerceAtLeast(1)
            urls.forEachIndexed { index, url ->
                val cell = imageCell(100 + index)
                bindImageCell(cell, url, null, repostCellWidth, dp(82))
                val lp = LinearLayout.LayoutParams(0, dp(82), 1f)
                lp.marginEnd = if (index == urls.lastIndex) 0 else gap
                imageRow.addView(cell, lp)
            }
            ref.author?.ccwStudentOid?.takeIf { it.isNotBlank() }?.let { oid ->
                avatarView.setOnClickListener { onAvatarClick(oid) }
            }
            view.setOnClickListener { onKcComments(post) }
        }

        private fun bindCreations(list: List<KcCreation>) {
            creations.removeAllViews()
            val shown = list.take(2)
            if (shown.isEmpty()) {
                creations.visibility = View.GONE
                return
            }
            creations.visibility = View.VISIBLE
            shown.forEachIndexed { index, creation ->
                val view = creationView(index)
                val cover: ImageView = view.findViewById(R.id.iv_kc_creation_cover)
                val title: TextView = view.findViewById(R.id.tv_kc_creation_title)
                val author: TextView = view.findViewById(R.id.tv_kc_creation_author)
                loadInto(
                    cover,
                    creation.coverUrl,
                    dp(48),
                    dp(48),
                    ThemePlaceholder.color(itemView.context, R.color.feed_media)
                )
                title.text = creation.title?.takeIf { it.isNotBlank() } ?: "未命名作品"
                author.text = (creation.authorName?.takeIf { it.isNotBlank() } ?: "创作者") + " 的作品"
                view.setOnClickListener {
                    creation.oid?.takeIf { it.isNotBlank() }?.let(onKcCreationClick)
                }
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = if (index == 0) 0 else gap }
                creations.addView(view, lp)
            }
        }

        private fun bindLike(post: KcPost) {
            likeBtn.text = if (post.likeCount > 0) formatCount(post.likeCount) else ""
            val color = if (post.likedByMe) R.color.feed_like else R.color.feed_text_muted
            applyTint(
                likeBtn,
                if (post.likedByMe) R.drawable.ic_like_filled else R.drawable.ic_like,
                color
            )
            likeBtn.setTextColor(ContextCompat.getColor(itemView.context, color))
            likeBtn.setOnClickListener {
                val liked = !post.likedByMe
                val count = (post.likeCount + if (liked) 1 else -1).coerceAtLeast(0)
                onKcLike?.invoke(post.copy(likedByMe = liked, likeCount = count))
            }
        }

        private fun applyTint(view: TextView, drawableRes: Int, colorRes: Int) {
            val drawable: Drawable = ContextCompat.getDrawable(view.context, drawableRes) ?: return
            val wrapped = DrawableCompat.wrap(drawable.mutate())
            DrawableCompat.setTint(wrapped, ContextCompat.getColor(view.context, colorRes))
            val size = dp(17)
            wrapped.setBounds(0, 0, size, size)
            view.setCompoundDrawables(wrapped, null, null, null)
            view.compoundDrawablePadding = dp(6)
        }

        private fun imageRow(index: Int): LinearLayout {
            while (imageRows.size <= index) {
                imageRows.add(
                    LinearLayout(itemView.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { topMargin = if (imageRows.isEmpty()) 0 else gap }
                    }
                )
            }
            return imageRows[index]
        }

        private fun imageCell(index: Int): View {
            while (imageCells.size <= index) {
                imageCells.add(
                    LayoutInflater.from(itemView.context).inflate(R.layout.item_kc_image, images, false)
                )
            }
            return imageCells[index]
        }

        private fun bindImageCell(cell: View, url: String, more: String?, widthPx: Int, heightPx: Int) {
            val image: ImageView = cell.findViewById(R.id.iv_kc_image)
            val moreView: TextView = cell.findViewById(R.id.tv_kc_image_more)
            loadInto(
                image,
                url,
                widthPx,
                heightPx,
                ThemePlaceholder.color(itemView.context, R.color.feed_media)
            )
            if (more == null) {
                moreView.visibility = View.GONE
            } else {
                moreView.visibility = View.VISIBLE
                moreView.text = more
            }
            cell.setOnClickListener { onKcImageClick(url) }
        }

        private fun creationView(index: Int): View {
            while (creationViews.size <= index) {
                creationViews.add(
                    LayoutInflater.from(itemView.context).inflate(R.layout.item_kc_creation, creations, false)
                )
            }
            return creationViews[index]
        }

        private fun dp(value: Int): Int = (value * density).toInt()
    }

    // ===================== CCW 单条 =====================

    private inner class PostHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {

        private val avatarFrame: FrameLayout = itemView.findViewById(R.id.fl_feed_avatars)
        private val name: TextView = itemView.findViewById(R.id.tv_feed_name)
        private val time: TextView = itemView.findViewById(R.id.tv_feed_time)
        private val action: TextView = itemView.findViewById(R.id.tv_feed_action)
        private val chip: TextView = itemView.findViewById(R.id.tv_feed_chip)
        private val text: TextView = itemView.findViewById(R.id.tv_feed_text)
        private val body: LinearLayout = itemView.findViewById(R.id.ll_feed_body)
        private val more: TextView = itemView.findViewById(R.id.tv_feed_more)

        private val avatarViews = ArrayList<ImageView>()
        private val quoteViews = ArrayList<View>()
        private val personViews = ArrayList<View>()
        private val tileRows = ArrayList<LinearLayout>()
        private val tileViews = ArrayList<View>()
        private val tagViews = ArrayList<TextView>()

        private val density = itemView.resources.displayMetrics.density
        private val gap = dp(8)
        private val tileGap = dp(8)
        private val avatarSize = dp(40)
        private val avatarStep = dp(22)

        fun bind(row: Row.Card) {
            val feed = row.groups.firstOrNull()?.feed ?: return
            val owners = ownersOf(row)
            val first = owners.firstOrNull()

            bindAvatars(owners)
            name.text = namesOf(owners)
            time.text = formatRelativeTime(feed.feedTime).let { if (it.isEmpty()) "" else "· $it" }
            action.text = actionText(row)
            bindChip(row)

            val ownerOid = first?.oid?.takeIf { it.isNotBlank() }
            name.setOnClickListener { ownerOid?.let(onAvatarClick) }
            itemView.setOnClickListener { openTarget(row) }

            body.removeAllViews()
            more.visibility = View.GONE
            more.setOnClickListener(null)

            when {
                feed.type == "FOLLOWING" -> bindFollowRow(row)
                feed.type in FeedAdapter.LIKE_TYPES -> bindLikeRow(row)
                feed.postContent != null -> quoteView(0).also {
                    bindArticle(it, feed.postContent!!)
                    body.addView(it)
                }
                feed.creationContent != null -> quoteView(0).also {
                    bindWork(it, feed.creationContent!!, row)
                    body.addView(it)
                }
                else -> Unit
            }

            // 纯文字兜底：没有内容卡时把 title / action 当正文（Twitter 纯文本推文）
            val fallback = feed.title?.trim().orEmpty()
            val textOnly = body.childCount == 0 && fallback.isNotBlank() && feed.type != "FOLLOWING"
            text.visibility = if (textOnly) View.VISIBLE else View.GONE
            text.text = if (textOnly) fallback else ""
            body.visibility = if (body.childCount == 0) View.GONE else View.VISIBLE
            itemView.isClickable = body.childCount > 0 || textOnly
        }

        // ---------- 头部 ----------

        private fun ownersOf(row: Row.Card): List<FeedOwnerInfo> {
            val group = row.groups.firstOrNull()
            val feed = group?.feed
            val fromSources = group?.sources
                ?.mapNotNull { it.ownerInfo }
                ?.filter { !it.oid.isNullOrBlank() || !it.name.isNullOrBlank() }
                .orEmpty()
            val list = if (fromSources.isNotEmpty()) fromSources else listOfNotNull(feed?.ownerInfo)
            return list.distinctBy { it.oid ?: it.name }
        }

        /** 协作作品：最多叠放 3 位参与者的头像，右侧内容左移，头像之间留描边环 */
        private fun bindAvatars(owners: List<FeedOwnerInfo>) {
            val shown = if (owners.isEmpty()) listOf(FeedOwnerInfo()) else owners.take(FeedAdapter.MAX_STACKED_AVATARS)
            val width = avatarSize + avatarStep * (shown.size - 1)
            val frameLp = avatarFrame.layoutParams ?: FrameLayout.LayoutParams(width, avatarSize)
            frameLp.width = width
            frameLp.height = avatarSize
            avatarFrame.layoutParams = frameLp

            avatarFrame.removeAllViews()
            shown.forEachIndexed { index, owner ->
                while (avatarViews.size <= index) {
                    val iv = ImageView(itemView.context).apply {
                        layoutParams = FrameLayout.LayoutParams(avatarSize, avatarSize)
                        background = ContextCompat.getDrawable(itemView.context, R.drawable.bg_feed_avatar_ring)
                        setPadding(dp(2), dp(2), dp(2), dp(2))
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        contentDescription = "头像"
                    }
                    avatarViews.add(iv)
                }
                val iv = avatarViews[index]
                (iv.layoutParams as FrameLayout.LayoutParams).leftMargin = avatarStep * index
                loadInto(
                    iv,
                    owner.avatar,
                    avatarSize,
                    avatarSize,
                    ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder),
                    circle = true
                )
                val oid = owner.oid?.takeIf { it.isNotBlank() }
                iv.setOnClickListener { oid?.let(onAvatarClick) }
                avatarFrame.addView(iv)
            }
        }

        /** 昵称：一位直接显示，多位「A、B 等 N 人」（对应网页端 cardHead 的写法） */
        private fun namesOf(owners: List<FeedOwnerInfo>): String {
            val names = owners.mapNotNull { it.name?.takeIf { n -> n.isNotBlank() } }
            if (names.isEmpty()) return "创作者"
            if (names.size <= 2) return TextUtils.join("、", names)
            return TextUtils.join("、", names.take(2)) + " 等 ${owners.size} 人"
        }

        // ---------- 关注：被关注的人行 ----------

        private fun bindFollowRow(row: Row.Card) {
            val people = row.groups.mapNotNull { it.feed?.socialActionContent?.studentBaseInfo }
            if (people.isEmpty()) return
            val limit = if (expanded.contains(row.key)) people.size else FeedAdapter.EXPAND_LIMIT
            people.take(limit).forEachIndexed { index, person ->
                val view = personView(index)
                bindPerson(view, person)
                body.addView(view)
                setTopGap(view, if (index == 0) 0 else gap)
            }
            bindMore(row, people.size, limit)
        }

        // ---------- 点赞 / 分享：单条引用卡，多条封面墙 ----------

        private fun bindLikeRow(row: Row.Card) {
            val isPost = row.groups.firstOrNull()?.feed?.type == "POST_LIKED"
            val items = row.groups.mapNotNull { group ->
                if (isPost) group.feed?.postContent else group.feed?.creationContent
            }
            if (items.isEmpty()) return

            if (items.size == 1) {
                val view = quoteView(0)
                if (isPost) bindArticle(view, items[0] as FeedPostContent)
                else bindWork(view, items[0] as FeedCreationContent, row)
                body.addView(view)
                return
            }

            val limit = if (expanded.contains(row.key)) items.size else FeedAdapter.EXPAND_LIMIT
            bindTileWall(items.take(limit), isPost)
            bindMore(row, items.size, limit)
        }

        /** 内容列可用宽度：优先实测，未测量时按「屏宽 - 两侧内边距 - 头像列」估算 */
        private fun contentWidth(): Int {
            val measured = body.width
            if (measured > 0) return measured
            val screen = itemView.resources.displayMetrics.widthPixels
            return (screen - dp(16 + 40 + 12 + 16)).coerceAtLeast(dp(120))
        }

        /** 封面墙：两条 / 四条用两列，其余最多三列，避免少量内容被挤在左侧。 */
        private fun bindTileWall(items: List<Any>, isPost: Boolean) {
            var tileIndex = 0
            val columns = if (items.size == 2 || items.size == 4) 2 else 3
            val tileWidth = ((contentWidth() - tileGap * (columns - 1)) / columns).coerceAtLeast(1)
            items.chunked(columns).forEachIndexed { rowIndex, chunk ->
                while (tileRows.size <= rowIndex) {
                    tileRows.add(
                        LinearLayout(itemView.context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = if (tileRows.isEmpty()) 0 else tileGap }
                        }
                    )
                }
                val rowView = tileRows[rowIndex]
                rowView.removeAllViews()
                chunk.forEachIndexed { i, item ->
                    val tile = tileView(tileIndex++)
                    bindTile(tile, item, isPost, tileWidth, dp(96))
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    lp.marginEnd = if (i == chunk.lastIndex) 0 else tileGap
                    rowView.addView(tile, lp)
                }
                repeat(columns - chunk.size) {
                    val holder = View(itemView.context).apply { visibility = View.INVISIBLE }
                    val lp = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    lp.marginEnd = if (chunk.size + it == columns - 1) 0 else tileGap
                    rowView.addView(holder, lp)
                }
                body.addView(rowView)
            }
        }

        private fun bindTile(view: View, item: Any, isPost: Boolean, widthPx: Int, heightPx: Int) {
            val cover: ImageView = view.findViewById(R.id.iv_tile_cover)
            val title: TextView = view.findViewById(R.id.tv_tile_title)
            val by: TextView = view.findViewById(R.id.tv_tile_by)

            val (name, authorName, coverUrl) = when (item) {
                is FeedPostContent -> Triple(
                    item.title, item.author?.name, item.featureImage?.url
                )
                is FeedCreationContent -> Triple(
                    item.creationTitle, item.studentBaseInfo?.name, item.coverLink ?: item.coverGifLink
                )
                else -> Triple(null, null, null)
            }

            loadInto(
                cover,
                coverUrl,
                widthPx,
                heightPx,
                ThemePlaceholder.color(itemView.context, R.color.feed_media)
            )
            title.text = name?.takeIf { it.isNotBlank() } ?: "未命名"
            if (authorName.isNullOrBlank()) {
                by.visibility = View.GONE
            } else {
                by.visibility = View.VISIBLE
                by.text = authorName
            }

            view.setOnClickListener {
                when (item) {
                    is FeedPostContent -> (item.oid ?: item.postOid)?.let(onArticleClick)
                    is FeedCreationContent -> item.creationOid?.let { onCardClick(it, item.coverLink ?: "") }
                }
            }
        }

        // ---------- 作品卡 ----------

        private fun bindWork(card: View, c: FeedCreationContent, row: Row.Card) {
            val coverWrapper: CardView = card.findViewById(R.id.cv_quote_cover)
            val cover: ImageView = card.findViewById(R.id.iv_quote_cover)
            val version: TextView = card.findViewById(R.id.tv_quote_version)
            val team: TextView = card.findViewById(R.id.tv_quote_team)
            val tag: TextView = card.findViewById(R.id.tv_quote_tag)
            val label: TextView = card.findViewById(R.id.tv_quote_label)
            val title: TextView = card.findViewById(R.id.tv_quote_title)
            val desc: TextView = card.findViewById(R.id.tv_quote_desc)
            val tags: LinearLayout = card.findViewById(R.id.ll_quote_tags)
            val by: TextView = card.findViewById(R.id.tv_quote_by)

            val coverUrl = c.coverLink ?: c.coverGifLink
            coverWrapper.visibility = if (coverUrl.isNullOrBlank()) View.GONE else View.VISIBLE
            if (!coverUrl.isNullOrBlank()) {
                loadInto(
                    cover,
                    coverUrl,
                    (contentWidth() - dp(24)).coerceAtLeast(1),
                    dp(150),
                    ThemePlaceholder.color(itemView.context, R.color.feed_media)
                )
            }

            // 版本号角标：customVersion 优先（V2），同日多次更新在下方小标题里提示
            val versionText = versionLabel(c)
            version.visibility = if (versionText == null) View.GONE else View.VISIBLE
            version.text = versionText
            team.visibility = if (c.isTeamwork) View.VISIBLE else View.GONE

            // 潜力作品在卡内补一个标签（精选由头部的类型胶囊表达，避免重复）
            val type = row.groups.firstOrNull()?.feed?.type
            if (type == "RECOMMEND_POTENTIAL" || type == "CREATION_RATED_AS_POTENTIAL") {
                tag.visibility = View.VISIBLE
                tag.text = "潜力新作"
                tag.setTextColor(ContextCompat.getColor(itemView.context, R.color.accent_teal))
            } else {
                tag.visibility = View.GONE
            }

            val descText = c.description?.trim().orEmpty()
            val isUpdate = type == "CREATION_ITERATED"
            val releaseCount = row.groups.firstOrNull()?.releaseIds?.size ?: 0
            val multi = releaseCount > 1

            // 小标题：更新内容 / 作品简介 + 同日多次更新（对应脚本的 label 行）
            if (isUpdate || descText.isNotBlank()) {
                label.visibility = View.VISIBLE
                label.text = buildString {
                    append(if (isUpdate) "更新内容" else "作品简介")
                    if (multi) append(" · 同日多次更新")
                }
            } else {
                label.visibility = View.GONE
            }

            when {
                descText.isNotBlank() -> {
                    desc.visibility = View.VISIBLE
                    desc.text = descText
                    desc.setTextColor(ContextCompat.getColor(itemView.context, R.color.text_primary))
                }
                isUpdate -> {
                    // 更新了却没写说明：给一句灰色占位，避免卡片只剩标题
                    desc.visibility = View.VISIBLE
                    desc.text = "作者没有填写更新说明"
                    desc.setTextColor(ContextCompat.getColor(itemView.context, R.color.feed_text_muted))
                    desc.alpha = 0.75f
                }
                else -> desc.visibility = View.GONE
            }
            if (descText.isNotBlank()) desc.alpha = 1f

            tags.visibility = View.GONE
            title.visibility = View.VISIBLE
            title.text = c.creationTitle?.trim().takeUnless { it.isNullOrBlank() } ?: "未命名作品"
            by.text = (c.studentBaseInfo?.name?.takeIf { it.isNotBlank() } ?: "未知作者") + " · 作品"

            card.setOnClickListener {
                val oid = c.creationOid?.takeIf { it.isNotBlank() } ?: return@setOnClickListener
                onCardClick(oid, coverUrl ?: "")
            }
        }

        private fun versionLabel(c: FeedCreationContent): String? {
            val raw = c.customVersion?.takeIf { it.isNotBlank() } ?: c.version?.takeIf { it.isNotBlank() }
            return raw?.let { if (it.startsWith("V", ignoreCase = true)) it.uppercase() else "V$it" }
        }

        // ---------- 文章卡 ----------

        private fun bindArticle(card: View, p: FeedPostContent) {
            val coverWrapper: CardView = card.findViewById(R.id.cv_quote_cover)
            val cover: ImageView = card.findViewById(R.id.iv_quote_cover)
            val version: TextView = card.findViewById(R.id.tv_quote_version)
            val team: TextView = card.findViewById(R.id.tv_quote_team)
            val tag: TextView = card.findViewById(R.id.tv_quote_tag)
            val label: TextView = card.findViewById(R.id.tv_quote_label)
            val title: TextView = card.findViewById(R.id.tv_quote_title)
            val desc: TextView = card.findViewById(R.id.tv_quote_desc)
            val tags: LinearLayout = card.findViewById(R.id.ll_quote_tags)
            val by: TextView = card.findViewById(R.id.tv_quote_by)

            val coverUrl = p.featureImage?.url
            coverWrapper.visibility = if (coverUrl.isNullOrBlank()) View.GONE else View.VISIBLE
            if (!coverUrl.isNullOrBlank()) {
                loadInto(
                    cover,
                    coverUrl,
                    (contentWidth() - dp(24)).coerceAtLeast(1),
                    dp(150),
                    ThemePlaceholder.color(itemView.context, R.color.feed_media)
                )
            }
            version.visibility = View.GONE
            team.visibility = View.GONE

            if (p.rank == "EXCELLENT" && SettingsManager.showFeaturedIcon(itemView.context)) {
                tag.visibility = View.VISIBLE
                tag.text = "精选"
                tag.setTextColor(ContextCompat.getColor(itemView.context, R.color.accent_orange))
            } else {
                tag.visibility = View.GONE
            }

            label.visibility = View.GONE
            title.text = p.title?.takeIf { it.isNotBlank() } ?: "无标题"
            desc.visibility = View.GONE

            // 文章标签：#生存 #联机（最多 4 个，对应网页端 articleBody 的 tags）
            val list = p.tags.orEmpty().filter { it.isNotBlank() }.take(4)
            if (list.isEmpty()) {
                tags.visibility = View.GONE
            } else {
                tags.visibility = View.VISIBLE
                tags.removeAllViews()
                list.forEachIndexed { index, item ->
                    val tv = tagView(index)
                    tv.text = "#$item"
                    tags.addView(tv)
                }
            }

            by.text = (p.author?.name?.takeIf { it.isNotBlank() } ?: "未知作者") + " · 文章"

            card.setOnClickListener {
                (p.oid ?: p.postOid)?.takeIf { it.isNotBlank() }?.let(onArticleClick)
            }
        }

        // ---------- 关注的人 ----------

        private fun bindPerson(row: View, person: FeedStudentBaseInfo) {
            val avatarView: ImageView = row.findViewById(R.id.iv_person_avatar)
            val nameView: TextView = row.findViewById(R.id.tv_person_name)
            val bioView: TextView = row.findViewById(R.id.tv_person_bio)
            val followBtn: TextView = row.findViewById(R.id.btn_person_follow)

            loadInto(
                avatarView,
                person.avatar,
                dp(40),
                dp(40),
                ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder),
                circle = true
            )
            nameView.text = person.name?.takeIf { it.isNotBlank() } ?: "未知用户"
            bioView.text = person.bio?.takeIf { it.isNotBlank() }
                ?: "${person.creationCount} 作品 · ${formatCount(person.followerCount)} 粉丝"

            val oid = person.oid?.takeIf { it.isNotBlank() }
            val open = View.OnClickListener { oid?.let(onAvatarClick) }
            row.setOnClickListener(open)
            avatarView.setOnClickListener(open)

            bindFollowButton(row, followBtn, oid)
        }

        private fun bindFollowButton(row: View, button: TextView, oid: String?) {
            button.visibility = View.GONE
            if (oid.isNullOrBlank()) return
            row.tag = oid

            button.setOnClickListener {
                val current = FollowManager.cachedStatus(oid) ?: FollowManager.UNFOLLOWED
                button.isEnabled = false
                FollowManager.toggle(itemView.context, oid, current) { newStatus ->
                    button.isEnabled = true
                    if (newStatus != null && row.tag == oid) {
                        FollowManager.applyToButton(button, newStatus)
                    } else if (newStatus == null) {
                        Toast.makeText(itemView.context, "操作失败，请稍后再试", Toast.LENGTH_SHORT).show()
                    }
                }
            }

            FollowManager.fetchStatus(itemView.context, oid) { status, isSelf ->
                if (row.tag != oid) return@fetchStatus
                if (isSelf || status == null) {
                    button.visibility = View.GONE
                    return@fetchStatus
                }
                button.visibility = View.VISIBLE
                FollowManager.applyToButton(button, status)
            }
        }

        // ---------- 展开 / 收起 ----------

        private fun bindMore(row: Row.Card, total: Int, limit: Int) {
            if (total <= FeedAdapter.EXPAND_LIMIT) {
                more.visibility = View.GONE
                return
            }
            val isExpanded = expanded.contains(row.key)
            more.visibility = View.VISIBLE
            more.text = if (isExpanded) "收起" else "还有 ${total - FeedAdapter.EXPAND_LIMIT} 个"
            more.setOnClickListener { setExpanded(row.key, !isExpanded) }
        }

        private fun setExpanded(key: String, expand: Boolean) {
            if (expand) expanded.add(key) else expanded.remove(key)
            val position = bindingAdapterPosition
            if (position != RecyclerView.NO_POSITION) notifySafe { notifyItemChanged(position) }
        }

        // ---------- 缓存视图 ----------

        private fun quoteView(index: Int): View {
            while (quoteViews.size <= index) {
                quoteViews.add(
                    LayoutInflater.from(itemView.context).inflate(R.layout.item_feed_quote, body, false)
                )
            }
            return quoteViews[index]
        }

        private fun personView(index: Int): View {
            while (personViews.size <= index) {
                personViews.add(
                    LayoutInflater.from(itemView.context).inflate(R.layout.item_feed_person, body, false)
                )
            }
            return personViews[index]
        }

        private fun tileView(index: Int): View {
            while (tileViews.size <= index) {
                tileViews.add(
                    LayoutInflater.from(itemView.context).inflate(R.layout.item_feed_tile, body, false)
                )
            }
            return tileViews[index]
        }

        private fun tagView(index: Int): TextView {
            while (tagViews.size <= index) {
                val tv = TextView(itemView.context).apply {
                    background = ContextCompat.getDrawable(itemView.context, R.drawable.bg_feed_chip)
                    setTextColor(ContextCompat.getColor(itemView.context, R.color.accent_purple))
                    textSize = 10f
                    gravity = Gravity.CENTER
                    setPadding(dp(6), dp(1), dp(6), dp(1))
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = dp(5) }
                }
                tagViews.add(tv)
            }
            return tagViews[index]
        }

        private fun setTopGap(view: View, gapPx: Int) {
            val lp = view.layoutParams as? LinearLayout.LayoutParams ?: return
            lp.topMargin = gapPx
            view.layoutParams = lp
        }

        // ---------- 类型标签 ----------

        private fun bindChip(row: Row.Card) {
            val type = row.groups.firstOrNull()?.feed?.type
            val label: String
            val colorRes: Int
            when (type) {
                "CREATION_ITERATED" -> { label = "作品更新"; colorRes = R.color.accent_teal }
                "CREATION_PUBLISHED" -> { label = "新作品"; colorRes = R.color.accent_blue }
                "CREATION_RATED_AS_EXCELLENT" -> { label = "精选"; colorRes = R.color.accent_orange }
                "CREATION_RATED_AS_POTENTIAL", "RECOMMEND_POTENTIAL" -> {
                    label = "潜力"; colorRes = R.color.accent_teal
                }
                "POST_PUBLISHED" -> { label = "文章"; colorRes = R.color.accent_purple }
                "CREATION_LIKED", "POST_LIKED" -> { label = "点赞"; colorRes = R.color.accent_danger }
                "CREATION_SHARE" -> { label = "分享"; colorRes = R.color.accent_teal }
                "FOLLOWING" -> { label = "关注"; colorRes = R.color.accent_teal }
                else -> {
                    chip.visibility = View.GONE
                    return
                }
            }
            chip.visibility = View.VISIBLE
            chip.text = label
            val color = ContextCompat.getColor(itemView.context, colorRes)
            chip.setTextColor(color)
            chip.backgroundTintList = ColorStateList.valueOf(
                ColorUtils.setAlphaComponent(color, CHIP_TINT_ALPHA)
            )
        }

        // ---------- 公共 ----------

        private fun openTarget(row: Row.Card) {
            val feed = row.groups.firstOrNull()?.feed ?: return
            val creation = feed.creationContent
            if (!creation?.creationOid.isNullOrBlank()) {
                onCardClick(creation!!.creationOid!!, creation.coverLink ?: "")
                return
            }
            val post = feed.postContent
            val articleOid = (post?.oid ?: post?.postOid)?.takeIf { it.isNotBlank() }
            if (articleOid != null) {
                onArticleClick(articleOid)
                return
            }
            feed.socialActionContent?.studentBaseInfo?.oid?.takeIf { it.isNotBlank() }?.let(onAvatarClick)
        }

        private fun actionText(row: Row.Card): String {
            val feed = row.groups.firstOrNull()?.feed ?: return "有新动态"
            val type = feed.type
            val count = row.groups.size
            return when {
                type == "FOLLOWING" ->
                    if (count > 1) "关注了 $count 位创作者" else "关注了创作者"
                type == "CREATION_PUBLISHED" ->
                    if (isSelfOwned(row)) "发布了新作品" else "参与的作品发布了"
                type == "CREATION_ITERATED" ->
                    if (isSelfOwned(row)) "更新了作品" else "参与的作品更新了"
                type == "CREATION_RATED_AS_EXCELLENT" -> "参与的作品被评为精选"
                type == "POST_PUBLISHED" -> "发布了文章"
                type == "CREATION_SHARE" ->
                    if (count > 1) "分享了 $count 个作品" else "分享了"
                type == "CREATION_LIKED" ->
                    if (count > 1) "赞了 $count 个作品" else "赞了"
                type == "POST_LIKED" ->
                    if (count > 1) "赞了 $count 篇文章" else "赞了"
                type == "RECOMMEND_POTENTIAL" || type == "CREATION_RATED_AS_POTENTIAL" ->
                    "的作品被评为“潜力新作”"
                else -> feed.title?.takeIf { it.isNotBlank() } ?: "有新动态"
            }
        }

        /** 作品是否由当前登录用户本人发布：决定「发布了新作品 / 参与的作品发布了」 */
        private fun isSelfOwned(row: Row.Card): Boolean {
            val feed = row.groups.firstOrNull()?.feed ?: return false
            val self = CookieManager.getStudentOid(itemView.context)?.takeIf { it.isNotBlank() } ?: return false
            val owners = ownersOf(row)
            if (owners.size > 1) return false
            val creator = feed.creationContent?.studentOid
                ?: feed.creationContent?.studentBaseInfo?.oid
                ?: owners.firstOrNull()?.oid
            return creator == self
        }

        private fun dp(value: Int): Int = (value * density).toInt()
    }

    // ===================== 格式化 =====================

    private fun formatRelativeTime(timestamp: Long): String {
        if (timestamp <= 0) return ""
        val diff = System.currentTimeMillis() - timestamp
        val minute = 60_000L
        val hour = 60 * minute
        val day = 24 * hour
        return when {
            diff < minute -> "刚刚"
            diff < hour -> "${diff / minute}分钟前"
            diff < day -> "${diff / hour}小时前"
            diff < 7 * day -> "${diff / day}天前"
            else -> {
                val cal = Calendar.getInstance().apply { timeInMillis = timestamp }
                val monthDay = "${cal.get(Calendar.MONTH) + 1}月${cal.get(Calendar.DAY_OF_MONTH)}日"
                if (cal.get(Calendar.YEAR) == Calendar.getInstance().get(Calendar.YEAR)) monthDay
                else "${cal.get(Calendar.YEAR)}年$monthDay"
            }
        }
    }

    /** 数量缩写：1234 -> 1.2k，23456 -> 2.3w，1234567 -> 1.2m */
    private fun formatCount(count: Int): String {
        return when {
            count >= 1_000_000 -> "${decimal(count / 1_000_000.0)}m"
            count >= 10_000 -> "${decimal(count / 10_000.0)}w"
            count >= 1_000 -> "${decimal(count / 1_000.0)}k"
            else -> count.toString()
        }
    }

    private fun decimal(value: Double): String {
        val rounded = Math.round(value * 10) / 10.0
        return if (rounded % 1.0 == 0.0) rounded.toInt().toString() else rounded.toString()
    }
}
