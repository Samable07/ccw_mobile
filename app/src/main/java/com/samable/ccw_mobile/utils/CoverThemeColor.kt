package com.samable.ccw_mobile.utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.util.LruCache
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.request.target.CustomTarget
import com.bumptech.glide.request.transition.Transition
import com.samable.ccw_mobile.R

/**
 * 从封面图提取主题色，用作卡片底部渐变/纯色区的底色。
 *
 * 结果按 url 缓存（进程内只提取一次），并统一压暗成「scrim」色，
 * 保证叠加其上的白色文字始终可读。
 */
object CoverThemeColor {

    /** 缩略图尺寸：提取颜色只需很小的采样 */
    private const val THUMB = 64

    private val cache = LruCache<String, Int>(64)

    /** 兜底 scrim：拿不到图片或提取失败时使用 */
    fun fallback(context: Context): Int =
        ContextCompat.getColor(context, R.color.scrim_fallback)

    /**
     * 异步提取 url 对应封面的主题色（主线程回调）。
     * url 为空或加载失败时回调兜底色。
     */
    fun of(context: Context, url: String?, onReady: (Int) -> Unit) {
        if (url.isNullOrBlank()) {
            onReady(fallback(context))
            return
        }
        cache.get(url)?.let {
            onReady(it)
            return
        }
        Glide.with(context).asBitmap().load(url)
            .into(object : CustomTarget<Bitmap>(THUMB, THUMB) {
                override fun onResourceReady(resource: Bitmap, transition: Transition<in Bitmap>?) {
                    val color = dominantColor(resource)?.let(::toScrim) ?: fallback(context)
                    cache.put(url, color)
                    onReady(color)
                }

                override fun onLoadFailed(error: android.graphics.drawable.Drawable?) {
                    onReady(fallback(context))
                }

                override fun onLoadCleared(placeholder: android.graphics.drawable.Drawable?) {}
            })
    }

    /**
     * 主色提取：把像素量化到 4 位/通道的桶里，取出现最多的桶的平均色。
     * 跳过接近纯黑/纯白/灰的像素，优先有彩度的颜色，避免得到一片死灰。
     */
    private fun dominantColor(src: Bitmap): Int? {
        // 硬件位图不支持 getPixels，先转成可读位图
        val bmp = if (src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            src
        }
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return null

        val pixels = IntArray(w * h)
        bmp.getPixels(pixels, 0, w, 0, 0, w, h)

        val count = HashMap<Int, Int>()
        val sumR = HashMap<Int, Long>()
        val sumG = HashMap<Int, Long>()
        val sumB = HashMap<Int, Long>()
        var allR = 0L
        var allG = 0L
        var allB = 0L
        var allCount = 0

        for (p in pixels) {
            if (Color.alpha(p) < 200) continue
            val r = Color.red(p)
            val g = Color.green(p)
            val b = Color.blue(p)
            val lum = (0.299 * r + 0.587 * g + 0.114 * b) / 255.0
            // 剔除近黑/近白像素（背景、边框），它们不代表主题色
            if (lum < 0.06 || lum > 0.94) continue
            allR += r; allG += g; allB += b; allCount++

            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val sat = if (max == 0) 0.0 else (max - min).toDouble() / max
            // 偏灰的像素不参与「主色」竞争，避免主色退化成灰色
            if (sat < 0.12) continue

            val key = (r shr 4 shl 8) or (g shr 4 shl 4) or (b shr 4)
            count[key] = (count[key] ?: 0) + 1
            sumR[key] = (sumR[key] ?: 0L) + r
            sumG[key] = (sumG[key] ?: 0L) + g
            sumB[key] = (sumB[key] ?: 0L) + b
        }

        // 有彩度主色：取出现最多的桶
        val best = count.maxByOrNull { it.value }?.key
        if (best != null) {
            val n = count.getValue(best)
            return Color.rgb(
                (sumR.getValue(best) / n).toInt(),
                (sumG.getValue(best) / n).toInt(),
                (sumB.getValue(best) / n).toInt()
            )
        }

        // 兜底：整图非极端像素的平均色（灰度封面也能给出一个近似色）
        if (allCount > 0) {
            return Color.rgb(
                (allR / allCount).toInt(),
                (allG / allCount).toInt(),
                (allB / allCount).toInt()
            )
        }
        return null
    }

    /** 压暗为 scrim 色：保留色相，限制明度上限，保证白色文字对比度 */
    private fun toScrim(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = hsv[2].coerceAtMost(0.42f)
        hsv[1] = hsv[1].coerceAtMost(0.85f)
        return Color.HSVToColor(hsv)
    }
}
