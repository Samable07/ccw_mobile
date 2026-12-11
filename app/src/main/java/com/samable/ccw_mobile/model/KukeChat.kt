package com.samable.ccw_mobile.model

import com.google.gson.annotations.SerializedName

// ===================== KukeChat（chat-api.kuke.ink/api/v1） =====================
// 字段与油猴脚本 `KukeChat for CCW` 里的 buildCard / PostRead 保持一致。
// 时间字段是 ISO 字符串（不带时区的按 UTC 处理，见 KukeChatApi.parseTime）。

/** KukeChat 用户（PostRead.author / comment.author） */
data class KcUser(
    val id: Long = 0,
    val username: String? = null,
    val nickname: String? = null,
    @SerializedName("avatar_url") val avatarUrl: String? = null,
    val bio: String? = null,
    /** 认证标记（服务端不一定下发，缺省 false） */
    val verified: Boolean = false,
    /** 绑定的 CCW 学生 oid，用来跳回 CCW 主页 */
    @SerializedName("ccw_student_oid") val ccwStudentOid: String? = null,
    @SerializedName("ccw_name") val ccwName: String? = null,
    @SerializedName("ccw_avatar_url") val ccwAvatarUrl: String? = null
) {
    /** 展示名：昵称优先，其次用户名 */
    val displayName: String
        get() = nickname?.takeIf { it.isNotBlank() }
            ?: username?.takeIf { it.isNotBlank() }
            ?: "KukeChat 用户"

    /** 头像：KukeChat 头像优先，其次 CCW 头像 */
    val displayAvatar: String?
        get() = avatarUrl?.takeIf { it.isNotBlank() } ?: ccwAvatarUrl?.takeIf { it.isNotBlank() }
}

/** 帖子上的话题 */
data class KcTopic(
    val id: Long = 0,
    val name: String? = null,
    @SerializedName("post_count") val postCount: Int = 0
)

/** 帖子关联的 CCW 作品（ccw_creations，最多展示 2 个） */
data class KcCreation(
    val oid: String? = null,
    val title: String? = null,
    @SerializedName("cover_url") val coverUrl: String? = null,
    @SerializedName("author_name") val authorName: String? = null
)

/** 转发 / 引用里被转的原文（PostReferenceRead，没有点赞等统计） */
data class KcPostRef(
    val id: Long = 0,
    @SerializedName("author_id") val authorId: Long = 0,
    val author: KcUser? = null,
    val content: String? = null,
    @SerializedName("image_urls") val imageUrls: List<String>? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("ccw_creations") val ccwCreations: List<KcCreation>? = null
)

/** 一条 KukeChat 动态（PostRead） */
data class KcPost(
    val id: Long = 0,
    @SerializedName("author_id") val authorId: Long = 0,
    val author: KcUser? = null,
    val content: String? = null,
    @SerializedName("ccw_creations") val ccwCreations: List<KcCreation>? = null,
    val visibility: String? = null,
    @SerializedName("image_urls") val imageUrls: List<String>? = null,
    @SerializedName("repost_of_id") val repostOfId: Long? = null,
    @SerializedName("repost_of") val repostOf: KcPostRef? = null,
    val topics: List<KcTopic>? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("updated_at") val updatedAt: String? = null,
    @SerializedName("like_count") val likeCount: Int = 0,
    @SerializedName("comment_count") val commentCount: Int = 0,
    @SerializedName("liked_by_me") val likedByMe: Boolean = false,
    @SerializedName("pinned_at") val pinnedAt: String? = null
) {
    val isRepost: Boolean get() = repostOf != null
    val isFriendsOnly: Boolean get() = visibility == "friends"
}

/** 登录 / 会话返回（access_token + user） */
data class KcSession(
    @SerializedName("access_token") val accessToken: String? = null,
    @SerializedName("token_type") val tokenType: String? = null,
    val user: KcUser? = null
)

/** 点赞返回 */
data class KcLikeResult(
    val liked: Boolean = false,
    @SerializedName("like_count") val likeCount: Int = 0
)

/** 评论（PostCommentRead） */
data class KcComment(
    val id: Long = 0,
    @SerializedName("post_id") val postId: Long = 0,
    @SerializedName("author_id") val authorId: Long = 0,
    val author: KcUser? = null,
    @SerializedName("parent_id") val parentId: Long? = null,
    @SerializedName("parent_author") val parentAuthor: KcUser? = null,
    val content: String? = null,
    @SerializedName("created_at") val createdAt: String? = null,
    @SerializedName("like_count") val likeCount: Int = 0,
    @SerializedName("liked_by_me") val likedByMe: Boolean = false
)
