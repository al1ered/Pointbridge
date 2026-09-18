package dev.pointbridge.remote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Stop is an interrupt everywhere (REMOTE.md, /v1/run/stop): every button sends `mode`, so no phone tap can end a CLI
 * by accident. Only a long press, which asks first, sends `"kill"`.
 */
class StopTest {
    @Test
    fun everyShapeCarriesTheMode() {
        // Nothing named: every job, and still an interrupt — this is the tap that used to kill everything.
        val all = Stops.body(StopTarget.Everything)
        assertEquals("interrupt", all.optString("mode"))
        assertFalse(all.has("key") || all.has("agent") || all.has("job"))
        val chat = Stops.body(StopTarget.Chat("bubble:b2"))
        assertEquals("bubble:b2", chat.optString("key"))
        assertEquals("interrupt", chat.optString("mode"))
        val agent = Stops.body(StopTarget.Agent("ui1"))
        assertEquals("ui1", agent.optString("agent"))
        assertFalse(agent.has("key"))
        val job = Stops.body(StopTarget.Job("j3"))
        assertEquals("j3", job.optString("job"))
        assertEquals("interrupt", job.optString("mode"))
    }

    @Test
    fun forceStopIsTheOnlyKill() {
        for (target in listOf(StopTarget.Everything, StopTarget.Chat("k"), StopTarget.Agent("a"), StopTarget.Job("j"))) {
            assertEquals("interrupt", Stops.body(target).optString("mode"))
            assertEquals("kill", Stops.body(target, kill = true).optString("mode"))
        }
        assertEquals("ui1", Stops.body(StopTarget.Agent("ui1"), kill = true).optString("agent"))
    }

    @Test
    fun anOlderDesktopSaysWhatItReallyDoes() {
        val new = setOf("stopModes", "questions")
        assertTrue(Stops.modes(new))
        assertEquals("Stop", Stops.allLabel(new, 1))
        assertEquals("Stop all", Stops.allLabel(new, 3))
        assertNull(Stops.allConfirm(new))
        // 0.9.9 sends no caps but does report jobs, and it already read mode:"interrupt" on an untargeted stop:
        // warning about it would be a lie, so a PC that reports jobs gets the plain label and no confirm.
        assertFalse(Stops.modes(emptySet()))
        assertTrue(Stops.interrupts(emptySet(), concurrent = true))
        assertEquals("Stop", Stops.allLabel(emptySet(), 1, concurrent = true))
        assertEquals("Stop all", Stops.allLabel(emptySet(), 3, concurrent = true))
        assertNull(Stops.allConfirm(emptySet(), concurrent = true))
        // Older than that: no caps, no jobs array, and mode is ignored — so it really does end them.
        assertEquals("Stop all (ends them)", Stops.allLabel(emptySet(), 1))
        assertEquals("Stop all (ends them)", Stops.allLabel(emptySet(), 4))
        assertNotNull(Stops.allConfirm(emptySet()))
        assertTrue(Stops.allConfirm(emptySet())!!.contains("keep their conversations"))
    }
}
