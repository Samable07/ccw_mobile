package com.samable.ccw_mobile.model

data class SearchResponse<T>(
    val body: SearchBody<T>?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class SearchBody<T>(
    val data: List<T>?,
    val offset: Int?,
    val page: Int,
    val perPage: Int,
    val sortField: String?,
    val sortType: String?,
    val totalNum: Int,
    val totalPages: Int
)