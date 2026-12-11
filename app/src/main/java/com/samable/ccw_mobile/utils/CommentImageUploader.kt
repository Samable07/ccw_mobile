package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.EditText
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * 评论图片上传（评论输入栏的「图片」按钮）。
 *
 * 复刻社区网页端的评论图上传链路（见 `api记录.txt` 的「图片上传 / 评论图片」章节）：
 *
 * 1. `POST https://community-web.ccw.site/storage/post-policy`（token Cookie + a/b 签名）
 *    负载 `{purpose, fileName, contentType, fileSize, contentHash}`，其中 fileName 与
 *    contentHash 都是「文件内容 MD5」，purpose 用 `WORK_COVER`（评论图/作品封面同一类）。
 *    响应给出 COS PostObject 直传地址 `url`、对象键 `objectKey`、展示地址 `resourceUrl`
 *    以及直传表单字段 `fields`。
 * 2. `POST <url>`（multipart/form-data）：fields 逐项 append，最后 append 名为 `file`
 *    的文件；成功后展示地址直接用 `resourceUrl`（`https://m.ccw.site/works-covers/<账号id>/<md5>.<ext>`）。
 *
 * 对象键由服务端按「内容寻址」生成（`works-covers/{账号数字id}/{md5}.{ext}`），同一张图
 * 重复上传得到同一个 URL；`alreadyExists=true` 时可直接复用 resourceUrl，不再传字节。
 *
 * 图片本身：常见的 png/jpeg/webp/gif 且体积、边长都在限内时**原样上传**（保留原格式，
 * 与网页端一致，扩展名跟着真实格式走）；超大图或 HEIC 之类浏览器也传不了的格式才降采样
 * 重编码，避免把几 MB 的原图直接甩到 CDN 上。
 */
object CommentImageUploader {

    private const val TAG = "CommentImageUploader"

    /** 网关：取直传策略 */
    private const val POLICY_URL = "https://community-web.ccw.site/storage/post-policy"

    /** 图片 CDN（与 COS 桶同一批对象） */
    private const val CDN_PREFIX = "https://m.ccw.site"

    /** 评论图/作品封面走同一个 purpose */
    private const val PURPOSE = "WORK_COVER"

    /** 原样上传的体积上限，超过则降采样重编码 */
    private const val MAX_RAW_BYTES = 8 * 1024 * 1024

    /** 缩放后的最长边上限 */
    private const val MAX_DIMEN = 1600

    private const val JPEG_QUALITY = 88

    private val main = Handler(Looper.getMainLooper())

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /** 待上传的图片：字节 + 扩展名（不带点）+ mime */
    private data class Prepared(val bytes: ByteArray, val ext: String, val mime: String)

    /** 直传策略 */
    private data class Policy(
        val host: String,
        val objectKey: String,
        val resourceUrl: String,
        val fields: JSONObject,
        val alreadyExists: Boolean
    )

    /**
     * 上传图片并在主线程回调：成功返回 m.ccw.site 图片 URL，失败返回可读的错误信息。
     * 内部在后台线程读图/压缩/上传，调用方无需切线程。
     */
    fun upload(context: Context, uri: Uri, onSuccess: (String) -> Unit, onError: (String) -> Unit) {
        val appContext = context.applicationContext
        Thread {
            try {
                val prepared = prepare(appContext, uri)
                val url = uploadToCcw(appContext, prepared)
                main.post { onSuccess(url) }
            } catch (e: Exception) {
                Log.e(TAG, "评论图片上传失败", e)
                main.post { onError(e.message ?: "网络错误") }
            }
        }.start()
    }

    // ===================== 插入输入框 =====================

    /**
     * 选图前记下的光标位置。
     *
     * 打开系统相册会让输入框失焦，部分机型回来后光标位置/焦点状态已经变了，所以点「图片」
     * 按钮的那一刻先记一份快照，等上传完成再按快照决定插到哪儿。
     */
    private data class Anchor(val focused: Boolean, val start: Int, val end: Int)

    private var anchor: Anchor? = null

    /** 点「图片」按钮时调用：有光标就记住位置，没光标则记为「追加到文末」 */
    fun captureAnchor(editText: EditText) {
        val length = editText.text?.length ?: 0
        anchor = if (editText.hasFocus() && editText.selectionStart >= 0) {
            val start = editText.selectionStart.coerceIn(0, length)
            Anchor(focused = true, start = start, end = editText.selectionEnd.coerceIn(start, length))
        } else {
            Anchor(focused = false, start = length, end = length)
        }
    }

    /**
     * 把 markdown 图片语法插进输入框：
     * - 输入框已聚焦（有光标）→ 插到光标处，有选区则替换选区；
     * - 输入框没聚焦（没有光标）→ 追加到已输入文本的最后面。
     * 与相邻文字之间自动补空格，避免 `![](url)` 和正文粘连成一段无法解析的文本。
     * 插入后把光标落到 `![](url)` 之后，方便继续打字。
     */
    fun insertMarkdown(editText: EditText, url: String): Boolean {
        val editable = editText.text ?: return false
        val markdown = "![]($url)"
        val saved = anchor
        anchor = null
        val start: Int
        val end: Int
        if (saved != null && saved.focused) {
            // 选图前有光标：按记下的位置插（选区则替换）
            start = saved.start.coerceIn(0, editable.length)
            end = saved.end.coerceIn(start, editable.length)
        } else if (saved == null && editText.hasFocus() && editText.selectionStart >= 0) {
            // 没有快照（例如别处调用）：当场读光标；selectionStart 可能为 -1，这里已排除
            start = editText.selectionStart.coerceIn(0, editable.length)
            end = editText.selectionEnd.coerceIn(start, editable.length)
        } else {
            // 没有光标：接到已输入文本的最后
            start = editable.length
            end = editable.length
        }
        val insert = buildString {
            if (start > 0 && !editable[start - 1].isWhitespace()) append(' ')
            append(markdown)
            if (end < editable.length && !editable[end].isWhitespace()) append(' ')
        }
        editable.replace(start, end, insert)
        editText.setSelection((start + insert.length).coerceAtMost(editable.length))
        return true
    }

    // ===================== 发送前处理 =====================

    /** 匹配内联图片语法：markdown `![](url)` 与 html `<img ...>` */
    private val IMAGE_TOKEN = Regex(
        "!\\[[^\\]\\n]*]\\([^)\\s]*\\)|<img\\b[^>]*>",
        RegexOption.IGNORE_CASE
    )

    /**
     * 发送前把图片整理成「独占一行」：
     * `![](url)` / `<img ...>` 前后各补一个换行，再清掉行首行尾多余空格、折叠连续空行。
     *
     * 服务端与客户端渲染都是按行解析 markdown 的，图片内联在文字中间会把整行撑高
     * （图片高度可达 240dp），同行文字被挤到行底甚至被图片盖住，所以发出去的内容里
     * 图片必须单独占一行。
     */
    fun normalizeImageBlocks(text: String): String {
        if (text.isEmpty()) return text
        if (!IMAGE_TOKEN.containsMatchIn(text)) return text.trim()
        return IMAGE_TOKEN.replace(text) { "\n${it.value}\n" }
            .replace(Regex("[ \\t]+\\n"), "\n")
            .replace(Regex("\\n[ \\t]+"), "\n")
            .replace(Regex("\\n{3,}"), "\n\n")
            .trim()
    }

    // ===================== 上传：策略 → COS 直传 =====================

    private fun uploadToCcw(context: Context, file: Prepared): String {
        val token = CookieManager.getToken(context)
            ?: throw IllegalStateException("登录状态失效，请重新登录")
        val hash = md5Hex(file.bytes)
        val fileName = "$hash.${file.ext}"

        val payload = JSONObject().apply {
            put("purpose", PURPOSE)
            put("fileName", fileName)
            put("contentType", file.mime)
            put("fileSize", file.bytes.size)
            put("contentHash", hash)
        }
        val policy = requestPolicy(token, payload, fileName)

        // 内容寻址：同图已存在时服务端直接给地址，不必再传一遍字节
        if (policy.alreadyExists && policy.resourceUrl.isNotEmpty()) {
            Log.d(TAG, "同图已存在，直接复用：${policy.resourceUrl}")
            return policy.resourceUrl
        }
        if (policy.host.isEmpty() || policy.fields.length() == 0) {
            // 少数情况下服务端只回一个展示地址
            if (policy.resourceUrl.isNotEmpty()) return policy.resourceUrl
            throw IllegalStateException("上传策略不可用（缺少直传地址）")
        }

        postToCos(policy, fileName, file)
        return policy.resourceUrl.ifEmpty {
            if (policy.objectKey.isNotEmpty()) "$CDN_PREFIX/${policy.objectKey}" else ""
        }.also {
            if (it.isEmpty()) throw IllegalStateException("上传成功但未拿到图片地址")
        }
    }

    /** 取直传策略；带签名失败时退回不带 a/b 的普通请求再试一次 */
    private fun requestPolicy(token: String, payload: JSONObject, fileName: String): Policy {
        val body = try {
            CommunityApi.signedPost(token, POLICY_URL, payload, "获取上传策略")
        } catch (e: Exception) {
            Log.w(TAG, "签名请求失败，退回普通请求：${e.message}")
            plainPost(token, payload)
        }
        return parsePolicy(body, fileName)
    }

    private fun plainPost(token: String, payload: JSONObject): JSONObject {
        val request = Request.Builder()
            .url(POLICY_URL)
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$token")
            .build()
        val text = client.newCall(request).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("获取上传策略失败：HTTP ${resp.code}")
            }
            body
        }
        val root = runCatching { JSONObject(text) }.getOrNull()
            ?: throw IllegalStateException("获取上传策略失败：响应不是 JSON")
        val inner = root.optJSONObject("body") ?: root
        val status = root.optInt("status", 200)
        if (status != 200) {
            throw IllegalStateException("获取上传策略失败：${root.optString("msg").ifEmpty { "状态 $status" }}")
        }
        return inner
    }

    private fun parsePolicy(body: JSONObject, fileName: String): Policy {
        val provider = body.optString("provider")
        if (provider.isNotEmpty() && !provider.equals("COS", ignoreCase = true)) {
            throw IllegalStateException("不支持的存储类型：$provider")
        }
        val host = body.optString("url").ifEmpty { body.optString("host") }
        val objectKey = body.optString("objectKey")
        val resourceUrl = body.optString("resourceUrl").ifEmpty {
            if (objectKey.isNotEmpty()) "$CDN_PREFIX/$objectKey" else ""
        }
        val fields = body.optJSONObject("fields") ?: JSONObject()
        // key 必须与 objectKey 一致；服务端没给 key 时按约定补上
        if (objectKey.isNotEmpty() && !fields.has("key")) fields.put("key", objectKey)
        if (!fields.has("key")) fields.put("key", fileName)

        val forbidOverwrite = body.optBoolean("forbidOverwrite", false)
        if (forbidOverwrite && !fields.has("x-cos-forbid-overwrite")) {
            fields.put("x-cos-forbid-overwrite", "true")
        }
        Log.d(TAG, "上传策略：host=$host key=${fields.optString("key")} exists=${body.optBoolean("alreadyExists", false)}")
        return Policy(
            host = host,
            objectKey = objectKey,
            resourceUrl = resourceUrl,
            fields = fields,
            alreadyExists = body.optBoolean("alreadyExists", false)
        )
    }

    /** 按策略把文件 multipart 直传 COS：fields 先 append，文件字段名固定为 file 且放最后 */
    private fun postToCos(policy: Policy, fileName: String, file: Prepared) {
        val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        val keys = policy.fields.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            // 表单字段一律按字符串提交（policy/签名都是字符串，数字会被 COS 判签失败）
            builder.addFormDataPart(key, policy.fields.optString(key))
        }
        builder.addFormDataPart(
            "file",
            fileName,
            file.bytes.toRequestBody(file.mime.toMediaType())
        )

        // 直传 COS 只认表单里的签名字段，不能再带 Cookie / a-b 头
        val request = Request.Builder()
            .url(policy.host)
            .post(builder.build())
            .build()
        client.newCall(request).execute().use { resp ->
            if (resp.isSuccessful) {
                Log.d(TAG, "直传成功：${policy.objectKey}")
                return
            }
            val text = resp.body?.string().orEmpty().take(300)
            // 409：同图并发重复上传（x-cos-forbid-overwrite 生效），地址其实已经存在
            if (resp.code == 409 && policy.resourceUrl.isNotEmpty()) {
                Log.d(TAG, "409 同图已存在，复用：${policy.resourceUrl}")
                return
            }
            throw IllegalStateException("图片直传失败：HTTP ${resp.code} $text".trim())
        }
    }

    // ===================== 读图 / 压缩 =====================

    private fun prepare(context: Context, uri: Uri): Prepared {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri).orEmpty().lowercase()
        if (mime.isNotEmpty() && !mime.startsWith("image/")) {
            throw IllegalStateException("只支持上传图片")
        }
        val raw = resolver.openInputStream(uri)?.use(InputStream::readBytes)
            ?: throw IllegalStateException("读取图片失败")
        if (raw.isEmpty()) throw IllegalStateException("图片内容为空")

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        val longSide = maxOf(bounds.outWidth, bounds.outHeight)

        // 常见格式 + 体积/边长都在限内：原样上传，格式与扩展名都跟原图一致（png 还是 png）
        val knownExt = extOfMime(mime)
        if (knownExt != null && raw.size <= MAX_RAW_BYTES && (longSide <= 0 || longSide <= MAX_DIMEN)) {
            return Prepared(raw, knownExt, mimeOfExt(knownExt))
        }

        // 需要压缩（超大图）或转码（HEIC 等浏览器也传不了的格式）：降采样后重编码
        var sample = 1
        while (longSide / (sample * 2) >= MAX_DIMEN) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size, options)
            ?: throw IllegalStateException("图片解码失败（格式不支持，建议先用 JPG/PNG）")
        val scaled = scaleDown(decoded)
        if (scaled !== decoded) decoded.recycle()

        // 有透明通道的按 PNG 存，其余转 JPEG；扩展名随之变化
        val keepPng = knownExt == "png" || knownExt == "gif" || knownExt == "webp" || decoded.hasAlpha()
        val ext = if (keepPng) "png" else "jpeg"
        val out = ByteArrayOutputStream()
        try {
            scaled.compress(
                if (keepPng) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,
                if (keepPng) 100 else JPEG_QUALITY,
                out
            )
        } finally {
            scaled.recycle()
        }
        return Prepared(out.toByteArray(), ext, mimeOfExt(ext))
    }

    private fun scaleDown(src: Bitmap): Bitmap {
        val longSide = maxOf(src.width, src.height)
        if (longSide <= MAX_DIMEN) return src
        val ratio = MAX_DIMEN.toFloat() / longSide
        val width = (src.width * ratio).toInt().coerceAtLeast(1)
        val height = (src.height * ratio).toInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(src, width, height, true)
    }

    /** mime → 扩展名（只认社区存储白名单里的四种格式） */
    private fun extOfMime(mime: String): String? = when (mime) {
        "image/png" -> "png"
        "image/jpeg", "image/jpg" -> "jpeg"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        else -> null
    }

    private fun mimeOfExt(ext: String): String = when (ext) {
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
