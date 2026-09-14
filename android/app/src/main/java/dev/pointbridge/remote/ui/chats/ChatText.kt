package dev.pointbridge.remote.ui.chats

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import dev.pointbridge.remote.ui.theme.Mono
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Message text split the way the desktop lays it out: paragraphs, headings, list items and fenced code. */
sealed interface Block {
    data class Para(val text: String) : Block
    data class Heading(val text: String) : Block
    data class Bullet(val marker: String, val depth: Int, val text: String) : Block
    data class Code(val lines: List<String>) : Block
    data object Gap : Block
}

private val HEADING = Regex("^\\s*#{1,4}\\s+(.*)$")
private val BULLET = Regex("^(\\s*)([-*•]|\\d{1,2}[.)])\\s+(.*)$")

fun blocks(text: String): List<Block> {
    val out = mutableListOf<Block>()
    var code: MutableList<String>? = null
    val para = StringBuilder()
    fun flush() {
        if (para.isNotEmpty()) { out += Block.Para(para.toString()); para.setLength(0) }
    }
    for (raw in text.trim().split('\n')) {
        val line = raw.replace("\t", "    ")
        if (line.trim().startsWith("```")) {
            if (code == null) { flush(); code = mutableListOf() } else { out += Block.Code(code!!); code = null }
            continue
        }
        code?.let { it += line; continue }
        if (line.isBlank()) {
            flush()
            if (out.isNotEmpty() && out.last() !is Block.Gap) out += Block.Gap
            continue
        }
        val heading = HEADING.matchEntire(line)
        val bullet = BULLET.matchEntire(line)
        when {
            heading != null -> { flush(); out += Block.Heading(heading.groupValues[1]) }
            bullet != null -> {
                flush()
                val marker = if (bullet.groupValues[2].matches(Regex("[-*•]"))) "–" else bullet.groupValues[2]
                out += Block.Bullet(marker, minOf(3, bullet.groupValues[1].length / 2), bullet.groupValues[3])
            }
            else -> { if (para.isNotEmpty()) para.append('\n'); para.append(line) }
        }
    }
    flush()
    code?.let { out += Block.Code(it) }
    while (out.lastOrNull() == Block.Gap) out.removeAt(out.lastIndex)
    return out
}

/** Inline markdown: **bold** and `code`; everything else stays as written. */
fun inline(text: String, codeColor: Color, codeBackground: Color): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(text, i + 2, end) }
                    i = end + 2
                } else { append("**"); i += 2 }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    withStyle(SpanStyle(fontFamily = Mono, color = codeColor, background = codeBackground)) { append(text, i + 1, end) }
                    i = end + 1
                } else { append('`'); i++ }
            }
            else -> {
                val next = listOf(text.indexOf("**", i), text.indexOf('`', i)).filter { it >= 0 }.minOrNull() ?: text.length
                append(text, i, if (next == i) i + 1 else next)
                i = if (next == i) i + 1 else next
            }
        }
    }
}

/** One line of plain text for list previews and notifications. */
/** What a message says in one line, or what it carries when it has no text ("Photo", "3 files"). */
fun preview(m: dev.pointbridge.remote.net.Message): String = oneLine(m.text).ifBlank { attachmentsLabel(m.attachments) }

fun attachmentsLabel(list: List<dev.pointbridge.remote.net.Attachment>): String = when {
    list.isEmpty() -> ""
    list.all { it.image } -> if (list.size == 1) "Photo" else "${list.size} photos"
    list.all { it.video } -> if (list.size == 1) "Video" else "${list.size} videos"
    list.size == 1 -> list[0].name
    else -> "${list.size} files"
}

/** Bytes as "820 KB", "12.4 MB". */
fun formatSize(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${(bytes + 512) / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024))
    else -> String.format(java.util.Locale.US, "%.1f GB", bytes / (1024.0 * 1024 * 1024))
}

fun oneLine(text: String): String {
    val b = StringBuilder()
    var code = false
    for (line in text.split('\n')) {
        if (line.trim().startsWith("```")) { code = !code; continue }
        val clean = line.replace("**", "").replaceFirst(Regex("^\\s*(#{1,4}|[-*•])\\s+"), "").trim()
        if (clean.isEmpty()) continue
        if (b.isNotEmpty()) b.append(' ')
        b.append(clean)
        if (b.length > 240) break
    }
    return b.toString().replace(Regex("\\s+"), " ")
}

private val ZONE: ZoneId get() = ZoneId.systemDefault()
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm")
private val WEEKDAY = DateTimeFormatter.ofPattern("EEE")
private val SHORT_DATE = DateTimeFormatter.ofPattern("d MMM")
private val LONG_DATE = DateTimeFormatter.ofPattern("MMMM d")

fun clock(at: Long): String = CLOCK.format(Instant.ofEpochMilli(at).atZone(ZONE))

fun listTime(at: Long): String {
    val time = Instant.ofEpochMilli(at).atZone(ZONE)
    val days = ChronoUnit.DAYS.between(time.toLocalDate(), LocalDate.now(ZONE))
    return when {
        days <= 0 -> CLOCK.format(time)
        days < 7 -> WEEKDAY.format(time)
        else -> SHORT_DATE.format(time)
    }
}

fun dayLabel(at: Long): String {
    val time = Instant.ofEpochMilli(at).atZone(ZONE)
    val days = ChronoUnit.DAYS.between(time.toLocalDate(), LocalDate.now(ZONE))
    return when {
        days <= 0 -> "Today"
        days == 1L -> "Yesterday"
        else -> LONG_DATE.format(time)
    }
}

fun day(at: Long): Long = Instant.ofEpochMilli(at).atZone(ZONE).toLocalDate().toEpochDay()
