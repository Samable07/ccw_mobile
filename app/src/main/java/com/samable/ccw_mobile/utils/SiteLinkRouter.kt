package com.samable.ccw_mobile.utils

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.samable.ccw_mobile.MainActivity
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.ui.article.ArticleDetailActivity
import com.samable.ccw_mobile.ui.creation.CreationDetailActivity
import com.samable.ccw_mobile.ui.featured.FeaturedActivity
import com.samable.ccw_mobile.ui.homepage.HomepageActivity
import com.samable.ccw_mobile.ui.online.OnlineActivity
import com.samable.ccw_mobile.ui.search.SearchActivity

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
 */
object SiteLinkRouter {

    /**
     * learn 域下按文章处理的首段路径。
     * article/story/{slug} 属于 article 的三段形态，由末尾取 oid 的规则覆盖，无需单独列别名。
     */
    private val ARTICLE_PATHS = setOf("article", "post")

    /** 剪贴板可能是一段带链接的文字：从任意文本中提取 http(s) URL */
    private val TEXT_URL_REGEX = Regex("""https?://[^\s<>"'\uFFFC]+""", RegexOption.IGNORE_CASE)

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

    /** 站内链接走原生页，否则用系统浏览器打开 */
    fun openOrBrowser(context: Context, url: String?) {
        if (url.isNullOrBlank()) return
        if (handle(context, url)) return
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(context, R.string.open_link_failed, Toast.LENGTH_SHORT).show()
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
