package com.samable.ccw_mobile.ui.creation.dashboard

import androidx.annotation.StringRes
import com.samable.ccw_mobile.R

/**
 * 数据看板的六个指标。
 *
 * [key] 同时用作 `dashboard/user/metrics/detail` 的 `type` 参数；
 * [field] 是概览与曲线接口里对应的字段名（`playCount` 之类）。
 */
enum class MetricType(
    val key: String,
    val field: String,
    @param:StringRes val labelRes: Int,
    @param:StringRes val tipRes: Int,
    @param:StringRes val unitRes: Int
) {
    PLAY_COUNT(
        "PLAY_COUNT", "playCount",
        R.string.cc_metric_play_count, R.string.cc_metric_play_count_tip, R.string.cc_unit_times
    ),
    PLAY_TIME(
        "PLAY_TIME", "playTime",
        R.string.cc_metric_play_time, R.string.cc_metric_play_time_tip, R.string.cc_unit_minute
    ),
    INCOME(
        "INCOME", "income",
        R.string.cc_metric_income, R.string.cc_metric_income_tip, R.string.cc_unit_coin
    ),
    FAVORITE_COUNT(
        "FAVORITE_COUNT", "favoriteCount",
        R.string.cc_metric_favorite, R.string.cc_metric_favorite_tip, R.string.cc_unit_person
    ),
    COMMENT_COUNT(
        "COMMENT_COUNT", "commentCount",
        R.string.cc_metric_comment, R.string.cc_metric_comment_tip, R.string.cc_unit_item
    ),
    SHARE_COUNT(
        "SHARE_COUNT", "shareCount",
        R.string.cc_metric_share, R.string.cc_metric_share_tip, R.string.cc_unit_times
    );

    companion object {
        /** 总览 Tab 的卡片顺序：收入跟在时长后面，和前两项一起构成「流量/变现」 */
        val OVERALL_ORDER = listOf(PLAY_COUNT, PLAY_TIME, INCOME, FAVORITE_COUNT, COMMENT_COUNT, SHARE_COUNT)

        /** 作品 Tab 的顺序：团队作品没有金币收入，把收入排最后，隐藏时布局不乱 */
        val CREATION_ORDER = listOf(PLAY_COUNT, PLAY_TIME, FAVORITE_COUNT, COMMENT_COUNT, SHARE_COUNT, INCOME)
    }
}

/** 统计周期；接口只认这四个值。 */
enum class TimePeriod(val value: String, @param:StringRes val labelRes: Int) {
    YESTERDAY("LAST_1_DAY", R.string.cc_period_yesterday),
    LAST_7_DAYS("LAST_7_DAYS", R.string.cc_period_7d),
    LAST_30_DAYS("LAST_30_DAYS", R.string.cc_period_30d),
    LAST_90_DAYS("LAST_90_DAYS", R.string.cc_period_90d);

    /**
     * 曲线接口用的周期：后端不提供单日序列，网页端把「昨天」退化请求近 7 天，
     * 概览与明细仍按 [value] 原样请求。
     */
    val timelinePeriod: TimePeriod
        get() = if (this == YESTERDAY) LAST_7_DAYS else this

    val timelineValue: String
        get() = timelinePeriod.value
}

/**
 * 概览：字段名 → 数值 / 增长率。用 Map 存是为了接口漏字段时能安全退化，
 * 不必给每个指标都写一个可空属性。
 */
data class OverviewStats(
    val values: Map<String, Float> = emptyMap(),
    val growth: Map<String, Float> = emptyMap()
) {
    fun valueOf(type: MetricType): Float = values[type.field] ?: 0f

    /** 增长率是小数（0.12 = +12%）；接口没给该字段时返回 null，不显示徽标 */
    fun growthOf(type: MetricType): Float? = growth[type.field]
}

/** 曲线上的一个采样点：当天 0 点时间戳 + 各指标的值 */
data class TimelineSample(
    val timestamp: Long,
    val values: Map<String, Float>
) {
    fun valueOf(type: MetricType): Float = values[type.field] ?: 0f
}

/** 明细排行的一行：作品 oid / 标题 / 指标值 / 占比（0~1） */
data class DetailRow(
    val oid: String,
    val title: String,
    val value: Float,
    val proportion: Float,
    /** 服务端返回的「其他收入」汇总行，不可点进作品 */
    val isOther: Boolean = false
)

/** 分布图的一个区间：区间名 + 人数 */
data class DistributionBucket(
    val category: String,
    val value: Float
)

/** 作品分布数据：试玩次数分布 / 试玩时长分布 */
data class DistributionData(
    val playCount: List<DistributionBucket> = emptyList(),
    val playTime: List<DistributionBucket> = emptyList()
)

/** 作品选择器里的一项 */
data class MyCreation(
    val oid: String,
    val title: String,
    val isTeamwork: Boolean = false
)
