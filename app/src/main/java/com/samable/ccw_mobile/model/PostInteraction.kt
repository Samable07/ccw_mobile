package com.samable.ccw_mobile.model

/**
 * 文章详情页「点赞 / 收藏 / 投币」互动接口的数据模型（键均为 relatedEntityId）
 *
 * 计数（公开，无需登录）：
 * - POST /post/like/stats       → body { action, count, ... }
 * - POST /post/favorite/stats   → body { action, count, ... }
 * - POST /post/donate/ranking_list → body { totalBucks, rankingList }
 *
 * 状态（登录后查询，body 为点赞/收藏记录，含 action 字段）：
 * - POST /post/like/detail      → body 非空即已点赞
 * - POST /post/favorite/detail  → body 非空即已收藏
 *
 * 互动动作：
 * - POST /post/like              负载 { relatedEntityId } → body true
 * - POST /post/favorite          负载 { relatedEntityId } → body true
 * - POST /post/favorite/delete   负载 { relatedEntityId } → body true
 * - POST /post/donate            负载 { bucks, relatedEntityId } → code 200 即成功
 */

/** 计数接口共用响应体：count 为总数 */
data class PostStatsResponse(
    val body: PostStats? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class PostStats(
    val action: String? = null,
    val count: Int = 0,
    val entityId: String? = null,
    val entityType: String? = null
)

/** 点赞状态记录：body 非空即已点赞 */
data class PostLikeDetailResponse(
    val body: PostLikeDetail? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class PostLikeDetail(
    val action: String? = null,
    val createdAt: Long = 0,
    val relatedEntityId: String? = null
)

/** 收藏状态记录：body 非空即已收藏 */
data class PostFavoriteDetailResponse(
    val body: PostFavoriteDetail? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class PostFavoriteDetail(
    val action: String? = null,
    val createdAt: Long = 0,
    val relatedEntityId: String? = null
)

/** 点赞/收藏/取消收藏动作响应：body true 即成功 */
data class PostActionResponse(
    val body: Boolean? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

/** 投币榜单响应：只取投币总数 totalBucks */
data class PostDonateRankingResponse(
    val body: PostDonateRankingBody? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class PostDonateRankingBody(
    val totalBucks: Int = 0
)
