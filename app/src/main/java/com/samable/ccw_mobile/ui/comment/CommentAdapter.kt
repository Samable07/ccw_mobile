package com.samable.ccw_mobile.ui.comment

import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.gson.Gson
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.Comment
import com.samable.ccw_mobile.model.CommentPageResponse
import com.samable.ccw_mobile.utils.BadgeHelper
import com.samable.ccw_mobile.utils.MarkdownRenderer
import com.samable.ccw_mobile.utils.SettingsManager
import com.samable.ccw_mobile.utils.TextCopyHelper
import com.samable.ccw_mobile.utils.ThemePlaceholder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 评论列表适配器（个人主页留言板 / 作品详情页评论共用）
 *
 * 含回复展开：POST comment/page?page=N&perPage=10 按 topicId + parentId 拉取子评论。
 */
class CommentAdapter(
    private val data: MutableList<Comment>,
    /** 点击评论者头像/昵称回调（参数为对应评论） */
    private val onCommenterClick: ((Comment) -> Unit)? = null,
    /**
     * 点击"回复"/点击评论回调：target 为被回复对象；
     * rootParentId 非空表示回复的是"评论的回复"（负载需带根评论 parentId），为空表示回复根评论本身。
     */
    private val onReplyClick: ((target: Comment, rootParentId: Long?) -> Unit)? = null,
    private val onImageClick: ((String) -> Unit)? = null
) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 展开状态与已加载回复（按评论 id）——回复作为 item 数据渲染，避免动态 addView 不触发重新测量 */
    private val expandedComments = mutableSetOf<Long>()
    private val loadedReplies = mutableMapOf<Long, List<Comment>>()
    private val replyPages = mutableMapOf<Long, Int>()

    // 回复预取：评论列表就绪后后台静默拉取各评论的回复并入缓存，
    // 用户点"展开回复"时命中缓存就地渲染、不再等网络（缓存与手动加载共用，互不冲突）
    private val prefetchExecutor = java.util.concurrent.Executors.newFixedThreadPool(2)
    /** 已进入预取流程的评论 id（仅在主线程访问） */
    private val prefetchingIds = mutableSetOf<Long>()
    private var appContext: android.content.Context? = null

    /** 顶置评论（weight>0）单独存放，支持分区折叠/展开 */
    private val pinnedComments = mutableListOf<Comment>()
    private var pinnedExpanded = true

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val avatar: ImageView = view.findViewById(R.id.iv_comment_avatar)
        val frame: ImageView = view.findViewById(R.id.iv_comment_frame)
        val name: TextView = view.findViewById(R.id.tv_comment_name)
        val badges: LinearLayout = view.findViewById(R.id.ll_badges)
        val time: TextView = view.findViewById(R.id.tv_comment_time)
        val content: TextView = view.findViewById(R.id.tv_comment_content)
        val like: TextView = view.findViewById(R.id.tv_comment_like)
        val likeIcon: ImageView = view.findViewById(R.id.iv_like_icon)
        val pinnedBadge: TextView = view.findViewById(R.id.tv_comment_pinned)
        val replyIcon: ImageView = view.findViewById(R.id.iv_reply_icon)
        val replyLabel: TextView = view.findViewById(R.id.tv_reply_label)
        val repliesToggle: TextView = view.findViewById(R.id.tv_replies_toggle)
        val repliesCollapse: TextView = view.findViewById(R.id.tv_replies_collapse)
        val repliesContainer: LinearLayout = view.findViewById(R.id.ll_replies)
    }

    /** 顶置分区 header：一行标题 + 折叠/展开箭头 */
    class PinnedHeaderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.tv_pinned_header_title)
        val arrow: ImageView = view.findViewById(R.id.iv_pinned_arrow)
        /** 首次绑定不做旋转动画，避免列表初次出现时箭头空转 */
        var arrowBound = false
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == TYPE_PINNED_HEADER) {
            val headerView = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_pinned_header, parent, false)
            val headerHolder = PinnedHeaderViewHolder(headerView)
            headerHolder.itemView.setOnClickListener {
                val wasExpanded = pinnedExpanded
                pinnedExpanded = !pinnedExpanded
                // 局部范围通知（而非整表刷新）：被收起的顶置评论淡出、下方评论平滑上移，
                // 展开时反向（淡入 + 下移），动画由 RecyclerView 的 DefaultItemAnimator 驱动
                if (pinnedComments.isNotEmpty()) {
                    if (wasExpanded) {
                        notifyItemRangeRemoved(1, pinnedComments.size)
                    } else {
                        notifyItemRangeInserted(1, pinnedComments.size)
                    }
                }
                // 刷新 header 文案与箭头（带 payload 复用同一 holder，避免交叉淡出闪烁）
                notifyItemChanged(0, "toggle")
            }
            return headerHolder
        }
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_comment, parent, false)
        val holder = ViewHolder(view)

        // 点击评论者头像/昵称跳转主页（监听只设置一次，复用不丢失）
        val commenterListener = View.OnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@OnClickListener
            val comment = commentAt(pos) ?: return@OnClickListener
            onCommenterClick?.invoke(comment)
        }
        holder.avatar.setOnClickListener(commenterListener)
        holder.name.setOnClickListener(commenterListener)

        // 点击"回复"：回调给页面进入回复模式（输入框提示回复对象）
        val replyListener = View.OnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@OnClickListener
            val comment = commentAt(pos) ?: return@OnClickListener
            onReplyClick?.invoke(comment, null)
        }
        holder.replyIcon.setOnClickListener(replyListener)
        holder.replyLabel.setOnClickListener(replyListener)

        // 点赞/取消点赞（乐观更新，失败回滚）
        val likeListener = View.OnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@OnClickListener
            val comment = commentAt(pos) ?: return@OnClickListener
            toggleLike(comment, holder.likeIcon, holder.like)
        }
        holder.likeIcon.setOnClickListener(likeListener)
        holder.like.setOnClickListener(likeListener)

        // 点击评论任意空白处直接回复该评论（头像/昵称/回复钮等子控件自己消费点击，不受影响）
        holder.itemView.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val comment = commentAt(pos) ?: return@setOnClickListener
            onReplyClick?.invoke(comment, null)
        }
        // 内容 TextView 因 movementMethod 自带 clickable，会先于 itemView 消费点击，单独挂监听
        holder.content.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val comment = commentAt(pos) ?: return@setOnClickListener
            onReplyClick?.invoke(comment, null)
        }
        // 长按评论正文：复制该条评论全文（优先于回复点击，不触发回复）
        holder.content.setOnLongClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnLongClickListener true
            val comment = commentAt(pos) ?: return@setOnLongClickListener true
            TextCopyHelper.copyComment(holder.content.context, comment.content)
            true
        }

        // 点击监听只设置一次（RecyclerView 标准做法，避免回收复用后监听丢失）
        holder.repliesToggle.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val comment = commentAt(pos) ?: return@setOnClickListener
            val subSize = comment.subComments?.size ?: 0
            val replyCount = (comment.replyCount ?: subSize).coerceAtLeast(subSize)
            val loaded = (loadedReplies[comment.id] ?: emptyList()).size + subSize
            val expanded = expandedComments.contains(comment.id)
            when {
                // 未展开：已全部加载过就地展开，否则请求下一页
                !expanded -> {
                    if (loaded >= replyCount) {
                        expandedComments.add(comment.id)
                        renderRepliesInPlace(holder, comment)
                    } else {
                        holder.repliesToggle.text = "加载中..."
                        loadReplies(comment, holder)
                    }
                }
                // 已展开且全部加载完（按钮显示"收起回复"）：收起
                loaded >= replyCount -> collapseRepliesInPlace(holder, comment)
                // 已展开但还有更多页（按钮显示"还有 N 条回复，点击展开"）：继续加载
                else -> {
                    holder.repliesToggle.text = "加载中..."
                    loadReplies(comment, holder)
                }
            }
        }
        // 收起楼中楼回复（展开状态下的独立按钮）
        holder.repliesCollapse.setOnClickListener {
            val pos = holder.bindingAdapterPosition
            if (pos == RecyclerView.NO_POSITION) return@setOnClickListener
            val comment = commentAt(pos) ?: return@setOnClickListener
            collapseRepliesInPlace(holder, comment)
        }
        return holder
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder !is ViewHolder) {
            bindPinnedHeader(holder as PinnedHeaderViewHolder)
            return
        }
        val comment = commentAt(position) ?: return

        // 置顶角标（weight>0 显示）
        holder.pinnedBadge.visibility = if (comment.weight > 0) View.VISIBLE else View.GONE

        // 头像
        Glide.with(holder.avatar)
            .load(comment.commenter?.avatar)
            .placeholder(ThemePlaceholder.drawable(holder.avatar.context, R.drawable.bg_circle_card))
            .circleCrop()
            .into(holder.avatar)
        // 头像框（commenter.virtualValue，有则叠加显示）
        val frameUrl = comment.commenter?.virtualValue
        if (!frameUrl.isNullOrEmpty()) {
            holder.frame.visibility = View.VISIBLE
            Glide.with(holder.frame).load(frameUrl).into(holder.frame)
        } else {
            holder.frame.visibility = View.GONE
        }

        // 昵称
        holder.name.text = comment.commenter?.name ?: "匿名用户"

        // 勋章（adorned=true，全部显示；可在设置中隐藏）
        renderBadges(holder.badges, holder.name, comment)

        // 时间
        holder.time.text = formatRelativeTime(comment.createdAt)

        // 内容：评论区只渲染 markdown 图片，其它标记（含表情的「分类名_表情名」下划线）原样显示
        // linkCards：主评论里的站内链接（作品/文章/用户）渲染为可点击的通栏卡片，其余链接显示为下划线蓝链
        holder.content.text = MarkdownRenderer.renderComment(
            comment.content, holder.content, onImageClick, linkCards = true, htmlInfo = comment.ext?.htmlInfo
        )

        // 点赞状态（已点赞显示实心爱心 + 强调色）
        bindLikeState(holder.likeIcon, holder.like, comment)

        // 回复展开/收起（就地渲染，不整表重绑定，避免展开/收起时头像重载闪烁）
        renderRepliesInPlace(holder, comment)
    }

    /** 就地渲染某条评论的回复区（展开则填充回复行并显示"收起"按钮），不触发整表重绑定 */
    private fun renderRepliesInPlace(holder: ViewHolder, comment: Comment) {
        val subReplies = comment.subComments ?: emptyList()
        val replies = (loadedReplies[comment.id] ?: emptyList()) + subReplies
        val replyCount = (comment.replyCount ?: subReplies.size).coerceAtLeast(subReplies.size)
        val expanded = expandedComments.contains(comment.id)

        holder.repliesContainer.removeAllViews()
        if (expanded) {
            replies.forEach { reply -> bindReplyRow(holder.repliesContainer, reply, comment) }
        }

        if (replyCount <= 0) {
            holder.repliesToggle.visibility = View.GONE
            holder.repliesCollapse.visibility = View.GONE
            return
        }
        holder.repliesToggle.visibility = View.VISIBLE
        holder.repliesCollapse.visibility = View.VISIBLE
        when {
            // 未展开：只显示展开按钮
            !expanded -> {
                holder.repliesToggle.text = "还有 $replyCount 条回复，点击展开"
                holder.repliesCollapse.visibility = View.GONE
            }
            // 已全部展开：只显示一个"收起回复"按钮
            replies.size >= replyCount -> {
                holder.repliesToggle.visibility = View.GONE
                holder.repliesCollapse.text = "收起回复"
            }
            // 部分展开：显示"还有 N 条回复，点击展开" + "收起"
            else -> {
                holder.repliesToggle.text = "还有 ${replyCount - replies.size} 条回复，点击展开"
                holder.repliesCollapse.text = "收起"
            }
        }
    }

    /** 就地收起某条评论的回复区（已加载的回复保留在缓存，再次展开无需重新请求） */
    private fun collapseRepliesInPlace(holder: ViewHolder, comment: Comment) {
        expandedComments.remove(comment.id)
        renderRepliesInPlace(holder, comment)
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        appContext = recyclerView.context.applicationContext
        // 调长默认的增删/位移动画时长，让顶置评论收起/展开的淡入淡出 + 位移更明显
        (recyclerView.itemAnimator as? androidx.recyclerview.widget.DefaultItemAnimator)?.apply {
            addDuration = 200
            removeDuration = 200
            moveDuration = 250
        }
    }

    override fun getItemCount(): Int {
        // 无顶置评论：只有普通评论
        if (pinnedComments.isEmpty()) return data.size
        // 有顶置评论：header + （展开时）顶置评论 + 普通评论
        return 1 + (if (pinnedExpanded) pinnedComments.size else 0) + data.size
    }

    override fun getItemViewType(position: Int): Int {
        if (pinnedComments.isEmpty()) return TYPE_NORMAL_COMMENT
        // position 0 恒为 header
        if (position == 0) return TYPE_PINNED_HEADER
        if (pinnedExpanded && position - 1 < pinnedComments.size) return TYPE_PINNED_COMMENT
        return TYPE_NORMAL_COMMENT
    }

    /** 顶置分区 header：显示数量与动作（展开时"收起"、折叠时"展开"），点击切换 */
    private fun bindPinnedHeader(holder: PinnedHeaderViewHolder) {
        holder.title.text = if (pinnedExpanded) "收起置顶评论 ${pinnedComments.size}" else "展开置顶评论 ${pinnedComments.size}"
        // 展开：箭头朝下；折叠：箭头朝右（ic_enter_right 默认朝右，旋转 90° 朝下）
        // 与工程栏折叠箭头一致：切换时带 200ms 旋转动画
        val target = if (pinnedExpanded) 90f else 0f
        if (!holder.arrowBound) {
            holder.arrow.rotation = target
            holder.arrowBound = true
        } else {
            holder.arrow.animate().rotation(target).setDuration(200).start()
        }
    }

    /** 按 RecyclerView position 映射到对应评论（header + 折叠状态影响偏移） */
    private fun commentAt(position: Int): Comment? {
        // 无顶置评论：全部映射到普通评论
        if (pinnedComments.isEmpty()) return data.getOrNull(position)
        if (position == 0) return null // header 位
        val index = position - 1
        // 展开时先映射顶置评论
        if (pinnedExpanded && index < pinnedComments.size) return pinnedComments[index]
        // 折叠时（或已越过顶置区）映射到普通评论
        return data.getOrNull(index - (if (pinnedExpanded) pinnedComments.size else 0))
    }

    /**
     * 追加一页评论：顶置评论（weight>0）聚合到顶置分区（可折叠），普通评论追加到列表尾部。
     * 首页时清空旧数据（重置分页状态）；跨页带去重，避免顶置评论重复插入。
     */
    fun setComments(comments: List<Comment>, isFirstPage: Boolean) {
        // 追加位置：现有全部 item 之后（顶置 header/顶置评论/普通评论都排在新页前面）
        val insertAt = itemCount
        if (isFirstPage) {
            data.clear()
            pinnedComments.clear()
        }
        // 顶置评论（weight>0）聚合到 pinnedComments 并置顶，权重高的在前
        val pinned = comments.filter { it.weight > 0 }
        val normal = comments.filter { it.weight <= 0 }
        if (pinned.isNotEmpty()) {
            val pinnedIds = pinned.mapTo(mutableSetOf()) { it.id }
            pinnedComments.removeAll { it.id in pinnedIds }
            pinnedComments.addAll(0, pinned.sortedByDescending { it.weight })
        }
        data.addAll(normal)
        if (isFirstPage || pinned.isNotEmpty()) {
            // 首页重建，或本页混有顶置评论（会插到列表头部、后续 item 整体位移）：整表刷新
            notifyDataSetChanged()
        } else {
            // 纯追加页只增不改：局部通知只绑定新页 item。整表重绑会把可见 item 全部
            // 重渲染（头像/头像框重载、markdown 重绘），翻页落在快速滑动中时直接掉帧
            notifyItemRangeInserted(insertAt, normal.size)
        }
        // 评论就绪后预取回复，让"展开回复"命中缓存直接显示
        prefetchReplies()
    }

    /**
     * 本地插入一条刚发表的回复：追加到对应父评论的已加载回复尾部，并保证该父评论处于展开状态；
     * 顺把父评论的 replyCount +1，让"还有 N 条回复"文案保持正确。
     */
    fun appendReply(parentId: Long, reply: Comment) {
        // 已插入过（如服务器先返回了同一条）则跳过，避免重复显示
        if ((loadedReplies[parentId] ?: emptyList()).any { it.id == reply.id }) return
        val parent = (pinnedComments + data).firstOrNull { it.id == parentId }
        parent?.let { it.replyCount = (it.replyCount ?: 0) + 1 }
        loadedReplies[parentId] = (loadedReplies[parentId] ?: emptyList()) + reply
        expandedComments.add(parentId)
        notifyDataSetChanged()
    }

    // ===================== 点赞/取消点赞 =====================

    /** 正在发送点赞请求的评论 id，防重复点击 */
    private val likingIds = mutableSetOf<Long>()

    /** 点赞状态渲染：已点赞 = 实心爱心 + 强调色，未点赞 = 描边爱心 + 次要色 */
    private fun bindLikeState(icon: ImageView, countView: TextView, comment: Comment) {
        val ctx = icon.context
        if (comment.liked) {
            icon.setImageResource(R.drawable.ic_like_filled)
            countView.setTextColor(resolveAccent(ctx))
        } else {
            icon.setImageResource(R.drawable.ic_like)
            countView.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.text_secondary))
        }
        countView.text = comment.likeCount.toString()
    }

    private fun resolveAccent(ctx: android.content.Context): Int {
        val tv = android.util.TypedValue()
        ctx.theme.resolveAttribute(R.attr.accentColor, tv, true)
        return tv.data
    }

    /**
     * 点赞/取消点赞：本地乐观更新 UI，请求 comment/like_record/create|delete（带 a/b 签名），
     * 失败时回滚并整体刷新（holder 可能已被复用，不直接改视图）。
     */
    private fun toggleLike(comment: Comment, icon: ImageView, countView: TextView) {
        if (likingIds.contains(comment.id)) return
        val target = !comment.liked
        comment.liked = target
        comment.likeCount = (comment.likeCount + if (target) 1 else -1).coerceAtLeast(0)
        bindLikeState(icon, countView, comment)
        likingIds.add(comment.id)
        val ctx = icon.context
        thread {
            var ok = false
            try {
                val cookie = com.samable.ccw_mobile.utils.CookieManager
                    .getCookieString(ctx)
                    ?: com.samable.ccw_mobile.utils.AbSigner.FALLBACK_COOKIE
                val jsonBody = """{"commentId":${comment.id}}"""
                val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
                val url = if (target) {
                    "https://community-web.ccw.site/comment/like_record/create"
                } else {
                    "https://community-web.ccw.site/comment/like_record/delete"
                }
                val request = Request.Builder()
                    .url(url)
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
                }
            } catch (e: Exception) {
                android.util.Log.e("Comment", "点赞请求失败：${e.message}")
            }
            mainHandler.post {
                likingIds.remove(comment.id)
                if (ok) return@post
                // 失败回滚（notifyDataSetChanged 避免 holder 复用导致改错视图）
                comment.liked = !target
                comment.likeCount = (comment.likeCount + if (target) -1 else 1).coerceAtLeast(0)
                notifyDataSetChanged()
                Toast.makeText(ctx, "点赞操作失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 展开回复（分页）：POST comment/page?page=N&perPage=10（此接口无需登录 token） */
    private fun loadReplies(comment: Comment, holder: ViewHolder) {
        val topicId = comment.topicId.takeIf { it > 0 } ?: comment.topic?.id ?: 0
        if (topicId <= 0) {
            holder.repliesToggle.text = "无法加载回复"
            return
        }
        val nextPage = (replyPages[comment.id] ?: 0) + 1
        android.util.Log.d("Comment", "loadReplies id=${comment.id} topicId=$topicId parentId=${comment.id} page=$nextPage")
        thread {
            val result = fetchRepliesPage(holder.itemView.context, topicId, comment.id, nextPage)
            mainHandler.post {
                if (!result.ok) {
                    holder.repliesToggle.text = "加载失败，点击重试"
                } else if (result.apiCode != null && result.apiCode != "200") {
                    // 接口业务错误：显示真实错误信息，不展开
                    holder.repliesToggle.text = "加载失败：${result.msg ?: "接口错误"}"
                } else if (result.replies.isEmpty() && nextPage == 1) {
                    holder.repliesToggle.text = "暂无回复"
                } else {
                    applyFetchedReplies(comment, nextPage, result.replies)
                    expandedComments.add(comment.id)
                    // holder 仍显示该评论时就地渲染（避免整表重绑定闪烁）；已被复用则整体刷新
                    val pos = holder.bindingAdapterPosition
                    if (pos != RecyclerView.NO_POSITION && commentAt(pos)?.id == comment.id) {
                        renderRepliesInPlace(holder, comment)
                    } else {
                        notifyDataSetChanged()
                    }
                }
            }
        }
    }

    /**
     * 把一页拉取到的回复并入缓存（去重：本地刚发表的回复/subComments 内嵌的回复可能已在）。
     * 只写缓存不动展开状态；全是重复项时仅计入页码（展开文案由 renderRepliesInPlace 重新计算）。
     */
    private fun applyFetchedReplies(comment: Comment, page: Int, newReplies: List<Comment>) {
        val existingIds = (loadedReplies[comment.id] ?: emptyList())
            .mapTo(mutableSetOf()) { it.id }
        comment.subComments?.forEach { existingIds.add(it.id) }
        val deduped = newReplies.filter { existingIds.add(it.id) }
        if (deduped.isNotEmpty()) {
            loadedReplies[comment.id] = (loadedReplies[comment.id] ?: emptyList()) + deduped
            replyPages[comment.id] = page
        }
    }

    // ===================== 回复预取 =====================

    /**
     * 预取所有未加载满回复的根评论：评论列表一就绪就在后台静默分页拉取并入 loadedReplies，
     * 之后点"展开回复"不再等网络、就地直接显示。预取失败静默忽略（点开时仍会实时请求兜底）。
     */
    private fun prefetchReplies() {
        val ctx = appContext ?: return
        (pinnedComments + data).forEach { comment ->
            val subCount = comment.subComments?.size ?: 0
            val replyCount = (comment.replyCount ?: subCount).coerceAtLeast(subCount)
            if (replyCount <= 0) return@forEach
            if ((loadedReplies[comment.id]?.size ?: 0) + subCount >= replyCount) return@forEach
            if (!prefetchingIds.add(comment.id)) return@forEach
            val topicId = comment.topicId.takeIf { it > 0 } ?: comment.topic?.id ?: 0
            if (topicId <= 0) {
                prefetchingIds.remove(comment.id)
                return@forEach
            }
            dispatchPrefetchPage(ctx, comment, topicId, (replyPages[comment.id] ?: 0) + 1)
        }
    }

    /** 预取一页：后台请求，主线程并入缓存；该评论还有剩余回复时链式继续下一页 */
    private fun dispatchPrefetchPage(ctx: android.content.Context, comment: Comment, topicId: Long, page: Int) {
        prefetchExecutor.execute {
            val result = fetchRepliesPage(ctx, topicId, comment.id, page)
            mainHandler.post {
                prefetchingIds.remove(comment.id)
                // 失败/业务错误：放弃本轮预取，交给点开时的实时请求兜底
                if (!result.ok || (result.apiCode != null && result.apiCode != "200")) return@post

                val subCount = comment.subComments?.size ?: 0
                val replyCount = (comment.replyCount ?: subCount).coerceAtLeast(subCount)
                val before = loadedReplies[comment.id]?.size ?: 0
                applyFetchedReplies(comment, page, result.replies)
                val after = loadedReplies[comment.id]?.size ?: 0
                // 本轮有新数据且还没拉满 → 继续预取下一页
                if (after > before && after + subCount < replyCount) {
                    if (prefetchingIds.add(comment.id)) {
                        dispatchPrefetchPage(ctx, comment, topicId, page + 1)
                    }
                }
            }
        }
    }

    /** 请求一页回复（阻塞网络调用，worker 线程执行）；ok=false 表示 HTTP/网络/解析失败 */
    private fun fetchRepliesPage(
        ctx: android.content.Context,
        topicId: Long,
        parentId: Long,
        page: Int
    ): RepliesPage {
        return try {
            val url = "https://community-web.ccw.site/comment/page?page=$page&perPage=10"
            val jsonBody = """{"topicId":$topicId,"parentId":$parentId,"statuses":["PUBLISHED","FOLDED"]}""".trimIndent()
            // 签名与请求须用同一份 Cookie（未登录用假 token 兜底）
            val cookie = com.samable.ccw_mobile.utils.CookieManager
                .getCookieString(ctx)
                ?: com.samable.ccw_mobile.utils.AbSigner.FALLBACK_COOKIE
            val (a, b) = com.samable.ccw_mobile.utils.AbSigner.sign(jsonBody, cookie)
            val request = Request.Builder()
                .url(url)
                .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .addHeader("Cookie", cookie)
                .addHeader("a", a)
                .addHeader("b", b)
                .build()

            client.newCall(request).execute().use { response ->
                val json = response.body?.string()
                if (!response.isSuccessful || json == null) {
                    android.util.Log.e("Comment", "回复接口失败：code=${response.code}")
                    return@use RepliesPage(false, null, null, emptyList())
                }
                val result = gson.fromJson(json, CommentPageResponse::class.java)
                val replies =
                    if (result.code == "200" || result.code == null) result.body?.data ?: emptyList() else emptyList()
                RepliesPage(true, result.code, result.msg, replies)
            }
        } catch (e: Exception) {
            android.util.Log.e("Comment", "加载回复失败：${e.message}")
            RepliesPage(false, null, null, emptyList())
        }
    }

    private class RepliesPage(
        val ok: Boolean,
        val apiCode: String?,
        val msg: String?,
        val replies: List<Comment>
    )

    /**
     * 渲染用户勋章（adorned=true 全部显示）：保持原始宽高比，高度与昵称行对齐；
     * 可在设置中隐藏。评论行与回复行共用。
     */
    private fun renderBadges(container: LinearLayout, nameView: TextView, comment: Comment) {
        val ctx = container.context
        container.removeAllViews()
        container.tag = comment.id
        if (SettingsManager.isUserBadgesHidden(ctx)) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        comment.commenter?.approvalTagRelations
            ?.filter { it.adorned }
            ?.forEach { rel ->
                if (!rel.approvalIconLink.isNullOrEmpty()) {
                    nameView.post {
                        if (container.tag != comment.id) return@post

                        // 延迟执行时页面可能已销毁，跳过避免 Glide.with 崩溃
                        val activity = ctx as? android.app.Activity
                        if (activity != null && (activity.isFinishing || activity.isDestroyed)) return@post

                        val badgeHeight = nameView.height
                        if (badgeHeight <= 0) return@post

                        val iv = ImageView(ctx).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT,
                                badgeHeight
                            ).apply {
                                marginStart = (2 * ctx.resources.displayMetrics.density).toInt()
                            }
                            adjustViewBounds = true
                            scaleType = ImageView.ScaleType.FIT_CENTER
                            contentDescription = rel.approvalTagName ?: "用户勋章"
                            setOnClickListener { v ->
                                BadgeHelper.showBadgePreview(v, rel)
                            }
                        }
                        Glide.with(ctx)
                            .load(rel.approvalIconLink)
                            .fitCenter()
                            .into(iv)
                        container.addView(iv)
                    }
                }
            }
    }

    /** root：所在根评论，回复行再回复时兜底取根评论 id 与其作者信息 */
    private fun bindReplyRow(container: LinearLayout, reply: Comment, root: Comment) {
        val ctx = container.context
        val row = LayoutInflater.from(ctx).inflate(R.layout.item_reply, container, false)
        val avatar = row.findViewById<ImageView>(R.id.iv_reply_avatar)
        val replyFrame = row.findViewById<ImageView>(R.id.iv_reply_frame)
        val name = row.findViewById<TextView>(R.id.tv_reply_name)
        val badges = row.findViewById<LinearLayout>(R.id.ll_reply_badges)
        val time = row.findViewById<TextView>(R.id.tv_reply_time)
        val content = row.findViewById<TextView>(R.id.tv_reply_content)
        val likeCount = row.findViewById<TextView>(R.id.tv_reply_like_count)
        val replyIcon = row.findViewById<ImageView>(R.id.iv_reply_comment_icon)
        val replyLabel = row.findViewById<TextView>(R.id.tv_reply_comment_label)

        Glide.with(avatar)
            .load(reply.commenter?.avatar)
            .placeholder(ThemePlaceholder.drawable(avatar.context, R.drawable.bg_circle_card))
            .circleCrop()
            .into(avatar)
        // 头像框（commenter.virtualValue，有则叠加显示）
        val replyFrameUrl = reply.commenter?.virtualValue
        if (!replyFrameUrl.isNullOrEmpty()) {
            replyFrame.visibility = View.VISIBLE
            Glide.with(replyFrame).load(replyFrameUrl).into(replyFrame)
        } else {
            replyFrame.visibility = View.GONE
        }
        name.text = reply.commenter?.name ?: "匿名用户"
        renderBadges(badges, name, reply)
        time.text = formatRelativeTime(reply.createdAt)
        // 回复内容：同样只渲染图片，其余标记原样显示；楼中楼回复不显示链接卡片，
        // 链接统一显示为带下划线的可点击链接（点击按站内路由/系统浏览器打开）。
        // 仅楼中楼回复（被回复对象不是根评论作者）才显示"回复 @xxx："前缀，@xxx 用主题强调色
        val rendered = MarkdownRenderer.renderComment(
            reply.content, content, onImageClick, linkCards = false, htmlInfo = reply.ext?.htmlInfo
        )
        val receiverName = reply.receiver?.name
        val nested = when {
            reply.replyToId != null && reply.parentId != null -> reply.replyToId != reply.parentId
            else -> reply.receiver?.accountOid != null && reply.receiver?.accountOid != root.commenter?.accountOid
        }
        content.text = if (nested && !receiverName.isNullOrEmpty()) {
            val prefix = "回复 @$receiverName："
            val value = android.util.TypedValue()
            ctx.theme.resolveAttribute(R.attr.accentColor, value, true)
            android.text.SpannableStringBuilder().apply {
                append(android.text.SpannableString(prefix).apply {
                    setSpan(
                        android.text.style.ForegroundColorSpan(value.data),
                        0, prefix.length,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                    )
                })
                append(rendered)
            }
        } else {
            rendered
        }
        likeCount.text = reply.likeCount.toString()
        bindLikeState(
            row.findViewById<ImageView>(R.id.iv_reply_like_icon),
            likeCount,
            reply
        )
        // 点击回复行的点赞图标/数字：点赞/取消点赞（乐观更新，失败回滚）
        val likeIcon = row.findViewById<ImageView>(R.id.iv_reply_like_icon)
        val likeListener = View.OnClickListener { toggleLike(reply, likeIcon, likeCount) }
        likeIcon.setOnClickListener(likeListener)
        likeCount.setOnClickListener(likeListener)

        // 点击回复行头像/昵称进入该用户主页（与根评论行为一致）；
        // 不单独挂监听会冒泡到整行、被当作"回复该回复"处理
        val commenterListener = View.OnClickListener {
            onCommenterClick?.invoke(reply)
        }
        avatar.setOnClickListener(commenterListener)
        name.setOnClickListener(commenterListener)

        // 点击回复行或其"回复"钮：回复这条回复（负载带根评论 parentId + replyToId）
        val replyListener = View.OnClickListener {
            onReplyClick?.invoke(reply, reply.parentId ?: root.id)
        }
        row.setOnClickListener(replyListener)
        replyIcon.setOnClickListener(replyListener)
        replyLabel.setOnClickListener(replyListener)
        // 内容 TextView 因 movementMethod 自带 clickable，会先于 row 消费点击，单独挂监听
        content.setOnClickListener(replyListener)
        // 长按回复正文：复制该条回复全文
        content.setOnLongClickListener {
            TextCopyHelper.copyComment(ctx, reply.content)
            true
        }

        container.addView(row)
    }

    companion object {
        private const val TYPE_PINNED_HEADER = 0
        private const val TYPE_PINNED_COMMENT = 1
        private const val TYPE_NORMAL_COMMENT = 2

        /** 相对时间：刚刚/N分钟前/N小时前/N天前/日期 */
        fun formatRelativeTime(timestamp: Long): String {
            val diff = System.currentTimeMillis() - timestamp
            return when {
                diff < 60_000 -> "刚刚"
                diff < 3_600_000 -> "${diff / 60_000}分钟前"
                diff < 86_400_000 -> "${diff / 3_600_000}小时前"
                diff < 7 * 86_400_000L -> "${diff / 86_400_000}天前"
                else -> java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault())
                    .format(java.util.Date(timestamp))
            }
        }
    }
}
