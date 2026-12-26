package com.samable.ccw_mobile.utils

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.samable.ccw_mobile.MainActivity
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.featured.FeaturedActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.online.OnlineActivity
import com.samable.ccw_mobile.ui.search.SearchActivity
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 站内链接路由：识别 CCW 站内 URL 并跳转到对应原生页面，未命中则回落系统浏览器。
 *
 * 支持的规则：
 * - learn.ccw.site/article/{oid}  → 文章详情
 * - learn.ccw.site/article/{slug}/{oid}  → 文章详情（使用末尾 oid）
 * - learn.ccw.site/post/{slug}、learn.ccw.site/article/story/{slug}  → 文章详情（同上，按 article 处理）
 * - learn.ccw.site/home           → 文章栏目（MainActivity tab）
 * - www.ccw.site/student/{oid}    → 用户主页
 * - www.ccw.site/detail/{oid}     → 作品详情
 * - www.ccw.site/discover         → 搜索页
 * - www.ccw.site/comment          → 墙裂推荐页
 * - www.ccw.site/mmo              → 联机作品页
 * - www.ccw.site/feed             → 动态栏目（MainActivity tab）
 * - www.ccw.site/                 → 首页栏目（MainActivity tab）
 * - ccw.site/s/{code}             → 短链：先解析 302 目标，再按上述规则处理（见 [openOrBrowser]）
 */
object SiteLinkRouter {

    /**
     * learn 域下按文章处理的首段路径。
     * article/story/{slug} 属于 article 的三段形态，由末尾取 oid 的规则覆盖，无需单独列别名。
     */
    private val ARTICLE_PATHS = setOf("article", "post")

    /** 剪贴板可能是一段带链接的文字：从任意文本中提取 http(s) URL */
    private val TEXT_URL_REGEX = Regex("""https?://[^\s<>"'\uFFFC]+""", RegexOption.IGNORE_CASE)

    /** 短链 https://ccw.site/s/{code} 或 https://www.ccw.site/s/{code} */
    private val SHORT_LINK_REGEX = Regex("""https?://(?:www\.)?ccw\.site/s/[A-Za-z0-9]+""", RegexOption.IGNORE_CASE)

    /** 解析短链重定向用：手动只取 302 Location，不跟随下载目标页 */
    private val shortLinkClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    /** URL 尾部常见正文标点（链接本身不会以这些字符结尾） */
    private val TRAILING_PUNCT = ".,;:!?、。，！？）】》\"'"

    /** 已跳转过的剪贴板内容：同一段文字回到主界面时不重复跳转 */
    private var lastHandledClipboardText: String? = null

    /**
     * 系统通知正文里允许超链接跳转的站内链接子集：
     * 作品详情 / 文章详情 / 用户主页 / 墙裂推荐 / 联机作品。
     * 其余站内链接（搜索、栏目 Tab 等）不视为可用链接，正文里保持纯文本。
     */
    fun isNotificationSupported(url: String?): Boolean = when (resolve(url)) {
        is Route.Article, is Route.Homepage, is Route.Creation, Route.Featured, Route.Online -> true
        else -> false
    }

    /** 处理链接：站内链接跳原生页并返回 true；站外或无法识别返回 false（由调用方决定是否用浏览器打开） */
    fun handle(context: Context, url: String?): Boolean {
        val route = resolve(url) ?: return false
        try {
            when (route) {
                is Route.Article -> startActivity(
                    context,
                    Intent(context, ArticleDetailActivity::class.java)
                        .putExtra(ArticleDetailActivity.KEY_ARTICLE_OID, route.oid)
                )

                is Route.Homepage -> startActivity(
                    context,
                    Intent(context, HomepageActivity::class.java)
                        .putExtra(HomepageActivity.KEY_STUDENT_OID, route.oid)
                )

                is Route.Creation -> startActivity(
                    context,
                    Intent(context, CreationDetailActivity::class.java)
                        .putExtra(CreationDetailActivity.KEY_CREATION_OID, route.oid)
                )

                Route.Search -> startActivity(context, Intent(context, SearchActivity::class.java))

                Route.Featured -> startActivity(context, Intent(context, FeaturedActivity::class.java))

                Route.Online -> startActivity(context, Intent(context, OnlineActivity::class.java))

                is Route.Tab -> {
                    val intent = Intent(context, MainActivity::class.java).apply {
                        // 回到已存在的主界面并复用实例，切换栏目而不是新建一个 MainActivity
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                        putExtra(MainActivity.EXTRA_TAB, route.index)
                    }
                    if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                }
            }
            return true
        } catch (e: Exception) {
            return false
        }
    }

    /**
     * 站内链接走原生页，否则用系统浏览器打开。
     * ccw.site 短链（/s/{code}）本身不对应任何原生页：先解析出它 302 到的目标页再按同一规则处理
     * （见 [openShortLink]），作品 / 文章等的分享短链不必再白白跳到浏览器。
     */
    fun openOrBrowser(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        if (handle(context, url)) return
        if (isShortLinkUrl(url)) {
            openShortLink(context, url)
            return
        }
        openInBrowser(context, url)
    }

    /** 用系统浏览器打开；没有可用浏览器时提示 */
    private fun openInBrowser(context: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } catch (e: Exception) {
            Toast.makeText(context, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ===================== 短链点击 =====================

    /** 短链解析结果缓存（短链 → 目标页 URL）：同一条短链再次点击免网络往返 */
    private val shortLinkTargets = ConcurrentHashMap<String, String>()

    /** 正在解析的短链：解析期间的重复点击直接忽略，避免一次点击跳两个页面 */
    private val resolvingShortLinks = ConcurrentHashMap.newKeySet<String>()

    private val mainHandler = Handler(Looper.getMainLooper())

    /**
     * 点击 ccw.site 短链：后台跟随 302 拿到目标页（[resolveShortLink]），目标命中站内规则 →
     * 应用内跳原生页；否则（站外 / 未支持的页面 / 解析失败）→ 把短链原样交给系统浏览器，
     * 由浏览器完成跳转。
     */
    private fun openShortLink(context: Context, shortUrl: String) {
        shortLinkTargets[shortUrl]?.let { target ->
            if (!handle(context, target)) openInBrowser(context, shortUrl)
            return
        }
        if (!resolvingShortLinks.add(shortUrl)) return
        thread {
            val target = resolveShortLink(shortUrl)
            if (target != null) shortLinkTargets[shortUrl] = target
            resolvingShortLinks.remove(shortUrl)
            mainHandler.post {
                // 解析期间宿主页面可能已关闭：退回应用 Context，避免拿失效的页面上下文启动
                val ctx = (context as? Activity)?.takeIf { !it.isFinishing && !it.isDestroyed }
                    ?: context.applicationContext
                if (target == null || !handle(ctx, target)) openInBrowser(ctx, shortUrl)
            }
        }
    }

    /**
     * 从任意文本中找出一条站内可解析链接并直接跳到对应原生页（作品/用户/文章等）。
     * 文本不一定是纯链接（可带前后文字/标点）；站外链接不处理。命中返回 true。
     */
    fun handleText(context: Context, text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        for (match in TEXT_URL_REGEX.findAll(text)) {
            var candidate = match.value
            while (candidate.isNotBlank()) {
                if (resolve(candidate) != null && handle(context, candidate)) return true
                if (candidate.last() !in TRAILING_PUNCT) break
                candidate = candidate.dropLast(1)
            }
        }
        return false
    }

    /** 从文本中提取第一条 ccw.site 短链；没有返回 null */
    fun findShortLink(text: String?): String? {
        if (text.isNullOrBlank()) return null
        return SHORT_LINK_REGEX.find(text)?.value
    }

    /**
     * 解析短链：跟随服务端 302 拿到目标页 URL（如 /student/{oid}?sharer=...）。
     * 阻塞网络调用，需在后台线程执行；失败返回 null。
     */
    fun resolveShortLink(shortUrl: String?): String? {
        if (shortUrl.isNullOrBlank()) return null
        var current = shortUrl.trim()
        return try {
            repeat(4) {
                val request = Request.Builder().url(current).head().build()
                shortLinkClient.newCall(request).execute().use { response ->
                    val location = response.header("Location")?.takeIf { it.isNotBlank() } ?: return null
                    val next = response.request.url.resolve(location)?.toString() ?: return null
                    if (!isShortLinkUrl(next)) return next
                    current = next
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }

    /** 是否仍为 /s/{code} 形态的 ccw.site 短链 */
    private fun isShortLinkUrl(url: String): Boolean {
        val uri = try {
            Uri.parse(url)
        } catch (e: Exception) {
            return false
        }
        val host = uri.host?.lowercase() ?: return false
        if (host != "ccw.site" && !host.endsWith(".ccw.site")) return false
        val segments = uri.pathSegments
        return segments.size >= 2 && segments[0] == "s" && segments[1].isNotBlank()
    }

    /**
     * 读取剪贴板：内容里只要包含一条站内支持的链接，就直接跳到对应原生页（作品/用户/文章等）。
     * 站外链接不处理；命中后记住该段文本，避免每次回到主界面都重复跳转。
     */
    fun handleClipboard(context: Context): Boolean {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return false
        val text = try {
            clipboard.primaryClip?.takeIf { it.itemCount > 0 }
                ?.getItemAt(0)?.coerceToText(context)?.toString()?.trim()
        } catch (_: Exception) {
            null
        }
        if (text.isNullOrBlank() || text == lastHandledClipboardText) return false
        if (handleText(context, text)) {
            lastHandledClipboardText = text
            return true
        }
        return false
    }

    private sealed interface Route {
        data class Article(val oid: String) : Route
        data class Homepage(val oid: String) : Route
        data class Creation(val oid: String) : Route
        data object Search : Route
        data object Featured : Route
        data object Online : Route
        data class Tab(val index: Int) : Route
    }

    /** 解析站内 URL；非站内或未匹配到规则返回 null */
    private fun resolve(url: String?): Route? {
        if (url.isNullOrBlank()) return null
        val uri = try {
            Uri.parse(url)
        } catch (e: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null
        // 只认 ccw.site 及其子域（learn./www./m. 等）
        val host = uri.host?.lowercase() ?: return null
        if (host != "ccw.site" && !host.endsWith(".ccw.site")) return null

        val segments = uri.pathSegments.orEmpty().filter { it.isNotBlank() }
        val first = segments.firstOrNull().orEmpty()
        val second = segments.getOrNull(1).orEmpty()
        val articleOid = if (first in ARTICLE_PATHS && segments.size >= 3) {
            segments.last()
        } else {
            second
        }

        return when {
            payloadHost(host) == "learn" -> when {
                first in ARTICLE_PATHS && articleOid.isNotBlank() -> Route.Article(articleOid)
                first == "home" -> Route.Tab(MainActivity.TAB_ARTICLE)
                else -> null
            }
            // www.ccw.site / m.ccw.site / 裸 ccw.site
            else -> when {
                segments.isEmpty() -> Route.Tab(MainActivity.TAB_HOME)
                first == "discover" -> Route.Search
                first == "comment" -> Route.Featured
                first == "mmo" -> Route.Online
                first == "feed" -> Route.Tab(MainActivity.TAB_FEED)
                first == "student" && second.isNotBlank() -> Route.Homepage(second)
                first == "detail" && second.isNotBlank() -> Route.Creation(second)
                else -> null
            }
        }
    }

    /** 取子域前缀：learn.ccw.site → learn；www.ccw.site → www；ccw.site → "" */
    private fun payloadHost(host: String): String =
        host.removeSuffix(".ccw.site").removeSuffix("ccw.site")

    private fun startActivity(context: Context, intent: Intent) {
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
