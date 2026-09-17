package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The real bytes: `desktop-state.json` is a `GET /v1/state` body taken from a headless Pointbridge desktop with every
 * connection field set (a *Hierarchy + communication* link, two *Communication* pairs, an open question and an agent
 * whose ultracode arguments deny the Workflow tool). It guards against the phone's parser and the desktop's writer
 * drifting apart in a way hand-written fixtures wouldn't catch.
 */
class DesktopStateTest {
    private val snap = Parse.snapshot(JSONObject(read("desktop-state.json")))
    private val team = snap.team

    private fun read(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(name)) { "missing test resource $name" }.use { it.readBytes().decodeToString() }

    @Test
    fun parsesEveryNewField() {
        // Management → UI team is Hierarchy + communication; the rest of the hierarchy is plain.
        assertEquals(listOf("b1"), team.bubble("b2")!!.talk)
        assertEquals(emptyList<String>(), team.bubble("b3")!!.talk)
        // Communication-only pairs, including one between a bubble and its controller's controller.
        assertEquals(listOf("b2" to "b3", "b1" to "b4"), team.peers)
        // The open question.
        assertEquals(1, snap.asks.size)
        val ask = snap.asks.first()
        assertEquals(12, ask.id)
        assertEquals("b2", ask.fromBubble)
        assertEquals("b4", ask.toBubble)
        assertEquals("qa", ask.by)
        assertEquals("answering", ask.state)
        assertEquals("9f2c1d0a7b3e4f55", ask.process)
        assertTrue(ask.question.startsWith("Which endpoint"))
        // The agent editor's warning, and null for everyone else.
        assertTrue(team.agent("ui")!!.warning!!.startsWith("Ultracode needs Claude Code's Workflow tool"))
        assertTrue(team.agents.any { it.warning == null })
    }

    @Test
    fun readsTheConnectionsBack() {
        // Hierarchy + communication keeps its direction and its controller.
        val both = team.connection("b1", "b2")!!
        assertEquals(Team.LinkMode.BOTH, both.mode)
        assertEquals("b1", both.controller)
        // Management → Core team was never given communication.
        assertEquals(Team.LinkMode.HIERARCHY, team.connection("b1", "b3")!!.mode)
        // A Communication pair has no controller and reads the same either way round.
        val talk = team.connection("b4", "b1")!!
        assertEquals(Team.LinkMode.TALK, talk.mode)
        assertNull(talk.controller)
        assertEquals(talk, team.connection("b1", "b4"))
        // Communication is not hierarchy: it never enters below(), so it can't make a loop. UI team and Core team are
        // siblings with a Communication pair, and neither ends up under the other.
        assertTrue("b3" !in team.below("b2"))
        assertTrue("b2" !in team.below("b3"))
        assertNull(team.whyNotParent("b3", "b2")) // so UI team may still be given power over Core team
        assertNotNull(team.whyNotParent("b1", "b4")) // b1 is the main bubble: never controllable
        // b4 is under b1 through the hierarchy (b1 → b3 → b4), which their Communication pair doesn't change.
        assertTrue("b4" in team.below("b1"))
        // Who each bubble's agents may ask.
        assertEquals(listOf("b1", "b3"), team.talkPartners("b2").map { it.id })
        assertEquals(setOf("b2", "b4"), team.talkPartners("b1").map { it.id }.toSet())
        assertEquals(emptyList<String>(), team.talkPartners("b3").filter { it.id == "b1" }.map { it.id })
    }

    @Test
    fun everyConnectionAppearsOnce() {
        val all = team.connections
        assertEquals(all.size, all.map { Team.pair(it.a, it.b) }.distinct().size)
        // 3 controller links (b1→b2, b1→b3, b3→b4) plus 2 Communication pairs.
        assertEquals(5, all.size)
        assertEquals(2, all.count { it.mode == Team.LinkMode.TALK })
        assertEquals(1, all.count { it.mode == Team.LinkMode.BOTH })
    }
}
