package com.tessera.mobile

import com.tessera.mobile.data.TiptapDocument
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TiptapDocumentTest {

    @Test
    fun detectsPlainParagraphDocAndConvertsRoundTrip() {
        val doc = TiptapDocument.plainTextToDoc("第一行\n第二行")
        assertTrue(TiptapDocument.isPlainParagraphDoc(doc))
        assertEquals("第一行\n第二行", TiptapDocument.plainParagraphDocToText(doc))
        assertFalse(TiptapDocument.isDocEmpty(doc))
    }

    @Test
    fun protectsDesktopRichDocAndAppendsParagraphsLosslessly() {
        val desktopJson = """
            {
              "type": "doc",
              "content": [
                {
                  "type": "heading",
                  "attrs": { "level": 2 },
                  "content": [{ "type": "text", "text": "本周总结" }]
                },
                {
                  "type": "table",
                  "content": [
                    {
                      "type": "tableRow",
                      "content": [
                        { "type": "tableHeader", "content": [{ "type": "paragraph", "content": [{ "type": "text", "text": "项目" }] }] },
                        { "type": "tableHeader", "content": [{ "type": "paragraph", "content": [{ "type": "text", "text": "结果" }] }] }
                      ]
                    }
                  ]
                },
                {
                  "type": "paragraph",
                  "content": [
                    { "type": "text", "text": "重要", "marks": [{ "type": "bold" }] },
                    { "type": "text", "text": "附件", "marks": [{ "type": "link", "attrs": { "href": "file:///C:/notes/a.png" } }] }
                  ]
                }
              ]
            }
        """.trimIndent()

        val parsed = TiptapDocument.parseToDoc(desktopJson)
        // Rich doc MUST NOT be treated as plain-text editable.
        assertFalse(TiptapDocument.isPlainParagraphDoc(parsed))

        // Preview blocks should parse heading, table, and formatted paragraph cleanly.
        val blocks = TiptapDocument.toPreviewBlocks(parsed)
        assertEquals(3, blocks.size)
        assertTrue(blocks[0] is TiptapDocument.PreviewBlock.Heading)
        assertTrue(blocks[1] is TiptapDocument.PreviewBlock.Table)

        // Lossless append MUST keep the first 3 desktop nodes 100% identical and append 2 paragraphs.
        val appended = TiptapDocument.appendPlainText(parsed, "手机补充第一行\n手机补充第二行")
        val content = appended["content"]!!.jsonArray
        assertEquals(5, content.size)
        assertEquals(parsed["content"]!!.jsonArray[0], content[0])
        assertEquals(parsed["content"]!!.jsonArray[1], content[1])
        assertEquals(parsed["content"]!!.jsonArray[2], content[2])
        assertEquals("手机补充第一行", content[3].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("手机补充第二行", content[4].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }

    @Test
    fun preservesTextlessRichBlocksSuchAsHorizontalRuleOnAppend() {
        val textlessRich = """{"type":"doc","content":[{"type":"horizontalRule"}]}"""
        val parsed = TiptapDocument.parseToDoc(textlessRich)
        assertFalse(TiptapDocument.isPlainParagraphDoc(parsed))
        assertFalse(TiptapDocument.isDocEmpty(parsed))

        val appended = TiptapDocument.appendPlainText(parsed, "分割线之后的内容")
        val content = appended["content"]!!.jsonArray
        assertEquals(2, content.size)
        assertEquals("horizontalRule", content[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("分割线之后的内容", content[1].jsonObject["content"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content)
    }
}
