package com.samable.ccw_mobile.ui.message

import android.graphics.Typeface
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.Article
import com.samable.ccw_mobile.model.ArticleSearchResponse
import com.samable.ccw_mobile.model.NotificationCreationInfo
import com.samable.ccw_mobile.model.NotificationItem
import com.samable.ccw_mobile.utils.MarkdownRenderer
import com.samable.ccw_mobile.utils.SiteLinkRouter
import com.samable.ccw_mobile.utils.ThemePlaceholder
import kotlin.concurrent.thread
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MessageAdapter(
    private val onCreationClick: (String) -> Unit = { _ -> },
    private val onArticleClick: (String) -> Unit = { _ -> },
    private val onItemClick: (String) -> Unit,
    /** 点击消息文本（带评论 id 的条目）弹出回复输入栏 */
    private val onReplyClick: ((NotificationItem) -> Unit)? = null
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** 当前是否为「系统通知/社区通知」Tab：该 Tab 下所有条目头像统一显示喇叭图标 */
    var isSystemTab: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    /** 系统样式 Tab 的昵称栏文案（MessageActivity 按所属 Tab 设置）；null 时用「系统通知」 */
    var headerLabel: String? = null

    // ===================== 通知合并（外观 > 合并通知，仅作品互动 Tab 开启） =====================

    /** 列表展示条目：单条消息，或合并后的点赞/收藏分组 */
    sealed class DisplayEntry {
        class Single(val item: NotificationItem) : DisplayEntry()
        /** items 按列表顺序（时间新→旧）；key = category|subjectOid */
        class Merged(val key: String, val category: String, val items: MutableList<NotificationItem>) : DisplayEntry()
    }

    private val TYPE_NORMAL = 0
    private val TYPE_MERGED = 1

    /** 合并时间窗：相邻的同种消息间隔超过 12 小时就不再合并（按时间倒序逐条比较） */
    private val MERGE_WINDOW_MS = 12 * 60 * 60 * 1000L

    /** 合并条目头行最多展示的头像数（第 4 个之后跟一个灰色数字圆展示总条数） */
    private val MAX_MERGE_AVATARS = 4

    /** 合并昵称单名最大长度：超过则截断为前缀 + …（见 NAME_TRUNCATE_PREFIX） */
    private val MAX_NAME_CHARS = 10
    private val NAME_TRUNCATE_PREFIX = 7

    /** 合并开关：开启时同一作品的点赞/收藏合并为一条 */
    private var mergeEnabled = false

    /** 已展开的合并组 key（点「查看全部」后按单条展示；重新加载列表时清空） */
    private val expandedKeys = mutableSetOf<String>()

    private var data = listOf<NotificationItem>()

    /** 展示用的条目列表（合并分组构建后的结果） */
    private var display: List<DisplayEntry> = emptyList()

    /** 设置合并开关；开关变化时按当前数据重建展示列表 */
    fun setMergeEnabled(enabled: Boolean) {
        if (mergeEnabled == enabled) return
        mergeEnabled = enabled
        rebuildDisplay()
        notifyDataSetChanged()
    }

    /**
     * 合并分组 key：作品互动栏目下的消息按「同类型 + 同一对象」分组（仍受 12 小时时间窗约束）。
     * 点赞评论（COMMENT_LIKED）按被赞的评论 id 分组——同一评论被多人点赞归为一组，
     * 引用卡展示的才是同一条评论内容；其余类型按 subjectOid（同一作品/文章）分组。
     */
    private fun mergeKey(item: NotificationItem): String? {
        val category = item.contentCategory ?: return null
        val subjectId = if (category == "COMMENT_LIKED") {
            item.target?.commentId?.takeIf { it.isNotBlank() }
                ?: item.triggeredById?.takeIf { it.isNotBlank() }
        } else {
            item.subjectOid?.takeIf { it.isNotBlank() }
        }
        return if (subjectId != null) "$category|$subjectId" else null
    }

    /** 按合并开关与展开状态，把原始数据构建成展示条目（合并组锚定在组内最新一条的位置） */
    private fun rebuildDisplay() {
        if (!mergeEnabled) {
            display = data.map { DisplayEntry.Single(it) }
            return
        }
        val list = mutableListOf<DisplayEntry>()
        val openGroups = mutableMapOf<String, DisplayEntry.Merged>()
        for (item in data) {
            val key = mergeKey(item)
            when {
                key == null || expandedKeys.contains(key) -> list.add(DisplayEntry.Single(item))
                else -> {
                    val existing = openGroups[key]
                    // 时间窗判断：与组内上一条（时间更近的那条）间隔超过 12 小时则断开，
                    // 从当前位置另起一组——只合并相连时间段内的同种消息
                    val lastTime = existing?.items?.lastOrNull()?.createdAtMs ?: 0L
                    val inWindow = existing != null &&
                            lastTime - item.createdAtMs <= MERGE_WINDOW_MS
                    if (inWindow) {
                        existing.items.add(item)
                    } else {
                        val group = DisplayEntry.Merged(
                            key,
                            item.contentCategory ?: "",
                            mutableListOf(item)
                        )
                        openGroups[key] = group
                        list.add(group)
                    }
                }
            }
        }
        display = list
    }

    fun submitData(newData: List<NotificationItem>) {
        data = newData
        expandedKeys.clear()
        rebuildDisplay()
        notifyDataSetChanged()
    }

    fun addData(newData: List<NotificationItem>) {
        // 游标翻页在加载间隙有新通知时可能返回与已有页重叠的条目（网页端同样按 id 去重）
        data = data + newData.filter { new -> data.none { it.id == new.id && it.id != null } }
        rebuildDisplay()
        notifyDataSetChanged()
    }

    fun clearData() {
        data = emptyList()
        expandedKeys.clear()
        rebuildDisplay()
        notifyDataSetChanged()
    }

    /** 当前消息页会话内的文章详情缓存；重进消息页会创建新的 Adapter 并重新加载。 */
    private val articleCache = mutableMapOf<String, Article>()
    private val loadingArticleIds = mutableSetOf<String>()

    override fun getItemViewType(position: Int): Int =
        if (display[position] is DisplayEntry.Merged) TYPE_MERGED else TYPE_NORMAL

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        return if (viewType == TYPE_MERGED) {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notification_merged, parent, false)
            MergedViewHolder(view)
        } else {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notification, parent, false)
            ViewHolder(view)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val entry = display[position]) {
            is DisplayEntry.Merged -> (holder as MergedViewHolder).bind(entry)
            is DisplayEntry.Single -> {
                val item = entry.item
                // 所有点击区域（整行 / 头像 / 正文 / 引用 / 站内卡片）统一在 ViewHolder.bind 内绑定，
                // 不在此处重复覆盖：曾经这里把「回复我的」的卡片点击也指向回复输入栏，
                // 导致点作品/文章卡片无法跳转详情页。
                (holder as ViewHolder).bind(item, isSystemTab)
            }
        }
    }

    override fun getItemCount(): Int = display.size

    inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        val avatar: ImageView = itemView.findViewById(R.id.iv_notify_avatar)
        private val name: TextView = itemView.findViewById(R.id.tv_notify_name)
        private val header: View = name.parent as View
        private val time: TextView = itemView.findViewById(R.id.tv_notify_time)
        private val likeIcon: ImageView = itemView.findViewById(R.id.iv_notify_like_icon)
        private val content: TextView = itemView.findViewById(R.id.tv_notify_content)
        val subjectCard: LinearLayout = itemView.findViewById(R.id.ll_notify_subject)
        private val cardCover: ImageView = itemView.findViewById(R.id.iv_notify_card_cover)
        private val cardTitle: TextView = itemView.findViewById(R.id.tv_notify_card_title)
        private val cardStats: TextView = itemView.findViewById(R.id.tv_notify_card_stats)
        private val quoteContainer: LinearLayout = itemView.findViewById(R.id.ll_notify_quote)
        private val quoteText: TextView = itemView.findViewById(R.id.tv_notify_quote)
        private val replyContent: TextView = itemView.findViewById(R.id.tv_notify_reply)

        /** 每次 bind 递增，用于丢弃 RecyclerView 复用后的过期文章加载回调 */
        private var bindSeq = 0L

        /** 当前条目是否处于「系统通知」Tab：开启正文站内链接跳转 */
        private var enableSystemLinks = false

        /** 当前条目小卡片对应文章的跳转 id（slug/subjectOid 兜底，拉到详情后升级为 article.oid） */
        var cardArticleOid: String? = null

        init {
            // 封面按圆角轮廓裁切：背景/占位图/图片统一为圆角矩形
            cardCover.clipToOutline = true
        }

        fun bind(item: NotificationItem, isSystemTab: Boolean) {
            bindSeq++
            enableSystemLinks = isSystemTab
            val category = item.contentCategory ?: ""
            val type = item.subjectType ?: item.content?.subjectType ?: "CREATION"
            val comment = (item.comment?.takeIf { it.isNotBlank() }
                ?: item.content?.comments?.takeIf { it.isNotBlank() })?.let(::cleanTagResidue)
            val message = item.message?.takeIf { it.isNotBlank() }?.let(::cleanTagResidue)
            // 系统通知 Tab 下的所有条目，或 FOLLOWED 类别，统一按系统通知样式显示
            val isSystem = isSystemTab || category == "FOLLOWED"

            // ===================== 头像 =====================
            if (isSystem) {
                // 系统通知：喇叭图标，无背景、放大显示
                val iconPadding = (6 * itemView.resources.displayMetrics.density).toInt()
                avatar.scaleType = ImageView.ScaleType.FIT_CENTER
                avatar.setPadding(iconPadding, iconPadding, iconPadding, iconPadding)
                avatar.setBackgroundResource(0)
                avatar.setImageResource(R.drawable.ic_speaker)
            } else {
                avatar.scaleType = ImageView.ScaleType.CENTER_CROP
                avatar.setPadding(0, 0, 0, 0)
                avatar.setBackgroundResource(R.drawable.bg_circle_card)
                avatar.setImageDrawable(null)
                // 真实头像在 senderInfo.avatar；顶层 avatar 常为通用占位图，放在后面回退
                val avatarUrl = item.senderInfo?.avatar?.takeIf { it.isNotBlank() }
                    ?: item.avatar?.takeIf { it.isNotBlank() }
                    ?: item.content?.avatar?.takeIf { it.isNotBlank() }
                Glide.with(itemView.context)
                    .load(avatarUrl)
                    .placeholder(ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(avatar)
            }

            // ===================== 昵称 =====================
            name.text = if (isSystem) {
                // 系统通知/社区通知：不显示具体用户，统一显示 Tab 对应名称
                headerLabel ?: itemView.context.getString(R.string.message_system_notification)
            } else {
                item.senderName?.takeIf { it.isNotBlank() }
                    ?: item.senderInfo?.name?.takeIf { it.isNotBlank() }
                    ?: item.content?.sender?.takeIf { it.isNotBlank() }
                    ?: "未知用户"
            }

            // ===================== 时间 =====================
            time.text = formatRelativeTime(item.createdAtMs)

            // ===================== 点赞图标（右上角） =====================
            val likeUrl = item.likeIcon?.takeIf { it.isNotBlank() }
                ?: item.content?.likeIcon?.takeIf { it.isNotBlank() }
            if (!isSystem && category == "CREATION_LIKED" && likeUrl != null) {
                likeIcon.visibility = View.VISIBLE
                Glide.with(itemView.context)
                    .load(likeUrl)
                    .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                    .into(likeIcon)
            } else {
                likeIcon.visibility = View.GONE
            }

            // ===================== 正文（HTML 安全渲染） =====================
            val mainContent = buildContent(item, category)
            content.text = mainContent
            // 内容为空（如 POST_COMMENT 已去掉开头文案）时隐藏，避免占位空行
            content.visibility = if (mainContent.isEmpty()) View.GONE else View.VISIBLE

            // ===================== 回复内容与嵌套引用处理 =====================
            val isProfileLeaveWords = category == "PROFILE_LEAVE_WORDS"
            val isPostComment = category == "POST_COMMENT"
            // 点赞评论（v3 新增 COMMENT_LIKED）：被赞的评论内容在 comment 字段，引用卡展示
            val isCommentLiked = category == "COMMENT_LIKED"
            // 拓展（EXTENSION）评论回复与作品/文章评论回复结构一致：
            // comment = 回复内容，message = 被回复的原评论/评测。
            // v3 新增 CREATION_COMMENTED/ARTICLE_COMMENTED（直接评论，无被回复内容）沿用同一渲染路径
            val isReply = category == "CREATION_COMMENT_REPLIED" ||
                    category == "ARTICLE_COMMENT_REPLIED" ||
                    category == "EXTENSION_COMMENT_REPLIED" ||
                    category == "CREATION_COMMENTED" ||
                    category == "ARTICLE_COMMENTED"

            // 1. 处理回复内容（replyContent）
            val replyText = when {
                // PROFILE_LEAVE_WORDS：使用 comment 字段
                isProfileLeaveWords -> comment
                // 文章评论：使用 comment 字段
                isPostComment -> comment
                // 其他类型的评论回复
                isReply -> comment
                else -> null
            }

            if (replyText != null) {
                replyContent.visibility = View.VISIBLE
                replyContent.text = renderMarkdown(replyText)
            } else {
                replyContent.visibility = View.GONE
            }

            // 2. 处理被引用的原评论（quoteContainer）
            // COMMENT_LIKED 的引用内容是被赞的评论（comment），其余类型是被回复的原评论（message）
            val quoteSource = if (isCommentLiked) comment else message
            val shouldShowQuote = when {
                // PROFILE_LEAVE_WORDS：显示 message 作为被回复的引用
                isProfileLeaveWords && message != null -> true
                // POST_COMMENT：显示 message 作为被回复的引用
                isPostComment && message != null -> true
                // COMMENT_LIKED：显示 comment 作为被赞的评论
                isCommentLiked && comment != null -> true
                // 其他评论回复类型
                isReply && message != null -> true
                else -> false
            }

            if (shouldShowQuote && quoteSource != null) {
                quoteContainer.visibility = View.VISIBLE
                // 引用里的图片同样独占一行（renderMarkdown 内部已统一处理）
                quoteText.text = renderMarkdown(quoteSource, quoteText)
            } else {
                quoteContainer.visibility = View.GONE
            }

            // ===================== 点击区域 =====================
            // 「回复我的」条目（带 triggeredById）：点整行/正文/引用弹出回复输入栏；
            // 其余条目：点整行跳发送者主页。系统通知 Tab 不设整段点击（避免拦截正文内的站内链接）。
            // 站内卡片（作品/文章）的点击与回复无关，始终跳详情页。
            val replyable = onReplyClick != null && item.triggeredById?.takeIf { it.isNotBlank() } != null
            val senderOid = item.senderOid?.takeIf { it.isNotBlank() }
                ?: item.content?.senderId?.takeIf { it.isNotBlank() }
            val isPostCard = category == "POST_COMMENT" || type.equals("POST", true)
            val creationOid = item.creationInfo?.oid?.takeIf { it.isNotBlank() }
                ?: item.subjectOid?.takeIf { it.isNotBlank() && type.equals("CREATION", true) }
            val rowListener = View.OnClickListener {
                if (replyable) onReplyClick?.invoke(item) else senderOid?.let(onItemClick)
            }
            if (isSystemTab) {
                itemView.setOnClickListener(null)
                avatar.setOnClickListener(null)
                header.setOnClickListener(null)
                content.setOnClickListener(null)
                replyContent.setOnClickListener(null)
                quoteContainer.setOnClickListener(null)
                subjectCard.setOnClickListener(null)
            } else {
                itemView.setOnClickListener(rowListener)
                header.setOnClickListener { senderOid?.let(onItemClick) }
                avatar.setOnClickListener { senderOid?.let(onItemClick) }
                content.setOnClickListener(if (replyable) rowListener else null)
                replyContent.setOnClickListener(if (replyable) rowListener else null)
                quoteContainer.setOnClickListener(if (replyable) rowListener else null)
                // 小卡片：作品 → 作品详情；文章 → 文章详情；无目标时回退发送者主页
                subjectCard.setOnClickListener {
                    when {
                        isPostCard -> cardArticleOid?.takeIf { it.isNotBlank() }
                            ?.let(onArticleClick) ?: senderOid?.let(onItemClick)
                        creationOid != null -> onCreationClick(creationOid)
                        else -> senderOid?.let(onItemClick)
                    }
                }
            }

            // ===================== 嵌入的作品/文章卡片 =====================
            if (isPostCard) {
                // 文章：按 slug 拉取文章详情，填充 compact 卡片（无 tag/额外元素）
                bindArticleCard(item)
            } else {
                // 作品：compact 卡片
                val cardInfo = item.creationInfo ?: item.articleInfo
                val cardTitleText = cardInfo?.title?.takeIf { it.isNotBlank() }
                val cardCoverUrl = cardInfo?.latestCoverLink?.takeIf { it.isNotBlank() }
                if (cardInfo != null && (cardTitleText != null || cardCoverUrl != null)) {
                    subjectCard.visibility = View.VISIBLE

                    if (cardTitleText != null) {
                        cardTitle.text = cardTitleText
                        cardTitle.visibility = View.VISIBLE
                    } else {
                        cardTitle.visibility = View.GONE
                    }

                    val stats = buildStats(cardInfo)
                    cardStats.text = stats
                    cardStats.visibility = if (stats.isBlank()) View.GONE else View.VISIBLE

                    if (cardCoverUrl != null) {
                        cardCover.visibility = View.VISIBLE
                        Glide.with(itemView.context)
                            .load(cardCoverUrl)
                            .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                            .transform(
                                CenterCrop(),
                                RoundedCorners(
                                    (6 * itemView.resources.displayMetrics.density).toInt()
                                )
                            )
                            .into(cardCover)
                    } else {
                        cardCover.visibility = View.GONE
                    }
                } else {
                    subjectCard.visibility = View.GONE
                }
            }
        }

        /**
         * 文章卡片：用 content.ext.slug（文章 id）拉取文章详情
         * （POST post/search?sortType=DESC，body {"oids":[...]}），
         * 填充通知自带的 compact 卡片（封面 + 标题 + 统计），无 tag 等额外元素
         */
        private fun bindArticleCard(item: NotificationItem) {
            // slug 优先取 content.ext.slug；v3 的条目可从 url（/post/{slug}）直接提取
            val slug = item.content?.ext?.slug?.takeIf { it.isNotBlank() }
                ?: item.url?.takeIf { it.startsWith("/post/") }
                    ?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            val subjectOid = item.subjectOid?.takeIf { it.isNotBlank() }
            val fallbackTitle = item.subjectOutline?.takeIf { it.isNotBlank() }
                ?: item.content?.subjectOutline

            // slug（UUID 格式）与 subjectOid（Mongo id 格式）都尝试，兼容两种 id
            val oids = listOfNotNull(slug, subjectOid).distinct()
            // 先用现有 id 兜底供点击跳转，拉到详情后升级为 article.oid
            cardArticleOid = oids.firstOrNull()
            if (oids.isEmpty()) {
                showArticleCard(fallbackTitle, null)
                return
            }
            val cacheKey = oids.first()
            articleCache[cacheKey]?.let { article ->
                showArticleCard(fallbackTitle, article)
                return
            }

            // 未命中缓存时先显示标题兜底，且同一文章只允许一个请求进行中。
            showArticleCard(fallbackTitle, null)
            if (!loadingArticleIds.add(cacheKey)) return
            Log.d("Message", "拉取文章卡片详情 ids=$oids")

            val token = bindSeq
            thread {
                try {
                    val url = "https://community-web.ccw.site/post/search?sortType=DESC"
                    val jsonBody = """{"oids": ${gson.toJson(oids)}}""".trimIndent()
                    val request = Request.Builder()
                        .url(url)
                        .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .addHeader("Content-Type", "application/json")
                        .build()
                    client.newCall(request).execute().use { response ->
                        val json = response.body?.string()
                        if (response.isSuccessful && json != null) {
                            val type = object : TypeToken<ArticleSearchResponse>() {}.type
                            val result: ArticleSearchResponse = gson.fromJson(json, type)
                            result.body?.data?.firstOrNull()?.let { article ->
                                articleCache[cacheKey] = article
                                if (article.oid.isNotBlank()) cardArticleOid = article.oid
                                itemView.post {
                                    if (token == bindSeq) showArticleCard(fallbackTitle, article)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("Message", "加载文章详情失败：${e.message}")
                } finally {
                    loadingArticleIds.remove(cacheKey)
                }
            }
        }

        private fun showArticleCard(fallbackTitle: String?, article: Article?) {
            subjectCard.visibility = View.VISIBLE
            if (article?.oid?.isNotBlank() == true) cardArticleOid = article.oid
            val coverUrl = article?.featureImage?.url
            val title = article?.title?.takeIf { it.isNotBlank() } ?: fallbackTitle ?: "无标题"
            val stats = article?.let(::buildArticleStats).orEmpty()

            cardTitle.text = title
            cardTitle.visibility = View.VISIBLE
            cardStats.text = stats
            cardStats.visibility = if (stats.isBlank()) View.GONE else View.VISIBLE
            if (coverUrl.isNullOrBlank()) {
                Glide.with(itemView.context).clear(cardCover)
                cardCover.visibility = View.GONE
            } else {
                cardCover.visibility = View.VISIBLE
                Glide.with(itemView.context)
                    .load(coverUrl)
                    .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                    .transform(
                        CenterCrop(),
                        RoundedCorners(
                            (6 * itemView.resources.displayMetrics.density).toInt()
                        )
                    )
                    .into(cardCover)
            }
        }

        private fun buildArticleStats(article: Article): String {
            val parts = mutableListOf<String>()
            if (article.viewCount > 0) parts.add("${formatCount(article.viewCount)}浏览")
            if (article.likeCount > 0) parts.add("${formatCount(article.likeCount)}赞")
            if (article.commentCount > 0) parts.add("${formatCount(article.commentCount)}评论")
            return parts.joinToString(" · ")
        }

        // ===================== 文案构建 =====================

        private fun buildContent(item: NotificationItem, category: String): CharSequence {
            val type = item.subjectType ?: item.content?.subjectType ?: "CREATION"
            val subjectLabel = when {
                type.equals("ARTICLE", true) || type.equals("POST", true) -> "文章"
                type.equals("EXTENSION", true) -> "拓展"
                else -> "作品"
            }
            val comment = (item.comment?.takeIf { it.isNotBlank() }
                ?: item.content?.comments?.takeIf { it.isNotBlank() })?.let(::cleanTagResidue)
            val message = item.message?.takeIf { it.isNotBlank() }?.let(::cleanTagResidue)

            return when {
                // PROFILE_LEAVE_WORDS：不显示正文内容，由 replyContent 和 quoteContainer 分别显示
                category == "PROFILE_LEAVE_WORDS" -> ""

                // 点赞评论/回复（v3 新增，内容互动分组）：主行只显示动作，
                // 被赞的评论内容由下方引用卡展示；被赞对象有父评论时为「回复」
                category == "COMMENT_LIKED" -> {
                    val likedReply = item.target?.parentCommentId?.takeIf { it.isNotBlank() } != null
                    if (likedReply) "赞了你的回复" else "赞了你的评论"
                }

                category == "CREATION_LIKED" || category == "ARTICLE_LIKED" ||
                        category == "POST_LIKED" ->
                    "赞了你的$subjectLabel"

                // 收藏：统一显示短句「收藏了你的作品/文章」（不渲染服务端的完整 HTML 长句）
                category == "CREATION_FAVORITE" || category == "ARTICLE_FAVORITE" ||
                        category == "CREATION_FAVORITED" || category == "ARTICLE_FAVORITED" -> {
                    "收藏了你的$subjectLabel"
                }

                // 素材市场（ASSET_MARKET）：服务端未带完整文案（comment/message 均为空），本地拼接
                category == "ASSET_MARKET_PURCHASED" -> {
                    if (comment != null) safeHtmlToSpanned(comment)
                    else {
                        val assetName = item.subjectOutline?.takeIf { it.isNotBlank() }
                            ?: item.content?.subjectOutline?.takeIf { it.isNotBlank() }
                            ?: "未知素材"
                        val senderName = item.senderName?.takeIf { it.isNotBlank() }
                            ?: item.senderInfo?.name?.takeIf { it.isNotBlank() }
                            ?: item.content?.sender?.takeIf { it.isNotBlank() }
                            ?: "未知用户"
                        "你的素材 $assetName 被 $senderName 加入了背包"
                    }
                }

                category == "POST_COMMENT" -> {
                    // 不显示「回复了我在《标题》文章里的评论」开头；回复内容由下方 replyContent 展示
                    ""
                }

                category == "EXTENSION_COMMENT_REPLIED" -> {
                    // 主行显示被评论的拓展名（subjectOutline，如《白猫的HTML》）；
                    // 回复内容由 replyContent 展示，被回复的原评测由 quoteContainer 展示
                    val extName = item.subjectOutline?.takeIf { it.isNotBlank() }
                        ?: item.content?.subjectOutline?.takeIf { it.isNotBlank() }
                        ?: "拓展"
                    "评论了拓展《$extName》"
                }

                category == "CREATION_COMMENT_REPLIED" || category == "ARTICLE_COMMENT_REPLIED" ||
                        category == "CREATION_COMMENTED" || category == "ARTICLE_COMMENTED" -> {
                    // 主行不再显示「评论了作品：xxx」——回复内容由下方 replyContent 单独展示
                    // （避免同一条评论内容重复出现两遍），被回复的原评论由 quoteContainer 展示
                    ""
                }

                category == "CREATION_SHARE" -> "分享了作品"

                category == "FOLLOWED" -> {
                    if (comment != null) safeHtmlToSpanned(comment) else "关注了你"
                }

                // 其他：优先 message 后 comment；服务端系统/社区类文案多为 HTML（公告、精选通知等），
                // 含标签时走 HTML 安全渲染，否则按 markdown 渲染（防止原始 ![]() 语法外露）
                else -> {
                    val text = message?.takeIf { it.isNotBlank() }
                        ?: comment?.takeIf { it.isNotBlank() }
                        ?: return ""
                    if (looksLikeHtml(text)) safeHtmlToSpanned(text) else renderMarkdown(text)
                }
            }
        }

        /** 粗判服务端文案是否为 HTML（系统/社区通知常见标签） */
        private fun looksLikeHtml(text: String): Boolean =
            text.contains("<a ") || text.contains("<br") || text.contains("<table") ||
                    text.contains("<b>") || text.contains("<img") || text.contains("<font")

        /** 系统通知 Tab：正文里的站内链接（作品/文章/用户/墙裂推荐/联机）可点击跳转，其余保持纯文本 */
        private fun systemLinkOptions(): Pair<((String) -> Unit)?, ((String) -> Boolean)?> {
            if (!enableSystemLinks) return null to null
            val onClick: (String) -> Unit = { url ->
                val ctx = itemView.context
                if (!SiteLinkRouter.handle(ctx, url)) {
                    Toast.makeText(ctx, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
                }
            }
            val filter: (String) -> Boolean = { url -> SiteLinkRouter.isNotificationSupported(url) }
            return onClick to filter
        }

        /** 渲染 markdown（共享 MarkdownRenderer：Markdown → HTML → 安全显示，支持图片） */
        private fun renderMarkdown(markdown: String, targetTv: TextView = content): Spanned {
            val (onLinkClick, linkFilter) = systemLinkOptions()
            val text = blockifyImages(markdown)
            return MarkdownRenderer.render(
                text, targetTv, onLinkClick = onLinkClick, linkFilter = linkFilter
            )
        }

        /**
         * 图片单独成行。
         *
         * 图片按行高参与排版（最高 240dp），内联在文字中间会把整行撑到图片那么高：
         * 同一行的文字被挤到行底、图片从行顶往下画，视觉上就是「图片压住文字 + 大片空白」。
         * 这里在图片语法前后各补一个换行，让每张图独占一行；顺带清掉行首缩进
         * （服务端文案里图片前常带空格，会多出一个空行）。
         */
        private fun blockifyImages(markdown: String): String = markdown
            .replace(Regex("(?m)^[ \\t]*(?=!\\[|<img\\b)"), "")
            .replace(Regex("(!\\[[^\\]]*]\\([^)]*\\)|<img\\b[^>]*>)"), "\n$1\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim('\n', ' ', '\t')

        /** 渲染 HTML（共享 MarkdownRenderer：安全显示、防注入） */
        private fun safeHtmlToSpanned(html: String, targetTv: TextView = content): Spanned {
            val (onLinkClick, linkFilter) = systemLinkOptions()
            return MarkdownRenderer.renderHtml(
                html, targetTv, onLinkClick = onLinkClick, linkFilter = linkFilter
            )
        }

        // ===================== 卡片数据 =====================

        private fun buildStats(info: NotificationCreationInfo): String {
            val parts = mutableListOf<String>()
            if (info.viewCount > 0) parts.add("${formatCount(info.viewCount)}浏览")
            if (info.likeCount > 0) parts.add("${formatCount(info.likeCount)}赞")
            if (info.commentCount > 0) parts.add("${formatCount(info.commentCount)}评论")
            return parts.joinToString(" · ")
        }
    }

    // ===================== 合并条目（点赞/收藏同一作品） =====================

    inner class MergedViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val avatars: LinearLayout = itemView.findViewById(R.id.ll_merged_avatars)
        private val name: TextView = itemView.findViewById(R.id.tv_merged_name)
        private val time: TextView = itemView.findViewById(R.id.tv_merged_time)
        private val content: TextView = itemView.findViewById(R.id.tv_merged_content)
        private val quoteContainer: LinearLayout = itemView.findViewById(R.id.ll_merged_quote)
        private val quoteText: TextView = itemView.findViewById(R.id.tv_merged_quote)
        private val subjectCard: LinearLayout = itemView.findViewById(R.id.ll_merged_subject)
        private val cardCover: ImageView = itemView.findViewById(R.id.iv_merged_card_cover)
        private val cardTitle: TextView = itemView.findViewById(R.id.tv_merged_card_title)
        private val cardStats: TextView = itemView.findViewById(R.id.tv_merged_card_stats)

        /** 每次 bind 递增：复用后过期的文章详情回调不再改卡片 */
        private var bindSeq = 0L

        init {
            // 封面按圆角轮廓裁切：背景/占位图/图片统一为圆角矩形
            cardCover.clipToOutline = true
        }

        /** 展开该合并组为逐条展示（本会话内保留，重新加载列表后恢复合并） */
        private fun expand(group: DisplayEntry.Merged) {
            expandedKeys.add(group.key)
            rebuildDisplay()
            notifyDataSetChanged()
        }

        /** 每次 bind 递增：ViewHolder 复用后，过期的 name.post 回调不再改文本 */
        private var nameBindSeq = 0L

        /**
         * 「昵称 + 等 N 人」按可用像素宽度截断：昵称从尾部逐字回退并补 …，
         * 截断计算预留了后缀与省略号的宽度，保证「等 N 人」永远完整。
         */
        private fun fitNameText(base: String, suffix: String, availablePx: Int): String {
            val paint = name.paint
            val suffixWidth = if (suffix.isNotEmpty()) paint.measureText(suffix) else 0f
            val ellipsisWidth = paint.measureText("…")
            var body = base
            var truncated = false
            while (body.isNotEmpty() &&
                paint.measureText(body) + suffixWidth + ellipsisWidth > availablePx
            ) {
                body = body.dropLast(1)
                truncated = true
            }
            return if (truncated) body.trimEnd() + "…" + suffix else base + suffix
        }

        fun bind(group: DisplayEntry.Merged) {
            // 组内按时间降序重排：时间/昵称/头像一律取最新的消息
            val items = group.items.sortedByDescending { it.createdAtMs }
            val first = items.first()
            val category = group.category
            val type = first.subjectType ?: "CREATION"
            val subjectLabel = when {
                type.equals("ARTICLE", true) || type.equals("POST", true) -> "文章"
                type.equals("EXTENSION", true) -> "拓展"
                else -> "作品"
            }
            val actionText = when {
                // 点赞评论/回复：主行动作与单条渲染一致，被赞评论内容在引用卡展示
                category == "COMMENT_LIKED" ->
                    if (first.target?.parentCommentId?.takeIf { it.isNotBlank() } != null) "赞了你的回复"
                    else "赞了你的评论"
                category.endsWith("_FAVORITE") -> "收藏了你的$subjectLabel"
                else -> "赞了你的$subjectLabel"
            }

            // 发送者头像堆叠：前 4 个重叠圆头像（+ 多人时一个灰色数字圆，点击展开）
            avatars.removeAllViews()
            val density = itemView.resources.displayMetrics.density
            val avatarSize = (26 * density).toInt()
            val avatarUrls = items.mapNotNull { entry ->
                entry.senderInfo?.avatar?.takeIf { a -> a.isNotBlank() }
                    ?: entry.avatar?.takeIf { a -> a.isNotBlank() }
            }.distinct().take(MAX_MERGE_AVATARS)
            avatarUrls.forEachIndexed { index, url ->
                val iv = ImageView(itemView.context)
                val lp = LinearLayout.LayoutParams(avatarSize, avatarSize)
                if (index > 0) lp.marginStart = -(9 * density).toInt()
                iv.layoutParams = lp
                iv.scaleType = ImageView.ScaleType.CENTER_CROP
                // 圆形底做描边圈，内边距让头像与圈之间留出 1dp 缝隙
                iv.background = ContextCompat.getDrawable(itemView.context, R.drawable.bg_circle_card)
                val pad = (1 * density).toInt()
                iv.setPadding(pad, pad, pad, pad)
                iv.contentDescription = null
                Glide.with(itemView.context)
                    .load(url)
                    .placeholder(ThemePlaceholder.drawable(itemView.context, R.drawable.bg_avatar_placeholder))
                    .circleCrop()
                    .into(iv)
                avatars.addView(iv)
            }
            // 灰色数字圆：5 人及以下不显示；超过 5 人时展示总条数，点击展开为逐条
            if (items.size > 5) {
                val countView = TextView(itemView.context)
                val countLp = LinearLayout.LayoutParams(avatarSize, avatarSize)
                countLp.marginStart = -(9 * density).toInt()
                countView.layoutParams = countLp
                countView.background = ContextCompat.getDrawable(itemView.context, R.drawable.bg_avatar_placeholder)
                countView.gravity = android.view.Gravity.CENTER
                countView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f)
                countView.setTypeface(countView.typeface, Typeface.BOLD)
                countView.setTextColor(ContextCompat.getColor(itemView.context, R.color.text_primary))
                countView.text = items.size.toString()
                countView.contentDescription = "共${items.size}条，点击展开"
                countView.setOnClickListener { expand(group) }
                avatars.addView(countView)
            }

            // 昵称：「名字、名字 等 N 人」整体一行；昵称过长时按可用宽度测量截断（前缀+…），
            // 截断计算预留了「 等 N 人」的宽度，保证后缀永远完整接在昵称后面
            val names = items.mapNotNull { entry ->
                entry.senderName?.takeIf { s -> s.isNotBlank() }
                    ?: entry.senderInfo?.name?.takeIf { s -> s.isNotBlank() }
            }.distinct()
            val shownNames = names.take(2).joinToString("、") { n ->
                if (n.length > MAX_NAME_CHARS) n.take(NAME_TRUNCATE_PREFIX) + "…" else n
            }.ifBlank { "未知用户" }
            val inlineSuffix = if (items.size > 2) " 等 ${items.size} 人" else ""
            // 首帧先按估算宽度截断（屏宽 - 页面/卡片内边距(32dp+32dp) - 头像堆叠实际宽
            // - 昵称列左间距(10dp)，再多留 16dp 安全余量），避免布局前闪现过长文本
            nameBindSeq++
            val seq = nameBindSeq
            val clusterViewCount = avatarUrls.size + if (items.size > 5) 1 else 0
            val clusterWidth = if (clusterViewCount > 0) {
                avatarSize + ((clusterViewCount - 1) * (avatarSize - (9 * density)).toInt())
            } else 0
            val estimatedWidth = (itemView.resources.displayMetrics.widthPixels
                    - ((32 + 32 + 10 + 16) * density).toInt() - clusterWidth).coerceAtLeast(0)
            name.text = fitNameText(shownNames, inlineSuffix, estimatedWidth)
            // 布局完成后用 TextView 真实宽度精确重算：
            // 估算在真机上可能偏大（字号缩放/字体差异），偏大会让 TextView 自带省略号
            // 把「等 N 人」截掉，这里按实测宽度兜底修正
            name.post {
                if (seq != nameBindSeq || name.width <= 0) return@post
                val realWidth = name.width - name.paddingLeft - name.paddingRight
                name.text = fitNameText(shownNames, inlineSuffix, realWidth)
            }
            // 合并条目时间取组内最新一条（列表按时间倒序，即首条）
            time.text = formatRelativeTime(first.createdAtMs)

            // 正文：动作 + 作品标题（标题加粗、主题色强调）
            val title = first.subjectOutline?.takeIf { it.isNotBlank() }
                ?: first.creationInfo?.title?.takeIf { it.isNotBlank() }
                ?: first.articleInfo?.title?.takeIf { it.isNotBlank() }
                ?: ""
            val contentBuilder = SpannableStringBuilder(actionText)
            if (title.isNotBlank()) {
                contentBuilder.append(" ").append(title)
                val start = contentBuilder.length - title.length
                contentBuilder.setSpan(
                    StyleSpan(Typeface.BOLD), start, contentBuilder.length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                contentBuilder.setSpan(
                    ForegroundColorSpan(ContextCompat.getColor(itemView.context, R.color.text_primary)),
                    start, contentBuilder.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            content.text = contentBuilder

            // 引用卡：点赞评论合并组展示被赞的评论内容（组内按同一评论分组，内容一致）
            if (category == "COMMENT_LIKED") {
                val quote = first.comment?.takeIf { it.isNotBlank() }?.let(::cleanTagResidue)
                if (quote != null) {
                    quoteContainer.visibility = View.VISIBLE
                    quoteText.text = MarkdownRenderer.render(quote, quoteText, onLinkClick = null, linkFilter = null)
                } else {
                    quoteContainer.visibility = View.GONE
                }
            } else {
                quoteContainer.visibility = View.GONE
            }

            // 作品/文章卡片：creationInfo 直接渲染；POST/ARTICLE 维度（点赞评论、文章点赞等）
            // 没有 creationInfo，用 post/search 拉文章详情填充
            val cardInfo = first.creationInfo ?: first.articleInfo
            val isArticleSubject = type.equals("POST", true) || type.equals("ARTICLE", true)
            if (cardInfo != null) {
                val cardTitleText = cardInfo.title?.takeIf { it.isNotBlank() }
                val cardCoverUrl = cardInfo.latestCoverLink?.takeIf { it.isNotBlank() }
                if (cardTitleText != null || cardCoverUrl != null) {
                    subjectCard.visibility = View.VISIBLE
                    if (cardTitleText != null) {
                        cardTitle.text = cardTitleText
                        cardTitle.visibility = View.VISIBLE
                    } else {
                        cardTitle.visibility = View.GONE
                    }
                    val stats = buildStats(cardInfo)
                    cardStats.text = stats
                    cardStats.visibility = if (stats.isBlank()) View.GONE else View.VISIBLE
                    if (cardCoverUrl != null) {
                        cardCover.visibility = View.VISIBLE
                        Glide.with(itemView.context)
                            .load(cardCoverUrl)
                            .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                            .transform(CenterCrop(), RoundedCorners((6 * density).toInt()))
                            .into(cardCover)
                    } else {
                        cardCover.visibility = View.GONE
                    }
                } else {
                    subjectCard.visibility = View.GONE
                }
            } else if (isArticleSubject) {
                bindMergedArticleCard(first)
            } else {
                subjectCard.visibility = View.GONE
            }

            // 整行点击：跳转对应作品/文章详情（合并条目不提供回复入口）
            val subjectOid = first.subjectOid?.takeIf { it.isNotBlank() }
            itemView.setOnClickListener {
                when {
                    subjectOid == null -> Unit
                    type.equals("POST", true) || type.equals("ARTICLE", true) -> onArticleClick(subjectOid)
                    else -> onCreationClick(subjectOid)
                }
            }
        }

        /**
         * 合并条目的文章卡片：creationInfo 缺失时（点赞评论、文章点赞等 POST/ARTICLE 维度消息）
         * 用 url 里的 slug / subjectOid 走 post/search 拉文章详情；命中缓存直接渲染。
         */
        private fun bindMergedArticleCard(item: NotificationItem) {
            val slug = item.content?.ext?.slug?.takeIf { it.isNotBlank() }
                ?: item.url?.takeIf { it.startsWith("/post/") }
                    ?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            val subjectOid = item.subjectOid?.takeIf { it.isNotBlank() }
            val oids = listOfNotNull(slug, subjectOid).distinct()
            if (oids.isEmpty()) {
                subjectCard.visibility = View.GONE
                return
            }
            val cacheKey = oids.first()
            articleCache[cacheKey]?.let { article ->
                showMergedArticleCard(article)
                return
            }
            // 未命中缓存先不显示卡片，同一文章只允许一个请求进行中
            subjectCard.visibility = View.GONE
            if (!loadingArticleIds.add(cacheKey)) return
            bindSeq++
            val seq = bindSeq
            thread {
                try {
                    val url = "https://community-web.ccw.site/post/search?sortType=DESC"
                    val jsonBody = """{"oids": ${gson.toJson(oids)}}""".trimIndent()
                    val request = Request.Builder()
                        .url(url)
                        .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                        .addHeader("Content-Type", "application/json")
                        .build()
                    client.newCall(request).execute().use { response ->
                        val json = response.body?.string()
                        if (response.isSuccessful && json != null) {
                            val type = object : TypeToken<ArticleSearchResponse>() {}.type
                            val result: ArticleSearchResponse = gson.fromJson(json, type)
                            result.body?.data?.firstOrNull()?.let { article ->
                                articleCache[cacheKey] = article
                                itemView.post {
                                    if (seq == bindSeq) showMergedArticleCard(article)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.e("Message", "加载文章详情失败：${e.message}")
                } finally {
                    loadingArticleIds.remove(cacheKey)
                }
            }
        }

        private fun showMergedArticleCard(article: Article) {
            subjectCard.visibility = View.VISIBLE
            val coverUrl = article.featureImage?.url
            cardTitle.text = article.title?.takeIf { it.isNotBlank() } ?: "无标题"
            cardTitle.visibility = View.VISIBLE
            val stats = buildArticleStats(article)
            cardStats.text = stats
            cardStats.visibility = if (stats.isBlank()) View.GONE else View.VISIBLE
            if (coverUrl.isNullOrBlank()) {
                Glide.with(itemView.context).clear(cardCover)
                cardCover.visibility = View.GONE
            } else {
                cardCover.visibility = View.VISIBLE
                Glide.with(itemView.context)
                    .load(coverUrl)
                    .placeholder(ThemePlaceholder.color(itemView.context, R.color.divider))
                    .transform(CenterCrop(), RoundedCorners((6 * itemView.resources.displayMetrics.density).toInt()))
                    .into(cardCover)
            }
        }

        private fun buildArticleStats(article: Article): String {
            val parts = mutableListOf<String>()
            if (article.viewCount > 0) parts.add("${formatCount(article.viewCount)}浏览")
            if (article.likeCount > 0) parts.add("${formatCount(article.likeCount)}赞")
            if (article.commentCount > 0) parts.add("${formatCount(article.commentCount)}评论")
            return parts.joinToString(" · ")
        }

        private fun buildStats(info: NotificationCreationInfo): String {
            val parts = mutableListOf<String>()
            if (info.viewCount > 0) parts.add("${formatCount(info.viewCount)}浏览")
            if (info.likeCount > 0) parts.add("${formatCount(info.likeCount)}赞")
            if (info.commentCount > 0) parts.add("${formatCount(info.commentCount)}评论")
            return parts.joinToString(" · ")
        }
    }

    companion object {
        private val gson = Gson()
        private val client = OkHttpClient.Builder()
            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()

        /**
         * 服务端通知文案偶发的标签残片：换行/分隔线标签（<br/>、<hr/>）在服务端生成文案时
         * 被截掉开头（"<b"/"<h"）只剩 "r/>"，Html 解析时它跟在 "<b>" 类开标签后会被当正文
         * 渲染出来（常出现在文案末尾）。渲染前把残片清掉。
         */
        private val TAG_RESIDUE_REGEX = Regex("(?<![A-Za-z0-9])r/>")

        private fun cleanTagResidue(text: String): String = text.replace(TAG_RESIDUE_REGEX, "")

        /** 相对时间：刚刚 / x分钟前 / x小时前 / x天前 / 日期 */
        fun formatRelativeTime(timestamp: Long): String {
            if (timestamp <= 0) return ""
            val now = System.currentTimeMillis()
            val diff = now - timestamp
            val minute = 60_000L
            val hour = 60 * minute
            val day = 24 * hour
            return when {
                diff < minute -> "刚刚"
                diff < hour -> "${diff / minute}分钟前"
                diff < day -> "${diff / hour}小时前"
                diff < 7 * day -> "${diff / day}天前"
                else -> SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date(timestamp))
            }
        }

        /** 数量缩写：1234 -> 1.2k，23456 -> 2.3w，1234567 -> 1.2m */
        fun formatCount(count: Int): String {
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
}
