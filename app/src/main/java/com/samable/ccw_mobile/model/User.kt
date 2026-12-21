package com.samable.ccw_mobile.model

data class UserProfile(
    val oid: String,
    val nickname: String,
    val avatar: String?,
    val cover: String?,
    val bio: String?,
    val studentNumber: String,
    val followerNum: Int = 0,
    val followingNum: Int = 0,
    val likeNum: Int = 0
)

data class LoginRequest(
    val username: String,
    val password: String
)

data class LoginResponse(
    val token: String,
    val user: UserProfile
)

data class ApiResponse<T>(
    val code: Int,
    val msg: String? = null,
    val data: T? = null
)

data class UserSearchResponse(
    val body: UserSearchBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class UserSearchBody(
    val data: List<UserSimple>?,
    val page: Int,
    val perPage: Int,
    val totalNum: Int,
    val totalPages: Int
)

data class UserSimple(
    val oid: String,
    val name: String,
    val avatar: String?,
    val bio: String? = null,
    val creationCount: Int = 0,
    val followerCount: Int = 0,
    var likeCount: Int = 0,
    var followingStatus: String = "UNFOLLOWED",  // UNFOLLOWED, FOLLOWED, BOTH_FOLLOWED
    val isSelf: Boolean = false,
    val virtualValue: String? = null  // 头像框URL
)

// 用户详情接口响应
data class StudentDetailResponse(
    val code: String,
    val msg: String?,
    val status: Int,
    val body: StudentDetail?
)

data class StudentDetail(
    val oid: String,
    val name: String,
    val avatar: String?,
    val bio: String?,
    val likeCount: Int,
    val followerCount: Int,
    val creationCount: Int,
    val favoriteCount: Int = 0,
    val followingStatus: String,
    val isSelf: Boolean,
    val virtualValue: String?  // 头像框URL
)

// ===================== 我的个人资料（POST /students/profile） =====================

data class StudentProfileResponse(
    val body: StudentProfile?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class StudentProfile(
    val avatar: String?,
    val name: String?,
    val bio: String?,
    val studentNumber: String?,
    val studentOid: String?,
    val commentCount: Int? = null,
    val studentCreatedDays: Int? = null,
    /** 最近一次登录/活跃时间（毫秒时间戳） */
    val lastLoginAt: Long? = null,
    val extraInfo: ExtraInfo? = null,
    val memberArchive: MemberArchive?,
    val statistics: StudentStatistics?
)

data class ExtraInfo(
    val selfIntroduction: String? = null
)

data class MemberArchive(
    val homepageCover: String?
)

data class StudentStatistics(
    val homeworkCount: Int = 0,
    val likeHomeworkCount: Int = 0
)