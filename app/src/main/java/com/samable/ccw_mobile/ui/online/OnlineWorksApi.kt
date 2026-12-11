package com.samable.ccw_mobile.ui.online

import android.util.Log
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.StudentOverview
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class OnlineSubjectPage(
    val page: Int,
    val totalPages: Int,
    val creationOids: List<String>,
    // PlayArea 单作品 OID（特殊作品，展示大卡片）
    val playAreaOids: List<String> = emptyList(),
    // 每个大卡片对应的模块标题/副标题数组，与 playAreaOids 顺序一致
    val headerTitles: List<String> = emptyList(),
    val headerSubtitles: List<String> = emptyList()
)

object OnlineWorksApi {

    private const val TAG = "OnlineWorks"
    private const val TOKEN = "JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536"
    private const val SUBJECT_URL = "https://community-web.ccw.site/subject_area/page_by_channel"
    private const val CREATION_BATCH_URL = "https://community-web.ccw.site/creation/page"

    private val gson = GsonBuilder().setLenient().create()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    // ===== 缓存（每次进程只加载一次，之后直接读缓存，减少 API 调用） =====
    @Volatile
    private var homeCache: List<CreationSimple>? = null

    @Volatile
    private var weeklyHotCache: List<CreationSimple>? = null

    private val pageCache = HashMap<String, List<CreationSimple>>()

    /**
     * 专题分页：subject_area/page_by_channel
     * 只提取 PlayAreaComponent.data.creationOid
     */
    fun fetchSubjectPage(page: Int, perPage: Int = 5, channel: String = "mmo"): OnlineSubjectPage {
        val jsonBody = """
            {
                "page": $page,
                "perPage": $perPage,
                "sortField": "campaignResourceId",
                "channel": "$channel",
                "scene": "CUSTOM_PAGE"
            }
        """.trimIndent()
        val request = Request.Builder()
            .url("$SUBJECT_URL?page=$page&perPage=$perPage&sortField=campaignResourceId&sortType=DESC")
            .post(jsonBody.toRequestBody(jsonMediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$TOKEN")
            .build()

        client.newCall(request).execute().use { response ->
            val json = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("专题请求失败：${response.code}")
            }
            return parseSubjectPage(json, page)
        }
    }

    /**
     * 用 creation/page + oids 数组批量拉取作品完整详情
     * URL: perPage=oid数量；body: {"oids": [...]}
     * 带缓存：同一批 oids 本次进程只请求一次
     */
    fun fetchCreationsByOids(oids: List<String>): List<CreationSimple> {
        if (oids.isEmpty()) return emptyList()
        val cacheKey = oids.joinToString(",")
        pageCache[cacheKey]?.let {
            Log.d(TAG, "命中缓存：${it.size} 个作品（${oids.size} 个 oid）")
            return it
        }

        Log.d(TAG, "准备批量拉取 ${oids.size} 个作品的详情")
        val url = "$CREATION_BATCH_URL?page=1&perPage=${oids.size}&sortType=DESC"
        val jsonBody = gson.toJson(mapOf("oids" to oids))
        val request = Request.Builder()
            .url(url)
            .post(jsonBody.toRequestBody(jsonMediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$TOKEN")
            .build()

        client.newCall(request).execute().use { response ->
            val json = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("作品详情请求失败：${response.code}")
            }
            val rawResult = parseCreationBatch(json)
            // 按 oids 顺序重排，保证 PlayArea 单作品在前
            val byOid = rawResult.associateBy { it.oid }
            val sorted = oids.mapNotNull { byOid[it] }
            Log.d(TAG, "拉取 ${rawResult.size} 个，按 oids 排序后 ${sorted.size} 个")
            pageCache[cacheKey] = sorted
            return sorted
        }
    }

    /**
     * 首页联机栏：带缓存，本次进程只请求一次
     */
    fun fetchHomeOnlineCreations(limit: Int = 8): List<CreationSimple> {
        homeCache?.let {
            Log.d(TAG, "命中首页缓存：${it.size} 个作品")
            return it
        }

        val oids = linkedSetOf<String>()
        var page = 1
        var totalPages = 1
        while (oids.size < limit && page <= totalPages && page <= 5) {
            val subjectPage = fetchSubjectPage(page)
            totalPages = subjectPage.totalPages.coerceAtLeast(1)
            oids.addAll(subjectPage.creationOids)
            page++
        }
        val result = fetchCreationsByOids(oids.take(limit))
        homeCache = result
        return result
    }

    /**
     * 首页本周热门栏：tags 频道专题页运营位（OperateCreationComponent）里的作品，带缓存
     */
    fun fetchHomeWeeklyHotCreations(limit: Int = 8): List<CreationSimple> {
        weeklyHotCache?.let {
            Log.d(TAG, "命中本周热门缓存：${it.size} 个作品")
            return it
        }

        val oids = linkedSetOf<String>()
        var page = 1
        var totalPages = 1
        while (oids.size < limit && page <= totalPages && page <= 5) {
            val subjectPage = fetchSubjectPage(page, channel = "tags")
            totalPages = subjectPage.totalPages.coerceAtLeast(1)
            oids.addAll(subjectPage.creationOids)
            page++
        }
        val result = fetchCreationsByOids(oids.take(limit))
        weeklyHotCache = result
        return result
    }

    /**
     * 本周热门口列表页：按页拉取 tags 频道专题，取每页运营位里未拉取过的作品。
     * fetchedOids 由调用方持有（跨页去重）；返回该页新增作品和专题总页数。
     */
    fun fetchWeeklyHotPage(page: Int, fetchedOids: MutableSet<String>): Pair<List<CreationSimple>, Int> {
        val subjectPage = fetchSubjectPage(page, channel = "tags")
        val newOids = subjectPage.creationOids.filter { it.isNotBlank() && fetchedOids.add(it) }
        val creations = if (newOids.isEmpty()) emptyList() else fetchCreationsByOids(newOids)
        return creations to subjectPage.totalPages.coerceAtLeast(1)
    }

    /**
     * 解析 creation/page 响应（分页结构）
     * body.data 为作品数组，每条含 oid、title、student 等
     */
    private fun parseCreationBatch(json: String): List<CreationSimple> {
        val root = gson.fromJson(json, JsonObject::class.java) ?: return emptyList()
        val bodyElement = root.get("body") ?: return emptyList()
        if (bodyElement.isJsonNull) return emptyList()
        return when {
            bodyElement.isJsonArray -> {
                bodyElement.asJsonArray.mapNotNull { element ->
                    if (element.isJsonNull || !element.isJsonObject) null
                    else parseOneCreation(element.asJsonObject)
                }
            }
            bodyElement.isJsonObject -> {
                val body = bodyElement.asJsonObject
                val dataElement = body.get("data") ?: return emptyList()
                if (dataElement.isJsonNull || !dataElement.isJsonArray) emptyList()
                else {
                    dataElement.asJsonArray.mapNotNull { element ->
                        if (element.isJsonNull || !element.isJsonObject) null
                        else parseOneCreation(element.asJsonObject)
                    }
                }
            }
            else -> emptyList()
        }
    }

    private fun parseOneCreation(body: JsonObject): CreationSimple? {
        val oid = body.stringOrNull("oid").orEmpty()
        if (oid.isBlank()) return null
        val studentElement = body.get("student")
        val student = if (studentElement != null && !studentElement.isJsonNull && studentElement.isJsonObject) {
            val studentObj = studentElement.asJsonObject
            StudentOverview(
                oid = studentObj.stringOrNull("oid"),
                name = studentObj.stringOrNull("name"),
                avatar = studentObj.stringOrNull("avatar"),
                bio = studentObj.stringOrNull("bio")
            )
        } else null
        // 最新发布版封面：作品未设置精选/最新封面时的兜底（如仅发布过版本的老作品）
        val releaseCoverLink = body.get("creationRelease")
            ?.takeIf { it.isJsonObject }?.asJsonObject
            ?.stringOrNull("coverLink")
        return CreationSimple(
            oid = oid,
            title = body.stringOrNull("title"),
            featuredCoverLink = body.stringOrNull("featuredCoverLink"),
            latestCoverLink = body.stringOrNull("latestCoverLink"),
            releaseCoverLink = releaseCoverLink,
            viewCount = body.intOrZero("viewCount"),
            likeCount = body.intOrZero("likeCount"),
            commentCount = body.intOrZero("commentCount"),
            favoriteCount = body.intOrZero("favoriteCount"),
            student = student,
            studentOid = body.stringOrNull("studentOid").orEmpty(),
            createdAt = body.longOrZero("createdAt"),
            updatedAt = body.longOrZero("updatedAt"),
            description = body.stringOrNull("description"),
            status = body.stringOrNull("status"),
            type = body.stringOrNull("type"),
            rank = body.stringOrNull("rank")
        )
    }

    private fun parseSubjectPage(json: String, fallbackPage: Int): OnlineSubjectPage {
        val root = gson.fromJson(json, JsonObject::class.java) ?: return OnlineSubjectPage(fallbackPage, 1, emptyList())
        val body = root.get("body")?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return OnlineSubjectPage(fallbackPage, 1, emptyList())
        val page = body.intOrZero("page").takeIf { it > 0 } ?: fallbackPage
        val totalPages = body.intOrZero("totalPages").coerceAtLeast(1)
        val data = body.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: return OnlineSubjectPage(page, totalPages, emptyList())

        val oids = linkedSetOf<String>()
        val playAreaOids = mutableListOf<String>()
        val headerTitles = mutableListOf<String>()
        val headerSubtitles = mutableListOf<String>()

        for (element in data) {
            if (!element.isJsonObject) continue
            val group = element.asJsonObject.get("subjectAreaGroup")
                ?.takeIf { it.isJsonObject }?.asJsonObject
                ?: continue
            val modules = group.get("modules")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
            // 每个 PlayArea 单作品模块：记录其 creationOid + 该模块 title/subtitle
            val (paInfos, opOids) = collectCreationOidsWithInfo(modules)
            for (info in paInfos) {
                playAreaOids.add(info.oid)
                headerTitles.add(info.title)
                headerSubtitles.add(info.subtitle)
                oids.add(info.oid)
            }
            oids.addAll(opOids)
        }
        Log.d(TAG, "专题第${page}页作品ID：${oids.size}（单作品${playAreaOids.size}）")
        return OnlineSubjectPage(
            page = page,
            totalPages = totalPages,
            creationOids = oids.toList(),
            playAreaOids = playAreaOids,
            headerTitles = headerTitles,
            headerSubtitles = headerSubtitles
        )
    }

    private data class PlayAreaInfo(
        val oid: String,
        val title: String,
        val subtitle: String
    )

    /**
     * 收集作品 OID，返回 (playAreaInfos, operateOids)：
     * playAreaInfos 按模块顺序记录单作品的 oid + 该模块 title/subtitle
     */
    private fun collectCreationOidsWithInfo(modules: JsonArray?): Pair<List<PlayAreaInfo>, List<String>> {
        val playAreaInfos = mutableListOf<PlayAreaInfo>()
        val operateOids = mutableListOf<String>()
        if (modules == null) return playAreaInfos to operateOids

        for (moduleElement in modules) {
            if (!moduleElement.isJsonObject) continue
            val moduleObj = moduleElement.asJsonObject
            val moduleTitle = moduleObj.stringOrNull("title").orEmpty()
            val moduleSubtitle = moduleObj.stringOrNull("subtitle").orEmpty()
            val components = moduleObj.get("components")
                ?.takeIf { it.isJsonArray }?.asJsonArray
                ?: continue
            for (componentElement in components) {
                if (!componentElement.isJsonObject) continue
                val component = componentElement.asJsonObject
                val type = component.stringOrNull("type").orEmpty()
                val data = component.get("data")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                when (type) {
                    "PlayAreaComponent" -> {
                        val oid = data.stringOrNull("creationOid")?.takeIf { it.isNotBlank() } ?: continue
                        playAreaInfos.add(PlayAreaInfo(oid, moduleTitle, moduleSubtitle))
                    }
                    "OperateCreationComponent" -> {
                        val oidArray = data.get("creationOids")?.takeIf { it.isJsonArray }?.asJsonArray ?: continue
                        var count = 0
                        for (oid in oidArray) {
                            if (oid.isJsonNull) continue
                            val oidStr = oid.asString.takeIf { it.isNotBlank() } ?: continue
                            operateOids.add(oidStr)
                            count++
                        }
                        Log.d(TAG, "OperateCreationComponent: 提取到 $count 个 creationOids")
                    }
                }
            }
        }
        return playAreaInfos to operateOids
    }

    private fun JsonObject.stringOrNull(key: String): String? {
        val value = get(key) ?: return null
        return if (value.isJsonNull) null else value.asString
    }

    private fun JsonObject.intOrZero(key: String): Int {
        return try {
            val value = get(key) ?: return 0
            if (value.isJsonNull) 0 else value.asInt
        } catch (_: Exception) {
            0
        }
    }

    private fun JsonObject.longOrZero(key: String): Long {
        return try {
            val value = get(key) ?: return 0L
            if (value.isJsonNull) 0L else value.asLong
        } catch (_: Exception) {
            0L
        }
    }
}
