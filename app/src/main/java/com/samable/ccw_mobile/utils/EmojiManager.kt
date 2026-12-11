package com.samable.ccw_mobile.utils

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.samable.ccw_mobile.model.EmojiCategoryItem
import com.samable.ccw_mobile.model.EmojiCategoryResponse
import com.samable.ccw_mobile.model.EmojiEntry
import com.samable.ccw_mobile.model.EmojiGroup
import com.samable.ccw_mobile.model.EmojiItem
import com.samable.ccw_mobile.model.EmojiListResponse
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * 站内表情：消息正文中以「(分类名_表情名)」形式出现（如 (小动物情绪艺术_神作)）。
 * emoji/all 返回的 category 是分类 id（字符串），需经 emoji/category/list 建 id→名字映射，
 * 组出「分类名_表情名 → imageUrl」查找表；另存「分类id_表情名」兜底键。
 * 先读本地缓存（第二次启动起即时可用），再后台刷新一次网络（覆盖首次安装与新增表情）。
 */
object EmojiManager {
    private const val TAG = "Emoji"
    private const val EMOJI_ALL_URL = "https://community-web.ccw.site/emoji/all"
    private const val CATEGORY_LIST_URL = "https://community-web.ccw.site/emoji/category/list"
    private const val PREFS_NAME = "emoji_cache"
    private const val KEY_MAP_JSON = "emoji_map_json"
    private const val KEY_GROUPS_JSON = "emoji_groups_json_v2" // v2：分组带分类图标

    /** 单次加载内的网络重试次数与基础间隔（间隔随次数递增） */
    private const val FETCH_ATTEMPTS = 3
    private const val RETRY_DELAY_MS = 2000L

    /** 整体失败后，距上次发起多久才允许再次触发（渲染路径每次渲染都会调 preload） */
    private const val RETRY_INTERVAL_MS = 15_000L

    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    /** key: "分类名_表情名"（或兜底 "分类id_表情名"）→ imageUrl；整体原子替换，线程安全 */
    @Volatile private var emojiUrls: Map<String, String> = emptyMap()

    /** 按分类分组的表情（表情面板用）；整体原子替换 */
    @Volatile private var groupedEmojis: List<EmojiGroup> = emptyList()

    /** 表情数据加载完成的回调（主线程）；面板注册后首次加载完成即回调 */
    private val listeners = mutableSetOf<() -> Unit>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listenerLock = Any()

    private val networkRefreshing = AtomicBoolean(false)

    /** 上次发起拉取的时刻（elapsedRealtime）：失败后间隔够久才允许渲染路径再次触发重试 */
    @Volatile private var lastAttemptAt = 0L

    /** 查表情图片地址；未命中返回 null（正文保留原文） */
    fun lookup(key: String): String? = emojiUrls[key]

    /** 按分类分组的表情（表情面板用）；未加载完成时为空列表 */
    fun groups(): List<EmojiGroup> = groupedEmojis

    /**
     * 面板注册数据回调：已加载完成时立即回调一次，否则等后台加载完成后回调（主线程）。
     * 返回的 Runnable 用于注销。
     */
    fun addListener(listener: () -> Unit): Runnable {
        val alreadyLoaded = groupedEmojis.isNotEmpty()
        if (alreadyLoaded) {
            mainHandler.post(listener)
        } else {
            synchronized(listenerLock) { listeners.add(listener) }
        }
        return Runnable { synchronized(listenerLock) { listeners.remove(listener) } }
    }

    /** 面板打开时确保数据就绪（走与渲染路径相同的加载/重试节流） */
    fun ensureLoaded(context: Context) {
        preload(context)
    }

    private fun notifyLoaded() {
        val snapshot = synchronized(listenerLock) { listeners.toList() }
        if (snapshot.isEmpty()) return
        mainHandler.post { snapshot.forEach { it() } }
    }

    /** 尽早预加载：先同步读本地缓存保证即时可用；无数据时后台拉取（失败可被后续渲染再次触发重试） */
    fun preload(context: Context) {
        val app = context.applicationContext
        if (emojiUrls.isNotEmpty() && groupedEmojis.isNotEmpty()) return
        if (emojiUrls.isEmpty() || groupedEmojis.isEmpty()) loadFromPrefs(app)
        if (emojiUrls.isNotEmpty() && groupedEmojis.isNotEmpty()) return
        // 失败重试节流：距上次发起不足 RETRY_INTERVAL_MS 时跳过，避免渲染路径反复打接口
        if (networkRefreshing.get() ||
            android.os.SystemClock.elapsedRealtime() - lastAttemptAt < RETRY_INTERVAL_MS
        ) return
        refreshFromNetwork(app)
    }

    private fun loadFromPrefs(context: Context) {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.getString(KEY_MAP_JSON, null)?.let { json ->
                val type = object : TypeToken<Map<String, String>>() {}.type
                val map: Map<String, String>? = gson.fromJson(json, type)
                if (!map.isNullOrEmpty()) emojiUrls = map
            }
            prefs.getString(KEY_GROUPS_JSON, null)?.let { json ->
                val type = object : TypeToken<List<EmojiGroup>>() {}.type
                val groups: List<EmojiGroup>? = gson.fromJson(json, type)
                if (!groups.isNullOrEmpty()) groupedEmojis = groups
            }
        } catch (e: Exception) {
            Log.e(TAG, "读取表情缓存失败：${e.message}")
        }
    }

    /** 后台拉取表情与分类，重建查找表并写缓存；单次加载内重试多次（冷启动时网络可能未就绪） */
    private fun refreshFromNetwork(context: Context) {
        if (!networkRefreshing.compareAndSet(false, true)) return
        lastAttemptAt = android.os.SystemClock.elapsedRealtime()
        thread {
            try {
                for (attempt in 1..FETCH_ATTEMPTS) {
                    try {
                        val emojis = fetchEmojis()
                        if (emojis.isNotEmpty()) {
                            val categories = fetchCategories()
                            val map = buildLookup(emojis, categories)
                            val groups = buildGroups(emojis, categories)
                            if (map.isNotEmpty()) {
                                emojiUrls = map
                                saveToPrefs(context, map)
                            }
                            if (groups.isNotEmpty()) {
                                groupedEmojis = groups
                                saveGroupsToPrefs(context, groups)
                            }
                            notifyLoaded()
                            break
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "拉取表情失败(第${attempt}次)：${e.message}")
                    }
                    if (attempt < FETCH_ATTEMPTS) Thread.sleep(RETRY_DELAY_MS * attempt)
                }
            } finally {
                networkRefreshing.set(false)
            }
        }
    }

    /** 组查找表：优先「分类名_表情名」（消息中的写法），「分类id_表情名」兜底；重复取先出现的 */
    private fun buildLookup(emojis: List<EmojiItem>, categories: Map<String, EmojiCategoryItem>): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        fun put(key: String, url: String) {
            if (!map.containsKey(key)) map[key] = url
        }
        for (e in emojis) {
            val url = e.imageUrl?.takeIf { it.isNotBlank() } ?: continue
            if (e.status != null && e.status != "ENABLED") continue
            val name = e.name?.takeIf { it.isNotBlank() } ?: continue
            val catId = e.category?.takeIf { it.isNotBlank() } ?: continue
            categories[catId]?.name?.let { put("${it}_$name", url) }
            put("${catId}_$name", url)
        }
        return map
    }

    /**
     * 按分类分组（表情面板）：分类顺序与 /emoji/category/list 一致，
     * 未在分类表中出现的分类追加到末尾（用分类 id 当名字兜底）。
     */
    private fun buildGroups(emojis: List<EmojiItem>, categories: Map<String, EmojiCategoryItem>): List<EmojiGroup> {
        val buckets = LinkedHashMap<String, MutableList<EmojiEntry>>()
        for (e in emojis) {
            val url = e.imageUrl?.takeIf { it.isNotBlank() } ?: continue
            if (e.status != null && e.status != "ENABLED") continue
            val name = e.name?.takeIf { it.isNotBlank() } ?: continue
            val catId = e.category?.takeIf { it.isNotBlank() } ?: continue
            val catName = categories[catId]?.name ?: catId
            buckets.getOrPut(catId) { mutableListOf() }
                .add(EmojiEntry(name = name, url = url, categoryName = catName, categoryId = catId))
        }
        if (buckets.isEmpty()) return emptyList()
        val ordered = LinkedHashMap<String, MutableList<EmojiEntry>>()
        for ((id, _) in categories) {
            buckets[id]?.let { ordered[id] = it }
        }
        for ((id, list) in buckets) {
            if (!ordered.containsKey(id)) ordered[id] = list
        }
        return ordered.map { (id, list) ->
            val cat = categories[id]
            EmojiGroup(name = cat?.name ?: id, id = id, iconUrl = cat?.imageUrl, entries = list)
        }
    }

    private fun fetchEmojis(): List<EmojiItem> {
        val request = Request.Builder()
            .url(EMOJI_ALL_URL)
            .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
            .addHeader("Content-Type", "application/json")
            .build()
        client.newCall(request).execute().use { response ->
            val json = response.body?.string()
            if (!response.isSuccessful || json == null) return emptyList()
            return gson.fromJson(json, EmojiListResponse::class.java).body ?: emptyList()
        }
    }

    /** 分类 id → 分类（名字 + 标志图）；失败返回空表（此时只剩 id 兜底键） */
    private fun fetchCategories(): Map<String, EmojiCategoryItem> {
        return try {
            val request = Request.Builder()
                .url(CATEGORY_LIST_URL)
                .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType()))
                .addHeader("Content-Type", "application/json")
                .build()
            client.newCall(request).execute().use { response ->
                val json = response.body?.string()
                if (!response.isSuccessful || json == null) return emptyMap()
                val body = gson.fromJson(json, EmojiCategoryResponse::class.java).body ?: emptyList()
                body.mapNotNull { c ->
                    val name = c.name?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    c.id.toString() to EmojiCategoryItem(id = c.id, name = name, imageUrl = c.imageUrl)
                }.toMap()
            }
        } catch (e: Exception) {
            Log.e(TAG, "拉取表情分类失败：${e.message}")
            emptyMap()
        }
    }

    private fun saveToPrefs(context: Context, map: Map<String, String>) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_MAP_JSON, gson.toJson(map)).apply()
        } catch (e: Exception) {
            Log.e(TAG, "写表情缓存失败：${e.message}")
        }
    }

    private fun saveGroupsToPrefs(context: Context, groups: List<EmojiGroup>) {
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putString(KEY_GROUPS_JSON, gson.toJson(groups)).apply()
        } catch (e: Exception) {
            Log.e(TAG, "写表情分组缓存失败：${e.message}")
        }
    }
}
