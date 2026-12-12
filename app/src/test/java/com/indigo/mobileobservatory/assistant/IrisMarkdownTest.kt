package com.indigo.mobileobservatory.assistant

import org.junit.Assert.*
import org.junit.Test

class IrisMarkdownTest {
    private fun IrisMarkdownBlock.text() = spans.joinToString("") { it.text }

    @Test fun observedChineseRecommendationHidesPairedMarkersEvenWithPaddingBeforeTheClose() {
        for (padding in listOf("", " ")) {
            val blocks = parseIrisMarkdown("按你保存的观测地点和当前时间，**首推昴星团（M45）" + padding +
                "**，现在仰角约 51°。\n\n- **拍摄**：拍照片或视频")
            assertEquals(2, blocks.size)
            assertFalse(blocks.any { "**" in it.text() })
            assertEquals("首推昴星团（M45）" + padding, blocks[0].spans.single { it.bold }.text)
            assertEquals("拍摄", blocks[1].spans.single { it.bold }.text)
            assertEquals(IrisBlockKind.LIST_ITEM, blocks[1].kind)
        }
    }

    @Test fun commonObservingInstructionsRenderAsStructuredBlocks() {
        val parsed = parseIrisMarkdown("## 今晚的目标\n\n- 先找 **M31**\n2. 试拍 *十秒*\n\n> 注意\n> 避开树木\n\n普通段落")
        assertEquals(listOf(IrisBlockKind.HEADING, IrisBlockKind.LIST_ITEM, IrisBlockKind.LIST_ITEM,
            IrisBlockKind.QUOTE, IrisBlockKind.PARAGRAPH), parsed.map { it.kind })
        assertEquals(2, parsed[0].level)
        assertEquals("•", parsed[1].marker)
        assertEquals(IrisMarkdownSpan("M31", bold = true), parsed[1].spans.last())
        assertEquals("2.", parsed[2].marker)
        assertEquals(IrisMarkdownSpan("十秒", italic = true), parsed[2].spans.last())
        assertEquals("注意\n避开树木", parsed[3].text())
    }

    @Test fun emphasisNestsButUnderscoresInNamesAndEscapedPunctuationStayVisible() {
        val result = parseIrisMarkdown("""**先 *试拍***，再看 ___M31___。mount_rate_x \*ok\*""").single()
        assertEquals("先 试拍，再看 M31。mount_rate_x *ok*", result.text())
        assertEquals(listOf("试拍", "M31"), result.spans.filter { it.italic && it.bold }.map { it.text })
        assertEquals("open **missing", parseIrisMarkdown("open **missing").single().text())
    }

    @Test fun codeBlocksAndInlineCodePreserveWhitespaceAndLiteralPunctuation() {
        val result = parseIrisMarkdown("Use ``a ` b``\r\n\r\n```json\r\n  { \"**n**\": 2 }\r\n\r\n```")
        assertEquals(IrisMarkdownSpan("a ` b", code = true), result.first().spans.last())
        assertEquals(IrisBlockKind.CODE, result.last().kind)
        assertEquals("  { \"**n**\": 2 }\n", result.last().text())
        assertEquals("~~~kotlin\n**raw**", parseIrisMarkdown("~~~kotlin\n**raw**").single().text())
    }

    @Test fun linksAreInertTextMetadataAndImagesUnsafeUrlsAndHtmlRemainLiteral() {
        val valid = "https://example.com/catalog/(M31)"
        val unsafe = "[x](javascript:alert(1)) ![preview](https://example.com/p) <b>text</b>"
        val result = parseIrisMarkdown("[目标]($valid) $unsafe").single()
        assertEquals("目标 $unsafe", result.text())
        assertEquals(listOf(IrisMarkdownSpan("目标", url = valid)), result.spans.filter { it.url != null })
        assertNull(parseIrisMarkdown("[key](https://someone@example.com/)").single().spans.single().url)
    }

    @Test fun chineseTargetsTableCanTouchBothSurroundingParagraphs() {
        val message = """
            现在是 20:51，适合手动推镜去找：
            | 目标 | 类型 | 亮度 | 当前高度 |
            |---|---|---|---|
            | **M 45 昴星团** | 疏散星团 | 1.2 等 | 70° |
            | 五车二 Capella | 恒星 | 0.08 等 | 53° |
            | 参宿七 Rigel | 恒星 | 0.18 等 | 33° |
            昴星团最高。
        """.trimIndent()
        val blocks = parseIrisMarkdown(message)
        assertEquals(listOf(IrisBlockKind.PARAGRAPH, IrisBlockKind.TABLE, IrisBlockKind.PARAGRAPH), blocks.map { it.kind })
        val rows = requireNotNull(blocks[1].table).rows
        assertEquals(4, rows.size)
        assertEquals(IrisMarkdownSpan("M 45 昴星团", bold = true), rows[1][0].spans.single())
        assertEquals("0.08 等", rows[2][2].spans.single().text)
        assertEquals("33°", rows[3][3].spans.single().text)
        assertEquals("昴星团最高。", blocks.last().text())
        val spoken = irisSpokenText(message)
        assertTrue("当前高度 70°" in spoken && "参宿七 Rigel" in spoken)
        assertTrue('|' !in spoken && '*' !in spoken)
    }

    @Test fun alignmentOptionalOuterPipesEscapedPipesAndCodeSpansStayInTheirOwnColumn() {
        val parsed = parseIrisMarkdown("Name | Band | Number\r\n:---|:---:|---:\r\nA\\|B | `Ha|O` | 3\r\n|Capella||\r\nNext.")
        val table = requireNotNull(parsed.first().table)
        assertEquals(listOf(IrisColumnAlignment.START, IrisColumnAlignment.CENTER, IrisColumnAlignment.END), table.alignments)
        assertEquals("A|B", table.rows[1][0].spans.single().text)
        assertEquals(IrisMarkdownSpan("Ha|O", code = true), table.rows[1][1].spans.single())
        assertTrue(table.rows.last()[2].spans.isEmpty())
        assertEquals("Next.", parsed.last().text())
    }

    @Test fun pipesInOrdinaryProseAndFencesAreNotTablesAndExtraFieldsAreNeverDropped() {
        val text = "a | b\n---|---|---\nM31 | M42"
        assertEquals(text, parseIrisMarkdown(text).single().text())
        assertEquals(IrisBlockKind.CODE, parseIrisMarkdown("~~~\n|A|B|\n|---|---|\n~~~").single().kind)
        val extra = parseIrisMarkdown("a|b\n---|---\n1|2|keep")
        assertEquals("1|2|keep", extra.last().text())
        val many = parseIrisMarkdown("a|b\n---|---\n" + (1..300).joinToString("\n") { "$it|$it" })
        assertTrue(requireNotNull(many.first().table).rows.size <= 128)
        assertTrue("300|300" in many.last().text())
    }

    @Test fun pathologicalResponsesHaveBoundedLayoutAndKeepTheRemainingSource() {
        val lines = (1..170).map { "- a$it" }
        val blocks = parseIrisMarkdown(lines.joinToString("\n"))
        assertEquals(161, blocks.size)
        assertEquals(lines.drop(160).joinToString("\n"), blocks.last().text())
        val invalid = "[".repeat(12_000)
        assertEquals(invalid, parseIrisMarkdown(invalid).single().text())
        val legacy = "x".repeat(16_385)
        assertEquals(legacy, parseIrisMarkdown(legacy).single().text())
    }
}
