package dev.pointbridge.remote.ui.terminal

import dev.pointbridge.remote.net.TermColors
import dev.pointbridge.remote.net.TermRun
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Theme

/**
 * The terminal's colours for a theme. The 16 ANSI colours come from the theme itself: red, green, yellow and blue
 * are its accents, magenta and cyan sit between them, and the greys are steps between its background and text, so
 * `ls --color` looks at home in every theme. Indexes 16–255 are the fixed xterm table.
 */
class TermPalette(theme: Theme) {
    /** RGB of ANSI 0–15. */
    val ansi: IntArray = ansi(theme)
    val foreground: Int = theme.text
    val background: Int = theme.bg

    /** RGB for a run's `fg`/`bg` value; [fallback] for the default colour. */
    fun rgb(value: Int, fallback: Int): Int = when {
        value == TermRun.DEFAULT || value < 0 -> fallback
        value < 16 -> ansi[value]
        value < 256 -> TermColors.xterm(value)
        TermColors.isTrue(value) -> TermColors.trueRgb(value)
        else -> fallback
    }

    companion object {
        fun ansi(t: Theme): IntArray {
            val mix = Palette::mix
            val magenta = mix(t.blue, t.red, .5f)
            val cyan = mix(t.blue, t.green, .5f)
            val accents = intArrayOf(t.red, t.green, t.amber, t.blue, magenta, cyan)
            // Bright accents step away from the background: lighter on dark themes, deeper on light ones.
            val bright = accents.map { if (t.light) mix(it, 0x000000, .18f) else mix(it, 0xffffff, .22f) }
            val out = IntArray(16)
            if (t.light) {
                out[0] = t.text
                out[7] = mix(t.text, t.bg, .3f)
                out[8] = mix(t.text, t.bg, .42f)
                out[15] = mix(t.text, t.bg, .55f)
            } else {
                out[0] = mix(t.bg, t.text, .2f)
                out[7] = mix(t.bg, t.text, .78f)
                out[8] = mix(t.bg, t.text, .45f)
                out[15] = t.text
            }
            for (i in 0 until 6) {
                out[1 + i] = accents[i]
                out[9 + i] = bright[i]
            }
            return out
        }
    }
}
