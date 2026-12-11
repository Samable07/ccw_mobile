package com.samable.ccw_mobile.ui.featured

import android.util.Log
import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.samable.ccw_mobile.model.CreationSimple
import com.samable.ccw_mobile.model.StudentOverview
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

/**
 * 墙裂推荐条目：作品 + 推荐语（该作品下的精选评论）
 */
data class FeaturedWork(
    val commentId: Long,
    val commenterName: String,
    val commenterOid: String,
    val commenterAvatar: String?,
    val commentContent: String,
    val creation: CreationSimple
)

object FeaturedWorksApi {

    private const val TAG = "FeaturedWorks"
    private const val TOKEN = "JFZEcqWdhbfE2PYa5cdbeed3b73fd835074af536"
    private const val FEATURED_URL = "https://community-web.ccw.site/featured_comment/page"
    private const val CREATION_BATCH_URL = "https://community-web.ccw.site/creation/page"

    private val gson = GsonBuilder().setLenient().create()
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    // ===== 缓存（每次进程只加载一次，之后直接读缓存，减少 API 调用） =====
    @Volatile
    private var cache: List<FeaturedWork>? = null

    /**
     * 墙裂推荐列表：
     * 1. POST /featured_comment/page 拉精选评论（含评论人、评论全文、作品 oid/标题/封面）；
     * 2. POST /creation/page（oids 批量）补齐作品作者、统计数等完整信息。
     * 单条作品详情拉取失败时降级为评论接口自带的标题/封面。
     */
    fun fetchFeaturedWorks(): List<FeaturedWork> {
        cache?.let {
            Log.d(TAG, "命中墙裂推荐缓存：${it.size} 条")
            return it
        }

        val raw = fetchFeaturedComments()
        if (raw.isEmpty()) return emptyList()

        val byOid = try {
            val oids = raw.map { it.creationOid }.filter { it.isNotBlank() }.distinct()
            if (oids.isEmpty()) emptyMap() else fetchCreationsByOids(oids).associateBy { it.oid }
        } catch (e: Exception) {
            Log.e(TAG, "批量拉取作品详情失败：${e.message}")
            emptyMap()
        }

        val result = raw.mapNotNull { r ->
            val creation = byOid[r.creationOid] ?: CreationSimple(
                oid = r.creationOid,
                title = r.title,
                featuredCoverLink = null,
                latestCoverLink = r.coverLink,
                student = null,
                studentOid = ""
            )
            if (creation.oid.isBlank()) return@mapNotNull null
            FeaturedWork(
                commentId = r.commentId,
                commenterName = r.commenterName,
                commenterOid = r.commenterOid,
                commenterAvatar = r.commenterAvatar,
                commentContent = r.commentContent,
                creation = creation
            )
        }
        Log.d(TAG, "墙裂推荐数据量：${result.size}")
        cache = result
        return result
    }

    private data class RawFeaturedComment(
        val commentId: Long,
        val commenterName: String,
        val commenterOid: String,
        val commenterAvatar: String?,
        val commentContent: String,
        val creationOid: String,
        val title: String?,
        val coverLink: String?
    )

    private fun fetchFeaturedComments(): List<RawFeaturedComment> {
        val request = Request.Builder()
            .url("$FEATURED_URL?page=1&perPage=20")
            .post("{}".toRequestBody(jsonMediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$TOKEN")
            .build()

        client.newCall(request).execute().use { response ->
            val json = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("精选评论请求失败：${response.code}")
            }
            val root = gson.fromJson(json, JsonObject::class.java)
                ?: return emptyList()
            val data = root.get("body")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return emptyList()

            return data.mapNotNull { element ->
                if (element.isJsonNull || !element.isJsonObject) return@mapNotNull null
                val obj = element.asJsonObject
                val commenter = obj.get("commenter")?.takeIf { it.isJsonObject }?.asJsonObject
                val creation = obj.get("creation")?.takeIf { it.isJsonObject }?.asJsonObject
                RawFeaturedComment(
                    commentId = obj.longOrZero("commentId"),
                    commenterName = commenter?.stringOrNull("name").orEmpty(),
                    commenterOid = commenter?.stringOrNull("oid").orEmpty(),
                    commenterAvatar = commenter?.stringOrNull("avatar"),
                    commentContent = obj.stringOrNull("content").orEmpty(),
                    creationOid = creation?.stringOrNull("oid").orEmpty(),
                    title = creation?.stringOrNull("title"),
                    coverLink = creation?.stringOrNull("coverLink")
                )
            }
        }
    }

    /** creation/page + oids 数组批量拉取作品完整信息（含作者），与联机栏共用同一接口 */
    private fun fetchCreationsByOids(oids: List<String>): List<CreationSimple> {
        val url = "$CREATION_BATCH_URL?page=1&perPage=${oids.size}&sortType=DESC"
        val request = Request.Builder()
            .url(url)
            .post(gson.toJson(mapOf("oids" to oids)).toRequestBody(jsonMediaType))
            .addHeader("Content-Type", "application/json")
            .addHeader("Cookie", "token=$TOKEN")
            .build()

        client.newCall(request).execute().use { response ->
            val json = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("作品详情请求失败：${response.code}")
            }
            val root = gson.fromJson(json, JsonObject::class.java) ?: return emptyList()
            val data = root.get("body")?.takeIf { it.isJsonObject }?.asJsonObject
                ?.get("data")?.takeIf { it.isJsonArray }?.asJsonArray
                ?: return emptyList()
            return data.mapNotNull { element ->
                if (element.isJsonNull || !element.isJsonObject) return@mapNotNull null
                parseCreation(element.asJsonObject)
            }
        }
    }

    private fun parseCreation(body: JsonObject): CreationSimple? {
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
        return CreationSimple(
            oid = oid,
            title = body.stringOrNull("title"),
            featuredCoverLink = body.stringOrNull("featuredCoverLink"),
            latestCoverLink = body.stringOrNull("latestCoverLink"),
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

    /** 推荐语大字：评论的第一行有效内容（跳过 -标签 标记行和空行） */
    fun firstCommentLine(content: String): String {
        return content.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !it.startsWith("-标签") }
            .orEmpty()
    }

    /** 展开后展示的完整评论（去掉 -标签 标记行） */
    fun fullCommentText(content: String): String {
        return content.lineSequence()
            .filterNot { it.trim().startsWith("-标签") }
            .joinToString("\n")
            .trim()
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
