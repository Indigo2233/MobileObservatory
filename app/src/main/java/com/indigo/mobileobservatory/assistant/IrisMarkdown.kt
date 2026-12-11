package com.indigo.mobileobservatory.assistant

import java.net.URI

internal enum class IrisBlockKind { PARAGRAPH, HEADING, CODE, LIST_ITEM, QUOTE }

internal data class IrisMarkdownSpan(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val code: Boolean = false,
    val url: String? = null
)

internal data class IrisMarkdownBlock(
    val kind: IrisBlockKind,
    val spans: List<IrisMarkdownSpan>,
    val level: Int = 0,
    val marker: String = ""
)

private val heading = Regex("""^ {0,3}(#{1,6})[ \t]+(.+)$""")
private val bullet = Regex("""^ {0,3}([-*+]|[0-9]{1,9}[.)])[ \t]+(.+)$""")
private val quote = Regex("""^ {0,3}> ?(.*)$""")
private val fence = Regex("""^ {0,3}(`{3,}|~{3,})(.*)$""")
private val escapeChars = """\`*_{}[]()#+-.!>~|"""
private fun plain(text: String) = IrisMarkdownBlock(IrisBlockKind.PARAGRAPH, listOf(IrisMarkdownSpan(text)))

/** The assistant accepts untrusted text. This parser produces styled text only, without an HTML or network layer. */
internal fun parseIrisMarkdown(text: String): List<IrisMarkdownBlock> {
    if (text.isEmpty()) return emptyList()
    // Replies are currently limited to 12,000 characters. Preserve unusually large pasted or legacy content.
    if (text.length > 16_384) return listOf(plain(text))
    val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = mutableListOf<IrisMarkdownBlock>()
    var index = 0
    while (index < lines.size) {
        val line = lines[index]
        if (line.isBlank()) { index++; continue }
        if (blocks.size >= 160) {
            blocks += plain(lines.subList(index, lines.size).joinToString("\n"))
            break
        }
        val opening = fence.matchEntire(line)
        if (opening != null) {
            val run = opening.groupValues[1]
            var end = index + 1
            while (end < lines.size) {
                val closing = fence.matchEntire(lines[end])
                if (closing != null && closing.groupValues[1][0] == run[0] &&
                    closing.groupValues[1].length >= run.length && closing.groupValues[2].isBlank()) break
                end++
            }
            if (end == lines.size) {
                blocks += plain(lines.subList(index, end).joinToString("\n"))
                break
            }
            val raw = lines.subList(index + 1, end).joinToString("\n")
            blocks += IrisMarkdownBlock(IrisBlockKind.CODE, listOf(IrisMarkdownSpan(raw, code = true)))
            index = end + 1
            continue
        }
        val h = heading.matchEntire(line)
        val li = bullet.matchEntire(line)
        val citation = quote.matchEntire(line)
        index++
        when {
            h != null -> blocks += IrisMarkdownBlock(IrisBlockKind.HEADING, inlineSpans(h.groupValues[2]), h.groupValues[1].length)
            li != null -> {
                val prefix = li.groupValues[1]
                blocks += IrisMarkdownBlock(IrisBlockKind.LIST_ITEM, inlineSpans(li.groupValues[2]),
                    marker = if (prefix.first().isDigit()) prefix else "•")
            }
            citation != null -> {
                val content = StringBuilder(citation.groupValues[1])
                while (index < lines.size) {
                    val more = quote.matchEntire(lines[index]) ?: break
                    content.append('\n').append(more.groupValues[1])
                    index++
                }
                blocks += IrisMarkdownBlock(IrisBlockKind.QUOTE, inlineSpans(content.toString()))
            }
            else -> {
                val start = index - 1
                while (index < lines.size && lines[index].isNotBlank() && !heading.matches(lines[index]) &&
                    !bullet.matches(lines[index]) && !quote.matches(lines[index]) && !fence.matches(lines[index])) index++
                blocks += IrisMarkdownBlock(IrisBlockKind.PARAGRAPH, inlineSpans(lines.subList(start, index).joinToString("\n")))
            }
        }
    }
    return blocks
}

private data class OpenStyle(val marker: String, val part: Int)

private fun inlineSpans(text: String): List<IrisMarkdownSpan> {
    val parts = mutableListOf<IrisMarkdownSpan>()
    val pending = mutableListOf<OpenStyle>()
    val literal = StringBuilder()
    val nextBacktick = matchingBackticks(text)
    var endLabel = -1
    var endUrl = -1
    fun flush() {
        if (literal.isNotEmpty()) {
            parts += IrisMarkdownSpan(literal.toString())
            literal.setLength(0)
        }
    }
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c == '\\' && i + 1 < text.length && text[i + 1] in escapeChars) {
            literal.append(text[i + 1])
            i += 2
            continue
        }
        if (c == '`') {
            var end = i + 1
            while (end < text.length && text[end] == c) end++
            val close = nextBacktick[i]
            if (close != null) {
                flush()
                parts += IrisMarkdownSpan(text.substring(end, close), code = true)
                i = close + (end - i)
            } else {
                literal.append(text, i, end)
                i = end
            }
            continue
        }
        if (c == '[') {
            if (endLabel < i) {
                endLabel = text.indexOf(']', i + 1).let { if (it < 0) text.length else it }
                endUrl = if (text.getOrNull(endLabel + 1) == '(') linkEnd(text, endLabel + 2) else -1
            }
            if (endUrl >= 0 && endLabel > i + 1) {
                val address = text.substring(endLabel + 2, endUrl)
                val label = text.substring(i + 1, endLabel)
                if (safeHttpUrl(address) && !label.contains('[') && text.getOrNull(i - 1) != '!') {
                    flush()
                    parts += IrisMarkdownSpan(label, url = address)
                } else literal.append(text, i, endUrl + 1)
                i = endUrl + 1
                continue
            }
        }
        if (c == '*' || c == '_') {
            var end = i + 1
            while (end < text.length && text[end] == c) end++
            val run = text.substring(i, end)
            val prev = text.getOrNull(i - 1)
            val next = text.getOrNull(end)
            val embeddedUnderscore = c == '_' && prev?.isLetterOrDigit() == true && next?.isLetterOrDigit() == true
            // Some providers leave a space inside a bold heading just before its closing punctuation.
            val spacedClose = run == "**" && pending.lastOrNull()?.marker == run &&
                (prev == ' ' || prev == '　') && (next == null || !next.isLetterOrDigit())
            var used = 0
            if (!embeddedUnderscore && run.length <= 3 && prev != null && (!prev.isWhitespace() || spacedClose)) {
                while (pending.isNotEmpty()) {
                    val open = pending.last()
                    if (open.marker[0] != c || open.marker.length > run.length - used) break
                    flush()
                    pending.removeAt(pending.lastIndex)
                    parts[open.part] = IrisMarkdownSpan("")
                    for (p in open.part + 1..parts.lastIndex) {
                        val part = parts[p]
                        parts[p] = part.copy(bold = part.bold || open.marker.length >= 2,
                            italic = part.italic || open.marker.length % 2 == 1)
                    }
                    used += open.marker.length
                }
            }
            if (used < run.length) {
                val rest = run.substring(used)
                if (!embeddedUnderscore && run.length <= 3 && next != null && !next.isWhitespace() && pending.size < 8) {
                    flush()
                    pending += OpenStyle(rest, parts.size)
                    parts += IrisMarkdownSpan(rest)
                } else literal.append(rest)
            }
            i = end
            continue
        }
        literal.append(c)
        i++
    }
    flush()
    return parts.filter { it.text.isNotEmpty() }
}

/** A code delimiter closes only at the next run of exactly the same width. Index once, including unmatched runs. */
private fun matchingBackticks(text: String): Map<Int, Int> {
    if ('`' !in text) return emptyMap()
    val previous = mutableMapOf<Int, Int>()
    val matches = mutableMapOf<Int, Int>()
    var i = text.indexOf('`')
    while (i >= 0) {
        var end = i + 1
        while (end < text.length && text[end] == '`') end++
        previous.put(end - i, i)?.let { start -> matches[start] = i }
        i = text.indexOf('`', end)
    }
    return matches
}

private fun linkEnd(text: String, start: Int): Int {
    var level = 0
    for (i in start until minOf(text.length, start + 2049)) {
        when (text[i]) {
            '(' -> level++
            ')' -> if (level-- == 0) return i
            '\n', '\t', ' ' -> return -1
        }
    }
    return -1
}

private fun safeHttpUrl(address: String): Boolean {
    val uri = runCatching { URI(address) }.getOrNull() ?: return false
    return (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) &&
        !uri.host.isNullOrBlank() && uri.rawUserInfo == null
}
