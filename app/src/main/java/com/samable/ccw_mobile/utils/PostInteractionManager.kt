package com.samable.ccw_mobile.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.samable.ccw_mobile.model.PostActionResponse
import com.samable.ccw_mobile.model.PostDonateRankingResponse
import com.samable.ccw_mobile.model.PostFavoriteDetailResponse
import com.samable.ccw_mobile.model.PostLikeDetailResponse
import com.samable.ccw_mobile.model.PostStatsResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 文章点赞 / 收藏 / 投币功能统一入口（社区网关，键为 relatedEntityId；写操作需登录 + a/b 签名）。
 *
 * 与网页端（learn 文章详情页）一致：
 * - 计数（公开）：POST /post/like/stats、/post/favorite/stats（body.count），
 *   投币总数 POST /post/donate/ranking_list（body.totalBucks）
 * - 状态（登录）：POST /post/like/detail、/post/favorite/detail（body 非空即已互动）
 * - 动作：POST /post/like { relatedEntityId }；POST /post/favorite / /post/favorite/delete
 *   { relatedEntityId }；POST /post/donate { bucks, relatedEntityId }
 *
 * 点赞无「取消点赞」接口，一个用户对同一文章只能点赞一次；收藏可反复切换；投币可多次。
 */
object PostInteractionManager {

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** 文章 oid → (已点赞, 已收藏, 已投币次数)，避免同一文章反复查询状态 */
    private data class Status(val liked: Boolean, val favorited: Boolean, val donateCount: Int)
    private val statusCache = mutableMapOf<String, Status>()

    fun cachedStatus(oid: String): Triple<Boolean, Boolean, Int>? =
        statusCache[oid]?.let { Triple(it.liked, it.favorited, it.donateCount) }

    fun isLoggedIn(context: Context): Boolean =
        !CookieManager.getToken(context).isNullOrEmpty()

    /**
     * 拉取三项公开计数（无需登录）。回调在主线程执行；任一接口失败该项回调 null。
     */
    fun fetchCounts(context: Context, oid: String, onResult: (like: Int?, favorite: Int?, donate: Int?) -> Unit) {
        val cookie = CookieManager.getCookieString(context) ?: ""
        thread {
            val like = fetchStats("post/like/stats", oid, cookie)
            val favorite = fetchStats("post/favorite/stats", oid, cookie)
            val donate = fetchDonateTotal(oid, cookie)
            mainHandler.post { onResult(like, favorite, donate) }
        }
    }

    private fun fetchStats(path: String, oid: String, cookie: String): Int? = try {
        val json = post("$path", """{"relatedEntityId": "$oid"}""", cookie)
        gson.fromJson(json, PostStatsResponse::class.java)
            ?.takeIf { it.code == "200" }?.body?.count
    } catch (e: Exception) {
        Log.e("PostInteraction", "拉取计数失败 $path：${e.message}")
        null
    }

    private fun fetchDonateTotal(oid: String, cookie: String): Int? = try {
        val json = post(
            "post/donate/ranking_list",
            """{"page": 1, "perPage": 1, "relatedEntityId": "$oid"}""",
            cookie
        )
        gson.fromJson(json, PostDonateRankingResponse::class.java)
            ?.takeIf { it.code == "200" }?.body?.totalBucks
    } catch (e: Exception) {
        Log.e("PostInteraction", "拉取投币总数失败：${e.message}")
        null
    }

    /**
     * 查询当前用户的点赞/收藏状态（需登录）。回调在主线程执行，并通过 success 明确区分
     * "确实未点赞/未收藏"（success=true，状态为 false）与"查询失败"（success=false），
     * 避免把网络失败误当成未互动而覆盖正确状态。
     *
     * @param force true 时跳过缓存强制重新查询（如下拉刷新、操作后校准）
     */
    fun fetchStatus(
        context: Context,
        oid: String,
        force: Boolean = false,
        onResult: (liked: Boolean, favorited: Boolean, donatedTimes: Int, success: Boolean) -> Unit
    ) {
        if (!force) {
            statusCache[oid]?.let { onResult(it.liked, it.favorited, it.donateCount, true); return }
        }
        val cookie = CookieManager.getCookieString(context)
        if (cookie.isNullOrEmpty()) {
            onResult(false, false, 0, false)
            return
        }
        thread {
            var liked = false
            var favorited = false
            var ok = false
            try {
                // 点赞/收藏检测：body 为记录对象（含 action），未互动为 null
                val likeJson = post("post/like/detail", """{"relatedEntityId": "$oid"}""", cookie)
                liked = gson.fromJson(likeJson, PostLikeDetailResponse::class.java)?.body != null
                val favJson = post("post/favorite/detail", """{"relatedEntityId": "$oid"}""", cookie)
                favorited = gson.fromJson(favJson, PostFavoriteDetailResponse::class.java)?.body != null
                ok = true
            } catch (e: Exception) {
                Log.e("PostInteraction", "查询文章互动状态失败：${e.message}")
            }
            val status = Status(liked, favorited, statusCache[oid]?.donateCount ?: 0)
            // 仅在两次查询都成功时写缓存：失败不落盘，否则会把默认 false 缓存住，之后再也纠正不回来
            if (ok) statusCache[oid] = status
            mainHandler.post { onResult(status.liked, status.favorited, status.donateCount, ok) }
        }
    }

    /**
     * 点赞。回调在主线程执行；success=false 表示失败。
     */
    fun like(context: Context, oid: String, onResult: (success: Boolean) -> Unit) {
        writeAction("post/like", """{"relatedEntityId": "$oid"}""", context) { ok ->
            // 仅更新已有缓存：缓存缺失时不知道收藏状态，补一条默认 false 会掩盖真实收藏状态
            if (ok) statusCache[oid]?.let { statusCache[oid] = it.copy(liked = true) }
            mainHandler.post { onResult(ok) }
        }
    }

    /**
     * 收藏 / 取消收藏。回调在主线程执行；success=false 表示失败。
     */
    fun setFavorite(context: Context, oid: String, favorite: Boolean, onResult: (success: Boolean) -> Unit) {
        val path = if (favorite) "post/favorite" else "post/favorite/delete"
        writeAction(path, """{"relatedEntityId": "$oid"}""", context) { ok ->
            // 同上：缓存缺失时留空，交由下次 fetchStatus 重新查询
            if (ok) statusCache[oid]?.let { statusCache[oid] = it.copy(favorited = favorite) }
            mainHandler.post { onResult(ok) }
        }
    }

    /**
     * 投币（bucks 枚）。回调在主线程执行；success=false 表示失败（金币不足等按 msg 提示）。
     */
    fun donate(context: Context, oid: String, bucks: Int, onResult: (success: Boolean, msg: String?) -> Unit) {
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            onResult(false, "请先登录")
            return
        }
        thread {
            var ok = false
            var message: String? = null
            try {
                val jsonBody = """{"bucks": $bucks, "relatedEntityId": "$oid"}"""
                val cookie = "token=$token"
                val (a, b) = AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/post/donate")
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
                    val msg = json?.let {
                        runCatching {
                            com.google.gson.JsonParser.parseString(it).asJsonObject
                                .get("msg")?.takeIf { e -> !e.isJsonNull }?.asString
                        }.getOrNull()
                    }
                    ok = response.isSuccessful && code == "200"
                    if (!ok) message = msg
                }
                if (ok) {
                    statusCache[oid] = Status(
                        statusCache[oid]?.liked ?: false,
                        statusCache[oid]?.favorited ?: false,
                        (statusCache[oid]?.donateCount ?: 0) + 1
                    )
                }
            } catch (e: Exception) {
                Log.e("PostInteraction", "投币失败：${e.message}")
                message = "网络错误"
            }
            mainHandler.post { onResult(ok, message) }
        }
    }

    /** 写动作通用：带 a/b 签名的 POST，code==200 且 body==true 视为成功 */
    private fun writeAction(path: String, jsonBody: String, context: Context, onDone: (Boolean) -> Unit) {
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            mainHandler.post { onDone(false) }
            return
        }
        thread {
            var ok = false
            try {
                val cookie = "token=$token"
                val (a, b) = AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/$path")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()
                client.newCall(request).execute().use { response ->
                    val json = response.body?.string()
                    val result = json?.let { runCatching { gson.fromJson(it, PostActionResponse::class.java) }.getOrNull() }
                    ok = response.isSuccessful && result?.code == "200"
                }
            } catch (e: Exception) {
                Log.e("PostInteraction", "$path 失败：${e.message}")
            }
            onDone(ok)
        }
    }

    /** 普通 POST（查询用，不带签名） */
    private fun post(path: String, jsonBody: String, cookie: String): String? {
        val builder = Request.Builder()
            .url("https://community-web.ccw.site/$path")
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
        if (cookie.isNotBlank()) builder.addHeader("Cookie", cookie)
        client.newCall(builder.build()).execute().use { response ->
            return response.body?.string()
        }
    }
}
