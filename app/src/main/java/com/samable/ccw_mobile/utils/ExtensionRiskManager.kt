package com.samable.ccw_mobile.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.google.gson.JsonParser
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** 拓展评价标签（如 安全 (84)、潜在风险 (4)） */
data class ExtensionReviewTag(val tag: String, val count: Int)

/**
 * CCW 扩展实验广场（未经 CCW 审核的扩展）信息，来自
 * GET https://bfs-web.ccw.site/extensions/{eid}
 */
data class ExtensionRiskInfo(
    val eid: String,
    val name: String,
    val version: String,
    val publisherName: String,
    val averageRating: Double,
    val reviewCount: Int,
    val tags: List<ExtensionReviewTag>,
    val reviewText: String,
    val reviewerName: String,
    /** 与网页端一致的安全分类：SAFE / UNKNOWN / DANGEROUS */
    val safetyType: Int,
    val detailUrl: String
) {
    companion object {
        const val SAFE = 0
        const val UNKNOWN = 1
        const val DANGEROUS = 2
    }
}

/**
 * 拓展风险评估信息管理器。
 * - 以 eid 为维度缓存（与作品无关），SharedPreferences + 内存两级缓存；
 * - 24 小时内重复查询直接返回缓存，过期后重新请求接口；
 * - 接口查无此拓展（官方内置扩展）永久缓存，之后不再请求接口；
 * - 网络失败不写缓存，下次可重试。
 */
object ExtensionRiskManager {

    private const val TAG = "ExtensionRisk"
    private const val TTL_MS = 24 * 60 * 60 * 1000L
    private const val PREFS_NAME = "extension_risk_cache"
    private const val KEY_PREFIX = "ext_"
    private const val API_BASE = "https://bfs-web.ccw.site/extensions/"
    private const val DETAIL_BASE = "https://assets.ccw.site/extension/"

    private val gson = Gson()
    private val mainHandler = Handler(Looper.getMainLooper())

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    private data class CacheEntry(val fetchedAt: Long, val found: Boolean, val info: ExtensionRiskInfo?)

    private val memoryCache = ConcurrentHashMap<String, CacheEntry>()
    private val pending = ConcurrentHashMap<String, MutableList<(ExtensionRiskInfo?) -> Unit>>()

    /**
     * 异步加载拓展信息，回调在主线程。
     * 返回 null 表示：非扩展广场拓展（官方内置/已下架）或网络失败，此时不应显示风险标记。
     */
    fun load(context: Context, eid: String, callback: (ExtensionRiskInfo?) -> Unit) {
        val app = context.applicationContext
        val key = eid.trim()
        if (key.isEmpty()) {
            mainHandler.post { callback(null) }
            return
        }
        val cached = readCache(app, key)
        if (cached != null) {
            val info = if (cached.found) cached.info else null
            mainHandler.post { callback(info) }
            return
        }
        var shouldFetch = false
        synchronized(pending) {
            val list = pending[key]
            if (list != null) {
                list.add(callback)
            } else {
                pending[key] = mutableListOf(callback)
                shouldFetch = true
            }
        }
        if (!shouldFetch) return
        thread {
            val entry = fetch(key)
            if (entry != null) writeCache(app, key, entry)
            val listeners = synchronized(pending) { pending.remove(key) }
            val info = if (entry?.found == true) entry.info else null
            mainHandler.post { listeners?.forEach { it(info) } }
        }
    }

    // ===================== 缓存 =====================

    private fun readCache(context: Context, key: String): CacheEntry? {
        val now = System.currentTimeMillis()
        val mem = memoryCache[key]
        if (mem != null) {
            if (isFresh(mem, now)) return mem
            memoryCache.remove(key)
        }
        val raw = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PREFIX + key, null) ?: return null
        val entry = try {
            gson.fromJson(raw, CacheEntry::class.java)
        } catch (e: Exception) {
            null
        } ?: return null
        if (!isFresh(entry, now)) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().remove(KEY_PREFIX + key).apply()
            return null
        }
        memoryCache[key] = entry
        return entry
    }

    private fun isFresh(entry: CacheEntry, now: Long): Boolean {
        // 官方内置拓展（接口查无记录）永久有效，不再重新请求
        if (!entry.found) return true
        val age = now - entry.fetchedAt
        return age in 0 until TTL_MS
    }

    private fun writeCache(context: Context, key: String, entry: CacheEntry) {
        memoryCache[key] = entry
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_PREFIX + key, gson.toJson(entry)).apply()
        } catch (e: Exception) {
            Log.e(TAG, "写入缓存失败：${e.message}")
        }
    }

    // ===================== 网络与解析 =====================

    private fun fetch(eid: String): CacheEntry? {
        return try {
            val request = Request.Builder().url(API_BASE + eid).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                val json = response.body?.string() ?: return null
                val now = System.currentTimeMillis()
                val root = try {
                    JsonParser.parseString(json).asJsonObject
                } catch (e: Exception) {
                    return null
                }
                val body = root.get("body")?.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return CacheEntry(now, false, null)
                val info = parseInfo(eid, body) ?: return CacheEntry(now, false, null)
                CacheEntry(now, true, info)
            }
        } catch (e: Exception) {
            Log.e(TAG, "获取拓展 $eid 信息失败：${e.message}")
            null
        }
    }

    private fun parseInfo(eid: String, body: com.google.gson.JsonObject): ExtensionRiskInfo? {
        val name = body.str("name") ?: eid
        val versions = body.getAsJsonArray("versions")
        val firstVersion = versions?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        val version = firstVersion?.str("version").orEmpty()
        val publisherName = body.getAsJsonObject("publisher")?.str("nickname").orEmpty()

        val stats = body.getAsJsonObject("stats")
        val rating = stats?.num("averageRating") ?: 0.0
        val reviewCount = (stats?.num("reviewCount") ?: 0.0).toInt()

        // 与网页端一致：仅展示风险类评价标签（排除「风险未知」），按数量降序取前 2 个
        val rawTags = stats?.getAsJsonArray("reviewTags")
        val tags = mutableListOf<ExtensionReviewTag>()
        rawTags?.forEach { el ->
            if (el.isJsonObject) {
                val obj = el.asJsonObject
                val tag = obj.str("tag") ?: return@forEach
                if (tag in SAFETY_TAGS) {
                    tags.add(ExtensionReviewTag(tag, (obj.num("count") ?: 0.0).toInt()))
                }
            }
        }
        tags.sortByDescending { it.count }
        val topTags = tags.take(2)

        var reviewText = ""
        var reviewerName = ""
        val reviews = stats?.getAsJsonArray("mostApprovedReviews")
        val topReview = reviews?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
        if (topReview != null) {
            val raw = topReview.str("content").orEmpty()
            val lines = raw.split("\n").toMutableList()
            while (lines.isNotEmpty() && (lines[0].startsWith("-评分") ||
                        lines[0].startsWith("-标签") || lines[0].startsWith("-版本"))) {
                lines.removeAt(0)
            }
            reviewText = lines.joinToString("\n").trim()
            reviewerName = topReview.getAsJsonObject("commenter")?.str("name").orEmpty()
        }

        val safeCount = tags.firstOrNull { it.tag == "安全" }?.count ?: 0
        val dangerCount = tags.firstOrNull { it.tag == "危险" }?.count ?: 0
        val potentialCount = tags.firstOrNull { it.tag == "潜在风险" }?.count ?: 0
        val safetyType = when {
            dangerCount >= safeCount && dangerCount >= 3 -> ExtensionRiskInfo.DANGEROUS
            dangerCount < safeCount && safeCount >= 5 && dangerCount < 3 && potentialCount <= 3 ->
                ExtensionRiskInfo.SAFE
            else -> ExtensionRiskInfo.UNKNOWN
        }

        return ExtensionRiskInfo(
            eid = eid,
            name = name,
            version = version,
            publisherName = publisherName,
            averageRating = rating,
            reviewCount = reviewCount,
            tags = topTags,
            reviewText = reviewText,
            reviewerName = reviewerName,
            safetyType = safetyType,
            detailUrl = "$DETAIL_BASE$eid?tab=sourceCode&version=$version"
        )
    }

    private val SAFETY_TAGS = setOf("安全", "危险", "潜在风险")

    private fun com.google.gson.JsonObject.str(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return try {
            el.asString
        } catch (e: Exception) {
            null
        }
    }

    private fun com.google.gson.JsonObject.num(key: String): Double? {
        val el = get(key) ?: return null
        if (el.isJsonNull || !el.isJsonPrimitive) return null
        return try {
            el.asDouble
        } catch (e: Exception) {
            null
        }
    }
}
