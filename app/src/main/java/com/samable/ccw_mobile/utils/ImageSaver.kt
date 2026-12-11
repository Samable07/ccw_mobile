package com.samable.ccw_mobile.utils

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * 图片下载 / 保存工具。
 *
 * 保存优先「原样落盘」：直接取图片原始字节写入相册，保留 PNG 透明通道、GIF 动图与原始画质；
 * 只有原始字节拿不到（防盗链、非标准响应等）时才回退成 Glide 解码后转码 JPEG。
 * 同一份缓存文件也可直接用于系统分享，避免保存和分享各下载一次。
 */
object ImageSaver {

    /** 缓存子目录：既做保存中转，也做分享文件的来源 */
    private const val CACHE_DIR = "image_downloads"

    /** 缓存文件保留时长（分享/保存完成后仍可能被接收方读取，不宜立即删除） */
    private const val CACHE_KEEP_MILLIS = 24 * 60 * 60 * 1000L

    private val mainHandler = Handler(Looper.getMainLooper())

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * 下载图片原始字节到缓存目录，供分享等场景使用。
     * [onResult] 在主线程回调：成功时给出文件与 MIME，失败时文件为 null。
     */
    fun downloadToCache(context: Context, url: String, onResult: (File?, String) -> Unit) {
        val appContext = context.applicationContext
        Thread {
            val fetched = fetch(appContext, url)
            mainHandler.post { onResult(fetched?.first, fetched?.second ?: "image/jpeg") }
        }.start()
    }

    /**
     * 下载 [url] 对应的图片并保存到系统相册；[onResult] 在主线程回调是否成功。
     * [album] 为相册下的子目录名（为空则直接放 Pictures 根目录）。
     */
    fun saveFromUrl(context: Context, url: String, album: String? = null, onResult: (Boolean) -> Unit = {}) {
        val appContext = context.applicationContext
        Thread {
            val fetched = fetch(appContext, url)
            if (fetched != null && publish(appContext, fetched.first, fetched.second, album)) {
                mainHandler.post { onResult(true) }
                return@Thread
            }
            // 原始字节不可用：回退到位图解码（Glide 必须回到主线程发起）
            mainHandler.post { saveBitmapFromUrl(appContext, url, album, onResult) }
        }.start()
    }

    /** 位图写入相册；返回是否成功 */
    fun saveBitmap(context: Context, bitmap: Bitmap, album: String? = null): Boolean {
        val name = "CCW_${stamp()}.jpg"
        return try {
            writeToGallery(context, name, "image/jpeg", album) { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }
        } catch (e: Exception) {
            android.util.Log.e("ImageSaver", "保存图片失败：${e.message}")
            false
        }
    }

    // -------------------- 下载 --------------------

    private fun saveBitmapFromUrl(context: Context, url: String, album: String?, onResult: (Boolean) -> Unit) {
        Glide.with(context).asBitmap().load(url).into(object : CustomTarget<Bitmap>() {
            override fun onResourceReady(bitmap: Bitmap, transition: Transition<in Bitmap>?) {
                // 原图可能是大图，压缩写盘放到后台线程，避免阻塞主线程
                Thread {
                    val ok = saveBitmap(context, bitmap, album)
                    mainHandler.post { onResult(ok) }
                }.start()
            }

            override fun onLoadFailed(errorDrawable: Drawable?) {
                onResult(false)
            }

            override fun onLoadCleared(placeholder: Drawable?) {}
        })
    }

    /** 拉取图片原始字节到缓存目录，失败返回 null */
    private fun fetch(context: Context, url: String): Pair<File, String>? {
        return try {
            val response = client.newCall(Request.Builder().url(url).build()).execute()
            response.use { resp ->
                val body = resp.body
                if (!resp.isSuccessful || body == null) return null
                val headerType = body.contentType()?.toString()?.substringBefore(';')?.trim()
                // 服务端明确声明非图片（典型是 200 的 HTML 错误页）时直接放弃，交给位图解码回退
                if (headerType != null && !headerType.startsWith("image/")) return null
                val mime = headerType ?: guessMimeType(url)
                val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
                clearStaleFiles(dir)
                val file = File(dir, "img_${System.currentTimeMillis()}_${Math.abs(url.hashCode())}.${extensionFor(mime)}")
                body.byteStream().use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                if (file.length() <= 0L) {
                    file.delete()
                    null
                } else {
                    file to mime
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("ImageSaver", "下载图片失败：${e.message}")
            null
        }
    }

    /** 清理过期缓存，避免缓存目录无限增长 */
    private fun clearStaleFiles(dir: File) {
        val files = dir.listFiles() ?: return
        val now = System.currentTimeMillis()
        files.forEach { file ->
            if (now - file.lastModified() > CACHE_KEEP_MILLIS) file.delete()
        }
    }

    // -------------------- 落盘 --------------------

    /**
     * 把文件写入系统相册。API 29+ 走 MediaStore（IS_PENDING 保证相册不会扫到半截文件），
     * 更低版本写公共 Pictures 目录（调用方需已获得 WRITE_EXTERNAL_STORAGE 权限）。
     */
    private fun publish(context: Context, file: File, mime: String, album: String?): Boolean {
        val name = "CCW_${stamp()}.${extensionFor(mime)}"
        return try {
            writeToGallery(context, name, mime, album) { out ->
                file.inputStream().use { input -> input.copyTo(out) }
            }
        } catch (e: Exception) {
            android.util.Log.e("ImageSaver", "保存图片失败：${e.message}")
            false
        }
    }

    private fun writeToGallery(
        context: Context,
        name: String,
        mime: String,
        album: String?,
        writer: (OutputStream) -> Unit
    ): Boolean {
        val relativeDir = if (album.isNullOrBlank()) {
            Environment.DIRECTORY_PICTURES
        } else {
            "${Environment.DIRECTORY_PICTURES}/$album"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, relativeDir)
                // 写入完成前对其他应用不可见，避免相册扫描到半截文件
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            try {
                resolver.openOutputStream(uri)?.use(writer) ?: run {
                    resolver.delete(uri, null, null)
                    return false
                }
                resolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                    null,
                    null
                )
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return true
        }

        @Suppress("DEPRECATION")
        val base = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES)
        val dir = if (album.isNullOrBlank()) base else File(base, album)
        if (!dir.exists() && !dir.mkdirs()) return false
        val dest = File(dir, name)
        dest.outputStream().use(writer)
        // 旧系统写公共目录后需要主动通知媒体库，否则相册里看不到刚保存的图片
        MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf(mime), null)
        return true
    }

    // -------------------- 类型推断 --------------------

    private fun stamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())

    private fun extensionFor(mime: String): String = when (mime.lowercase(Locale.US)) {
        "image/png" -> "png"
        "image/webp" -> "webp"
        "image/gif" -> "gif"
        "image/bmp", "image/x-ms-bmp" -> "bmp"
        "image/heic", "image/heif" -> "heic"
        "image/svg+xml" -> "svg"
        else -> "jpg"
    }

    /** 没有 Content-Type 时按 URL 后缀猜类型，实在猜不到按 JPEG 处理 */
    private fun guessMimeType(url: String): String {
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        return when {
            path.endsWith(".png") -> "image/png"
            path.endsWith(".webp") -> "image/webp"
            path.endsWith(".gif") -> "image/gif"
            path.endsWith(".bmp") -> "image/bmp"
            path.endsWith(".heic") || path.endsWith(".heif") -> "image/heic"
            path.endsWith(".svg") -> "image/svg+xml"
            else -> "image/jpeg"
        }
    }
}
