package com.samable.ccw_mobile.modeck.mapping

import android.util.Base64
import android.util.Log
import android.webkit.CookieManager
import com.samable.ccw_mobile.modeck.model.InputMapping
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 原生直连路径：下载播放器加载的 .sb3 工程文件，从 project.json 读取
 * gandi.configs.modeckInputMapping（官方 WorksDetail 分析同源）。
 * 不依赖页面内 VM 能否被捕获，是 readWorkMapping（页面内直读）失败时的兜底。
 * 非法内容（HTML/非 ZIP）会被 ZipInputStream 拒绝并返回 null。
 */
object WorkMappingSb3 {

    private const val TAG = "CreationPlay"

    /** project.json 解析上限，防异常大文件撑爆内存 */
    private const val MAX_JSON_BYTES = 16 * 1024 * 1024

    /** 依次尝试候选 URL；返回第一个定论（含"未配置"空表），全部失败返回 null */
    fun fetchMapping(urls: List<String>): InputMapping? {
        for (url in urls) {
            fetchOne(url)?.let { return it }
        }
        return null
    }

    private fun fetchOne(url: String): InputMapping? {
        return try {
            val client = OkHttpClient.Builder()
                .callTimeout(60, TimeUnit.SECONDS)
                .build()
            val builder = Request.Builder()
                .url(url)
                .get()
                .header("Referer", "https://www.ccw.site/") // OSS 可能开了防盗链
            // sb3 与页面同域时可能需要登录态；带不上也不影响公开资源
            CookieManager.getInstance().getCookie(url)?.let { builder.header("Cookie", it) }
            client.newCall(builder.build()).execute().use { resp ->
                val contentType = resp.header("Content-Type")
                if (!resp.isSuccessful) {
                    Log.d(TAG, "sb3 fetch failed: HTTP ${resp.code} type=$contentType url=$url")
                    return null
                }
                val body = resp.body ?: return null
                val src = body.byteStream()
                val head = ByteArray(4)
                var headRead = 0
                while (headRead < 4) {
                    val n = src.read(head, headRead, 4 - headRead)
                    if (n == -1) { break }
                    headRead += n
                }
                val isZip = headRead == 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
                    head[2] == 0x03.toByte() && head[3] == 0x04.toByte()
                Log.d(TAG, "sb3 head: type=$contentType head=${head.toHex(headRead)} len=${body.contentLength()}")
                val pushback = PushbackInputStream(src, 8)
                if (headRead > 0) { pushback.unread(head, 0, headRead) }
                if (isZip) { parseZip(pushback) } else { parseMaybeJson(pushback) }
            }
        } catch (e: Exception) {
            Log.d(TAG, "sb3 mapping fetch failed: $e")
            null
        }
    }

    /** ZIP 路径：找 project.json（容忍 ./ 前缀与大小写差异）；找不到时记录前 20 个条目名 */
    private fun parseZip(src: InputStream): InputMapping? {
        ZipInputStream(src).use { zip ->
            var entry = zip.nextEntry
            val names = mutableListOf<String>()
            while (entry != null) {
                val simple = entry.name.substringAfterLast('/').lowercase()
                if (simple == "project.json") {
                    return WorkMapping.fromSb3ProjectJson(readCapped(zip))
                }
                if (names.size < 20) { names.add(entry.name) }
                entry = zip.nextEntry
            }
            Log.d(TAG, "sb3 zip has no project.json; entries=$names")
            return null
        }
    }

    /**
     * 非 ZIP 开头：CCW 的 OSS 存的是 base64 文本（type 标成 application/zip 是误标）。
     * 依次尝试：project.json 原文 → base64 解码后直接是 ZIP → 解码后带前缀的 ZIP（扫 PK 头）
     * → 解码后是 JSON 原文；全部不中则记录样本。
     */
    private fun parseMaybeJson(src: InputStream): InputMapping? {
        val text = readCapped(src)
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) {
            return WorkMapping.fromSb3ProjectJson(trimmed)
        }
        if (trimmed.length >= 16 && trimmed.matches(Regex("[A-Za-z0-9+/=\\s]+"))) {
            val bytes = try { Base64.decode(trimmed, Base64.DEFAULT) } catch (e: Exception) { null }
            if (bytes != null && bytes.isNotEmpty()) {
                Log.d(
                    TAG,
                    "sb3 b64 decoded: ${bytes.size}B head=${bytes.take(8).joinToString("") { "%02x".format(it) }}"
                )
                if (bytes.size >= 4 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte()) {
                    return parseZip(ByteArrayInputStream(bytes))
                }
                val pkIndex = indexOf(bytes, byteArrayOf(0x50, 0x4B, 0x03, 0x04))
                if (pkIndex >= 0) {
                    Log.d(TAG, "sb3 b64: PK signature at offset $pkIndex")
                    return parseZip(ByteArrayInputStream(bytes, pkIndex, bytes.size - pkIndex))
                }
                val asText = String(bytes, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
                if (asText.startsWith("{")) {
                    return WorkMapping.fromSb3ProjectJson(asText)
                }
            }
        }
        Log.d(TAG, "sb3 body not zip/json/b64: ${trimmed.take(200)}")
        return null
    }

    private fun indexOf(data: ByteArray, pattern: ByteArray): Int {
        if (data.size < pattern.size) { return -1 }
        outer@ for (i in 0..data.size - pattern.size) {
            for (j in pattern.indices) {
                if (data[i + j] != pattern[j]) { continue@outer }
            }
            return i
        }
        return -1
    }

    private fun ByteArray.toHex(count: Int): String =
        take(count).joinToString("") { "%02x".format(it) }

    private fun readCapped(src: InputStream): String {
        val out = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val n = src.read(chunk)
            if (n == -1) { break }
            total += n
            if (total > MAX_JSON_BYTES) { break }
            out.write(chunk, 0, n)
        }
        return out.toString("UTF-8")
    }
}
