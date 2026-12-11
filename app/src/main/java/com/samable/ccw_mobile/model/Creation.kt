package com.samable.ccw_mobile.model
import com.google.gson.annotations.Expose


data class CreationSimple(
    val oid: String,
    val title: String?,
    val featuredCoverLink: String?,
    val latestCoverLink: String?,
    val releaseCoverLink: String? = null, // creationRelease.coverLink：最新发布版的封面，前两者为空时的兜底
    val viewCount: Int = 0,
    val likeCount: Int = 0,
    val commentCount: Int = 0,
    val favoriteCount: Int = 0,
    val student: StudentOverview?,
    val studentOid: String,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val description: String? = null,
    val status: String? = null,
    val type: String? = null,
    val rank: String? = null  // 精选作品: "EXCELLENT"
)
data class StudentOverview(
    val oid: String? = null,
    val name: String? = null,
    val avatar: String? = null,
    val bio: String? = null
)

data class PagesResponse<T>(
    val data: List<T>?,
    val offset: Int?,
    val page: Int,
    val perPage: Int,
    val sortField: String,
    val sortType: String,
    val totalNum: Int,
    val totalPages: Int
)

