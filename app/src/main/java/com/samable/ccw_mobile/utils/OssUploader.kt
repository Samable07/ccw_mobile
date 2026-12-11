package com.samable.ccw_mobile.utils

import android.util.Base64
import android.util.Log
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * OSS 图片上传（复刻社区网页端的上传链路）：
 *
 * 1. POST https://community-web.ccw.site/ccw-main/status（带 token Cookie）
 *    → body.data 为 AES-CBC 加密的 STS 凭证 JSON；body.datetime 为过期时间。
 *    解密密钥/IV 来自「cookie-user-id」Cookie：key = 其后 16 位，iv = 其前 16 位。
 *    该值由登录接口 Set-Cookie 下发（LoginActivity 保存）；未取到时退回 token 候选值。
 *    解密结果形如 {"accessKeyId":…,"accessKeySecret":…,"securityToken":…}。
 *
 * 2. 以 STS 凭证对 PUT 请求做 OSS V1 签名（Authorization: OSS ak:sig + x-oss-security-token 头），
 *    把图片二进制 PUT 到
 *    https://zhishi.oss-cn-beijing.aliyuncs.com/creator-college/images/<md5hex>.<ext>
 *
 * 3. 返回引用 URL https://m.ccw.site/creator-college/images/<md5hex>.<ext>
 *    （m.ccw.site 与 OSS 桶为同一对象，网页端即以此域名引用）。
 */
object OssUploader {

    private const val TAG = "OssUploader"
    private const val BUCKET = "zhishi"
    private const val ENDPOINT = "https://$BUCKET.oss-cn-beijing.aliyuncs.com"
    private const val CDN_PREFIX = "https://m.ccw.site"
    private const val KEY_PREFIX = "creator-college/images"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    data class StsToken(
        val accessKeyId: String,
        val accessKeySecret: String,
        val securityToken: String
    )

    /**
     * 上传图片并返回最终引用 URL（m.ccw.site 域名）。
     * 文件名用随机 32 位十六进制（与网页端一致），避免与已存在对象冲突（409）。
     * @param ext 扩展名（不带点），如 "png" / "jpeg" / "webp" / "gif"
     */
    fun uploadImage(context: android.content.Context, bytes: ByteArray, ext: String): String {
        val token = CookieManager.getToken(context)
            ?: throw IllegalStateException("登录状态失效，请重新登录")
        val sts = fetchSts(token, CookieManager.getCookieUserId(context))
        var key = "$KEY_PREFIX/${randomHex32()}.$ext"
        try {
            putObject(sts, key, bytes, "image/$ext")
        } catch (e: OssConflictException) {
            // 409：对象已存在且不可覆盖，换一个名字重试一次
            key = "$KEY_PREFIX/${randomHex32()}.$ext"
            putObject(sts, key, bytes, "image/$ext")
        }
        return "$CDN_PREFIX/$key"
    }

    /** OSS 返回 409（对象冲突，如桶禁止覆盖已存在对象）时抛出 */
    private class OssConflictException(message: String) : Exception(message)

    // ===================== STS 凭证 =====================

    private fun fetchSts(token: String, cookieUserId: String?): StsToken {
        val cookie = buildString {
            append("token=$token")
            if (!cookieUserId.isNullOrEmpty()) append("; cookie-user-id=$cookieUserId")
        }
        val request = Request.Builder()
            .url("https://community-web.ccw.site/ccw-main/status")
            .post("".toRequestBody())
            .addHeader("Cookie", cookie)
            .build()
        val json = client.newCall(request).execute().body?.string()
            ?: throw IllegalStateException("获取上传凭证失败：空响应")
        Log.d(TAG, "status 响应：$json")

        val root = JSONObject(json)
        val body = root.optJSONObject("body")
        val encrypted = body?.optString("data").orEmpty()
        if (encrypted.isEmpty()) {
            throw IllegalStateException("获取上传凭证失败：${root.optString("msg")}")
        }

        // AES 密钥/IV 来自 cookie-user-id：key = 后 16 位，iv = 前 16 位。
        // 该 Cookie 由登录接口下发（LoginActivity 已保存）；未取到时退回 token 全串/token 后 24 位。
        val keyCandidates = linkedSetOf<String>()
        if (!cookieUserId.isNullOrEmpty() && cookieUserId.length >= 16) keyCandidates.add(cookieUserId)
        keyCandidates.add(token)
        keyCandidates.add(token.takeLast(24))
        var lastError: Exception? = null
        for (candidate in keyCandidates) {
            if (candidate.length < 16) continue
            try {
                val plain = aesCbcDecrypt(encrypted, candidate.takeLast(16), candidate.take(16))
                val obj = JSONObject(plain)
                val ak = obj.optString("accessKeyId")
                if (ak.isNotEmpty()) {
                    return StsToken(ak, obj.optString("accessKeySecret"), obj.optString("securityToken"))
                }
            } catch (e: Exception) {
                lastError = e
            }
        }
        throw IllegalStateException(
            "上传凭证解密失败，请退出后重新登录再试（需要 cookie-user-id）",
            lastError
        )
    }

    private fun aesCbcDecrypt(base64Data: String, key: String, iv: String): String {
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(
            Cipher.DECRYPT_MODE,
            SecretKeySpec(key.toByteArray(StandardCharsets.UTF_8), "AES"),
            IvParameterSpec(iv.toByteArray(StandardCharsets.UTF_8))
        )
        val plain = cipher.doFinal(Base64.decode(base64Data, Base64.DEFAULT))
        return String(plain, StandardCharsets.UTF_8)
    }

    // ===================== OSS PUT（V1 签名） =====================

    private fun putObject(sts: StsToken, key: String, bytes: ByteArray, contentType: String) {
        val gmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        val date = gmt.format(Date())
        val contentMd5 = Base64.encodeToString(md5(bytes), Base64.NO_WRAP)

        // StringToSign = VERB\nContent-MD5\nContent-Type\nDate\nCanonicalizedOSSHeaders + CanonicalizedResource
        val stringToSign = "PUT\n$contentMd5\n$contentType\n$date\n" +
            "x-oss-security-token:${sts.securityToken}\n" +
            "/$BUCKET/$key"
        val signature = Base64.encodeToString(
            hmacSha1(sts.accessKeySecret.toByteArray(StandardCharsets.UTF_8), stringToSign.toByteArray(StandardCharsets.UTF_8)),
            Base64.NO_WRAP
        )

        val request = Request.Builder()
            .url("$ENDPOINT/$key")
            .put(bytes.toRequestBody(contentType.toMediaType()))
            .addHeader("Date", date)
            .addHeader("Content-MD5", contentMd5)
            .addHeader("x-oss-security-token", sts.securityToken)
            .addHeader("Authorization", "OSS ${sts.accessKeyId}:$signature")
            .build()
        val response = client.newCall(request).execute()
        val respBody = response.body?.string()
        if (!response.isSuccessful) {
            val ossCode = Regex("<Code>([^<]+)</Code>").find(respBody.orEmpty())?.groupValues?.get(1)
            Log.e(TAG, "OSS PUT 失败：${response.code} $ossCode $respBody")
            if (response.code == 409) {
                throw OssConflictException("图片上传失败：409 ${ossCode.orEmpty()}".trim())
            }
            throw IllegalStateException("图片上传失败：${response.code} ${ossCode.orEmpty()}".trim())
        }
        Log.d(TAG, "OSS PUT 成功：$key")
    }

    // ===================== 工具 =====================

    private fun randomHex32(): String =
        UUID.randomUUID().toString().replace("-", "")

    private fun md5(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("MD5").digest(bytes)

    private fun hmacSha1(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(key, "HmacSHA1"))
        return mac.doFinal(data)
    }
}
