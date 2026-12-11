package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.Color
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.TextViewCompat
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.samable.ccw_mobile.R
import com.samable.ccw_mobile.model.StudentDetailResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import android.os.Handler
import android.os.Looper
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 关注功能统一入口：关注/取关请求 + 关注状态缓存 + 按钮三态外观。
 *
 * 状态与接口一致：
 * - UNFOLLOWED   未关注（点击 → 关注）
 * - FOLLOWED     已关注（点击 → 取关）
 * - BOTH_FOLLOWED 互相关注（点击 → 取关）
 */
object FollowManager {

    const val UNFOLLOWED = "UNFOLLOWED"
    const val FOLLOWED = "FOLLOWED"
    const val BOTH_FOLLOWED = "BOTH_FOLLOWED"

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    /** oid → 关注状态缓存，避免同一张名片反复拉取 */
    private val statusCache = mutableMapOf<String, String>()

    fun cachedStatus(oid: String): String? = statusCache[oid]

    /** 把 detail 接口查到的状态写入缓存（isSelf 时归一化为 UNFOLLOWED）并返回 */
    fun applyFetchedStatus(oid: String, status: String?, isSelf: Boolean): String {
        val normalized = if (isSelf) UNFOLLOWED else (status ?: UNFOLLOWED)
        statusCache[oid] = normalized
        return normalized
    }

    /**
     * 查询某用户的关注状态（POST creation/student/detail，cookie 可选）。
     * 回调在主线程执行；status 为 null 表示查询失败。
     */
    fun fetchStatus(
        context: Context,
        oid: String,
        onResult: (status: String?, isSelf: Boolean) -> Unit
    ) {
        statusCache[oid]?.let { cached ->
            onResult(cached, false)
            return
        }
        thread {
            try {
                val jsonBody = """{"studentOid": "$oid"}"""
                val builder = Request.Builder()
                    .url("https://community-web.ccw.site/creation/student/detail")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                // 有 cookie 就带上，无 cookie 也能查公开信息
                CookieManager.getToken(context)?.let { builder.addHeader("Cookie", "token=$it") }

                val response = client.newCall(builder.build()).execute()
                val json = response.body?.string()
                val detail = if (response.isSuccessful && json != null) {
                    gson.fromJson(json, StudentDetailResponse::class.java).body
                } else null

                if (detail != null) {
                    statusCache[oid] = detail.followingStatus
                    mainHandler.post { onResult(detail.followingStatus, detail.isSelf) }
                } else {
                    mainHandler.post { onResult(null, false) }
                }
            } catch (e: Exception) {
                android.util.Log.e("FollowManager", "查询关注状态失败：${e.message}")
                mainHandler.post { onResult(null, false) }
            }
        }
    }

    /**
     * 关注/取关（POST following/follow 或 following/unfollow，需要登录）。
     * UNFOLLOWED → 关注，其余状态 → 取关。
     * 回调在主线程执行；参数为服务器返回的新状态，null 表示失败。
     */
    fun toggle(context: Context, oid: String, currentStatus: String, onResult: (String?) -> Unit) {
        val token = CookieManager.getToken(context)
        if (token.isNullOrEmpty()) {
            onResult(null)
            return
        }
        val follow = currentStatus == UNFOLLOWED
        thread {
            try {
                val jsonBody = """{"followingOid": "$oid"}"""
                val cookie = "token=$token"
                val (a, b) = AbSigner.sign(jsonBody, cookie)
                val request = Request.Builder()
                    .url("https://community-web.ccw.site/study-community/following/${if (follow) "follow" else "unfollow"}")
                    .post(jsonBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Cookie", cookie)
                    .addHeader("a", a)
                    .addHeader("b", b)
                    .build()

                val response = client.newCall(request).execute()
                val json = response.body?.string()
                var newStatus: String? = null
                if (response.isSuccessful && json != null) {
                    // 响应形如 {"body":"BOTH_FOLLOWED","code":"200",...}
                    runCatching {
                        gson.fromJson(json, JsonObject::class.java)?.get("body")?.takeIf { it.isJsonPrimitive }
                    }.getOrNull()?.asString?.let { newStatus = it }
                }
                newStatus?.let { statusCache[oid] = it }
                mainHandler.post { onResult(newStatus) }
            } catch (e: Exception) {
                android.util.Log.e("FollowManager", "关注操作失败：${e.message}")
                mainHandler.post { onResult(null) }
            }
        }
    }

    /**
     * 按状态刷新按钮外观：图标 + 文字 + 背景色。
     * status 可能为 null（接口未返回），按未关注处理。
     */
    fun applyToButton(button: TextView, status: String?) {
        val context = button.context
        // 空心态文字/图标/描边随日夜间语义色（夜间白、白天深色）
        val hollowColor = ContextCompat.getColor(context, R.color.text_primary)
        when (status) {
            FOLLOWED -> applyStyle(
                button, R.drawable.ic_follow_remove, "已关注",
                textColor = hollowColor, hollow = true
            )
            BOTH_FOLLOWED -> applyStyle(
                button, R.drawable.ic_follow_both, "已互粉",
                textColor = hollowColor, hollow = true
            )
            else -> applyStyle(
                button, R.drawable.ic_follow_add, "关注",
                bgColor = ThemeManager.accentColor(context), textColor = Color.BLACK
            )
        }
    }

    /** 实心态：bgColor 为背景色；空心态：透明底 + 描边/文字/图标同色（随日夜间） */
    private fun applyStyle(
        button: TextView,
        iconRes: Int,
        text: String,
        bgColor: Int = Color.TRANSPARENT,
        textColor: Int = Color.WHITE,
        hollow: Boolean = false
    ) {
        button.text = text
        button.setTextColor(textColor)
        if (hollow) {
            button.setBackgroundResource(R.drawable.bg_btn_follow_outline)
            button.backgroundTintList = null
        } else {
            // 统一换成实心圆角底再 tint，避免原底（如半透明 secondary）染色后颜色不正
            button.setBackgroundResource(R.drawable.bg_btn_follow)
            button.backgroundTintList = android.content.res.ColorStateList.valueOf(bgColor)
        }
        val icon = androidx.core.content.ContextCompat.getDrawable(button.context, iconRes)
        if (icon != null) {
            icon.setBounds(0, 0, icon.intrinsicWidth, icon.intrinsicHeight)
            // 图标颜色跟随文字颜色，保证在浅色/深色背景上都可见
            TextViewCompat.setCompoundDrawableTintList(
                button, android.content.res.ColorStateList.valueOf(textColor)
            )
            button.setCompoundDrawables(icon, null, null, null)
            button.compoundDrawablePadding =
                (4 * button.resources.displayMetrics.density).toInt()
        }
    }
}
