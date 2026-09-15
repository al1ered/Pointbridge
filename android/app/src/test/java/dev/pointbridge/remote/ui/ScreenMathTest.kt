package dev.pointbridge.remote.ui

import dev.pointbridge.remote.ui.screen.Mod
import dev.pointbridge.remote.ui.screen.ModifierLatch
import dev.pointbridge.remote.ui.screen.StreamOptions
import dev.pointbridge.remote.ui.screen.StreamQuality
import dev.pointbridge.remote.ui.screen.Touchpad
import dev.pointbridge.remote.ui.screen.tapFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenMathTest {
    private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, 1e-4f)

    @Test
    fun presetsAndQuery() {
        assertEquals(StreamQuality.MEDIUM, StreamQuality.of(null))
        assertEquals(StreamQuality.HIGH, StreamQuality.of("high"))
        assertEquals(2000, StreamQuality.LOW.kbps)
        assertEquals(2560, StreamQuality.HIGH.max)
        assertEquals("quality=low&fps=15", StreamOptions.query(StreamQuality.LOW, 15))
        assertEquals("quality=high&fps=60", StreamOptions.query(StreamQuality.HIGH, 55))
        assertEquals(30, StreamOptions.fps(24))
    }

    @Test
    fun tapsLandThroughZoomAndPan() {
        // A 1000×600 box showing a 16:10 picture 960×600, centred (20 px bars left and right).
        val centre = tapFraction(500f, 300f, 1000f, 600f, 960f, 600f, 1f, 0f, 0f)!!
        near(.5f, centre.first); near(.5f, centre.second)
        val corner = tapFraction(20f, 0f, 1000f, 600f, 960f, 600f, 1f, 0f, 0f)!!
        near(0f, corner.first); near(0f, corner.second)
        assertNull("the bars aren't the picture", tapFraction(10f, 300f, 1000f, 600f, 960f, 600f, 1f, 0f, 0f))
        // Zoomed 2× about the centre: the box's centre is still the picture's centre, its left edge a quarter in.
        val zoomed = tapFraction(20f, 300f, 1000f, 600f, 960f, 600f, 2f, 0f, 0f)!!
        near((500f + (20f - 500f) / 2 - 20f) / 960f, zoomed.first)
        near(.5f, zoomed.second)
        // Panned 100 px right: what's under the centre moved right, so the centre shows content further left.
        val panned = tapFraction(500f, 300f, 1000f, 600f, 960f, 600f, 2f, 100f, 0f)!!
        near((500f - 50f - 20f) / 960f, panned.first)
    }

    @Test
    fun tapsDragsAndDoubleTaps() {
        assertTrue(Touchpad.isTap(120, 3f, 8f))
        assertFalse("too long", Touchpad.isTap(400, 3f, 8f))
        assertFalse("moved", Touchpad.isTap(120, 20f, 8f))
        assertTrue("a touch soon after a tap drags", Touchpad.startsDrag(100, 10f, 8f))
        assertFalse("too late", Touchpad.startsDrag(Touchpad.DRAG_WINDOW_MS + 1, 10f, 8f))
        assertFalse("too far from the tap", Touchpad.startsDrag(100, 200f, 8f))
        assertFalse("clock went backwards", Touchpad.startsDrag(-5, 0f, 8f))
        assertTrue(Touchpad.LONG_PRESS_MS > Touchpad.TAP_MS)
    }

    @Test
    fun movementGain() {
        val slow = Touchpad.gain(1f, 16f, 1f)
        val fast = Touchpad.gain(40f, 16f, 1f)
        near(Touchpad.BASE, slow)
        assertTrue("fast strokes carry further", fast > slow * 1.8f)
        assertTrue("but not without limit", fast <= Touchpad.BASE * 2.21f)
        near(slow * .6f, Touchpad.gain(1f, 16f, Touchpad.speedFactor("slow")))
        assertEquals(1f, Touchpad.speedFactor(null))
        val (dx, dy) = Touchpad.move(30f, -40f, 16f, 3f, 1f) // 10, -13.3 dp
        assertTrue(dx > 0 && dy < 0)
        near(-4f / 3f, dy / dx)
    }

    @Test
    fun modifiersLatchAndLock() {
        val latch = ModifierLatch()
        assertEquals(listOf("KEY_LEFTSHIFT" to true), latch.tap(Mod.SHIFT))
        assertEquals(ModifierLatch.State.LATCHED, latch.state(Mod.SHIFT))
        assertEquals(listOf("KEY_LEFTCTRL" to true), latch.hold(Mod.CTRL))
        assertEquals(emptyList<Pair<String, Boolean>>(), latch.hold(Mod.CTRL))
        assertEquals(setOf(Mod.SHIFT, Mod.CTRL), latch.held())
        assertEquals(setOf("shift", "ctrl"), ModifierLatch.names(latch.held()))
        // A click uses the latched Shift; the locked Ctrl stays down.
        assertEquals(listOf("KEY_LEFTSHIFT" to false), latch.consume())
        assertEquals(ModifierLatch.State.LOCKED, latch.state(Mod.CTRL))
        assertEquals(emptyList<Pair<String, Boolean>>(), latch.consume())
        // Tapping a locked one lets go; tapping a latched one again too.
        assertEquals(listOf("KEY_LEFTCTRL" to false), latch.tap(Mod.CTRL))
        latch.tap(Mod.SUPER)
        assertEquals(listOf("KEY_LEFTMETA" to false), latch.tap(Mod.SUPER))
        assertEquals(setOf("super"), ModifierLatch.names(setOf(Mod.SUPER)))
        latch.tap(Mod.ALT)
        latch.hold(Mod.SHIFT)
        assertEquals(listOf("KEY_LEFTSHIFT" to false, "KEY_LEFTALT" to false), latch.releaseAll())
        assertTrue(latch.held().isEmpty())
    }
}
