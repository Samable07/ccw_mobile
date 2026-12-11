package com.samable.ccw_mobile.model

/**
 * 作品详情页「点赞 / 收藏」互动接口的数据模型
 *
 * 互动状态（登录后查询，未登录返回 401）：
 * - POST /creation/like/detail     负载 { creationOid } → body 为点赞记录（含已选表情 action），未点赞为 null
 * - POST /creation_favorite/detail 负载 { creationOid } → body 为收藏记录，未收藏为 null
 *
 * 互动动作：
 * - POST /creation_stats/like            负载 { oid, action } → body 为点赞后的总数
 * - POST /creation_favorite/favorite     负载 { creationOid } → body true
 * - POST /creation_favorite/unfavorite   负载 { creationOid } → body true
 */

data class LikeDetailResponse(
    val body: LikeDetail? = null,   // 点赞记录，未点赞为 null
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

/** 点赞记录：action 为已选表情（如 "SIX"） */
data class LikeDetail(
    val action: String? = null,
    val createdAt: Long = 0,
    val creationOid: String? = null
)

data class FavoriteDetailResponse(
    val body: FavoriteDetail? = null,  // 收藏记录，未收藏为 null
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

/** 收藏记录 */
data class FavoriteDetail(
    val creationOid: String? = null,
    val favoritedAt: Long = 0,
    val studentOid: String? = null,
    val updatedAt: Long = 0
)

data class LikeActionResponse(
    val body: Int? = null,      // 点赞后的点赞总数
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class FavoriteActionResponse(
    val body: Boolean? = null,  // 收藏/取消收藏是否成功
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

// ===================== 投币（study-trade/trade/donate） =====================

/**
 * 投币榜单响应：POST /creation_donated_record/ranking_list?page=&perPage=
 * 负载 { creationOid }。body.totalBucks 为该作品收到的金币总数（浮点），
 * body.curUserDonatedRecord 非空表示当前用户已投过币。
 */
data class DonateRankingResponse(
    val body: DonateRankingBody? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class DonateRankingBody(
    val totalBucks: Double = 0.0,
    val curUserDonatedRecord: DonateRecord? = null
)

data class DonateRecord(
    val bucks: Double = 0.0,
    val creationOid: String? = null,
    val donatorOid: String? = null
)

/** 投币动作响应：POST /study-trade/trade/donate，code=="200" 即成功（body 为 null） */
data class DonateActionResponse(
    val body: Boolean? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)
