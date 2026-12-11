package com.samable.ccw_mobile.model

import com.google.gson.annotations.SerializedName
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

// ===================== 消息通知 v3（POST notification/v3/page） =====================
// 2026-11 接口改版（旧 notification/page + stats/v2 已下线）：
//  - 分页由 page/totalPages 改为 cursor 游标（首页传 null，之后带上一页的 nextCursor）；
//  - 分组调整为 CONTENT_INTERACTION / REPLY / FRIEND_SHARE / SYSTEM / COMMUNITY；
//  - createdAt 由毫秒时间戳改为 ISO 8601 字符串；
//  - 每页响应携带 readToken，供 mark_read 把本页条目标记为已读；
//  - 读接口与网页端一致需要 a/b 签名头（见 utils.AbSigner）。

data class NotificationV3PageResponse(
    val body: NotificationV3Body? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class NotificationV3Body(
    val filter: String? = null,
    /** 下一页游标；为 null 时表示没有更多数据 */
    val nextCursor: String? = null,
    val visibleAt: String? = null,
    val readTokenExpiresAt: String? = null,
    /** 本页条目的已读凭据，配合 mark_read 使用（约 10 分钟有效） */
    val readToken: String? = null,
    val hasMore: Boolean = false,
    val items: List<NotificationItem>? = null
)

data class NotificationItem(
    val id: String? = null,
    val group: String? = null,
    /** READ / UNREAD */
    val readState: String? = null,
    /** ISO 8601 字符串（如 2026-11-20T14:19:39.765Z），毫秒时间戳见 [createdAtMs] */
    val createdAt: String? = null,
    val contentCategory: String? = null,
    val subjectType: String? = null,
    val subjectOid: String? = null,
    val subjectOutline: String? = null,
    val senderName: String? = null,
    val senderOid: String? = null,
    val senderType: String? = null,
    val senderInfo: NotificationSenderInfo? = null,
    val avatar: String? = null,
    /** 主文案（HTML 或 markdown）；评论类消息为回复内容 */
    val comment: String? = null,
    /** 引用文案：评论回复的被回复原评论、好友邀请的邀请语等 */
    val message: String? = null,
    val messageType: String? = null,
    val commentType: String? = null,
    /** 系统类通知的标题（如「用户登录」「文章设置为精选」） */
    val title: String? = null,
    val likeIcon: String? = null,
    /** 站内跳转链接（相对路径，如 /detail/{oid}、/post/{slug}） */
    val url: String? = null,
    val target: NotificationTarget? = null,
    val actions: NotificationActions? = null,
    /** 触发本通知的评论 id（「回复我的」里作为回复目标） */
    val triggeredById: String? = null,
    val content: NotificationContent? = null,
    val creationInfo: NotificationCreationInfo? = null,
    val articleInfo: NotificationCreationInfo? = null,
    val extensionInfo: Any? = null,
    val followInfo: Any? = null,
    val studentInfo: Any? = null,
    val assetMarketInfo: Any? = null
) {
    /** createdAt ISO 字符串 → 毫秒时间戳（缺失或解析失败返回 0） */
    val createdAtMs: Long
        get() = runCatching {
            ISO_FORMAT.parse(createdAt ?: "")?.time ?: 0L
        }.getOrDefault(0L)

    private companion object {
        // ISO 字符串按前缀解析到秒即可（SimpleDateFormat 停在模式结束处，忽略 .msZ 后缀）
        val ISO_FORMAT = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }
}

/** 跳转目标：URL（站内链接）/ COMMENT（评论定位，含被回复的 parentCommentId）/ NONE */
data class NotificationTarget(
    val type: String? = null,
    val url: String? = null,
    val commentId: String? = null,
    val parentCommentId: String? = null,
    val subjectType: String? = null,
    val subjectId: String? = null
)

/** 条目允许的操作（网页端据此显示回复/举报入口，App 暂只关心 reply） */
data class NotificationActions(
    val reply: Boolean = false,
    val report: Boolean = false
)

// 嵌套 content：字段为 snake_case，需 @SerializedName
// v3 中评论类消息的 content 已清空；点赞/系统类消息仍携带点赞贴纸、标题等
data class NotificationContent(
    @SerializedName("subject_type") val subjectType: String? = null,
    @SerializedName("subject_oid") val subjectOid: String? = null,
    @SerializedName("subject_outline") val subjectOutline: String? = null,
    val sender: String? = null,
    @SerializedName("sender_id") val senderId: String? = null,
    @SerializedName("senderType") val senderType: String? = null,
    val avatar: String? = null,
    @SerializedName("like_icon") val likeIcon: String? = null,
    @SerializedName("homework_title") val homeworkTitle: String? = null,
    @SerializedName("homework_id") val homeworkId: String? = null,
    @SerializedName("student_id") val studentId: String? = null,
    val comments: String? = null,
    val message: String? = null,
    val ext: NotificationExt? = null
)

/** content.ext：文章扩展信息（slug 供跳转文章详情） */
data class NotificationExt(
    val slug: String? = null
)

data class NotificationSenderInfo(
    val approvedContent: Any? = null,
    val avatar: String? = null,
    val name: String? = null,
    val oid: String? = null
)

data class NotificationCreationInfo(
    val commentCount: Int = 0,
    val creationRelease: Any? = null,
    val favoriteCount: Int = 0,
    val latestCoverLink: String? = null,
    val likeCount: Int = 0,
    val oid: String? = null,
    val remixedCount: Int = 0,
    val title: String? = null,
    val viewCount: Int = 0
)

// ===================== 消息未读统计 v3（POST notification/v3/summary） =====================

data class NotificationSummaryResponse(
    val body: NotificationSummaryBody? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class NotificationSummaryBody(
    /** prepareMarkAll=true 时返回：readToken 配合 mark_read(group=ALL) 一键全部已读 */
    val markAll: NotificationMarkAllInfo? = null,
    val visibleAt: String? = null,
    /** 五个分组（CONTENT_INTERACTION/REPLY/FRIEND_SHARE/SYSTEM/COMMUNITY）的未读数与最新一条预览 */
    val groups: List<NotificationGroupStat>? = null,
    val totalUnread: Int = 0
)

data class NotificationGroupStat(
    val group: String? = null,
    val unreadCount: Int = 0,
    val preview: NotificationPreview? = null
)

data class NotificationPreview(
    val createdAt: String? = null,
    val id: String? = null,
    val text: String? = null
)

data class NotificationMarkAllInfo(
    val readToken: String? = null,
    val expiresAt: String? = null,
    val matchedCount: Int = 0
)

// ===================== 标记已读 v3（POST notification/v3/mark_read） =====================
// 请求体二选一：{group, filter, readToken, ids:[≤50]}（按条目）或 {group:"ALL", readToken}（全部，需先 summary prepareMarkAll）

data class NotificationMarkReadResponse(
    val body: NotificationMarkReadBody? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class NotificationMarkReadBody(
    val changedCount: Int = 0,
    val completed: Boolean = false,
    val retryAfterMs: Int = 0,
    val summaryInvalidated: Boolean = false
)
