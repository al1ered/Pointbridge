package dev.pointbridge.remote.ui.learn

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style

/** The Markdown subset lessons use (REMOTE.md, Learn): paragraphs, `###` headings, bullet lists and fenced code. */
sealed interface MdBlock {
    data class Paragraph(val text: String) : MdBlock
    data class Heading(val text: String) : MdBlock
    /** One list; [numbered] items show their own number. */
    data class Bullets(val items: List<String>, val numbered: Boolean) : MdBlock
    data class Code(val code: String) : MdBlock
}

private val HEADING = Regex("^#{1,6}\\s+(.*)$")
private val BULLET = Regex("^\\s*[-*+]\\s+(.*)$")
private val NUMBER = Regex("^\\s*\\d{1,3}[.)]\\s+(.*)$")

fun mdBlocks(md: String): List<MdBlock> {
    val out = mutableListOf<MdBlock>()
    val para = StringBuilder()
    var items: MutableList<String>? = null
    var numbered = false
    var code: StringBuilder? = null
    fun flushPara() { if (para.isNotBlank()) out += MdBlock.Paragraph(para.toString().trim()); para.setLength(0) }
    fun flushList() { items?.let { if (it.isNotEmpty()) out += MdBlock.Bullets(it.toList(), numbered) }; items = null }
    for (raw in md.replace("\r\n", "\n").split('\n')) {
        if (raw.trimStart().startsWith("```")) {
            if (code == null) { flushPara(); flushList(); code = StringBuilder() }
            else { out += MdBlock.Code(code.toString().trimEnd('\n')); code = null }
            continue
        }
        code?.let { it.append(raw).append('\n'); continue }
        val line = raw.trimEnd()
        if (line.isBlank()) { flushPara(); flushList(); continue }
        val heading = HEADING.matchEntire(line.trim())
        val bullet = BULLET.matchEntire(line)
        val number = NUMBER.matchEntire(line)
        when {
            heading != null -> { flushPara(); flushList(); out += MdBlock.Heading(heading.groupValues[1].trim()) }
            bullet != null || number != null -> {
                flushPara()
                val isNumber = bullet == null
                if (items != null && numbered != isNumber) flushList()
                if (items == null) { items = mutableListOf(); numbered = isNumber }
                items!! += (bullet ?: number)!!.groupValues[1].trim()
            }
            // An indented line after a list item continues that item.
            items != null && raw.startsWith("  ") -> items!![items!!.lastIndex] = items!!.last() + " " + line.trim()
            else -> { flushList(); if (para.isNotEmpty()) para.append(' '); para.append(line.trim()) }
        }
    }
    code?.let { out += MdBlock.Code(it.toString().trimEnd('\n')) }
    flushPara()
    flushList()
    return out
}

/** Styles for inline spans; separate so tests don't need the app's fonts. */
data class MdStyles(val bold: SpanStyle, val italic: SpanStyle, val code: SpanStyle)

/** Inline Markdown: `**bold**`, `*italic*` (or `_italic_`) and `` `code` ``; unmatched markers stay as typed. */
fun mdInline(text: String, styles: MdStyles): AnnotatedString = buildAnnotatedString {
    var i = 0
    val plain = StringBuilder()
    fun flush() { if (plain.isNotEmpty()) { append(plain.toString()); plain.setLength(0) } }
    while (i < text.length) {
        val c = text[i]
        when {
            c == '\\' && i + 1 < text.length && text[i + 1] in "*_`\\" -> { plain.append(text[i + 1]); i += 2 }
            c == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) { flush(); withStyle(styles.code) { append(text.substring(i + 1, end)) }; i = end + 1 } else { plain.append(c); i++ }
            }
            text.startsWith("**", i) -> {
                var end = text.indexOf("**", i + 2)
                // "***" closes an inner *italic* first, then the bold.
                if (end > 0 && text.startsWith("***", end)) end++
                if (end > i + 2) { flush(); withStyle(styles.bold) { append(mdInline(text.substring(i + 2, end), styles)) }; i = end + 2 } else { plain.append("**"); i += 2 }
            }
            (c == '*' || c == '_') && i + 1 < text.length && !text[i + 1].isWhitespace() && (c == '*' || i == 0 || !text[i - 1].isLetterOrDigit()) -> {
                var end = text.indexOf(c, i + 1)
                // An underscore inside a word (snake_case) doesn't close italics.
                while (c == '_' && end > 0 && end + 1 < text.length && text[end + 1].isLetterOrDigit()) end = text.indexOf(c, end + 1)
                if (end > i + 1 && !text[end - 1].isWhitespace()) { flush(); withStyle(styles.italic) { append(mdInline(text.substring(i + 1, end), styles)) }; i = end + 1 }
                else { plain.append(c); i++ }
            }
            else -> { plain.append(c); i++ }
        }
    }
    flush()
}

@Composable
fun mdStyles(): MdStyles {
    val p = pal
    return remember(p) {
        MdStyles(
            bold = SpanStyle(fontWeight = FontWeight.SemiBold, color = p.text),
            italic = SpanStyle(fontStyle = FontStyle.Italic),
            code = SpanStyle(fontFamily = Mono, fontSize = 13.sp, color = p.syntax(2), background = p.c(0xff1f1f1f)),
        )
    }
}

/** Lesson prose: the blocks laid out with the app's type scale. */
@Composable
fun Markdown(md: String, modifier: Modifier = Modifier, color: Color = pal.text2, size: TextUnit = Size.body, onCode: (@Composable (String) -> Unit)? = null) {
    val p = pal
    val styles = mdStyles()
    val blocks = remember(md) { mdBlocks(md) }
    val body = style(size).copy(color = color, lineHeight = size * 1.5f)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Paragraph -> BasicText(mdInline(b.text, styles), style = body)
                is MdBlock.Heading -> BasicText(mdInline(b.text, styles), Modifier.padding(top = 6.dp), style = style(Size.name, FontWeight.SemiBold).copy(color = p.text))
                is MdBlock.Bullets -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    b.items.forEachIndexed { i, item ->
                        Row {
                            BasicText(if (b.numbered) "${i + 1}." else "–", Modifier.widthIn(min = 20.dp), style = body.copy(color = p.text3))
                            Spacer(Modifier.width(4.dp))
                            BasicText(mdInline(item, styles), style = body)
                        }
                    }
                }
                is MdBlock.Code -> if (onCode != null) onCode(b.code) else CodeBlock(b.code, "java")
            }
        }
    }
}
