package dev.pointbridge.remote.ui.terminal

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import dev.pointbridge.remote.net.TermLine
import dev.pointbridge.remote.net.TermRun
import kotlin.math.ceil

/**
 * Draws terminal rows onto an Android canvas in a fixed cell grid. Plain ASCII runs go out as one string (a
 * monospace font keeps them on the grid); anything else is placed a character per cell, squeezed when a fallback
 * glyph is wider than its cells.
 */
class TermRenderer(typeface: Typeface?) {
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { this.typeface = typeface ?: Typeface.MONOSPACE }
    private val fill = Paint()

    var cellW = 0f
        private set
    var cellH = 0f
        private set
    private var ascent = 0f

    /** Sets the font size in pixels and works out the cell. */
    fun setTextSize(px: Float) {
        text.textSize = px
        cellW = text.measureText("MMMMMMMMMM") / 10f
        val fm = text.fontMetrics
        cellH = ceil((fm.descent - fm.ascent) * 1.08f)
        ascent = -fm.ascent + ((fm.descent - fm.ascent) * .04f)
    }

    fun fillRect(canvas: Canvas, left: Float, top: Float, right: Float, bottom: Float, argb: Int) {
        fill.color = argb
        canvas.drawRect(left, top, right, bottom, fill)
    }

    /**
     * Draws [line] with its first cell at [x0], its top at [top]. [cursor] is the cursor's column on this row (or -1);
     * [cursorAlpha] how strongly it's drawn (a hollow-looking block while the keyboard is away).
     */
    fun drawLine(canvas: Canvas, line: TermLine, x0: Float, top: Float, colors: TermPalette, cursor: Int = -1, cursorAlpha: Float = 1f) {
        val baseline = top + ascent
        var col = 0
        var cursorDrawn = cursor < 0
        for (run in line) {
            val cells = run.cells
            val flags = run.flags
            val inverse = flags and TermRun.INVERSE != 0
            var fg = colors.rgb(run.fg, colors.foreground)
            var bg = colors.rgb(run.bg, colors.background)
            if (inverse) { val t = fg; fg = bg; bg = t }
            val left = x0 + col * cellW
            if (run.bg != TermRun.DEFAULT || inverse) fillRect(canvas, left, top, left + cells * cellW, top + cellH, OPAQUE or bg)
            val cursorInRun = !cursorDrawn && cursor in col until col + cells
            if (cursorInRun) {
                cursorDrawn = true
                val cx = x0 + (if (flags and TermRun.WIDE != 0) col else cursor) * cellW
                val cw = if (flags and TermRun.WIDE != 0) 2 * cellW else cellW
                fillRect(canvas, cx, top, cx + cw, top + cellH, alpha(cursorAlpha) or fg)
            }
            if (flags and TermRun.INVISIBLE == 0 && !(run.text.isBlank() && flags and (TermRun.UNDERLINE or TermRun.STRIKE) == 0)) {
                style(flags, fg)
                when {
                    flags and TermRun.WIDE != 0 -> glyph(canvas, run.text, left, 2 * cellW, baseline)
                    run.text.all { it.code in 0x20..0x7e } -> canvas.drawText(run.text, left, baseline, text)
                    else -> {
                        var i = 0
                        var c = col
                        while (i < run.text.length) {
                            val cp = run.text.codePointAt(i)
                            val n = Character.charCount(cp)
                            glyph(canvas, run.text.substring(i, i + n), x0 + c * cellW, cellW, baseline)
                            i += n
                            c++
                        }
                    }
                }
                // The character under a strong cursor turns the background's colour, as a block cursor shows it.
                if (cursorInRun && cursorAlpha > .6f) {
                    val index = cursor - col
                    val ch = if (flags and TermRun.WIDE != 0) run.text else run.text.codePointOffset(index)
                    if (ch.isNotBlank()) {
                        style(flags, bg)
                        val cx = x0 + (if (flags and TermRun.WIDE != 0) col else cursor) * cellW
                        glyph(canvas, ch, cx, if (flags and TermRun.WIDE != 0) 2 * cellW else cellW, baseline)
                    }
                }
            }
            col += cells
        }
        if (!cursorDrawn) fillRect(canvas, x0 + cursor * cellW, top, x0 + (cursor + 1) * cellW, top + cellH, alpha(cursorAlpha) or colors.foreground)
    }

    private fun String.codePointOffset(index: Int): String {
        if (index < 0) return ""
        var i = 0
        var n = 0
        while (i < length) {
            val cp = codePointAt(i)
            val size = Character.charCount(cp)
            if (n == index) return substring(i, i + size)
            i += size
            n++
        }
        return ""
    }

    private fun style(flags: Int, rgb: Int) {
        text.color = (if (flags and TermRun.DIM != 0) DIM else OPAQUE) or rgb
        text.isFakeBoldText = flags and TermRun.BOLD != 0
        text.textSkewX = if (flags and TermRun.ITALIC != 0) -.2f else 0f
        text.isUnderlineText = flags and TermRun.UNDERLINE != 0
        text.isStrikeThruText = flags and TermRun.STRIKE != 0
    }

    private fun glyph(canvas: Canvas, s: String, left: Float, width: Float, baseline: Float) {
        if (s.isBlank() && !text.isUnderlineText && !text.isStrikeThruText) return
        val w = text.measureText(s)
        if (w > width * 1.04f && w > 0f) {
            text.textScaleX = width / w
            canvas.drawText(s, left, baseline, text)
            text.textScaleX = 1f
        } else {
            canvas.drawText(s, left + (width - w) / 2f, baseline, text)
        }
    }

    private companion object {
        const val OPAQUE = 0xff000000.toInt()
        const val DIM = 0x99000000.toInt()
        fun alpha(a: Float): Int = ((a.coerceIn(0f, 1f) * 255).toInt() shl 24)
    }
}
