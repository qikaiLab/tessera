package com.tessera.mobile.data

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Handles desktop Tiptap/ProseMirror JSON documents safely on Android:
 * - Parses any Tiptap JSON into rich read-only preview blocks (headings, lists, tasks, quotes,
 *   code blocks, tables, links, inline marks) without recursive stack overflow.
 * - Detects whether a document is empty or pure plain paragraphs (directly editable as plain text).
 * - Appends new plain-text paragraphs directly to `doc.content` for rich desktop documents so
 *   desktop formatting, tables, marks, horizontal rules, empty task lists, and local file links
 *   are 100% preserved untouched.
 */
object TiptapDocument {

    data class InlineRun(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val underline: Boolean = false,
        val strike: Boolean = false,
        val code: Boolean = false,
        val linkHref: String? = null
    )

    sealed class PreviewBlock {
        data class Heading(val level: Int, val runs: List<InlineRun>) : PreviewBlock()
        data class Paragraph(val runs: List<InlineRun>) : PreviewBlock()
        data class BulletItem(val depth: Int, val runs: List<InlineRun>) : PreviewBlock()
        data class OrderedItem(val depth: Int, val index: Int, val runs: List<InlineRun>) : PreviewBlock()
        data class TaskItem(val depth: Int, val checked: Boolean, val runs: List<InlineRun>) : PreviewBlock()
        data class Blockquote(val runs: List<InlineRun>) : PreviewBlock()
        data class CodeBlock(val code: String) : PreviewBlock()
        data object HorizontalRule : PreviewBlock()
        data class Table(val rows: List<List<String>>, val hasHeaderRow: Boolean) : PreviewBlock()
    }

    fun emptyDoc(): JsonObject = JsonObject(
        mapOf(
            "type" to JsonPrimitive("doc"),
            "content" to JsonArray(listOf(paragraphNode("")))
        )
    )

    fun paragraphNode(line: String): JsonObject {
        val content = if (line.isEmpty()) {
            JsonArray(emptyList())
        } else {
            JsonArray(
                listOf(
                    JsonObject(
                        mapOf(
                            "type" to JsonPrimitive("text"),
                            "text" to JsonPrimitive(line)
                        )
                    )
                )
            )
        }
        return JsonObject(
            mapOf(
                "type" to JsonPrimitive("paragraph"),
                "content" to content
            )
        )
    }

    fun plainTextToDoc(text: String): JsonObject {
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        return JsonObject(
            mapOf(
                "type" to JsonPrimitive("doc"),
                "content" to JsonArray(lines.map { paragraphNode(it) })
            )
        )
    }

    fun plainTextToSerializedDoc(text: String): String {
        if (text.trim().isEmpty()) return ""
        return TesseraJson.encodeToString(JsonObject.serializer(), plainTextToDoc(text))
    }

    fun parseToDoc(raw: String?): JsonObject {
        if (raw.isNullOrBlank()) return emptyDoc()
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            runCatching {
                val parsed = TesseraJson.parseToJsonElement(trimmed)
                if (parsed is JsonObject && parsed["type"]?.jsonPrimitive?.contentOrNull == "doc") {
                    return parsed
                }
            }
        }
        return plainTextToDoc(raw)
    }

    /**
     * True only when a document has no text AND no non-paragraph rich blocks (such as empty
     * tables, horizontal rules, or unchecked empty task items).
     */
    fun isDocEmpty(doc: JsonObject?): Boolean {
        if (doc == null) return true
        if (!isPlainParagraphDoc(doc)) return false
        return extractPlainText(doc).trim().isEmpty()
    }

    fun isEntryValueEmpty(value: String?): Boolean {
        if (value.isNullOrBlank()) return true
        val trimmed = value.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            runCatching {
                val parsed = TesseraJson.parseToJsonElement(trimmed)
                if (parsed is JsonObject && parsed["type"]?.jsonPrimitive?.contentOrNull == "doc") {
                    return isDocEmpty(parsed)
                }
            }
        }
        return false
    }

    /**
     * Returns true ONLY when the document contains exclusively plain paragraphs with unformatted
     * text nodes (or is empty) and no extra doc/node attributes.
     */
    fun isPlainParagraphDoc(doc: JsonObject?): Boolean {
        if (doc == null) return true
        if (doc.keys.any { it != "type" && it != "content" }) return false
        val content = doc["content"] as? JsonArray ?: return true
        for (child in content) {
            val obj = child as? JsonObject ?: return false
            if (obj.keys.any { it != "type" && it != "content" && it != "attrs" }) return false
            val type = obj["type"]?.jsonPrimitive?.contentOrNull ?: return false
            if (type != "paragraph") return false
            val attrs = obj["attrs"] as? JsonObject
            if (attrs != null && attrs.isNotEmpty()) return false
            val inline = obj["content"] as? JsonArray ?: continue
            for (node in inline) {
                val nodeObj = node as? JsonObject ?: return false
                if (nodeObj.keys.any { it != "type" && it != "text" && it != "marks" }) return false
                val nodeType = nodeObj["type"]?.jsonPrimitive?.contentOrNull ?: return false
                if (nodeType != "text") return false
                val marks = nodeObj["marks"] as? JsonArray
                if (marks != null && marks.isNotEmpty()) return false
            }
        }
        return true
    }

    fun isPlainParagraphValue(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return true
        return isPlainParagraphDoc(parseToDoc(raw))
    }

    fun plainParagraphDocToText(doc: JsonObject): String {
        val content = doc["content"] as? JsonArray ?: return ""
        return content.mapNotNull { child ->
            val obj = child as? JsonObject ?: return@mapNotNull null
            val inline = obj["content"] as? JsonArray ?: return@mapNotNull ""
            inline.joinToString("") { node ->
                (node as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull ?: ""
            }
        }.joinToString("\n")
    }

    /**
     * Losslessly appends one or more plain-text paragraphs to the end of an existing Tiptap JSON
     * document without touching or altering any existing nodes (including textless rich nodes
     * like horizontal rules, empty tables, or empty task lists).
     */
    fun appendPlainText(existingDoc: JsonObject, appendText: String): JsonObject {
        val cleaned = appendText.replace("\r\n", "\n").replace('\r', '\n').trimEnd('\n')
        if (cleaned.isBlank()) return existingDoc

        val existingNodes = (existingDoc["content"] as? JsonArray)?.toList().orEmpty()
        val baseNodes = if (isPlainParagraphDoc(existingDoc) && isDocEmpty(existingDoc)) {
            emptyList()
        } else {
            existingNodes
        }
        val newParagraphs = cleaned.split('\n').map { paragraphNode(it) }

        val updatedMap = existingDoc.toMutableMap()
        updatedMap["type"] = JsonPrimitive("doc")
        updatedMap["content"] = JsonArray(baseNodes + newParagraphs)
        return JsonObject(updatedMap)
    }

    fun appendPlainTextToValue(existingRaw: String?, appendText: String): String {
        val base = parseToDoc(existingRaw)
        val merged = appendPlainText(base, appendText)
        return TesseraJson.encodeToString(JsonObject.serializer(), merged)
    }

    fun extractPlainText(doc: JsonElement?): String {
        if (doc == null) return ""
        val sb = StringBuilder()
        val stack = ArrayDeque<Pair<JsonObject, Boolean>>()
        if (doc is JsonObject) stack.addLast(doc to false)

        while (stack.isNotEmpty()) {
            val (node, exiting) = stack.removeLast()
            val type = node["type"]?.jsonPrimitive?.contentOrNull
            if (exiting) {
                if (type == "tableCell" || type == "tableHeader") sb.append(' ')
                else if (type in BLOCK_BREAK_TYPES) sb.append('\n')
                continue
            }
            if (type == "text") {
                sb.append(node["text"]?.jsonPrimitive?.contentOrNull.orEmpty())
            } else if (type == "hardBreak") {
                sb.append('\n')
            }
            val children = node["content"] as? JsonArray
            if (children != null && children.isNotEmpty()) {
                stack.addLast(node to true)
                for (i in children.size - 1 downTo 0) {
                    val child = children[i] as? JsonObject ?: continue
                    stack.addLast(child to false)
                }
            }
        }
        return sb.toString().replace(Regex("\n{2,}"), "\n").trim()
    }

    fun extractPlainTextFromValue(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val trimmed = raw.trim()
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            runCatching {
                val parsed = TesseraJson.parseToJsonElement(trimmed)
                if (parsed is JsonObject && parsed["type"]?.jsonPrimitive?.contentOrNull == "doc") {
                    return extractPlainText(parsed)
                }
            }
        }
        return raw
    }

    fun toPreviewBlocks(doc: JsonObject): List<PreviewBlock> {
        val blocks = mutableListOf<PreviewBlock>()
        val content = doc["content"] as? JsonArray ?: return blocks
        for (child in content) {
            val node = child as? JsonObject ?: continue
            collectBlock(node, depth = 0, out = blocks)
        }
        return blocks
    }

    private fun collectBlock(node: JsonObject, depth: Int, out: MutableList<PreviewBlock>) {
        if (depth > 16) return
        val type = node["type"]?.jsonPrimitive?.contentOrNull ?: return
        val children = node["content"] as? JsonArray

        when (type) {
            "heading" -> {
                val level = (node["attrs"] as? JsonObject)?.get("level")?.jsonPrimitive?.intOrNull ?: 2
                out.add(PreviewBlock.Heading(level.coerceIn(1, 6), collectInlineRuns(children)))
            }
            "paragraph" -> {
                out.add(PreviewBlock.Paragraph(collectInlineRuns(children)))
            }
            "bulletList" -> {
                children?.forEach { itemEl ->
                    val item = itemEl as? JsonObject ?: return@forEach
                    collectListItem(item, depth, kind = "bullet", index = 0, out = out)
                }
            }
            "orderedList" -> {
                val start = (node["attrs"] as? JsonObject)?.get("start")?.jsonPrimitive?.intOrNull ?: 1
                children?.forEachIndexed { idx, itemEl ->
                    val item = itemEl as? JsonObject ?: return@forEachIndexed
                    collectListItem(item, depth, kind = "ordered", index = start + idx, out = out)
                }
            }
            "taskList" -> {
                children?.forEach { itemEl ->
                    val item = itemEl as? JsonObject ?: return@forEach
                    val checked = (item["attrs"] as? JsonObject)?.get("checked")?.jsonPrimitive?.booleanOrNull ?: false
                    collectListItem(item, depth, kind = "task", index = if (checked) 1 else 0, out = out)
                }
            }
            "blockquote" -> {
                val runs = mutableListOf<InlineRun>()
                children?.forEachIndexed { idx, childEl ->
                    val childObj = childEl as? JsonObject ?: return@forEachIndexed
                    val childType = childObj["type"]?.jsonPrimitive?.contentOrNull
                    if (childType == "paragraph" || childType == "heading") {
                        if (runs.isNotEmpty()) runs.add(InlineRun("\n"))
                        runs.addAll(collectInlineRuns(childObj["content"] as? JsonArray))
                    } else {
                        val fallbackText = extractPlainText(childObj)
                        if (fallbackText.isNotBlank()) {
                            if (runs.isNotEmpty()) runs.add(InlineRun("\n"))
                            runs.add(InlineRun(fallbackText))
                        }
                    }
                }
                if (runs.isNotEmpty()) out.add(PreviewBlock.Blockquote(runs))
            }
            "codeBlock" -> {
                val code = children?.joinToString("") { el ->
                    (el as? JsonObject)?.get("text")?.jsonPrimitive?.contentOrNull.orEmpty()
                }.orEmpty()
                out.add(PreviewBlock.CodeBlock(code))
            }
            "horizontalRule" -> {
                out.add(PreviewBlock.HorizontalRule)
            }
            "table" -> {
                val rows = mutableListOf<List<String>>()
                var hasHeader = false
                children?.forEachIndexed { rowIdx, rowEl ->
                    val rowObj = rowEl as? JsonObject ?: return@forEachIndexed
                    val cells = (rowObj["content"] as? JsonArray)?.mapNotNull { cellEl ->
                        val cellObj = cellEl as? JsonObject ?: return@mapNotNull null
                        if (rowIdx == 0 && cellObj["type"]?.jsonPrimitive?.contentOrNull == "tableHeader") {
                            hasHeader = true
                        }
                        extractPlainText(cellObj).trim()
                    }.orEmpty()
                    if (cells.isNotEmpty()) rows.add(cells)
                }
                if (rows.isNotEmpty()) out.add(PreviewBlock.Table(rows, hasHeader))
            }
            else -> {
                val text = extractPlainText(node)
                if (text.isNotBlank()) out.add(PreviewBlock.Paragraph(listOf(InlineRun(text))))
            }
        }
    }

    private fun collectListItem(
        item: JsonObject,
        depth: Int,
        kind: String,
        index: Int,
        out: MutableList<PreviewBlock>
    ) {
        val itemChildren = item["content"] as? JsonArray ?: return
        var emittedPrimary = false
        for (childEl in itemChildren) {
            val child = childEl as? JsonObject ?: continue
            val childType = child["type"]?.jsonPrimitive?.contentOrNull
            if (!emittedPrimary && (childType == "paragraph" || childType == "heading")) {
                emitListMarker(kind, depth, index, collectInlineRuns(child["content"] as? JsonArray), out)
                emittedPrimary = true
            } else {
                if (!emittedPrimary) {
                    emitListMarker(kind, depth, index, emptyList(), out)
                    emittedPrimary = true
                }
                collectBlock(child, depth + 1, out)
            }
        }
    }

    private fun emitListMarker(
        kind: String,
        depth: Int,
        index: Int,
        runs: List<InlineRun>,
        out: MutableList<PreviewBlock>
    ) {
        when (kind) {
            "bullet" -> out.add(PreviewBlock.BulletItem(depth, runs))
            "ordered" -> out.add(PreviewBlock.OrderedItem(depth, index, runs))
            "task" -> out.add(PreviewBlock.TaskItem(depth, checked = index == 1, runs = runs))
        }
    }

    private fun collectInlineRuns(inlineNodes: JsonArray?): List<InlineRun> {
        if (inlineNodes == null) return emptyList()
        val runs = mutableListOf<InlineRun>()
        for (el in inlineNodes) {
            val obj = el as? JsonObject ?: continue
            val type = obj["type"]?.jsonPrimitive?.contentOrNull
            if (type == "hardBreak") {
                runs.add(InlineRun("\n"))
                continue
            }
            if (type != "text") continue
            val text = obj["text"]?.jsonPrimitive?.contentOrNull ?: continue
            var bold = false
            var italic = false
            var underline = false
            var strike = false
            var code = false
            var linkHref: String? = null
            val marks = obj["marks"] as? JsonArray
            marks?.forEach { markEl ->
                val mark = markEl as? JsonObject ?: return@forEach
                when (mark["type"]?.jsonPrimitive?.contentOrNull) {
                    "bold" -> bold = true
                    "italic" -> italic = true
                    "underline" -> underline = true
                    "strike" -> strike = true
                    "code" -> code = true
                    "link" -> linkHref = (mark["attrs"] as? JsonObject)?.get("href")?.jsonPrimitive?.contentOrNull
                }
            }
            runs.add(InlineRun(text, bold, italic, underline, strike, code, linkHref))
        }
        return runs
    }

    private val BLOCK_BREAK_TYPES = setOf("paragraph", "heading", "codeBlock", "listItem", "taskItem", "tableRow")
}
