package com.samable.ccw_mobile.model

// ===================== 表情（POST emoji/all、emoji/category/list） =====================

/** emoji/all：body 为表情数组；category 存的是分类 id（字符串） */
data class EmojiListResponse(
    val body: List<EmojiItem>? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class EmojiItem(
    val id: Int = 0,
    val category: String? = null,
    val name: String? = null,
    val imageUrl: String? = null,
    val status: String? = null
)

/** emoji/category/list：body 为分类数组；消息中的表情用分类「名字」引用，需经 id 映射 */
data class EmojiCategoryResponse(
    val body: List<EmojiCategoryItem>? = null,
    val code: String? = null,
    val msg: String? = null,
    val status: Int? = null
)

data class EmojiCategoryItem(
    val id: Int = 0,
    val name: String? = null,
    /** 分类标志图（表情面板顶部的分类图标）；部分分类可能为 null */
    val imageUrl: String? = null
)

// ===================== 表情输入面板 =====================

/** 面板里的单个表情：正文中以「(分类名_表情名)」引用，故同时带出分类名 */
data class EmojiEntry(
    val name: String = "",
    val url: String = "",
    val categoryName: String = "",
    val categoryId: String = ""
)

/** 按分类分组后的表情（面板顶部用分类图标做切换标签，图标缺失时回退分类名文字） */
data class EmojiGroup(
    val name: String = "",
    val id: String = "",
    val iconUrl: String? = null,
    val entries: List<EmojiEntry> = emptyList()
)
