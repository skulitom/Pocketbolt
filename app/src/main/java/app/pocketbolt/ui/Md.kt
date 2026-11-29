package app.pocketbolt.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import app.pocketbolt.runs.Target

/** The subset of Markdown that agents write. Tolerates an unfinished document, since it is re-parsed as text streams in. */
object Md {
    sealed interface Block {
        data class Para(val text: String) : Block
        data class Head(val level: Int, val text: String) : Block

        /** [index] counts code blocks in the document: with the item's key it identifies a Run button. */
        data class Code(val lang: String, val code: String, val closed: Boolean, val index: Int) : Block
        data class Item(val depth: Int, val marker: String, val text: String) : Block
        data class Quote(val text: String) : Block
        data class Table(val rows: List<List<String>>) : Block
        data object Rule : Block
    }

    private val fence = Regex("^(\\s*)(`{3,}|~{3,})\\s*([^`]*)$")
    private val bullet = Regex("^(\\s*)([-*+]|\\d{1,3}[.)])\\s+(.*)$")
    private val rule = Regex("^\\s*([-*_])(\\s*\\1){2,}\\s*$")
    private val tableSep = Regex("^\\s*\\|?\\s*:?-{2,}:?\\s*(\\|\\s*:?-{2,}:?\\s*)*\\|?\\s*$")

    fun parse(src: String): List<Block> {
        val out = mutableListOf<Block>()
        val lines = src.split('\n')
        val para = StringBuilder()
        var codes = 0

        fun flush() {
            if (para.isNotBlank()) out += Block.Para(para.toString().trim())
            para.setLength(0)
        }

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            val f = fence.find(line)
            if (f != null) {
                flush()
                val indent = f.groupValues[1].length
                val mark = f.groupValues[2]
                val body = mutableListOf<String>()
                var closed = false
                i++
                while (i < lines.size) {
                    val t = lines[i].trim()
                    if (t.length >= mark.length && t.all { it == mark[0] }) {
                        closed = true
                        break
                    }
                    // Fences inside list items are indented along with their content.
                    body += lines[i].let { l -> l.drop(l.takeWhile { it == ' ' }.length.coerceAtMost(indent)) }
                    i++
                }
                out += Block.Code(f.groupValues[3].trim().substringBefore(' ').lowercase(), body.joinToString("\n").trimEnd(), closed, codes++)
                i++
                continue
            }
            val b = bullet.find(line)
            when {
                line.isBlank() -> flush()
                line.startsWith("#") && line.trimStart('#').startsWith(" ") && line.takeWhile { it == '#' }.length <= 6 -> {
                    flush()
                    out += Block.Head(line.takeWhile { it == '#' }.length, line.trimStart('#').trim().trimEnd('#').trim())
                }
                rule.matches(line) -> { flush(); out += Block.Rule }
                b != null -> {
                    flush()
                    out += Block.Item(b.groupValues[1].length / 2, b.groupValues[2].let { if (it.length == 1) "•" else it }, b.groupValues[3])
                }
                line.startsWith(">") -> {
                    flush()
                    val text = line.removePrefix(">").trim()
                    val prev = out.lastOrNull()
                    if (prev is Block.Quote) out[out.lastIndex] = Block.Quote(prev.text + "\n" + text) else out += Block.Quote(text)
                }
                '|' in line && i + 1 < lines.size && tableSep.matches(lines[i + 1]) && '-' in lines[i + 1] -> {
                    flush()
                    val rows = mutableListOf(cells(line))
                    i += 2
                    while (i < lines.size && '|' in lines[i] && lines[i].isNotBlank()) {
                        rows += cells(lines[i])
                        i++
                    }
                    out += Block.Table(rows)
                    continue
                }
                // An indented line after a list item continues it.
                line.startsWith("  ") && para.isEmpty() && out.lastOrNull() is Block.Item && i > 0 && lines[i - 1].isNotBlank() -> {
                    val prev = out.last() as Block.Item
                    out[out.lastIndex] = prev.copy(text = prev.text + " " + line.trim())
                }
                else -> {
                    if (para.isNotEmpty()) para.append('\n')
                    para.append(line)
                }
            }
            i++
        }
        flush()
        return out
    }

    private fun cells(line: String) = line.trim().trim('|').split('|').map { it.trim() }

    /** Which shell a code block is for; null when it is not something to run. */
    fun target(lang: String): Target? = when (lang) {
        "bash", "sh", "shell", "zsh" -> Target.LINUX
        "android", "adb", "android-sh" -> Target.ANDROID
        else -> null
    }

    private val inline = Regex(
        "(`+)(.+?)\\1|\\*\\*(.+?)\\*\\*|__(.+?)__|~~(.+?)~~|(?<![\\w*])\\*(?!\\s)(.+?)(?<!\\s)\\*(?!\\w)|(?<!\\w)_(?!\\s)(.+?)(?<!\\s)_(?!\\w)|\\[([^\\]]+)]\\((https?://[^)\\s]+)\\)|(https?://[^\\s<>)\\]]*[\\w/])",
        RegexOption.DOT_MATCHES_ALL,
    )

    fun inline(text: String, code: Color, codeBg: Color, link: Color): AnnotatedString = buildAnnotatedString { span(text, code, codeBg, link, 0) }

    private fun AnnotatedString.Builder.span(text: String, code: Color, codeBg: Color, link: Color, depth: Int) {
        var at = 0
        for (m in inline.findAll(text)) {
            append(text.substring(at, m.range.first))
            at = m.range.last + 1
            val g = m.groupValues
            fun inner(s: String, style: SpanStyle) = withStyle(style) {
                if (depth < 4) span(s, code, codeBg, link, depth + 1) else append(s)
            }
            when {
                g[2].isNotEmpty() -> withStyle(SpanStyle(fontFamily = FontFamily.Monospace, color = code, background = codeBg)) { append(g[2].trim()) }
                g[3].isNotEmpty() -> inner(g[3], SpanStyle(fontWeight = FontWeight.SemiBold))
                g[4].isNotEmpty() -> inner(g[4], SpanStyle(fontWeight = FontWeight.SemiBold))
                g[5].isNotEmpty() -> inner(g[5], SpanStyle(textDecoration = TextDecoration.LineThrough))
                g[6].isNotEmpty() -> inner(g[6], SpanStyle(fontStyle = FontStyle.Italic))
                g[7].isNotEmpty() -> inner(g[7], SpanStyle(fontStyle = FontStyle.Italic))
                g[9].isNotEmpty() -> url(g[8], g[9], link)
                g[10].isNotEmpty() -> url(g[10], g[10], link)
                else -> append(m.value)
            }
        }
        append(text.substring(at))
    }

    private fun AnnotatedString.Builder.url(label: String, url: String, color: Color) =
        withLink(LinkAnnotation.Url(url, TextLinkStyles(SpanStyle(color = color, textDecoration = TextDecoration.Underline)))) { append(label) }
}
