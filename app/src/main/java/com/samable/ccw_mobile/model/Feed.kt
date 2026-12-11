package com.samable.ccw_mobile.model

import com.google.gson.annotations.SerializedName

// ===================== 动态流（POST spread_feed/list） =====================
// body 为数组；lastFeedId 为游标分页

data class FeedListResponse(
    val body: List<FeedItem>? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

// ===================== 聚合动态（POST spread_feed/aggregated/list） =====================
// body = { items:[分组], hasMore, nextCursor }；cursor 为游标分页
// 每个分组把「同一次行为产生的多条 feed」收在一起：
// - 协作作品：sources 里是全部参与者的 ownerInfo，releaseIds 是同日发布的版本 id；
// - 点赞 / 关注 / 分享：分组内每条 feed 各带一个内容对象。
data class AggregatedFeedBody(
    val items: List<FeedGroup>? = null,
    val hasMore: Boolean = false,
    val nextCursor: String? = null
)

data class FeedGroup(
    val groupId: String? = null,
    val feed: FeedItem? = null,
    val sources: List<FeedSource>? = null,
    val releaseIds: List<String>? = null
)

data class FeedSource(
    val feedId: String? = null,
    val ownerInfo: FeedOwnerInfo? = null
)

data class FeedItem(
    val feedId: String? = null,
    val feedTime: Long = 0,
    val type: String? = null,
    val title: String? = null,
    val ownerId: String? = null,
    val ownerType: String? = null,
    val ownerInfo: FeedOwnerInfo? = null,
    val socialActionContent: FeedSocialAction? = null,
    val creationContent: FeedCreationContent? = null,
    val postContent: FeedPostContent? = null
)

data class FeedOwnerInfo(
    val oid: String? = null,
    val name: String? = null,
    val avatar: String? = null,
    val bio: String? = null,
    val gender: String? = null,
    val virtualValue: String? = null
)

/** type=FOLLOWING：关注行为 */
data class FeedSocialAction(
    val action: String? = null,
    val targetId: String? = null,
    val studentBaseInfo: FeedStudentBaseInfo? = null,
    /** 当前登录用户与被关注人的关系：FOLLOWED / BOTH_FOLLOWED / UNFOLLOWED */
    val followStatusWithCurrent: String? = null
)

/** type=CREATION_LIKED / CREATION_ITERATED：作品信息 */
data class FeedCreationContent(
    @SerializedName("creationOid") val creationOid: String? = null,
    @SerializedName("creationTitle") val creationTitle: String? = null,
    @SerializedName("coverLink") val coverLink: String? = null,
    @SerializedName("coverGifLink") val coverGifLink: String? = null,
    val description: String? = null,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val viewCount: Int = 0,
    val studentOid: String? = null,
    val studentBaseInfo: FeedStudentBaseInfo? = null,
    @SerializedName("teamMemberRespList") val teamMemberRespList: List<Any>? = null,
    @SerializedName("isTeamwork") val isTeamwork: Boolean = false,
    /** 版本号：V1 / V2…（customVersion 优先） */
    val version: String? = null,
    val customVersion: String? = null,
    /** 本次更新对应的发布 id，用于打开指定版本 */
    val creationReleaseOid: String? = null,
    val type: String? = null
)

/** type=POST_PUBLISHED：文章信息 */
data class FeedPostContent(
    val oid: String? = null,
    @SerializedName("postOid") val postOid: String? = null,
    val slug: String? = null,
    val title: String? = null,
    val featureImage: FeedFeatureImage? = null,
    val tags: List<String>? = null,
    /** EXCELLENT 表示精选文章 */
    val rank: String? = null,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val viewCount: Int = 0,
    val status: String? = null,
    val visibility: String? = null,
    val author: FeedAuthor? = null,
    val publishedAt: Long = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0
)

data class FeedStudentBaseInfo(
    val oid: String? = null,
    val name: String? = null,
    val avatar: String? = null,
    val bio: String? = null,
    val gender: String? = null,
    val virtualValue: String? = null,
    val creationCount: Int = 0,
    val followerCount: Int = 0
)

data class FeedFeatureImage(
    val url: String? = null,
    val alt: String? = null,
    val caption: String? = null
)

data class FeedAuthor(
    val oid: String? = null,
    val name: String? = null,
    val avatar: String? = null
)
