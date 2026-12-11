package com.samable.ccw_mobile.utils

import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 社区接口标头 a/b 签名：
 *  1. POST /health/check → 从 body 数组每项的 traceId 里，取下标为 hex(traceId[0])+1 的字符，
 *     过滤空值后倒序拼接得到 token（此接口要求 token Cookie，任意非空值即可，未登录可用假 token）；
 *  2. POST /base/dateTime → body 数值转字符串作为标头 b；
 *  3. a = HMAC-MD5(key=token, msg="ccw" + 原始请求体 + b) 的 hex。
 *
 * 注意：签名用的 cookie 必须与最终业务请求的 Cookie 标头完全一致（浏览器里 fetch 同源自带
 * Cookie 才跑得通）。cookie 为空时用假 token 兜底，调用方的请求也要带上同一个值。
 * 必须在后台线程调用（内部有两次网络请求）。
 */
object AbSigner {

    private const val BASE = "https://community-web.ccw.site"

    /** 未登录时 health/check 的兜底 Cookie（服务端只要求非空 token） */
    const val FALLBACK_COOKIE = "token=ccw_mobile"

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** 返回 (a, b)，调用方加到请求标头上；cookie 须与业务请求的 Cookie 一致 */
    fun sign(rawBody: String, cookie: String?): Pair<String, String> {
        val ck = cookie?.takeIf { it.isNotBlank() } ?: FALLBACK_COOKIE

        val token = runCatching {
            val root = JsonParser.parseString(post("$BASE/health/check", ck)).asJsonObject
            val items = root.get("body")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return@runCatching ""
            items.mapNotNull { el ->
                val traceId = el.asJsonObject.get("traceId")?.takeIf { !it.isJsonNull }?.asString
                    ?: return@mapNotNull null
                val idx = Character.digit(traceId[0], 16)
                if (idx < 0) null else traceId.getOrNull(idx + 1)?.toString()
            }.reversed().joinToString("")
        }.getOrDefault("")

        val b = runCatching {
            val root = JsonParser.parseString(post("$BASE/base/dateTime", ck)).asJsonObject
            root.get("body")?.takeIf { !it.isJsonNull }?.asJsonPrimitive?.asString ?: ""
        }.getOrDefault("")

        return hmacMd5(token, rawBody, b) to b
    }

    private fun hmacMd5(token: String, rawBody: String, b: String): String {
        if (token.isEmpty()) return ""
        val mac = Mac.getInstance("HmacMD5")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacMD5"))
        return mac.doFinal(("ccw$rawBody$b").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    /** 发起 POST 并返回响应原文 */
    private fun post(url: String, cookie: String): String {
        val request = Request.Builder()
            .url(url)
            .post("".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .addHeader("Accept", "application/json")
            .addHeader("Cookie", cookie)
            .build()
        client.newCall(request).execute().use { response ->
            return response.body?.string().orEmpty()
        }
    }
}
