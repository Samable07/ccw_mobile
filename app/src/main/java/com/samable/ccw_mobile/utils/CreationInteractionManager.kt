package com.samable.ccw_mobile.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.samable.ccw_mobile.model.DonateActionResponse
import com.samable.ccw_mobile.model.DonateRankingResponse
import com.samable.ccw_mobile.model.FavoriteActionResponse
import com.samable.ccw_mobile.model.FavoriteDetailResponse
import com.samable.ccw_mobile.model.LikeActionResponse
import com.samable.ccw_mobile.model.LikeDetailResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 作品点赞 / 收藏功能统一入口（社区网关，写操作需登录 + 标头 a/b 签名）。
 *
 * 接口与网页端一致：
 * - 点赞：POST /creation_stats/like                负载 { oid, action }，body 返回点赞总数
 * - 收藏：POST /creation_favorite/favorite         负载 { creationOid }，body 返回 true
 * - 取消收藏：POST /creation_favorite/unfavorite   负载 { creationOid }，body 返回 true
 * - 状态：POST /creation/like/detail + /creation_favorite/detail（登录后查询）
 *
 * 注意：点赞无「取消」接口，一个用户对同一作品只能点赞一次（表情固定为 SIX）。
 */
object CreationInteractionManager {

    /** 点赞表情：网页端可选多种表情，此处固定用抓包记录到的 SIX */
    private const val LIKE_ACTION = "SIX"

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** 作品 oid → (已点赞, 已收藏)，避免同一作品反复查询状态 */
    private data class Status(val liked: Boolean, val favorited: Boolean)
    private val statusCache = mutableMapOf<String, Status>()

    fun cachedStatus(oid: String): Pair<Boolean, Boolean>? =
        statusCache[oid]?.let { it.liked to it.favorited }

    fun isLoggedIn(context: Context): Boolean =
        !CookieManager.getToken(context).isNullOrEmpty()

    /**
     * 查询作品的点赞/收藏状态（需登录）。回调在主线程执行；查询失败时回退为 (false, false)。
     */
    fun fetchStatus(context: Context, oid: String, onResult: (liked: Boolean, favorited: Boolean) -> Unit) {
        statusCache[oid]?.let { onResult(it.liked, it.favorited); return }
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            onResult(false, false)
            return
        }
        thread {
            val cookie = "token=$token"
            var liked = false
            var favorited = false
            try {
                // 点赞检测：已点赞时 body 为点赞记录对象（含 action），未点赞为 null
                val likeJson = post("creation/like/detail", """{"creationOid": "$oid"}""", cookie)
                liked = gson.fromJson(likeJson, LikeDetailResponse::class.java)?.body != null
                // 收藏检测：已收藏时 body 为收藏记录对象，未收藏为 null
                val favJson = post("creation_favorite/detail", """{"creationOid": "$oid"}""", cookie)
                favorited = gson.fromJson(favJson, FavoriteDetailResponse::class.java)?.body != null
            } catch (e: Exception) {
                Log.e("CreationInteraction", "查询互动状态失败：${e.message}")
            }
            val status = Status(liked, favorited)
            statusCache[oid] = status
            mainHandler.post { onResult(status.liked, status.favorited) }
        }
    }

    /**
     * 点赞。回调在主线程执行；newCount 为服务器返回的最新点赞总数，null 表示失败。
     */
    fun like(context: Context, oid: String, onResult: (newCount: Int?) -> Unit) {
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            onResult(null)
            return
        }
        thread {
            var newCount: Int? = null
            try {
                val jsonBody = """{"oid": "$oid", "action": "$LIKE_ACTION"}"""
                val json = postSigned("creation_stats/like", jsonBody, "token=$token")
                val result = json?.let { runCatching { gson.fromJson(it, LikeActionResponse::class.java) }.getOrNull() }
                if (result?.code == "200") {
                    newCount = result.body
                    statusCache[oid] = Status(true, statusCache[oid]?.favorited ?: false)
                } else {
                    Log.e("CreationInteraction", "点赞失败：code=${result?.code} msg=${result?.msg}")
                }
            } catch (e: Exception) {
                Log.e("CreationInteraction", "点赞失败：${e.message}")
            }
            mainHandler.post { onResult(newCount) }
        }
    }

    /**
     * 收藏 / 取消收藏。回调在主线程执行；success 表示服务器是否确认成功。
     */
    fun setFavorite(context: Context, oid: String, favorite: Boolean, onResult: (success: Boolean) -> Unit) {
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            onResult(false)
            return
        }
        thread {
            var success = false
            try {
                val path = if (favorite) "creation_favorite/favorite" else "creation_favorite/unfavorite"
                val jsonBody = """{"creationOid": "$oid"}"""
                val json = postSigned(path, jsonBody, "token=$token")
                val result = json?.let { runCatching { gson.fromJson(it, FavoriteActionResponse::class.java) }.getOrNull() }
                if (result?.code == "200") {
                    success = true
                    statusCache[oid] = Status(statusCache[oid]?.liked ?: false, favorite)
                } else {
                    Log.e("CreationInteraction", "收藏操作失败：code=${result?.code} msg=${result?.msg}")
                }
            } catch (e: Exception) {
                Log.e("CreationInteraction", "收藏操作失败：${e.message}")
            }
            mainHandler.post { onResult(success) }
        }
    }

    /** 普通 POST（读取状态用，不带签名） */
    private fun post(path: String, jsonBody: String, cookie: String): String {
        val builder = Request.Builder()
            .url("https://community-web.ccw.site/$path")
            .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
        if (cookie.isNotBlank()) builder.addHeader("Cookie", cookie)
        client.newCall(builder.build()).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }

    // ===================== 投币 =====================

    /**
     * 查询作品投币情况：POST /creation_donated_record/ranking_list?page=1&perPage=1，
     * 负载 { creationOid }。回调在主线程执行：
     * - total 为该作品累计收到的金币数（body.totalBucks，浮点四舍五入为整数枚）
     * - donated 表示当前用户是否已投过币（body.curUserDonatedRecord 非空）
     * - success=false 表示查询失败（未登录或网络异常），调用方不应据此覆盖已有状态
     */
    fun fetchDonateStatus(
        context: Context,
        oid: String,
        onResult: (total: Int, donated: Boolean, success: Boolean) -> Unit
    ) {
        val token = CookieManager.getToken(context)
        val cookie = if (token.isNullOrEmpty()) "" else "token=$token"
        thread {
            var total = 0
            var donated = false
            var ok = false
            try {
                val json = post(
                    "creation_donated_record/ranking_list?page=1&perPage=1",
                    """{"creationOid": "$oid"}""",
                    cookie
                )
                val result = runCatching { gson.fromJson(json, DonateRankingResponse::class.java) }.getOrNull()
                if (result?.code == "200") {
                    total = Math.round(result.body?.totalBucks ?: 0.0).toInt()
                    donated = result.body?.curUserDonatedRecord != null
                    ok = true
                } else {
                    Log.e("CreationInteraction", "查询投币情况失败：code=${result?.code} msg=${result?.msg}")
                }
            } catch (e: Exception) {
                Log.e("CreationInteraction", "查询投币情况失败：${e.message}")
            }
            mainHandler.post { onResult(total, donated, ok) }
        }
    }

    /**
     * 投币：POST /study-trade/trade/donate，负载 { bucks, objectId, objectType:"CREATION" }（带 a/b 签名）。
     * 回调在主线程执行；success=false 时 msg 为服务端提示（金币不足等）或网络错误。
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
                val jsonBody = """{"bucks": $bucks, "objectId": "$oid", "objectType": "CREATION"}"""
                val cookie = "token=$token"
                val json = postSigned("study-trade/trade/donate", jsonBody, cookie)
                val result = json?.let { runCatching { gson.fromJson(it, DonateActionResponse::class.java) }.getOrNull() }
                ok = result?.code == "200"
                if (!ok) message = result?.msg
            } catch (e: Exception) {
                Log.e("CreationInteraction", "投币失败：${e.message}")
                message = "网络错误"
            }
            mainHandler.post { onResult(ok, message) }
        }
    }

    /** 带 a/b 签名的 POST（写操作用；签名 cookie 须与业务请求 Cookie 一致） */
    private fun postSigned(path: String, jsonBody: String, cookie: String): String? {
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
            return response.body?.string()
        }
    }
}
