package com.samable.ccw_mobile.model

import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.samable.ccw_mobile.R

data class ArticleSearchResponse(
    val body: ArticleSearchBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class ArticleSearchBody(
    val data: List<Article>?,
    val page: Int,
    val perPage: Int,
    val totalNum: Int,
    val totalPages: Int
)

data class Article(
    val oid: String,
    val title: String,
    val content: String?,
    val excerpt: String?,
    val viewCount: Int,
    val likeCount: Int,
    val commentCount: Int,
    val author: ArticleAuthor?,
    val authorOid: String,
    val featureImage: ArticleFeatureImage?,
    val tags: List<String>?,
    val createdAt: Long,
    val publishedAt: Long,
    val updatedAt: Long,
    val status: String,
    val visibility: String,
    val rank: String? = null
)

data class ArticleAuthor(
    val oid: String,
    val name: String,
    val avatar: String?
)

data class ArticleFeatureImage(
    val url: String?,
    val alt: String?,
    val caption: String?
)
