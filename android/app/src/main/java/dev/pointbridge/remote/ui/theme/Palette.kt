package dev.pointbridge.remote.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import kotlin.math.roundToInt

/**
 * The desktop's colour themes (Palette.java). The UI is written in Pointbridge Dark colours and [Palette.map]
 * turns every grey (by level) and each accent into the active theme's colour, exactly as the desktop does,
 * so the phone matches whichever theme the PC uses.
 *
 * `syntax` is keyword, type, function, string, number, comment, annotation, tag, property, escape.
 */
class Theme(
    val id: String, val name: String, val light: Boolean,
    val bg: Int, val panel: Int, val canvas: Int, val text: Int, val selection: Int,
    val green: Int, val amber: Int, val red: Int, val blue: Int,
    vararg val syntax: Int,
)

val THEMES: List<Theme> = listOf(
    Theme("pointbridge-dark", "Pointbridge Dark", false, 0x000000, 0x0e0e0e, 0x161616, 0xededed, 0x2f4a6e,
        0x4ade80, 0xfbbf24, 0xf87171, 0x7ab8ff,
        0xc0a3dc, 0xe3c28f, 0x8fb7e3, 0xa8c98f, 0xe0a37c, 0x6c7077, 0x86c1b9, 0xe39a9a, 0x8fc1d9, 0xd8b88a),
    Theme("dark-plus", "Dark+", false, 0x111111, 0x181818, 0x1f1f1f, 0xcccccc, 0x264f78,
        0x73c991, 0xe2c08d, 0xf14c4c, 0x3794ff,
        0x569cd6, 0x4ec9b0, 0xdcdcaa, 0xce9178, 0xb5cea8, 0x6a9955, 0xdcdcaa, 0x569cd6, 0x9cdcfe, 0xd7ba7d),
    Theme("light-plus", "Light+", true, 0xe4e4e4, 0xf8f8f8, 0xffffff, 0x3b3b3b, 0xadd6ff,
        0x388a34, 0x895503, 0xe51400, 0x005fb8,
        0x0000ff, 0x267f99, 0x795e26, 0xa31515, 0x098658, 0x008000, 0x795e26, 0x800000, 0x001080, 0xee0000),
    Theme("one-dark", "One Dark Pro", false, 0x1b1f23, 0x21252b, 0x282c34, 0xabb2bf, 0x3e4451,
        0x98c379, 0xe5c07b, 0xe06c75, 0x61afef,
        0xc678dd, 0xe5c07b, 0x61afef, 0x98c379, 0xd19a66, 0x7f848e, 0x61afef, 0xe06c75, 0xe06c75, 0x56b6c2),
    Theme("dracula", "Dracula", false, 0x191a21, 0x21222c, 0x282a36, 0xf8f8f2, 0x44475a,
        0x50fa7b, 0xffb86c, 0xff5555, 0x8be9fd,
        0xff79c6, 0x8be9fd, 0x50fa7b, 0xf1fa8c, 0xbd93f9, 0x6272a4, 0x50fa7b, 0xff79c6, 0x66d9ef, 0xff79c6),
    Theme("catppuccin-mocha", "Catppuccin Mocha", false, 0x11111b, 0x181825, 0x1e1e2e, 0xcdd6f4, 0x45475a,
        0xa6e3a1, 0xf9e2af, 0xf38ba8, 0x89b4fa,
        0xcba6f7, 0xf9e2af, 0x89b4fa, 0xa6e3a1, 0xfab387, 0x9399b2, 0xf9e2af, 0x89b4fa, 0xb4befe, 0xf5c2e7),
    Theme("catppuccin-macchiato", "Catppuccin Macchiato", false, 0x181926, 0x1e2030, 0x24273a, 0xcad3f5, 0x494d64,
        0xa6da95, 0xeed49f, 0xed8796, 0x8aadf4,
        0xc6a0f6, 0xeed49f, 0x8aadf4, 0xa6da95, 0xf5a97f, 0x939ab7, 0xeed49f, 0x8aadf4, 0xb7bdf8, 0xf5bde6),
    Theme("catppuccin-frappe", "Catppuccin Frappé", false, 0x232634, 0x292c3c, 0x303446, 0xc6d0f5, 0x51576d,
        0xa6d189, 0xe5c890, 0xe78284, 0x8caaee,
        0xca9ee6, 0xe5c890, 0x8caaee, 0xa6d189, 0xef9f76, 0x949cbb, 0xe5c890, 0x8caaee, 0xbabbf1, 0xf4b8e4),
    Theme("catppuccin-latte", "Catppuccin Latte", true, 0xdce0e8, 0xe6e9ef, 0xeff1f5, 0x4c4f69, 0xccd0da,
        0x40a02b, 0xdf8e1d, 0xd20f39, 0x1e66f5,
        0x8839ef, 0xdf8e1d, 0x1e66f5, 0x40a02b, 0xfe640b, 0x7c7f93, 0xdf8e1d, 0x1e66f5, 0x7287fd, 0xea76cb),
    Theme("nord", "Nord", false, 0x242933, 0x292e39, 0x2e3440, 0xd8dee9, 0x434c5e,
        0xa3be8c, 0xebcb8b, 0xbf616a, 0x88c0d0,
        0x81a1c1, 0x8fbcbb, 0x88c0d0, 0xa3be8c, 0xb48ead, 0x616e88, 0xd08770, 0x81a1c1, 0x88c0d0, 0xebcb8b),
    Theme("gruvbox-dark", "Gruvbox Dark", false, 0x161819, 0x1d2021, 0x282828, 0xebdbb2, 0x504945,
        0xb8bb26, 0xfabd2f, 0xfb4934, 0x83a598,
        0xfb4934, 0xfabd2f, 0x8ec07c, 0xb8bb26, 0xd3869b, 0x928374, 0xfe8019, 0x83a598, 0x83a598, 0xfe8019),
    Theme("solarized-dark", "Solarized Dark", false, 0x001e26, 0x00252f, 0x002b36, 0x93a1a1, 0x274642,
        0x859900, 0xb58900, 0xdc322f, 0x268bd2,
        0x859900, 0xb58900, 0x268bd2, 0x2aa198, 0xd33682, 0x586e75, 0x6c71c4, 0x268bd2, 0x268bd2, 0xdc322f),
    Theme("solarized-light", "Solarized Light", true, 0xe2dbc5, 0xeee8d5, 0xfdf6e3, 0x586e75, 0xe3dcc6,
        0x859900, 0xb58900, 0xdc322f, 0x268bd2,
        0x859900, 0xb58900, 0x268bd2, 0x2aa198, 0xd33682, 0x93a1a1, 0x6c71c4, 0x268bd2, 0x268bd2, 0xdc322f),
    Theme("monokai", "Monokai", false, 0x171814, 0x1e1f1c, 0x272822, 0xf8f8f2, 0x49483e,
        0xa6e22e, 0xe6db74, 0xf92672, 0x66d9ef,
        0xf92672, 0x66d9ef, 0xa6e22e, 0xe6db74, 0xae81ff, 0x75715e, 0xa6e22e, 0xf92672, 0x66d9ef, 0xae81ff),
    Theme("github-dark", "GitHub Dark", false, 0x000000, 0x010409, 0x0d1117, 0xe6edf3, 0x1f3a5f,
        0x3fb950, 0xd29922, 0xf85149, 0x58a6ff,
        0xff7b72, 0xffa657, 0xd2a8ff, 0xa5d6ff, 0x79c0ff, 0x8b949e, 0xd2a8ff, 0x7ee787, 0x79c0ff, 0xffa198),
    Theme("github-light", "GitHub Light", true, 0xe7ebef, 0xf6f8fa, 0xffffff, 0x1f2328, 0xcfe4ff,
        0x1a7f37, 0x9a6700, 0xcf222e, 0x0969da,
        0xcf222e, 0x953800, 0x8250df, 0x0a3069, 0x0550ae, 0x6e7781, 0x8250df, 0x116329, 0x0550ae, 0x82071e),
    Theme("tokyo-night", "Tokyo Night", false, 0x101014, 0x16161e, 0x1a1b26, 0xa9b1d6, 0x2f3549,
        0x9ece6a, 0xe0af68, 0xf7768e, 0x7aa2f7,
        0xbb9af7, 0x0db9d7, 0x7aa2f7, 0x9ece6a, 0xff9e64, 0x565f89, 0x7dcfff, 0xf7768e, 0x7dcfff, 0x89ddff),
    Theme("rose-pine", "Rosé Pine", false, 0x110f19, 0x16141f, 0x191724, 0xe0def4, 0x403d52,
        0x9ccfd8, 0xf6c177, 0xeb6f92, 0xc4a7e7,
        0x31748f, 0x9ccfd8, 0xebbcba, 0xf6c177, 0xf6c177, 0x6e6a86, 0xc4a7e7, 0x9ccfd8, 0x9ccfd8, 0xeb6f92),
)

fun themeById(id: String?): Theme = THEMES.firstOrNull { it.id == id } ?: THEMES[0]

/** Pointbridge Dark accents and syntax colours as the UI code writes them, in the theme's order. */
private val SOURCE = intArrayOf(
    0x2f4a6e, 0x2c3a4c, 0x282b30, 0x262b31,             // text selection, code selection, unfocused, find match
    0x4ade80, 0xfbbf24, 0xf87171, 0x7ab8ff,             // green, amber, red, blue
    0x4f9a66, 0x5a86b4, 0xb45c5c, 0x3b2020, 0xff9a9a,   // git added, modified, deleted, danger plate, danger text
    0xc0a3dc, 0xe3c28f, 0x8fb7e3, 0xa8c98f, 0xe0a37c, 0x6c7077, 0x86c1b9, 0xe39a9a, 0x8fc1d9, 0xd8b88a,
)

/** Syntax kind colours from Syntax.java, in kind order (text, keyword, type, …, operator). */
private val SYNTAX = longArrayOf(
    0xffd4d4d4, 0xffc0a3dc, 0xffe3c28f, 0xff8fb7e3, 0xffa8c98f, 0xffe0a37c, 0xff6c7077, 0xffe0a37c, 0xff86c1b9,
    0xff8f8f8f, 0xffe39a9a, 0xffe3c28f, 0xff8fc1d9, 0xffd8b88a, 0xff8fb7e3, 0xff8fc1d9, 0xffe39a9a, 0xffa5a5a5,
)

class Palette(val theme: Theme) {
    private val identity = theme === THEMES[0]
    private val greys = IntArray(256)
    private val target = IntArray(SOURCE.size)

    init {
        val strong = if (theme.light) mix(theme.text, 0x000000, .55f) else mix(theme.text, 0xffffff, .7f)
        for (v in 0..255) {
            greys[v] = when {
                v <= 0x0e -> mix(theme.bg, theme.panel, v / 14f)
                v <= 0x16 -> mix(theme.panel, theme.canvas, (v - 0x0e) / 8f)
                v <= 0xed -> mix(theme.canvas, theme.text, (v - 0x16) / 215f)
                else -> mix(theme.text, strong, (v - 0xed) / 18f)
            }
        }
        val to = intArrayOf(
            theme.selection, theme.selection, mix(theme.selection, theme.canvas, .5f), mix(theme.selection, theme.canvas, .3f),
            theme.green, theme.amber, theme.red, theme.blue,
            mix(theme.green, theme.canvas, .25f), mix(theme.blue, theme.canvas, .25f), mix(theme.red, theme.canvas, .2f),
            mix(theme.red, theme.panel, .8f), mix(theme.red, theme.text, .3f),
        )
        to.copyInto(target)
        theme.syntax.copyInto(target, to.size, 0, minOf(theme.syntax.size, target.size - to.size))
    }

    /** The active theme's version of a Pointbridge Dark ARGB colour (alpha kept); other colours pass through. */
    fun map(argb: Int): Int {
        if (identity) return argb
        val r = (argb ushr 16) and 255
        val g = (argb ushr 8) and 255
        val b = argb and 255
        if (r == g && g == b) return (argb and 0xff000000.toInt()) or greys[r]
        val rgb = argb and 0xffffff
        for (i in SOURCE.indices) if (SOURCE[i] == rgb) return (argb and 0xff000000.toInt()) or target[i]
        return argb
    }

    fun map(argb: Long): Int = map(argb.toInt())

    /** A Pointbridge Dark colour, themed. */
    fun c(argb: Long): Color = Color(map(argb))

    /** Same as [c] with its alpha scaled. */
    fun c(argb: Long, alpha: Float): Color = c(argb).copy(alpha = alpha.coerceIn(0f, 1f))

    fun syntax(kind: Int): Color = c(SYNTAX.getOrElse(kind) { SYNTAX[0] })

    // Tokens from Ui.java and ChatPanel.java.
    val bg = c(0xff000000)
    val panel = c(0xff0e0e0e)
    val canvas = c(0xff161616)
    val raised = c(0xff1c1c1c)
    val raisedHi = c(0xff242424)
    val border = c(0xff262626)
    val borderHi = c(0xff3a3a3a)
    val hairline = c(0xff1f1f1f)
    val text = c(0xffededed)
    val text2 = c(0xffa1a1a1)
    val text3 = c(0xff6f6f6f)
    val text4 = c(0xff4b4b4b)
    val green = c(0xff4ade80)
    val amber = c(0xfffbbf24)
    val red = c(0xfff87171)
    val blue = c(0xff7ab8ff)
    val gitAdded = c(0xff4f9a66)
    val gitModified = c(0xff5a86b4)
    val gitDeleted = c(0xffb45c5c)
    val dangerPlate = c(0xff3b2020)
    val dangerText = c(0xffff9a9a)
    val bubbleIn = c(0xff212121)
    val bubbleOut = c(0xff3a3a3a)
    val avatarRing = c(0xff464646)
    val codePlate = c(0xff111111)
    val pill = c(0xff1c1c1c)
    val badge = c(0xff3a3a3a)
    val separator = c(0xff1a1a1a)
    val composer = c(0xff151515)
    val light get() = theme.light

    companion object {
        fun mix(a: Int, b: Int, t: Float): Int {
            val ar = (a shr 16) and 255; val ag = (a shr 8) and 255; val ab = a and 255
            val br = (b shr 16) and 255; val bg = (b shr 8) and 255; val bb = b and 255
            return ((ar + (br - ar) * t).roundToInt() shl 16) or ((ag + (bg - ag) * t).roundToInt() shl 8) or (ab + (bb - ab) * t).roundToInt()
        }
    }
}

val LocalPalette = staticCompositionLocalOf { Palette(THEMES[0]) }

val pal: Palette
    @Composable @ReadOnlyComposable get() = LocalPalette.current
