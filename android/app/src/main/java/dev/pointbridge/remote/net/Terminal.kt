package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

// Terminal sessions on the PC (REMOTE.md, Terminal): the PC runs the emulator, the phone draws its screen.

/** A shell session on the PC. [exit] is set once the shell ended (null while running, or when killed by a signal). */
data class TerminalSession(
    val id: String, val title: String, val cwd: String, val cols: Int, val rows: Int,
    val running: Boolean, val exit: Int?, val created: Long,
)

/** [enabled] is the desktop's phone switch; [sessions] is empty while it is off. */
data class TerminalsState(val enabled: Boolean, val sessions: List<TerminalSession>)

/** A run of cells sharing colours and flags. A [TermRun.WIDE] run holds one double-width character. */
data class TermRun(val text: String, val fg: Int, val bg: Int, val flags: Int) {
    /** Cells this run covers. */
    val cells: Int get() = if (flags and WIDE != 0) 2 else text.codePointCount(0, text.length)

    companion object {
        const val BOLD = 1
        const val DIM = 2
        const val ITALIC = 4
        const val UNDERLINE = 8
        const val INVERSE = 16
        const val STRIKE = 32
        const val WIDE = 64
        const val INVISIBLE = 128

        /** `fg`/`bg` value for the default colour. */
        const val DEFAULT = -1
        /** Colours at or above this are 24-bit: `TRUECOLOR + 0xRRGGBB`. */
        const val TRUECOLOR = 16777216
    }
}

/** A screen row: its runs left to right. Trailing blank cells may be missing. */
typealias TermLine = List<TermRun>

data class TermCursor(val x: Int, val y: Int, val visible: Boolean)

/**
 * What a session's screen looks like now. [lines] always has [rows] entries. [scrollback] counts the lines above
 * the screen the PC keeps.
 */
data class TermFrame(
    val cols: Int, val rows: Int, val cursor: TermCursor, val alt: Boolean, val title: String, val scrollback: Int,
    val lines: List<TermLine>,
) {
    /** A `lines` event applied: changed rows replaced, the rest kept as the same objects. */
    fun apply(o: JSONObject): TermFrame {
        val changed = o.optJSONObject("lines")
        var next = lines
        if (changed != null && changed.length() > 0) {
            val copy = lines.toMutableList()
            for (key in changed.keys()) {
                val row = key.toIntOrNull() ?: continue
                if (row in copy.indices) copy[row] = TermParse.line(changed.optJSONArray(key))
            }
            next = copy
        }
        return copy(
            cursor = o.optJSONObject("cursor")?.let(TermParse::cursor) ?: cursor,
            title = if (o.has("title") && !o.isNull("title")) o.optString("title") else title,
            scrollback = if (o.has("scrollback")) o.optInt("scrollback") else scrollback,
            alt = if (o.has("alt")) o.optBoolean("alt") else alt,
            lines = next,
        )
    }

    /** The text of row [row], trailing blanks dropped (for copying). */
    fun text(row: Int): String = TermParse.text(lines.getOrNull(row).orEmpty())
}

object TermParse {
    fun terminals(o: JSONObject): TerminalsState = TerminalsState(
        o.optBoolean("enabled"),
        o.optJSONArray("sessions").let { a ->
            if (a == null) emptyList() else List(a.length()) { i ->
                val s = a.getJSONObject(i)
                TerminalSession(
                    s.optString("id"), s.optString("title"), s.optString("cwd"), s.optInt("cols", 80), s.optInt("rows", 24),
                    s.optBoolean("running", true), if (s.has("exit") && !s.isNull("exit")) s.optInt("exit") else null, s.optLong("created"),
                )
            }
        },
    )

    fun cursor(o: JSONObject) = TermCursor(o.optInt("x"), o.optInt("y"), o.optBoolean("visible", true))

    /** `["text", fg, bg, flags]` runs; anything malformed is skipped. */
    fun line(a: JSONArray?): TermLine {
        if (a == null) return emptyList()
        val out = ArrayList<TermRun>(a.length())
        for (i in 0 until a.length()) {
            val run = a.optJSONArray(i) ?: continue
            val text = run.optString(0)
            if (text.isEmpty()) continue
            out += TermRun(text, run.optInt(1, TermRun.DEFAULT), run.optInt(2, TermRun.DEFAULT), run.optInt(3, 0))
        }
        return out
    }

    fun screen(o: JSONObject): TermFrame {
        val cols = o.optInt("cols", 80).coerceAtLeast(1)
        val rows = o.optInt("rows", 24).coerceAtLeast(1)
        val a = o.optJSONArray("lines")
        return TermFrame(
            cols, rows, o.optJSONObject("cursor")?.let(::cursor) ?: TermCursor(0, 0, true), o.optBoolean("alt"),
            o.optString("title"), o.optInt("scrollback"),
            List(rows) { r -> line(a?.optJSONArray(r)) },
        )
    }

    fun text(line: TermLine): String = buildString { line.forEach { if (it.flags and TermRun.INVISIBLE == 0) append(it.text) else append(" ".repeat(it.cells)) } }.trimEnd()
}

/** The xterm colour table for indexes 16–255, and how 24-bit values are packed. */
object TermColors {
    private val CUBE = intArrayOf(0, 95, 135, 175, 215, 255)

    /** RGB (no alpha) of an xterm palette index from 16 to 255: the 6×6×6 cube, then 24 greys. */
    fun xterm(index: Int): Int {
        require(index in 16..255) { "not a cube or grey index: $index" }
        if (index >= 232) {
            val v = 8 + (index - 232) * 10
            return (v shl 16) or (v shl 8) or v
        }
        val i = index - 16
        return (CUBE[i / 36] shl 16) or (CUBE[(i / 6) % 6] shl 8) or CUBE[i % 6]
    }

    /** Whether [value] is a 24-bit colour, and its RGB. */
    fun isTrue(value: Int): Boolean = value >= TermRun.TRUECOLOR
    fun trueRgb(value: Int): Int = (value - TermRun.TRUECOLOR) and 0xffffff
}
