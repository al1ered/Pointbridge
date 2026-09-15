package dev.pointbridge.remote.ui.terminal

import dev.pointbridge.remote.net.TermRun
import dev.pointbridge.remote.ui.theme.themeById
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class TermPaletteTest {
    @Test
    fun ansiFollowsTheTheme() {
        val dark = themeById("pointbridge-dark")
        val colors = TermPalette(dark)
        assertEquals(dark.red, colors.rgb(1, 0))
        assertEquals(dark.green, colors.rgb(2, 0))
        assertEquals(dark.amber, colors.rgb(3, 0))
        assertEquals(dark.blue, colors.rgb(4, 0))
        assertEquals(dark.text, colors.rgb(15, 0))
        assertNotEquals(colors.rgb(1, 0), colors.rgb(9, 0)) // bright red differs
        assertEquals(0x5f87af, colors.rgb(67, 0))
        assertEquals(0xabcdef, colors.rgb(TermRun.TRUECOLOR + 0xabcdef, 0))
        assertEquals(0x010203, colors.rgb(TermRun.DEFAULT, 0x010203))
    }

    @Test
    fun lightThemesKeepTextDark() {
        val light = themeById("light-plus")
        val colors = TermPalette(light)
        assertEquals(light.text, colors.rgb(0, 0)) // "black" is the theme's text
        assertEquals(light.bg, colors.background)
        // Bright colours get deeper on a light background, not paler.
        val brightRed = colors.rgb(9, 0)
        assertEquals(true, (brightRed shr 16 and 255) <= (light.red shr 16 and 255))
    }
}
