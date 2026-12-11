package com.samable.ccw_mobile.ui.article

import android.content.Context
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.StudentOverview
import com.samable.ccw_mobile.model.UserSimple
import com.samable.ccw_mobile.ui.search.SearchCardBinder
import com.samable.ccw_mobile.ui.search.SearchCardImageLoader
import com.samable.ccw_mobile.utils.CommunityApi
import com.samable.ccw_mobile.utils.CookieManager
import com.samable.ccw_mobile.utils.FollowManager
import org.json.JSONObject
import kotlin.concurrent.thread

/**
 * 正文里的「作品卡片 / 用户卡片」支持。
 *
 * ## 数据格式（与网页端编辑器的实体一致）
 * - 作品卡片：entity type `project`，data `{creationId, projectType}`，mutability IMMUTABLE
 * - 用户卡片：entity type `user`，data `{userId, userType:"RICH"}`，mutability MUTABLE
 * - `projectType`（网页端编辑器的四种展示类型）：[TYPE_TEXT_LINK]/[TYPE_WORK_CARD] 用普通作品卡，
 *   [TYPE_STAGE_CARD]/[TYPE_TUTORIAL_EXAMPLE] 用大作品卡（`item_work_card_large`）；
 *   网页端插入未选类型时是 DEFAULT，兼容按普通卡处理。
 *
 * ## 编辑器里的表达
 * 卡片在正文里落成一行占位文本：
 * `[[card:w|<作品oid>|<标题>|<projectType>]]` / `[[card:u|<用户oid>|<昵称>]]`
 * （作品卡片的类型段可省略，省略按 WORK_CARD），
 * 由 [ArticleEditActivity.buildDraftContent] 转成 atomic 块 + 实体。
 *
 * 显示上不再另开「已插入卡片」区：编辑页与详情页都用 [ArticleCardSpan] 把占位行原地换成
 * 全站内置的 `item_work_card` / `item_user_card`（绑定统一走 SearchCardBinder），
 * 两处共用 [cardGaps] 和同一套渲染参数，不再有文章专用的卡片样式。
 * 编辑页点卡片进编辑面板，详情页点卡片跳转。
 */
object ArticleCards {

    const val WORK = "w"
    const val USER = "u"

    // 作品卡片的展示类型，取值与网页端编辑器一致（entity data.projectType）
    const val TYPE_TEXT_LINK = "TEXT_LINK" // 最小
    const val TYPE_WORK_CARD = "WORK_CARD" // 卡片
    const val TYPE_STAGE_CARD = "STAGE_CARD" // 舞台
    const val TYPE_TUTORIAL_EXAMPLE = "TUTORIAL_EXAMPLE" // 教程示例
    const val TYPE_DEFAULT = "DEFAULT" // 网页端插入后未选类型的默认值

    // 用户卡片的展示类型，取值与网页端编辑器一致（entity data.userType）
    const val UTYPE_TEXT_LINK = "TEXT_LINK" // 文字链
    const val UTYPE_BRIEF = "BRIEF" // 缩略图
    const val UTYPE_NORMAL = "NORMAL" // 小尺寸
    const val UTYPE_RICH = "RICH" // 大尺寸（网页端插入用户卡片时的默认值）
    const val UTYPE_CROSSWISE = "CROSSWISE" // 横向

    /** 编辑页类型选择弹层的选项顺序（文案见 strings.xml 的 article_card_type_*） */
    val WORK_TYPE_OPTIONS = listOf(
        TYPE_TEXT_LINK, TYPE_WORK_CARD, TYPE_STAGE_CARD, TYPE_TUTORIAL_EXAMPLE
    )

    /** 编辑页用户卡片类型选项顺序（文案见 strings.xml 的 article_card_utype_*） */
    val USER_TYPE_OPTIONS = listOf(
        UTYPE_TEXT_LINK, UTYPE_BRIEF, UTYPE_NORMAL, UTYPE_RICH, UTYPE_CROSSWISE
    )

    /** 归一化（按卡片种类）：作品缺失/DEFAULT/未知值按普通卡，用户按大尺寸 RICH */
    fun normalizeType(kind: String, type: String?): String = when (kind) {
        WORK ->
            if (type == TYPE_TEXT_LINK || type == TYPE_STAGE_CARD || type == TYPE_TUTORIAL_EXAMPLE) type
            else TYPE_WORK_CARD
        USER ->
            if (type in USER_TYPE_OPTIONS) type.orEmpty()
            else UTYPE_RICH
        else -> TYPE_WORK_CARD
    }

    /** 大卡片类型（舞台 / 教程示例）用 `item_work_card_large` 渲染 */
    fun isLargeType(type: String?): Boolean =
        type == TYPE_STAGE_CARD || type == TYPE_TUTORIAL_EXAMPLE

    /** 普通作品卡片在正文里的宽度比例（缩窄 + 居中，不占满整行）；大卡片 / 用户卡片占满 */
    const val NORMAL_CARD_WIDTH_FRACTION = 0.7f

    private const val BASE = "https://community-web.ccw.site"

    // 第 4 段（卡片展示类型）用枚举精确匹配：标题里出现 `]` / `|` 也不会被误切。
    // 末尾的对齐段（|left/center/right）是历史格式，解析时容忍但忽略（卡片一律居中）
    private val PLACEHOLDER = Regex(
        "^\\[\\[card:([wu])\\|([^|\\]]*)\\|(.*?)(?:\\|(TEXT_LINK|WORK_CARD|STAGE_CARD|TUTORIAL_EXAMPLE|" +
            "DEFAULT|BRIEF|NORMAL|RICH|CROSSWISE))?(?:\\|(left|center|right))?\\]\\]$"
    )

    data class Ref(val kind: String, val oid: String, val label: String, val type: String = TYPE_WORK_CARD)

    /** 解析单行占位；不是卡片行返回 null */
    fun parsePlaceholder(line: String): Ref? {
        val m = PLACEHOLDER.find(line.trim()) ?: return null
        return Ref(m.groupValues[1], m.groupValues[2], m.groupValues[3], normalizeType(m.groupValues[1], m.groupValues[4]))
    }

    fun placeholder(kind: String, oid: String, label: String, type: String? = null): String {
        val base = "[[card:$kind|$oid|$label"
        // 有类型就带上（作品/用户卡片的展示类型，见 WORK_TYPE_OPTIONS / USER_TYPE_OPTIONS）
        return if (type != null) "$base|${normalizeType(kind, type)}]]" else "$base]]"
    }

    fun key(kind: String, oid: String) = "$kind:$oid"

    /** 卡片展示数据（作品与用户共用一套，用不到的字段留空） */
    data class Info(
        val kind: String,
        val oid: String,
        var title: String = "",
        var cover: String = "",
        var author: String = "",
        var avatar: String = "",
        var views: Int = 0,
        var likes: Int = 0,
        var comments: Int = 0,
        var rank: String = "",
        var bio: String = "",
        var avatarFrame: String = "",
        var creationCount: Int = 0,
        var followerCount: Int = 0,
        var likeCount: Int = 0,
        var loaded: Boolean = false
    )

    // ===================== 数据拉取（后台线程） =====================

    /** 按 oid 拉取卡片数据；失败返回 null */
    fun fetch(token: String, kind: String, oid: String): Info? = try {
        if (kind == WORK) fetchWork(token, oid) else fetchUser(token, oid)
    } catch (e: Exception) {
        null
    }

    private fun fetchWork(token: String, oid: String): Info {
        val body = CommunityApi.signedPost(
            token,
            "$BASE/creation/detail",
            JSONObject().apply {
                put("oid", oid)
                put("accessKey", "")
            },
            "加载作品"
        )
        val student = body.optJSONObject("student")
        val release = body.optJSONObject("creationRelease")
        val cover = sequenceOf(
            body.optString("featuredCoverLink"),
            body.optString("latestCoverLink"),
            release?.optString("coverLink").orEmpty()
        ).firstOrNull { it.isNotEmpty() && it != "null" }.orEmpty()
        return Info(
            kind = WORK,
            oid = oid,
            title = body.optString("title").takeIf { it != "null" }.orEmpty(),
            cover = cover,
            author = student?.optString("name")?.takeIf { it != "null" }.orEmpty(),
            avatar = student?.optString("avatar")?.takeIf { it != "null" }.orEmpty(),
            views = body.optInt("viewCount"),
            likes = body.optInt("likeCount"),
            comments = body.optInt("commentCount").takeIf { it > 0 }
                ?: body.optJSONObject("statistics")?.optInt("commentCount") ?: 0,
            rank = body.optString("rank").takeIf { it != "null" }.orEmpty(),
            loaded = true
        )
    }

    private fun fetchUser(token: String, oid: String): Info {
        val profile = runCatching {
            CommunityApi.signedPost(
                token,
                "$BASE/students/profile",
                JSONObject().apply { put("studentOid", oid) },
                "加载用户"
            )
        }.getOrNull()
        val stats = runCatching {
            CommunityApi.signedPost(
                token,
                "$BASE/creation/student/detail",
                JSONObject().apply { put("studentOid", oid) },
                "加载用户统计"
            )
        }.getOrNull()
        // 两个接口都带 name/avatar/bio，互为兜底：profile 偶发失败/缺字段时
        // 用 stats 顶上（stats 失败则统计归零），避免头像或昵称白白空着
        fun pick(key: String): String = sequenceOf(profile, stats)
            .filterNotNull()
            .map { it.optString(key).takeIf { v -> v.isNotEmpty() && v != "null" }.orEmpty() }
            .firstOrNull { it.isNotEmpty() }
            .orEmpty()
        return Info(
            kind = USER,
            oid = oid,
            title = pick("name"),
            bio = pick("bio"),
            avatar = pick("avatar"),
            creationCount = stats?.optInt("creationCount") ?: 0,
            followerCount = stats?.optInt("followerCount") ?: 0,
            likeCount = stats?.optInt("likeCount") ?: 0,
            avatarFrame = pick("virtualValue"),
            loaded = true
        )
    }

    // ===================== 共享缓存 / 预取（正文渲染用） =====================

    /** 已拉取到的卡片数据，key = "w:oid" / "u:oid"；详情页与编辑器共用，避免同一张卡重复打接口 */
    private val infoCache = HashMap<String, Info>()
    private val infoLoading = HashSet<String>()
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 缓存里的卡片数据；还没拉到返回 null */
    fun cached(kind: String, oid: String): Info? = infoCache[key(kind, oid)]

    /**
     * 预取一批卡片数据（后台线程 + 去重）。全部结束后在主线程回调，
     * [onDone] 的 changed 表示是否真的拿到了新数据（没变化就不用重排正文）。
     */
    fun prefetch(context: Context, refs: List<Ref>, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        val token = CookieManager.getToken(app).orEmpty()
        val pending = refs.asSequence()
            .filter { it.oid.isNotEmpty() }
            .distinctBy { key(it.kind, it.oid) }
            .filter { infoCache[key(it.kind, it.oid)]?.loaded != true }
            .filter { infoLoading.add(key(it.kind, it.oid)) }
            .toList()
        if (token.isEmpty() || pending.isEmpty()) {
            onDone(false)
            return
        }
        thread {
            var changed = false
            for (ref in pending) {
                val k = key(ref.kind, ref.oid)
                val info = fetch(token, ref.kind, ref.oid)
                infoLoading.remove(k)
                if (info != null) {
                    infoCache[k] = info
                    changed = true
                }
            }
            mainHandler.post { onDone(changed) }
        }
    }

    // ===================== 内联卡片（完全复用内置卡片样式） =====================

    /** 正文卡片上下留白：编辑页与详情页共用，避免两处各写一套样式参数 */
    fun cardGaps(context: Context): Pair<Int, Int> {
        val d = context.resources.displayMetrics.density
        return (10 * d).toInt() to (16 * d).toInt()
    }

    /**
     * 用 `item_work_card` / `item_work_card_large` / `item_article_link_card` / `item_user_card`
     * 渲染一张卡片，交给 [ArticleCardSpan] 画进正文文字流。
     *
     * [workType] 是作品卡片的展示类型：
     * - 舞台 / 教程示例 → 大卡片 `item_work_card_large`（与动态 / 精选页同款）；
     * - 最小 → `item_article_link_card`（与评论区链接卡片同款：图标 + 作品 + 名称通栏小卡）；
     * - 其余（卡片 / DEFAULT / 用户卡片）→ 普通卡片 `item_work_card` / `item_user_card`。
     *
     * 卡片 View 不会挂到视图树上（它由 span 直接 draw 到 Canvas），所以：
     * - 点击由宿主处理（编辑页按坐标反查 span、详情页用 ClickableSpan），这里不设点击监听；
     * - 封面/头像异步加载完成后通过 [onContentChanged] 通知宿主重绘。
     */
    fun createInlineCard(
        context: Context,
        info: Info,
        workType: String? = null,
        onContentChanged: () -> Unit
    ): View {
        // 与搜索页同一套卡片模板 + 同一套绑定（SearchCardBinder），保证观感一致
        val wrapper = FrameLayout(context)
        val normalized = normalizeType(info.kind, workType)
        val card = when {
            info.kind == USER -> LayoutInflater.from(context).inflate(R.layout.item_user_card, wrapper, false)
            normalized == TYPE_TEXT_LINK -> {
                // 最小：评论区链接卡片同款小卡，只显示作品名，不需要封面加载回调
                LayoutInflater.from(context).inflate(R.layout.item_article_link_card, wrapper, false).also {
                    it.findViewById<TextView>(R.id.tv_link_title).text =
                        info.title.ifBlank { info.oid }
                }
            }
            isLargeType(normalized) -> LayoutInflater.from(context).inflate(R.layout.item_work_card_large, wrapper, false)
            else -> LayoutInflater.from(context).inflate(R.layout.item_work_card, wrapper, false)
        }
        // 最小小卡没有图片，不需要 loader
        val loader: SearchCardImageLoader =
            { view, url, placeholder, circle ->
                loadImage(context, url.orEmpty(), view, placeholder, circle, onContentChanged)
            }
        if (info.kind == WORK) {
            when (normalized) {
                TYPE_TEXT_LINK -> Unit // 上面已绑定
                TYPE_STAGE_CARD, TYPE_TUTORIAL_EXAMPLE ->
                    SearchCardBinder.bindLargeWorkCard(card, info.toCreationSimple(), load = loader)
                else ->
                    // 与搜索页完全同一套绑定参数（含精选角标），不再传文章专用的 showFeatured=false
                    SearchCardBinder.bindWorkCard(card, info.toCreationSimple(), load = loader)
            }
        } else {
            SearchCardBinder.bindUserCard(card, info.toUserSimple(), load = loader)
            // 关注按钮与列表卡片保持同一套外观（图标 / 文字 / 圆角 / 主题色）。
            // 整个卡片是离屏绘制的，没有 View 树来分发按钮点击，按钮本身不挂监听；
            // 点它和点卡片其它位置一样，由宿主统一处理（编辑页弹选项、详情页跳转）。
            val follow = card.findViewById<TextView>(R.id.btn_follow)
            follow.visibility = View.VISIBLE
            FollowManager.applyToButton(follow, FollowManager.cachedStatus(info.oid))
        }
        wrapper.addView(card)
        return wrapper
    }

    private fun Info.toCreationSimple() = CreationSimple(
        oid = oid,
        title = title.ifBlank { null },
        featuredCoverLink = cover.ifBlank { null },
        latestCoverLink = null,
        viewCount = views,
        likeCount = likes,
        commentCount = comments,
        rank = rank.ifBlank { null },
        student = StudentOverview(oid = null, name = author.ifBlank { null }, avatar = avatar.ifBlank { null }),
        studentOid = ""
    )

    private fun Info.toUserSimple() = UserSimple(
        oid = oid,
        name = title.ifBlank { "未知用户" },
        avatar = avatar.ifBlank { null },
        bio = bio,
        creationCount = creationCount,
        followerCount = followerCount,
        likeCount = likeCount,
        virtualValue = avatarFrame.ifBlank { null }
    )

    /**
     * 统一走 Glide，并在图片就绪/失败后通知宿主重绘（卡片不在视图树上，需要手动 invalidate）。
     *
     * 必须用 [CustomTarget] 而不是 `into(imageView)`：卡片 View 由 span 直接画到 Canvas、
     * 从不 attach 到窗口，Glide 的 ViewTarget 会等 view attach 才发起请求——请求永远不开始，
     * 封面/头像就一直停在占位图上。CustomTarget 不依赖视图树，加载完手动 setDrawable 即可。
     */
    private fun loadImage(
        context: Context,
        url: String,
        target: ImageView,
        placeholder: Drawable?,
        circle: Boolean,
        onContentChanged: () -> Unit
    ) {
        // 地址还没拿到（或拉取失败）：直接显示占位图，别让 Glide 拿空串去请求
        if (url.isBlank()) {
            if (placeholder != null) target.setImageDrawable(placeholder)
            return
        }
        if (placeholder != null) target.setImageDrawable(placeholder)
        try {
            val builder = Glide.with(context.applicationContext)
                .asDrawable()
                .load(url)
            if (circle) builder.circleCrop()
            builder.into(object : CustomTarget<Drawable>() {
                override fun onResourceReady(resource: Drawable, transition: Transition<in Drawable>?) {
                    target.setImageDrawable(resource)
                    onContentChanged()
                }

                override fun onLoadFailed(errorDrawable: Drawable?) {
                    (errorDrawable ?: placeholder)?.let { target.setImageDrawable(it) }
                    onContentChanged()
                }

                override fun onLoadCleared(placeholder: Drawable?) {
                    placeholder?.let { target.setImageDrawable(it) }
                }
            })
        } catch (_: Exception) {
            onContentChanged()
        }
    }
}
