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
