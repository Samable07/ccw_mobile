package com.samable.ccw_mobile.ui.article

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import java.io.StringReader

/**
 * 解析 learn.ccw.site/article/{oid} 直出的 Next.js HTML。
 *
 * 正文数据储存在最后一个 <script> 标签内：
 * `self.__next_f.push([1,"1b:[\"$\",\"$L1d\",null,{\"article\":{...}}]..."])`
 * 载荷第二项是 JSON 编码的字符串；解出后是「十六进制长度前缀 + RSC flight 数组」，
 * 数组的某个元素对象里带有 article 字段。
 */
object ArticlePageParser {

    private const val PUSH_MARK = "self.__next_f.push("
    private const val MAX_DEPTH = 8

    /** 从最后一个 script 开始向前扫描，返回第一个含 article 的对象；找不到返回 null。 */
    fun extractArticle(html: String): JsonObject? {
        val scripts = extractScriptContents(html)
        for (script in scripts.asReversed()) {
            extractArticleFromScript(script)?.let { return it }
        }
        // Next.js 会把 RSC flight 载荷切成很多小块分别 push，article 对象经常跨块，
        // 单块解析全部失败时把所有载荷按顺序拼起来，按 flight 流格式（hex长度:JSON 段）解码
        decodeFlightStream(collectAllPayloads(scripts))?.let { segments ->
            for (element in segments) {
                findArticleDeep(element, 0)?.let { return it }
            }
        }
        return null
    }

    /** 按文档顺序收集所有 push 载荷字符串（第二项为原始字符串的才计入） */
    private fun collectAllPayloads(scripts: List<String>): String {
        val sb = StringBuilder()
        for (script in scripts) {
            var idx = script.lastIndexOf(PUSH_MARK)
            while (idx >= 0) {
                val value = try {
                    JsonParser.parseReader(
                        JsonReader(StringReader(script.substring(idx + PUSH_MARK.length)))
                            .apply { isLenient = true }
                    )
                } catch (_: Exception) {
                    null
                }
                val array = value?.takeIf { it.isJsonArray }?.asJsonArray
                if (array != null && array.size() > 1 && array[1].isJsonPrimitive) {
                    sb.append(array[1].asString)
                }
                idx = script.lastIndexOf(PUSH_MARK, idx - 1)
            }
        }
        return sb.toString()
    }

    /**
     * 解码 RSC flight 流：`1b:["$","$L1d",...]` 反复拼接，每段格式为「hex 长度:JSON 文本」。
     * 逐段取固定长度切分并解析，返回全部 JSON 段；格式不符时返回 null。
     */
    private fun decodeFlightStream(text: String): JsonArray? {
        val result = JsonArray()
        var p = 0
        while (p < text.length) {
            val colon = text.indexOf(':', p)
            if (colon < 0) return null
            val lenStr = text.substring(p, colon)
            if (lenStr.isEmpty() || lenStr.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
            val len = lenStr.toIntOrNull(16) ?: return null
            if (len <= 0 || colon + 1 + len > text.length) return null
            val segment = text.substring(colon + 1, colon + 1 + len)
            try {
                result.add(JsonParser.parseString(segment))
            } catch (_: Exception) {
                return null
            }
            p = colon + 1 + len
        }
        return if (result.size() > 0) result else null
    }

    private fun extractScriptContents(html: String): List<String> {
        val result = mutableListOf<String>()
        val regex = Regex("<script[^>]*>([\\s\\S]*?)</script>", RegexOption.IGNORE_CASE)
        for (match in regex.findAll(html)) {
            match.groupValues.getOrNull(1)?.let { result.add(it) }
        }
        return result
    }

    /** 一个 script 里可能有多次 push，从最后一个 push 往前找。 */
    private fun extractArticleFromScript(script: String): JsonObject? {
        var idx = script.lastIndexOf(PUSH_MARK)
        while (idx >= 0) {
            val value = try {
                JsonParser.parseReader(
                    JsonReader(StringReader(script.substring(idx + PUSH_MARK.length)))
                        .apply { isLenient = true }
                )
            } catch (_: Exception) {
                null
            }
            value?.takeIf { it.isJsonArray }?.asJsonArray?.let { array ->
                // 第二项是 JSON 编码的字符串载荷（如 "1b:[\"$\",...]"）
                if (array.size() > 1) {
                    val encodedElement = array[1]
                    if (encodedElement.isJsonPrimitive) {
                        val encoded = encodedElement.asString
                        if (encoded != null) {
                            decodePayload(encoded)?.let { return it }
                        }
                    }
                }
            }
            idx = script.lastIndexOf(PUSH_MARK, idx - 1)
        }
        return null
    }

    private fun decodePayload(encoded: String): JsonObject? {
        // 解码后形如 "1b:[\"$\",\"$L1d\",null,{...}]"，跳过长度前缀取首个 '['
        val bracket = encoded.indexOf('[')
        if (bracket < 0) return null
        val payload = try {
            JsonParser.parseString(encoded.substring(bracket)).asJsonArray
        } catch (_: Exception) {
            return null
        }
        return findArticleIn(payload, 0)
    }

    private fun findArticleIn(array: JsonArray, depth: Int): JsonObject? {
        if (depth > MAX_DEPTH) return null
        for (element in array) {
            findArticleDeep(element, depth)?.let { return it }
        }
        return null
    }

    private fun findArticleDeep(element: JsonElement, depth: Int): JsonObject? {
        if (depth > MAX_DEPTH) return null
        return when {
            element.isJsonObject -> {
                val obj = element.asJsonObject
                obj.get("article")
                    ?.takeIf { it.isJsonObject }
                    ?.asJsonObject
                    ?: findArticleInObject(obj, depth + 1)
            }
            element.isJsonArray -> findArticleIn(element.asJsonArray, depth + 1)
            else -> null
        }
    }

    private fun findArticleInObject(obj: JsonObject, depth: Int): JsonObject? {
        if (depth > MAX_DEPTH) return null
        for ((_, value) in obj.entrySet()) {
            findArticleDeep(value, depth)?.let { return it }
        }
        return null
    }
}