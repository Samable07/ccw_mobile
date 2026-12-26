package com.samable.ccw_mobile.model

// ===================== 评论/留言（POST comment/page_by_topic） =====================

data class CommentPageResponse(
    val body: CommentBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class CommentBody(
    val data: List<Comment>?,
    val offset: Int?,
    val page: Int,
    val perPage: Int,
    val totalNum: Int,
    val totalPages: Int
)

data class Comment(
    val id: Long,
    /** 顶置时间戳：>0 表示该评论被顶置，0 表示普通评论 */
    val weight: Long = 0,
    val content: String,
    val createdAt: Long,
    /** 点赞数/是否已点赞：本地点赞后乐观更新，故为 var */
    var likeCount: Int = 0,
    var liked: Boolean = false,
    /** 根评论 id：回复"评论的回复"时作为负载 parentId */
    val parentId: Long? = null,
    /** 被回复的那条评论 id：与 parentId 不同即楼中楼回复（显示"回复 @xxx："） */
    val replyToId: Long? = null,
    /** 回复的对象（仅回复有此字段），楼中楼回复显示"回复 @xxx：" */
    val receiver: Commenter? = null,
    /** 本地发表回复后会 +1，故为 var */
    var replyCount: Int? = null,
    val topicId: Long = 0,
    val topic: CommentTopic? = null,
    val subComments: List<Comment>? = null,
    val commenter: Commenter? = null,
    /** 服务端附加信息：htmlInfo 以 URL 为键保存标题/描述，命中时评论链接渲染为卡片 */
    val ext: CommentExt? = null
)

data class CommentExt(
    val htmlInfo: Map<String, HtmlInfo>? = null
)

data class HtmlInfo(
    val title: String? = null,
    val description: String? = null
)

data class CommentTopic(
    val id: Long = 0
)

data class Commenter(
    val accountOid: String? = null,
    val name: String? = null,
    val avatar: String? = null,
    /** 头像框图片 url（有则叠加在头像上显示） */
    val virtualValue: String? = null,
    val approvalTagRelations: List<ApprovalTagRelation>? = null
)

// ===================== 发表评论（POST comment/create） =====================

data class CommentCreateResponse(
    val body: CommentCreateBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

/** comment/create 响应体：仅返回评论字段，无 commenter 信息（由客户端用当前登录用户补齐） */
data class CommentCreateBody(
    val id: Long,
    val content: String,
    val createdAt: Long,
    val topicId: Long = 0,
    val parentId: Long? = null,
    val replyToId: Long? = null,
    val receiverId: Long? = null,
    val sectionType: String? = null,
    val status: String? = null
)

// 勋章标签详情（/approval/list 与评论用户信息中的 approvalTag 嵌套字段）
data class ApprovalTag(
    val name: String? = null,
    val description: String? = null,
    val prerequisite: String? = null,
    val tag: String? = null,
    val iconLink: String? = null,
    val mediumImage: String? = null
)

// 个人勋章角标（adorned 区分是否佩戴）
data class ApprovalTagRelation(
    val adorned: Boolean = false,
    val approvalIconLink: String? = null,
    val approvalTagName: String? = null,
    val approvalTag: ApprovalTag? = null
)

// 用户勋章列表（POST /approval/list）
data class ApprovalListResponse(
    val body: List<ApprovalTagRelation>?,
    val code: String?,
    val msg: String?,
    val status: Int?
)
