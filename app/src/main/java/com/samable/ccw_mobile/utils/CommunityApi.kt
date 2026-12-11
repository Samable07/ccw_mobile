package com.samable.ccw_mobile.utils

import android.util.Log
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 社区网关（community-web.ccw.site）带 a/b 签名的 POST 统一入口。
 *
 * 网关要求写操作（create/update/publish/recall/delete 等）携带 a/b 签名头，
 * 查询接口（page/detail 等）网页端同样经此通道发送，统一签名无副作用。
 * a/b 由 [AbSigner] 计算（health/check + base/dateTime 两次前置请求），
 * 因此必须在后台线程调用。
 */
object CommunityApi {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        // 写操作禁止 OkHttp 静默重发：连接抖动时重试会让服务端执行两次，
        // 第二次返回「已发布/不存在」之类的错误，表现为“功能生效但弹错误提示”
        .retryOnConnectionFailure(false)
        .build()

    /** 业务失败（code != 200）或网络异常时抛出，message 形如「步骤：原因」 */
    class ApiError(message: String) : Exception(message)

    /**
     * 发送带 a/b 签名的 POST 并解析响应。
     * 成功（code=="200"）返回 body 对象（可能为空对象）；否则抛 [ApiError]。
     */
    fun signedPost(token: String, url: String, payload: JSONObject, step: String): JSONObject {
        val body = signedPostElement(token, url, payload, step) ?: return JSONObject()
        // 部分接口（如 post/publish）成功时返回纯文本（如「发布成功」）而非 JSON，
        // 网页端也对此接口做了 skipTransformResponse 处理，这里原样塞进 raw 视为成功
        if (!body.isJsonObject) return JSONObject().put("raw", body.toString())
        return JSONObject(body.toString())
    }

    /**
     * 与 [signedPost] 相同，但把 body 原样作为 JSON 元素返回，供数组/对象混合的接口自取。
     * body 为空（null）时返回 null。
     */
    fun signedPostElement(token: String, url: String, payload: JSONObject, step: String): JsonElement? {
        val rawBody = payload.toString()
        val cookie = "token=$token"
        return try {
            val (a, b) = AbSigner.sign(rawBody, cookie)
            val request = Request.Builder()
                .url(url)
                .post(rawBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .addHeader("Cookie", cookie)
                .addHeader("a", a)
                .addHeader("b", b)
                .build()
            val json = client.newCall(request).execute().body?.string()
                ?: throw ApiError("$step：响应为空")
            val root = runCatching { JsonParser.parseString(json) }.getOrNull()
            if (root == null || !root.isJsonObject) {
                // 纯文本响应（如 post/publish 返回「发布成功」）：原样返回，由调用方决定怎么处理
                return JsonPrimitive(json)
            }
            val obj = root.asJsonObject
            // 网关的成功判定以 status == 200 为准（网页端 axios 拦截器就是比 +e.data.status），
            // code 字段各接口不统一，只作为兜底，否则会把成功响应误判成失败
            if (isSuccess(obj)) {
                val body = obj.get("body")
                if (body == null || body.isJsonNull) null else body
            } else {
                val msg = obj.get("msg")?.takeIf { !it.isJsonNull }?.asString
                    ?: obj.get("code")?.takeIf { !it.isJsonNull }?.asString
                    ?: "未知错误"
                throw ApiError("$step：$msg")
            }
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            Log.e("CommunityApi", "$step 请求失败：$url", e)
            throw ApiError("$step：网络错误（${e.message}）")
        }
    }

    /**
     * 发送带 a/b 签名的 POST，返回**原始响应文本**，不做成功判定。
     *
     * 供 post/publish 这类「业务码才是准绳」的接口使用：网关对发布失败会返回
     * HTTP 200 + `code:"10001"`（敏感信息），只按 status 判定会误判成成功。
     */
    fun signedPostRaw(token: String, url: String, payload: JSONObject, step: String): String {
        val rawBody = payload.toString()
        val cookie = "token=$token"
        return try {
            val (a, b) = AbSigner.sign(rawBody, cookie)
            val request = Request.Builder()
                .url(url)
                .post(rawBody.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .addHeader("Cookie", cookie)
                .addHeader("a", a)
                .addHeader("b", b)
                .build()
            client.newCall(request).execute().body?.string() ?: throw ApiError("$step：响应为空")
        } catch (e: ApiError) {
            throw e
        } catch (e: Exception) {
            Log.e("CommunityApi", "$step 请求失败：$url", e)
            throw ApiError("$step：网络错误（${e.message}）")
        }
    }

    /** 成功判定：status == 200 为主，code == "200" 兜底（两者都缺才判失败） */
    private fun isSuccess(obj: com.google.gson.JsonObject): Boolean {
        val status = runCatching {
            obj.get("status")?.takeIf { !it.isJsonNull }?.asInt
        }.getOrNull()
        if (status != null) return status == 200
        val code = runCatching {
            obj.get("code")?.takeIf { !it.isJsonNull }?.asString
        }.getOrNull()
        return code == "200"
    }
}
