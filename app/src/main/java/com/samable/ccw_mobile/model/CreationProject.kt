package com.samable.ccw_mobile.model

/**
 * 作品详情页「工程」栏目相关接口的数据模型
 */

// ===================== 1&2. 作者推荐 + 特别鸣谢（POST /creation_attribute/detail） =====================

data class CreationAttributeResponse(
    val body: CreationAttribute?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class CreationAttribute(
    val createdAt: Long = 0,
    val creationOid: String? = null,
    val recommendationCreation: List<AttributeItem>? = null, // 推荐作品
    val recommendationPost: List<AttributeItem>? = null,     // 推荐（相关）文章
    val recommendationProjectTemplate: List<AttributeItem>? = null, // 模板（本次不使用）
    val specialThanks: List<AttributeItem>? = null           // 特别鸣谢
)

/** 推荐/鸣谢条目：oid + 附加说明（tag） */
data class AttributeItem(
    val oid: String? = null,
    val tag: String? = null
)

// ===================== 3. 工程统计（POST /creation_release/code_profiling/detail） =====================

data class CodeProfilingResponse(
    val body: CodeProfilingBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class CodeProfilingBody(
    val creationOid: String? = null,
    val creationReleaseOid: String? = null,
    val profiling: CodeProfiling? = null
)

data class CodeProfiling(
    val count: Int = 0,               // 总积木数量
    val validBlockCount: Int = 0,     // 有效积木数量
    val hatBlockCount: Int = 0,       // 帽子积木数量（代码块）
    val spriteCount: Int = 0,         // 角色数量
    val functionCount: Int = 0,       // 自制积木数量
    val listCount: Int = 0,           // 列表数量
    val varCount: Int = 0,            // 变量数量
    val audioCount: Int = 0,          // 音频数量
    val costumeCount: Int = 0,        // 造型数量
    val projectSize: String = "0",    // 工程大小（B）
    val audioSize: String = "0",      // 音频大小（B）
    val costumeSize: String = "0"     // 造型大小（B）
)

// ===================== 4. 迭代详情（POST /creation_release/page） =====================

data class CreationReleasePageResponse(
    val body: CreationReleasePageBody?,
    val code: String?,
    val msg: String?,
    val status: Int?
)

data class CreationReleasePageBody(
    val data: List<CreationReleaseItem>? = null,
    val page: Int = 1,
    val perPage: Int = 20,
    val totalNum: Int = 0,
    val totalPages: Int = 0
)

data class CreationReleaseItem(
    val oid: String? = null,
    val customVersion: String? = null, // 版本号，如 "1.3.2.1"
    val version: String? = null,       // 第几次更新，如 "60.0"
    val description: String? = null,   // 更新内容
    val extensions: List<String>? = null, // 使用的拓展，如 ["pen"]
    val createdAt: Long = 0,
    val submittedAt: Long = 0,
    val updatedAt: Long = 0,
    val tags: List<String>? = null,    // 如 ["Beta"]
    val profiling: ReleaseProfiling? = null
)

/** 单版本统计（code_profiling 接口与 release page 接口均返回）
 * 注意：release/page 接口返回的是字符串形态（如 "6546"），用 String 兼容数值/字符串两种形态
 */
data class ReleaseProfiling(
    val blockChangeCount: String = "0",   // 修改的积木数量
    val spriteChangeCount: String = "0"   // 修改的角色数量
)
