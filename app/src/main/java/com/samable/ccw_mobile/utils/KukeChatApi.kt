package com.samable.ccw_mobile.utils

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.model.KcComment
import com.samable.ccw_mobile.model.KcLikeResult
import com.samable.ccw_mobile.model.KcPost
import com.samable.ccw_mobile.model.KcSession
import com.samable.ccw_mobile.model.KcUser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * KukeChat 客户端（不是 CCW 官方接口）。
 *
 * 接口与鉴权整套照搬油猴脚本 `KukeChat for CCW-0.8.4`：
 * - Base：https://chat-api.kuke.ink/api/v1
 * - 每个请求都要带防重放头：X-Kuke-Client / Timestamp / Nonce / Proof，
 *   Proof = sha256("METHOD|path|timestamp|nonce|KukeChat")（path 不含 query）；
 * - 业务鉴权用 Bearer token，来自 POST /auth/cookie-login 的 access_token；
 * - 动态：GET /posts/feed?scope=square|friends|mine&before_id=…（游标是帖子 id，倒序翻页）；
 * - 点赞：POST /posts/{id}/like；评论：GET/POST /posts/{id}/comments。
 *
 * 所有方法都是同步阻塞的，调用方必须在子线程执行。
 */
object KukeChatApi {

    /** KukeChat 主站（账号注册 / 管理都在这里） */
    const val WEB_REGISTER_URL = "https://kuke.ink"

    private const val BASE = "https://chat-api.kuke.ink/api/v1"
    private const val CLIENT = "kukechat-ccw/0.8.4"
    private const val PLATFORM = "web"

    private const val PREF = "kukechat_session"
    private const val KEY_TOKEN = "token"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_NAME = "user_name"
    private const val KEY_AVATAR = "user_avatar"
    private const val KEY_CCW_OID = "ccw_oid"

    // 自动登录用的账号密码（与登录会话分开存，退出登录时会一并清掉）
    private const val PREF_CRED = "kukechat_credentials"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_PASSWORD = "password"

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    class ApiException(val status: Int, message: String) : Exception(message)

    // ===================== 会话 =====================

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun isLoggedIn(context: Context): Boolean = token(context) != null

    fun token(context: Context): String? =
        prefs(context).getString(KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    fun userName(context: Context): String? = prefs(context).getString(KEY_NAME, null)

    fun userAvatar(context: Context): String? = prefs(context).getString(KEY_AVATAR, null)

    /** 绑定过 CCW 的话，返回 CCW 学生 oid */
    fun ccwOid(context: Context): String? =
        prefs(context).getString(KEY_CCW_OID, null)?.takeIf { it.isNotBlank() }

    fun logout(context: Context) {
        prefs(context).edit().clear().apply()
    }

    /** 手动退出登录：清会话同时忘掉保存的账号密码，之后不再自动登录 */
    fun logoutAndForget(context: Context) {
        logout(context)
        credPrefs(context).edit().clear().apply()
    }

    // ===================== 自动登录凭据 =====================

    private fun credPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREF_CRED, Context.MODE_PRIVATE)

    /** 手动登录成功后保存账号密码，token 失效时用于自动重新登录 */
    fun saveCredentials(context: Context, account: String, password: String) {
        val name = account.trim()
        if (name.isEmpty() || password.isEmpty()) return
        credPrefs(context).edit()
            .putString(KEY_ACCOUNT, name)
            .putString(KEY_PASSWORD, password)
            .apply()
    }

    fun savedAccount(context: Context): String? =
        credPrefs(context).getString(KEY_ACCOUNT, null)?.takeIf { it.isNotBlank() }

    fun savedPassword(context: Context): String? =
        credPrefs(context).getString(KEY_PASSWORD, null)?.takeIf { it.isNotEmpty() }

    fun clearCredentials(context: Context) {
        credPrefs(context).edit().clear().apply()
    }

    /**
     * 用保存的账号密码自动重新登录（token 失效或本地会话被清掉时调用）。
     * 成功写入新会话返回 true；没有保存密码、网络异常或被服务端拒绝返回 false。
     * 账号密码被服务端明确拒绝（4xx）时清掉保存的密码，避免每次进页面反复尝试。
     */
    fun reloginWithSavedCredentials(context: Context): Boolean {
        val account = savedAccount(context) ?: return false
        val password = savedPassword(context) ?: return false
        return try {
            login(context, account, password)
            true
        } catch (e: ApiException) {
            // 账号密码被明确拒绝（非限流等）才清掉保存的密码，网络/5xx 保留以便下次重试
            if (e.status == 400 || e.status == 401 || e.status == 403) clearCredentials(context)
            false
        } catch (e: Exception) {
            false
        }
    }

    private fun saveSession(context: Context, session: KcSession) {
        val user = session.user
        prefs(context).edit()
            .putString(KEY_TOKEN, session.accessToken)
            .putLong(KEY_USER_ID, user?.id ?: 0L)
            .putString(KEY_NAME, user?.displayName)
            .putString(KEY_AVATAR, user?.displayAvatar)
            .putString(KEY_CCW_OID, user?.ccwStudentOid)
            .apply()
    }

    /**
     * 账号密码登录（KukeChat 自己的账号，不是 CCW 账号）。
     * 成功后会写入本地会话，后续请求自动带 Bearer。
     */
    fun login(context: Context, account: String, password: String): KcUser? {
        val body = gson.toJson(
            mapOf(
                "username_or_email" to account,
                "password" to password,
                "remember_me" to true
            )
        )
        val raw = execute(context, "POST", "/auth/cookie-login", body, auth = false)
        val session = gson.fromJson(raw, KcSession::class.java)
            ?: throw ApiException(0, "登录失败")
        if (session.accessToken.isNullOrBlank()) throw ApiException(0, "登录失败：没有拿到 token")
        saveSession(context, session)
        return session.user
    }

    /** 校验本地 token 是否还有效，并刷新用户资料；返回 null 表示未登录 / 已失效 */
    fun me(context: Context): KcUser? {
        if (!isLoggedIn(context)) return null
        return try {
            val raw = execute(context, "GET", "/auth/me", null, auth = true)
            val user = gson.fromJson(raw, KcUser::class.java)
            if (user != null) {
                prefs(context).edit()
                    .putString(KEY_NAME, user.displayName)
                    .putString(KEY_AVATAR, user.displayAvatar)
                    .putString(KEY_CCW_OID, user.ccwStudentOid)
                    .apply()
            }
            user
        } catch (e: Exception) {
            if (e is ApiException && e.status == 401) logout(context)
            null
        }
    }

    // ===================== 动态 =====================

    /** 广场：所有人的公开动态（GET /posts/feed?scope=square） */
    fun feedSquare(context: Context, beforeId: Long?, limit: Int = 20): List<KcPost> =
        fetchFeed(context, "square", beforeId, limit)

    /** 好友动态：互关好友 + 自己（GET /posts/feed?scope=friends） */
    fun feedFriends(context: Context, beforeId: Long?, limit: Int = 20): List<KcPost> =
        fetchFeed(context, "friends", beforeId, limit)

    /**
     * CCW 关注流：把「我在 CCW 关注的人」在 KukeChat 发的动态拉回来
     * （POST /ccw/feed，body = { ccw_oids, before_id, limit }）。
     * 脚本里「关注」栏走的就是这个接口，而不是 scope=friends——后者只有 KukeChat 侧互关好友，
     * 新账号一个好友都没有，永远是空的。
     */
    fun feedByCcw(context: Context, ccwOids: List<String>, beforeId: Long?, limit: Int = 20): List<KcPost> {
        if (ccwOids.isEmpty()) return emptyList()
        val payload = mutableMapOf<String, Any>(
            "ccw_oids" to ccwOids.take(500),
            "limit" to limit
        )
        if (beforeId != null && beforeId > 0) payload["before_id"] = beforeId
        val raw = execute(context, "POST", "/ccw/feed", gson.toJson(payload), auth = true)
        val type = object : TypeToken<List<KcPost>>() {}.type
        return gson.fromJson<List<KcPost>>(raw, type) ?: emptyList()
    }

    private fun fetchFeed(context: Context, scope: String, beforeId: Long?, limit: Int): List<KcPost> {
        val path = buildString {
            append("/posts/feed?scope=").append(scope)
            append("&limit=").append(limit)
            if (beforeId != null && beforeId > 0) append("&before_id=").append(beforeId)
        }
        val raw = execute(context, "GET", path, null, auth = true)
        val type = object : TypeToken<List<KcPost>>() {}.type
        return gson.fromJson<List<KcPost>>(raw, type) ?: emptyList()
    }

    /**
     * 转发：POST /posts，body 带 repost_of_id（与脚本「转发到我的动态」一致）。
     * content 为空就是纯转发。
     */
    fun repost(context: Context, postId: Long, content: String, visibility: String = "public"): KcPost? {
        val payload = mapOf(
            "content" to content.trim(),
            "visibility" to visibility,
            "repost_of_id" to postId
        )
        val raw = execute(context, "POST", "/posts", gson.toJson(payload), auth = true)
        return runCatching { gson.fromJson(raw, KcPost::class.java) }.getOrNull()
    }

    /** 点赞 / 取消点赞 */
    fun toggleLike(context: Context, postId: Long): KcLikeResult {
        val raw = execute(context, "POST", "/posts/$postId/like", "{}", auth = true)
        return gson.fromJson(raw, KcLikeResult::class.java) ?: KcLikeResult()
    }

    // ===================== 评论 =====================

    fun comments(context: Context, postId: Long, limit: Int = 50): List<KcComment> {
        val raw = execute(context, "GET", "/posts/$postId/comments?limit=$limit", null, auth = true)
        val type = object : TypeToken<List<KcComment>>() {}.type
        return gson.fromJson<List<KcComment>>(raw, type) ?: emptyList()
    }

    fun sendComment(context: Context, postId: Long, content: String, parentId: Long? = null): KcComment? {
        val payload = mutableMapOf<String, Any>("content" to content)
        parentId?.let { payload["parent_id"] = it }
        val raw = execute(context, "POST", "/posts/$postId/comments", gson.toJson(payload), auth = true)
        return gson.fromJson(raw, KcComment::class.java)
    }

    // ===================== 请求底座 =====================

    private fun execute(
        context: Context,
        method: String,
        path: String,
        body: String?,
        auth: Boolean
    ): String {
        val token = if (auth) token(context) else null
        if (auth && token == null) throw ApiException(401, "未登录 KukeChat")

        val proofPath = path.substringBefore('?')
        val timestamp = System.currentTimeMillis().toString()
        val nonce = randomHex(16)
        val proof = sha256("$method|$proofPath|$timestamp|$nonce|KukeChat")

        val builder = Request.Builder()
            .url(BASE + path)
            .addHeader("X-Kuke-Client", CLIENT)
            .addHeader("X-Kuke-Platform", PLATFORM)
            .addHeader("X-Kuke-Timestamp", timestamp)
            .addHeader("X-Kuke-Nonce", nonce)
            .addHeader("X-Kuke-Proof", proof)
            .addHeader("Accept", "application/json")
        token?.let { builder.addHeader("Authorization", "Bearer $it") }

        val requestBody = when (method) {
            "GET" -> null
            else -> (body ?: "{}").toRequestBody("application/json; charset=utf-8".toMediaType())
        }
        builder.method(method, requestBody)

        client.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw ApiException(response.code, parseError(text, response.code))
            }
            return text
        }
    }

    private fun parseError(text: String, code: Int): String {
        val fallback = "KukeChat 请求失败（$code）"
        if (text.isBlank()) return fallback
        return runCatching {
            val detail = JsonParser.parseString(text).asJsonObject.get("detail")
            when {
                detail == null || detail.isJsonNull -> fallback
                detail.isJsonPrimitive -> detail.asString
                detail.isJsonObject -> detail.asJsonObject.get("message")?.asString ?: fallback
                else -> fallback
            }
        }.getOrDefault(fallback)
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun randomHex(length: Int): String {
        val bytes = ByteArray((length + 1) / 2)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }.take(length)
    }

    // ===================== 时间 =====================

    /**
     * KukeChat 的 created_at 形如 2026-11-29T12:34:56（UTC，无时区后缀）或带 Z / 毫秒。
     * 统一转成本地时区的毫秒时间戳。
     */
    fun parseTime(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        var value = raw.trim()
        val hasZone = value.endsWith("Z", ignoreCase = true) ||
                Regex(".*[+-]\\d{2}:\\d{2}$").matches(value)
        // SimpleDateFormat 的 SSS 只吃 3 位，这里直接抹掉小数秒
        value = value.replace(Regex("\\.\\d+"), "")
        val pattern = if (hasZone) "yyyy-MM-dd'T'HH:mm:ssXXX" else "yyyy-MM-dd'T'HH:mm:ss"
        return runCatching {
            val format = SimpleDateFormat(pattern, Locale.US)
            if (!hasZone) format.timeZone = TimeZone.getTimeZone("UTC")
            format.parse(value)?.time ?: 0L
        }.getOrDefault(0L)
    }
}
