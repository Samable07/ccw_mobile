package com.samable.ccw_mobile.model

/**
 * 作品详情接口响应（POST /creation/detail）
 * 请求负载：{ "oid": "...", "accessKey": "" }
 */
data class CreationDetailResponse(
    val body: CreationDetail?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class CreationDetail(
    val oid: String,
    val title: String?,
    val updatedAt: Long = 0,        // 更新日期（时间戳）
    val viewCount: Int = 0,         // 浏览量
    val tags: List<String>? = null, // 作品标签
    val hashTags: List<String>? = null, // 作品话题标签
    val remixedCount: Int = 0,      // 改编数
    val student: StudentOverview? = null, // 作者信息
    val likeCount: Int = 0,         // 点赞数
    val favoriteCount: Int = 0,     // 收藏数
    val description: String? = null,// 作品简介
    val teamMemberRespList: List<CreationTeamMember>? = null, // 全部作者（含协作作者）
    val creationRelease: CreationRelease? = null, // 当前版本（含操作说明）
    val isOpenSource: Boolean? = null,            // 是否开源
    val sourceOpenLevel: String? = null,          // 源码开放级别：PUBLIC / SOURCE_READABLE / PRIVATE（PRIVATE=未开源）
    // 封面（详情接口未传 coverUrl extra 时兜底用；与列表接口同一套作品对象字段）
    val featuredCoverLink: String? = null,
    val latestCoverLink: String? = null
)

/**
 * 作品协作作者（teamMemberRespList 条目）
 */
data class CreationTeamMember(
    val authority: String? = null,
    val avatar: String? = null,
    val name: String? = null,
    val role: String? = null,       // 协作角色，如 ALL/PLAN/CODE/ART/MUSIC
    val userOid: String? = null,    // 跳转用户主页用
    val profile: String? = null,
    val priority: Int = 0           // 越小越靠前（主作者为 0）
)

/**
 * 当前版本信息
 */
data class CreationRelease(
    val tags: List<String>? = null,          // 版本标签，如 ["Beta"]
    val customVersion: String? = null,       // 当前版本号，如 "2.0.2.11"
    val operatingInstruction: String? = null, // 当前操作说明
    val coverLink: String? = null,           // 当前版本封面（无精选/最新封面时兜底）
    val coverGifLink: String? = null         // 当前版本动图封面
)
