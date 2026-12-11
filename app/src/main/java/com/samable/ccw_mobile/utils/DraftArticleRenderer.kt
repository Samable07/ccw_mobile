package com.samable.ccw_mobile.utils

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URLEncoder
import java.util.Locale

/**
 * 将文章服务（learn.ccw.site）返回的 Draft.js raw JSON 正文转换为安全 HTML。
 *
 * CCW 编辑器正文结构：
 * - 原子块 type="atomic"：正文里的占位（图片 / 视频 embed / 分隔符等），
 *   实体 key 在 `block.entityRanges[0].key`，实体内容在 `entityMap[key]`
 * - 普通块 type="unstyled"：可能带 `inlineStyleRanges`（BOLD/ITALIC…/center 对齐/颜色）
 *   与 `entityRanges`（文本片段对应的实体，如内联图片/链接）
 * - 表格块 type="table"：每个块是表格的一个单元格，`data.tableKey` 分组、
 *   `data.tablePosition`（"tableKey-行-列"）定位；收集后整体输出为 ccwtable 标签
 * - 实体类型：images（正文图片）、videos（站内 mp4 视频）、embed（B 站等站外视频，渲染为
 *   ccwvideo 标签由 MarkdownRenderer 生成视频卡片）、LINK（站内/站外链接）
 * - 行内颜色样式（grey1~5/blue1~5/red…/purple…/green…）：映射为 <font color> 标签，
 *   色值取自 CCW 编辑器色板
 */
object DraftArticleRenderer {

    /** CCW 编辑器行内颜色样式 → 色值（取自编辑器前端色板定义） */
    val COLOR_STYLES: Map<String, String> = mapOf(
        "grey1" to "#FFFFFF", "grey2" to "#E8E6E6", "grey3" to "#C7C7C7",
        "grey4" to "#595959", "grey5" to "#000000",
        "blue1" to "#E5F0FE", "blue2" to "#C8E0FE", "blue3" to "#0057E1",
        "blue4" to "#003A96", "blue5" to "#001D4B",
        "red1" to "#F9C5B4", "red2" to "#F3A78F", "red3" to "#ED5829",
        "red4" to "#9E3B1B", "red5" to "#4F1D0E",
        "purple1" to "#D2ACF7", "purple2" to "#BA83F0", "purple3" to "#8015E8",
        "purple4" to "#550E9B", "purple5" to "#2B074D",
        "green1" to "#B1D3BB", "green2" to "#7FA88B", "green3" to "#407C51",
        "green4" to "#2B5336", "green5" to "#15291B"
    )

    /** 段落对齐样式：CCW 编辑器将其作为覆盖整段的 inlineStyle 写入 */
    private val ALIGN_STYLES = setOf("center", "left", "right", "justify")

    /** 正文里的作品卡片 / 用户卡片（实体解析结果）；type 为展示类型（与网页端一致） */
    data class CardRef(
        val kind: String,
        val oid: String,
        val label: String,
        val type: String = ""
    )

    /** 卡片类型常量，与 ArticleCards 保持一致 */
    private const val CARD_WORK = "w"
    private const val CARD_USER = "u"

    /**
     * 扫描正文里所有作品卡片 / 用户卡片，供调用方在渲染前预取卡片数据。
     * 返回顺序与正文出现顺序一致，已去重。
     */
    fun collectCards(rawContent: String?): List<CardRef> {
        if (rawContent.isNullOrBlank()) return emptyList()
        return try {
            val root = JsonParser.parseString(rawContent).asJsonObject
            val entityMap = root.getAsJsonObject("entityMap") ?: return emptyList()
            val blocks = root.getAsJsonArray("blocks") ?: return emptyList()
            val result = LinkedHashMap<String, CardRef>()
            for (element in blocks) {
                val block = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                if (block.get("type")?.takeIf { it.isJsonPrimitive }?.asString
                        ?.lowercase(Locale.ROOT) != "atomic"
                ) {
                    continue
                }
                val ref = block.cardRef(entityMap) ?: continue
                result.putIfAbsent("${ref.kind}:${ref.oid}", ref)
            }
            result.values.toList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** atomic 块 → 卡片引用（不是卡片返回 null） */
    private fun JsonObject.cardRef(entityMap: JsonObject?): CardRef? {
        val entityKey = getAsJsonArray("entityRanges")
            ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("key")?.asString
            ?: getAsJsonObject("data")?.get("entityKey")?.asString
            ?: getAsJsonObject("data")?.get("key")?.asString
        val entity = entityKey?.let { entityMap?.getAsJsonObject(it) } ?: return null
        val type = entity.get("type")?.takeIf { it.isJsonPrimitive }?.asString
            ?.lowercase(Locale.ROOT) ?: return null
        val data = entityDataOf(entity) ?: return null
        return when (type) {
            "project", "project-list" -> {
                val oid = firstString(data, "creationId", "creationOid", "projectOid", "oid")
                if (oid.isEmpty()) null
                else CardRef(
                    CARD_WORK, oid, firstString(data, "title", "name", "creationTitle"),
                    firstString(data, "projectType")
                )
            }
            "user" -> {
                val oid = firstString(data, "userId", "studentOid", "userOid", "oid")
                if (oid.isEmpty()) null
                else CardRef(
                    CARD_USER, oid, firstString(data, "name", "nickname", "userName"),
                    firstString(data, "userType")
                )
            }
            else -> null
        }
    }

    /** 实体的 data：可能是对象，也可能是 JSON 字符串 */
    private fun entityDataOf(entity: JsonObject): JsonObject? {
        val raw = entity.get("data") ?: return null
        return when {
            raw.isJsonObject -> raw.asJsonObject
            raw.isJsonPrimitive && raw.asJsonPrimitive.isString ->
                runCatching { JsonParser.parseString(raw.asString).asJsonObject }.getOrNull()
            else -> null
        }
    }

    /** 依次取第一个非空字符串字段（不同版本/不同端写入的字段名有出入） */
    private fun firstString(data: JsonObject, vararg names: String): String {
        for (name in names) {
            val value = data.get(name)?.takeIf { it.isJsonPrimitive }?.asString
            if (!value.isNullOrEmpty() && value != "null") return value
        }
        return ""
    }

    /** 卡片标签：<ccwcard kind="w" oid="…" label="…" type="…">，由 MarkdownRenderer 换成真实卡片 */
    private fun cardTag(card: CardRef): String =
        "<p align=\"center\"><ccwcard kind=\"${card.kind}\" oid=\"${escapeAttribute(card.oid)}\"" +
            " label=\"${escapeAttribute(card.label)}\"" +
            " type=\"${escapeAttribute(card.type)}\"></ccwcard></p>"

    fun toHtml(rawContent: String?): String {
        if (rawContent.isNullOrBlank()) return ""
        return try {
            val root = JsonParser.parseString(rawContent).asJsonObject
            val entityMap = root.getAsJsonObject("entityMap")
            val blocks = root.getAsJsonArray("blocks") ?: return ""
            // 表格：把散落的单元格块收集成整表（key → 该表首格位置的整表标签）
            val tables = collectTables(blocks, entityMap)
            blocks.joinToString("") { blockElement ->
                val block = blockElement.takeIf { it.isJsonObject }?.asJsonObject
                    ?: return@joinToString ""
                val key = block.get("key")?.takeIf { it.isJsonPrimitive }?.asString
                when {
                    key != null && tables.htmlByAnchorKey.containsKey(key) -> tables.htmlByAnchorKey.getValue(key)
                    key != null && tables.cellKeys.contains(key) -> ""
                    else -> block.toBlockHtml(entityMap)
                }
            }
        } catch (_: Exception) {
            escape(rawContent)
        }
    }

    // ===================== 表格 =====================

    private class TableCell(val row: Int, val col: Int, val block: JsonObject, val align: String?)

    private class Tables(
        /** 整表 HTML，挂在表格首格的 block key 上（遍历到该块时输出整表） */
        val htmlByAnchorKey: Map<String, String>,
        /** 所有表格单元格的 block key（输出时跳过） */
        val cellKeys: Set<String>
    )

    /** 按 data.tableKey 分组单元格，拼装为 ccwtable 标签（负载为 URL 编码的 JSON 网格） */
    private fun collectTables(blocks: JsonArray, entityMap: JsonObject?): Tables {
        val groups = LinkedHashMap<String, MutableList<TableCell>>()
        val anchorKeys = LinkedHashMap<String, String>()
        for (element in blocks) {
            val block = element.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            if (block.get("type")?.takeIf { it.isJsonPrimitive }?.asString?.lowercase(Locale.ROOT) != "table") continue
            val data = block.getAsJsonObject("data") ?: continue
            val tableKey = data.get("tableKey")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            val position = data.get("tablePosition")?.takeIf { it.isJsonPrimitive }?.asString ?: continue
            // tablePosition 形如 "tableKey-行-列"；tableKey 本身可能含 '-'，去掉前缀后取末两段
            val parts = position.removePrefix("$tableKey-").split("-")
            val row = parts.getOrNull(0)?.toIntOrNull() ?: continue
            val col = parts.getOrNull(1)?.toIntOrNull() ?: continue
            if (row < 0 || col < 0) continue
            val align = data.get("text-align")?.takeIf { it.isJsonPrimitive }?.asString
                ?: data.get("textAlign")?.takeIf { it.isJsonPrimitive }?.asString
            groups.getOrPut(tableKey) { mutableListOf() }.add(TableCell(row, col, block, align))
            anchorKeys.putIfAbsent(tableKey, block.get("key")?.asString.orEmpty())
        }
        if (groups.isEmpty()) return Tables(emptyMap(), emptySet())

        val htmlByAnchorKey = mutableMapOf<String, String>()
        val cellKeys = mutableSetOf<String>()
        for ((tableKey, cells) in groups) {
            cellKeys += cells.mapNotNull { it.block.get("key")?.asString }
            val rowCount = cells.maxOf { it.row } + 1
            val colCount = cells.maxOf { it.col } + 1
            val grid = Array(rowCount) { arrayOfNulls<String>(colCount) }
            val aligns = Array(rowCount) { arrayOfNulls<String>(colCount) }
            for (cell in cells) {
                // 单元格从简：剔除图片（正文表格场景基本不出现，且自绘表格不解析 ImageGetter）
                val cellHtml = buildBlockContent(
                    cell.block.get("text")?.asString.orEmpty(),
                    cell.block.getAsJsonArray("inlineStyleRanges"),
                    cell.block.getAsJsonArray("entityRanges"),
                    entityMap
                ).replace(Regex("<img[^>]*/?>"), "")
                grid[cell.row][cell.col] = cellHtml
                aligns[cell.row][cell.col] = cell.align
            }
            val payload = JsonObject().apply {
                add("rows", toJsonGrid(grid))
                add("aligns", toJsonGrid(aligns))
            }
            val anchorKey = anchorKeys[tableKey].orEmpty()
            if (anchorKey.isBlank()) continue
            val encoded = URLEncoder.encode(payload.toString(), "UTF-8")
            htmlByAnchorKey[anchorKey] = "<p align=\"center\"><ccwtable data=\"$encoded\"></ccwtable></p>"
        }
        return Tables(htmlByAnchorKey, cellKeys)
    }

    private fun toJsonGrid(grid: Array<Array<String?>>): JsonArray {
        val rows = JsonArray()
        for (row in grid) {
            val jsonRow = JsonArray()
            for (cell in row) jsonRow.add(cell ?: "")
            rows.add(jsonRow)
        }
        return rows
    }

    private fun JsonObject.toBlockHtml(entityMap: JsonObject?): String {
        val type = get("type")?.asString?.lowercase(Locale.ROOT).orEmpty()
        val depth = (get("depth")?.asInt ?: 0).coerceIn(0, 8)
        val indent = "&nbsp; &nbsp; ".repeat(depth)

        // 原子块（图片 / 视频 embed 等）：显示为整段内容
        if (type == "atomic") {
            val atomic = atomicHtml(this, entityMap)
            return "$indent$atomic"
        }

        val text = get("text")?.asString.orEmpty()
        val inlineRanges = getAsJsonArray("inlineStyleRanges")
        // 对齐可能在 block.data.textAlign；CCW 编辑器更常见的是把 center 等作为覆盖整段的
        // 行内样式（offset=0 且 length>=整段）写入 inlineStyleRanges
        val styleAlign = inlineRanges?.asSequence()
            ?.mapNotNull { element ->
                val range = element.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                val style = range.get("style")?.asString?.lowercase(Locale.ROOT) ?: return@mapNotNull null
                val offset = range.get("offset")?.asInt ?: 0
                val length = range.get("length")?.asInt ?: 0
                if (style in ALIGN_STYLES && offset == 0 && length >= text.length) style else null
            }
            ?.firstOrNull()
        val blockAlign = styleAlign ?: getAsJsonObject("data")?.get("textAlign")?.asString
        val body = buildBlockContent(text, inlineRanges, getAsJsonArray("entityRanges"), entityMap)

        return when {
            type.startsWith("header-one") -> "$indent<h1>$body</h1>"
            type.startsWith("header-two") -> "$indent<h2>$body</h2>"
            type.startsWith("header-three") -> "$indent<h3>$body</h3>"
            // 引用：使用标准 blockquote 标签，确保正确闭合
            type == "blockquote" || type == "pullquote" -> "$indent<blockquote>$body</blockquote>"
            type.contains("unordered-list") -> "$indent• $body<br/>"
            type.contains("ordered-list") -> "$indent$body<br/>"
            type == "code-block" || type == "code" -> "$indent<pre>$body</pre>"
            else -> "$indent${paragraph(body, blockAlign)}"
        }
    }

    /** 单遍扫描：合并 inlineStyleRanges + entityRanges 输出正确闭合的 HTML 片段 */
    private fun buildBlockContent(
        text: String,
        inlineRanges: com.google.gson.JsonArray?,
        entityRanges: com.google.gson.JsonArray?,
        entityMap: JsonObject?
    ): String {
        val chars = text.toCharArray()
        val openTags = Array<MutableList<String>?>(chars.size + 1) { null }
        val closeTags = Array<MutableList<String>?>(chars.size + 1) { null }
        val embedInfo = Array<String?>(chars.size + 1) { null }

        // 行内样式（含对齐 + 颜色）
        inlineRanges?.forEach { element ->
            val range = element.asJsonObject
            val start = range.get("offset")?.asInt ?: return@forEach
            val length = range.get("length")?.asInt ?: 0
            val end = start + length
            if (start < 0 || end > chars.size || start > end) return@forEach
            val styleName = range.get("style")?.asString ?: return@forEach
            when (styleName.uppercase(Locale.ROOT)) {
                "BOLD" -> { openTags.getOrPut(start) { mutableListOf() }.add("b"); closeTags.getOrPut(end) { mutableListOf() }.add("b") }
                "ITALIC" -> { openTags.getOrPut(start) { mutableListOf() }.add("i"); closeTags.getOrPut(end) { mutableListOf() }.add("i") }
                "UNDERLINE" -> { openTags.getOrPut(start) { mutableListOf() }.add("u"); closeTags.getOrPut(end) { mutableListOf() }.add("u") }
                "STRIKETHROUGH", "STRIKETHROUGHSTYLE" -> { openTags.getOrPut(start) { mutableListOf() }.add("s"); closeTags.getOrPut(end) { mutableListOf() }.add("s") }
                "CODE", "MONOSPACE" -> { openTags.getOrPut(start) { mutableListOf() }.add("code"); closeTags.getOrPut(end) { mutableListOf() }.add("code") }
                else -> {
                    // 编辑器色板颜色（grey/blue/red/purple/green 系列）→ <font color>
                    COLOR_STYLES[styleName.lowercase(Locale.ROOT)]?.let { hex ->
                        openTags.getOrPut(start) { mutableListOf() }.add("color:$hex")
                        closeTags.getOrPut(end) { mutableListOf() }.add("color")
                    }
                }
            }
        }

        // 文本实体（链接 / 行内图片）
        entityRanges?.forEach { element ->
            val range = element.asJsonObject
            val start = range.get("offset")?.asInt ?: return@forEach
            val length = range.get("length")?.asInt ?: 0
            val end = start + length
            if (start < 0 || end > chars.size || start > end) return@forEach
            val entityKey = range.get("key")?.asString ?: return@forEach
            val entity = entityMap?.getAsJsonObject(entityKey) ?: return@forEach
            val entityType = entity.get("type")?.asString ?: return@forEach
            val entityData = entity.getAsJsonObject("data")

            when {
                entityType.contains("image", ignoreCase = true) -> {
                    val url = pickUrl(entityData) ?: return@forEach
                    if (!isSafeUrl(url)) return@forEach
                    val width = entityData?.get("width")?.asInt ?: entityData?.get("widthPx")?.asInt
                    val style = if (width != null && width > 0) " style=\"width:${width}px;\"" else ""
                    openTags.getOrPut(start) { mutableListOf() }
                        .add("img:${url}\u0000$style\u0000${imageTypeAttr(entityData)}")
                    closeTags.getOrPut(end) { mutableListOf() }.add("img")
                }
                entityType.contains("video", ignoreCase = true) || entityType.equals("embed", ignoreCase = true) -> {
                    val url = pickUrl(entityData) ?: return@forEach
                    if (!isSafeUrl(url)) return@forEach
                    val title = entityData?.get("title")?.takeIf { it.isJsonPrimitive }?.asString.orEmpty()
                    openTags.getOrPut(start) { mutableListOf() }.add("video:${url}\u0000$title")
                    closeTags.getOrPut(end) { mutableListOf() }.add("video")
                }
                else -> {
                    val url = pickUrl(entityData) ?: return@forEach
                    if (!isSafeUrl(url)) return@forEach
                    openTags.getOrPut(start) { mutableListOf() }.add("a:${url}")
                    closeTags.getOrPut(end) { mutableListOf() }.add("a")
                }
            }
        }

        val result = StringBuilder()
        chars.forEachIndexed { index, character ->
            closeTags[index]?.asReversed()?.forEach { tag ->
                when {
                    tag.startsWith("img:") -> result.append("</span>")
                    // video/color 标签在打开时一次性输出完整元素，闭合时无需输出
                    tag == "video" -> Unit
                    tag == "color" -> result.append("</font>")
                    else -> result.append("</$tag>")
                }
            }
            openTags[index]?.forEach { tag ->
                when {
                    tag.startsWith("img:") -> {
                        val parts = tag.removePrefix("img:").split("\u0000")
                        val url = parts.getOrElse(0) { "" }
                        val style = parts.getOrElse(1) { "" }
                        val typeAttr = parts.getOrElse(2) { "" }
                        result.append("<span$style><img src=\"${escapeAttribute(url)}\"$typeAttr/></span>")
                    }
                    tag.startsWith("video:") -> {
                        val (url, title) = tag.removePrefix("video:").split("\u0000", limit = 2)
                        result.append(videoTag(url, title))
                    }
                    tag.startsWith("color:") ->
                        result.append("<font color=\"${tag.removePrefix("color:")}\">")
                    tag.startsWith("a:") ->
                        result.append("<a href=\"${escapeAttribute(tag.removePrefix("a:"))}\">")
                    else -> result.append("<$tag>")
                }
            }
            embedInfo[index]?.let { result.append(it) }
            result.append(escape(character.toString()))
        }
        closeTags[chars.size]?.asReversed()?.forEach { tag ->
            when {
                tag.startsWith("img:") -> result.append("</span>")
                tag == "video" -> Unit
                tag == "color" -> result.append("</font>")
                else -> result.append("</$tag>")
            }
        }
        return result.toString()
    }

    /** 原子块：图片 / 站外 embed，渲染为可点击内容或链接 */
    private fun atomicHtml(block: JsonObject, entityMap: JsonObject?): String {
        // 兼容：实体 key 在 entityRanges[0].key（CCW 标准）；旧数据可能在 block.data
        val entityKey = block.getAsJsonArray("entityRanges")
            ?.firstOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?.get("key")?.asString
            ?: block.getAsJsonObject("data")?.get("entityKey")?.asString
            ?: block.getAsJsonObject("data")?.get("key")?.asString
        val entity = entityKey?.let { entityMap?.getAsJsonObject(it) } ?: return "<p></p>"
        val type = entity.get("type")?.asString?.lowercase(Locale.ROOT).orEmpty()
        val data = entityDataOf(entity)
        val card = block.cardRef(entityMap)

        return when {
            // 作品卡片 / 用户卡片：交给 MarkdownRenderer 用真实卡片模板绘制
            card != null -> cardTag(card)
            // 图片（type: "images" / "image"）：独立显示，不可点击，不额外换行；
            // imageType（LINK 最小 / BRIEF 缩略图 / NORMAL 小尺寸 / FULLSCREEN 大尺寸）
            // 随标签带出，由 MarkdownRenderer 决定显示宽度
            type.contains("image") -> {
                val url = pickUrl(data)
                if (url != null && isSafeUrl(url)) {
                    "<img src=\"${escapeAttribute(url)}\"${imageTypeAttr(data)}/>"
                } else "<p></p>"
            }
            // 站外内容（B 站等 iframe embed）：可点击文字，跳转浏览器
            type == "iframe" -> {
                val url = pickUrl(data)?.takeIf { isSafeUrl(it) }
                if (url != null) {
                    val label = embedLabel(url)
                    "<p align=\"center\"><a href=\"${escapeAttribute(cleanEmbedUrl(url))}\">$label</a></p>"
                } else "<p></p>"
            }
            // 视频（站内 mp4 直链 / B 站播放器页）：渲染为内置视频卡片，点击应用内播放
            type == "embed" || type.contains("video") -> {
                val url = pickUrl(data)
                if (url != null && isSafeUrl(url)) {
                    val title = data?.get("title")?.takeIf { it.isJsonPrimitive }?.asString
                    "<p align=\"center\">${videoTag(url, title)}</p>"
                } else "<p></p>"
            }
            // 链接实体：独立成段、可点击
            else -> {
                val url = pickUrl(data)
                if (url != null && isSafeUrl(url)) {
                    "<p><a href=\"${escapeAttribute(url)}\">${escape(url)}</a></p>"
                } else "<p></p>"
            }
        }
    }

    /** embed URL 清理：去掉 iframe 尾巴，还原干净页面地址 */
    private fun cleanEmbedUrl(url: String): String {
        if (!url.contains("%22") && !url.contains("iframe")) return url
        val clean = url.substringBefore("%22").substringBefore("&lt;").substringBefore(">")
        return clean.ifBlank { url }
    }

    private fun embedLabel(url: String): String {
        val clean = cleanEmbedUrl(url)
        val host = clean.substringAfter("://").substringBefore("/")
        val isBilibili = host.contains("bilibili") || host.contains("b23.tv")
        return if (isBilibili) "🎬 视频（B站）" else "🔗 外部内容"
    }

    /** 视频卡片标签：MarkdownRenderer 渲染为可点击卡片（mp4 直链原生播放，B 站等外链内嵌 WebView 播放） */
    private fun videoTag(url: String, title: String?): String {
        return "<ccwvideo src=\"${escapeAttribute(url)}\" data-title=\"${escapeAttribute(title.orEmpty())}\"></ccwvideo>"
    }

    /** 图片实体的尺寸类型属性（LINK/BRIEF/NORMAL/FULLSCREEN，缺省时不输出） */
    private fun imageTypeAttr(data: JsonObject?): String {
        val imageType = data?.get("imageType")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        return if (imageType.isEmpty()) "" else " data-image-type=\"${escapeAttribute(imageType)}\""
    }

    private fun paragraph(body: String, align: String?): String {
        val textAlign = align?.lowercase(Locale.ROOT)
        return when (textAlign) {
            "left" -> "<p align=\"left\">$body</p>"
            "right" -> "<p align=\"right\">$body</p>"
            "center" -> "<p align=\"center\">$body</p>"
            "justify" -> "<p align=\"justify\">$body</p>"
            else -> "<p>$body</p>"
        }
    }

    private fun pickUrl(data: JsonObject?): String? = data?.let {
        it.get("url")?.asString?.takeIf { url -> url.isNotBlank() }
            ?: it.get("src")?.asString?.takeIf { url -> url.isNotBlank() }
            ?: it.get("href")?.asString?.takeIf { url -> url.isNotBlank() }
    }

    private fun isSafeUrl(url: String?): Boolean =
        url != null && (url.startsWith("https://") || url.startsWith("http://"))

    private fun escape(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    private fun escapeAttribute(value: String): String = escape(value).replace("'", "&#39;")
}

/** 小型工具：为数组索引安全地取或建 MutableList */
private fun <T> Array<MutableList<T>?>.getOrPut(index: Int, create: () -> MutableList<T>): MutableList<T> {
    val current = this[index]
    if (current != null) return current
    val created = create()
    this[index] = created
    return created
}