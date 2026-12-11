package com.samable.ccw_mobile.ui.creation.dashboard

import com.samable.ccw_mobile.utils.CommunityApi
import org.json.JSONArray
import org.json.JSONObject

/**
 * 创作中心数据看板接口。
 *
 * 七个接口都在 community-web 网关上，全部需要登录态（Cookie token + a/b 签名），
 * 由 [CommunityApi.signedPostElement] 统一发送（内部还会先请求 health/check 与
 * base/dateTime 取签名材料），**必须在后台线程调用**。
 *
 * 响应形态：`/dashboard/` 下的接口不套分页包——概览是对象、曲线与明细是数组；
 * 只有作品列表 `/creation/own/page` 是标准分页包。
 */
object DashboardApi {

    private const val BASE = "https://community-web.ccw.site"

    /** 服务端在金币收入明细里混入的汇总行标记 */
    private const val OTHER_INCOME = "其他收入"

    /** 网页端 `U.k.PUBLISHED` 的值，对应「公共项目」这一分类 */
    private val PUBLIC_STATUSES = listOf("PUBLISHED", "BANNED", "SUBMITTED", "REJECTED")

    /** 概览：`{"timePeriod": "..."}` → 六组「值 + 增长率」 */
    fun overview(token: String, period: TimePeriod, step: String = "加载概览"): OverviewStats {
        val body = postObject(token, "$BASE/dashboard/user/overview", periodPayload(period), step)
        return parseOverview(body)
    }

    /** 按天趋势：返回一天一个采样点，涵盖全部六个指标字段 */
    fun timeline(token: String, period: TimePeriod, step: String = "加载趋势"): List<TimelineSample> {
        val body = postArray(
            token, "$BASE/dashboard/user/metrics",
            JSONObject().put("timePeriod", period.timelineValue), step
        )
        val samples = mutableListOf<TimelineSample>()
        for (i in 0 until body.length()) {
            val item = body.optJSONObject(i) ?: continue
            samples.add(TimelineSample(item.optLong("createdAt"), readMetrics(item)))
        }
        return samples
    }

    /** 明细排行：`{"timePeriod","type"}` → 未分页数组（按值从大到小） */
    fun detail(
        token: String,
        period: TimePeriod,
        type: MetricType,
        step: String = "加载排行"
    ): List<DetailRow> {
        val body = postArray(
            token, "$BASE/dashboard/user/metrics/detail",
            JSONObject().apply {
                put("timePeriod", period.value)
                put("type", type.key)
            },
            step
        )
        val rows = mutableListOf<DetailRow>()
        for (i in 0 until body.length()) {
            val item = body.optJSONObject(i) ?: continue
            val bizId = item.optString("bizId")
            if (bizId.isEmpty()) continue
            val isOther = bizId == OTHER_INCOME
            // 除金币收入外，服务端也会混入「其他收入」行，网页端把这些行过滤掉
            if (isOther && type != MetricType.INCOME) continue
            val creation = item.optJSONObject("creation")
            rows.add(
                DetailRow(
                    oid = bizId,
                    title = creation?.optString("title")?.takeIf { it.isNotEmpty() && it != "null" }
                        ?: bizId,
                    value = item.optFloat("value") ?: 0f,
                    proportion = item.optFloat("proportion") ?: 0f,
                    isOther = isOther
                )
            )
        }
        return rows
    }

    /** 单个作品的概览（字段与总览一致） */
    fun creationOverview(
        token: String,
        period: TimePeriod,
        creationOid: String,
        step: String = "加载作品概览"
    ): OverviewStats {
        val body = postObject(
            token, "$BASE/dashboard/creation/overview",
            periodPayload(period).put("creationOid", creationOid), step
        )
        return parseOverview(body)
    }

    /** 单个作品的按天趋势 */
    fun creationTimeline(
        token: String,
        period: TimePeriod,
        creationOid: String,
        step: String = "加载作品趋势"
    ): List<TimelineSample> {
        val body = postArray(
            token, "$BASE/dashboard/creation/metrics",
            JSONObject().apply {
                put("timePeriod", period.timelineValue)
                put("creationOid", creationOid)
            },
            step
        )
        val samples = mutableListOf<TimelineSample>()
        for (i in 0 until body.length()) {
            val item = body.optJSONObject(i) ?: continue
            samples.add(TimelineSample(item.optLong("createdAt"), readMetrics(item)))
        }
        return samples
    }

    /** 单个作品的分布数据：试玩次数 / 试玩时长各自一组「区间 + 人数」 */
    fun creationDistribution(
        token: String,
        period: TimePeriod,
        creationOid: String,
        step: String = "加载分布数据"
    ): DistributionData {
        val body = postObject(
            token, "$BASE/dashboard/creation/metrics/distribution",
            JSONObject().apply {
                put("timePeriod", period.value)
                put("creationOid", creationOid)
            },
            step
        )
        if (body == null) return DistributionData()
        return DistributionData(
            playCount = parseBuckets(body.optJSONArray("playCountDistribution")),
            playTime = parseBuckets(body.optJSONArray("playTimeDistribution"))
        )
    }

    /**
     * 作品选择器的数据源。
     *
     * statuses 用网页端 `U.k.PUBLISHED` 那一组常量，**四个值一起传**：
     * `["PUBLISHED","BANNED","SUBMITTED","REJECTED"]`。网页端把它当作「公共项目」这个
     * 分类的筛选条件，只传 PUBLISHED 会把审核中/已下架/被驳回的作品漏掉。
     * 排序按最近通过时间倒序，与网页端一致。
     */
    fun myCreations(
        token: String,
        studentOid: String,
        perPage: Int = 60,
        step: String = "加载作品列表"
    ): List<MyCreation> {
        val body = postObject(
            token,
            "$BASE/creation/own/page?page=1&perPage=$perPage&sortField=lastPassedAt&sortType=DESC",
            JSONObject().apply {
                put("page", 1)
                put("perPage", perPage)
                put("sortField", "lastPassedAt")
                put("sortType", "DESC")
                put("studentOids", JSONArray().put(studentOid))
                put("statuses", JSONArray().apply { PUBLIC_STATUSES.forEach { put(it) } })
            },
            step
        )
        val data = body?.optJSONArray("data") ?: return emptyList()
        val list = mutableListOf<MyCreation>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val oid = item.optString("oid")
            if (oid.isEmpty()) continue
            list.add(
                MyCreation(
                    oid = oid,
                    title = item.optString("title").takeIf { it.isNotEmpty() && it != "null" } ?: "",
                    isTeamwork = item.optBoolean("isTeamwork")
                )
            )
        }
        return list
    }

    // ===================== 内部实现 =====================

    private fun periodPayload(period: TimePeriod) = JSONObject().put("timePeriod", period.value)

    private fun postObject(
        token: String,
        url: String,
        payload: JSONObject,
        step: String
    ): JSONObject? {
        val body = CommunityApi.signedPostElement(token, url, payload, step) ?: return null
        return if (body.isJsonObject) JSONObject(body.toString()) else null
    }

    private fun postArray(
        token: String,
        url: String,
        payload: JSONObject,
        step: String
    ): JSONArray {
        val body = CommunityApi.signedPostElement(token, url, payload, step) ?: return JSONArray()
        return if (body.isJsonArray) JSONArray(body.toString()) else JSONArray()
    }

    private fun parseOverview(body: JSONObject?): OverviewStats {
        if (body == null) return OverviewStats()
        val values = mutableMapOf<String, Float>()
        val growth = mutableMapOf<String, Float>()
        MetricType.entries.forEach { type ->
            body.optFloat(type.field)?.let { values[type.field] = it }
            body.optFloat(type.field + "Growth")?.let { growth[type.field] = it }
        }
        return OverviewStats(values, growth)
    }

    private fun readMetrics(item: JSONObject): Map<String, Float> {
        val map = mutableMapOf<String, Float>()
        MetricType.entries.forEach { type ->
            item.optFloat(type.field)?.let { map[type.field] = it }
        }
        return map
    }

    private fun parseBuckets(array: JSONArray?): List<DistributionBucket> {
        if (array == null) return emptyList()
        val list = mutableListOf<DistributionBucket>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val category = item.optString("category")
            if (category.isEmpty()) continue
            list.add(DistributionBucket(category, item.optFloat("value") ?: 0f))
        }
        return list
    }

    /** 数值字段可能是数字也可能被序列化成字符串，统一按 Float 取 */
    private fun JSONObject.optFloat(key: String): Float? {
        if (!has(key) || isNull(key)) return null
        return when (val value = opt(key)) {
            is Number -> value.toFloat()
            is String -> value.toFloatOrNull()
            else -> null
        }
    }
}
