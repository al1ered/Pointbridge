package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionsTest {
    // Router (main) → Lead → Ui, Backend; Backend → Code Search; Ui ~ Render (Communication); Lead → Ui is Both.
    private val stateJson = """{
        "team": {"rootId": "r", "agents": [
            {"id": "router", "name": "Router", "provider": "opencode", "warning": null},
            {"id": "cl", "name": "Claude Lead", "provider": "claude", "effort": "ultracode",
             "warning": "Ultracode needs Claude Code's Workflow tool, but these arguments deny it. Remove \"Workflow\" from permissions.deny in --settings."},
            {"id": "ui1", "name": "UiDesigner1", "provider": "claude"},
            {"id": "bd1", "name": "BackendDev1", "provider": "claude"}],
          "bubbles": [
            {"id": "r", "name": "Router", "parent": "", "parents": [], "members": ["router"]},
            {"id": "l", "name": "Lead", "parent": "r", "parents": ["r"], "talk": [], "members": ["cl"]},
            {"id": "u", "name": "Ui", "parent": "l", "parents": ["l"], "talk": ["l", "nope"], "members": ["ui1"]},
            {"id": "b", "name": "Backend", "parent": "l", "parents": ["l"], "members": ["bd1"]},
            {"id": "s", "name": "Code Search", "parent": "b", "parents": ["b"], "members": []},
            {"id": "n", "name": "Render", "parent": "l", "parents": ["l"], "members": []}],
          "peers": [["n", "u"], ["u", "n"], ["u", "u"], ["x"], ["b", "r"]]},
        "asks": [{"id": 12, "from": "ui1", "fromBubble": "u", "to": "bd1", "toBubble": "b", "by": "bd1",
                  "question": "Which endpoint returns the chunk list?", "state": "answering", "startedAt": 5, "process": "9f2c"}]
    }"""

    private val snap = Parse.snapshot(JSONObject(stateJson))
    private val team = snap.team

    @Test
    fun parsesNewFields() {
        assertEquals(listOf("l"), team.bubble("u")!!.talk) // an id that isn't a controller is dropped
        assertEquals(emptyList<String>(), team.bubble("b")!!.talk)
        assertEquals(listOf("n" to "u", "b" to "r"), team.peers) // each pair once, smaller id first; bad entries skipped
        assertNull(team.agent("router")!!.warning)
        assertTrue(team.agent("cl")!!.warning!!.startsWith("Ultracode needs"))
        val ask = snap.asks.single()
        assertEquals(12, ask.id)
        assertEquals("answering", ask.state)
        assertEquals("9f2c", ask.process)
        assertEquals("b", ask.toBubble)
        val ended = Parse.askEnded(JSONObject("""{"id":12,"state":"answered","from":"ui1","fromBubble":"u","to":"bd1","toBubble":"b","by":"bd1","endedAt":9}"""))
        assertEquals(AskEnded(12, "answered", "ui1", "u", "bd1", "b", "bd1", 9), ended)
    }

    @Test
    fun olderDesktopsSendNone() {
        val old = Parse.snapshot(JSONObject("""{"team":{"rootId":"r","agents":[{"id":"a"}],"bubbles":[{"id":"r","parent":""},{"id":"c","parent":"r"}]}}"""))
        assertEquals(emptyList<Pair<String, String>>(), old.team.peers)
        assertEquals(emptyList<String>(), old.team.bubble("c")!!.talk)
        assertEquals(emptyList<Ask>(), old.asks)
        assertNull(old.team.agent("a")!!.warning)
        assertEquals(Team.LinkMode.HIERARCHY, old.team.connection("r", "c")!!.mode)
        assertEquals(emptyList<Ask>(), Parse.snapshot(JSONObject("{}")).asks)
    }

    @Test
    fun connectionModesBothWays() {
        val both = team.connection("l", "u")!!
        assertEquals(Team.LinkMode.BOTH, both.mode)
        assertEquals("l", both.controller)
        assertEquals(both, team.connection("u", "l"))
        assertEquals(Team.Connection("l", "b", Team.LinkMode.HIERARCHY, "l"), team.connection("b", "l"))
        // Communication pairs read the same either way, in bubble order.
        assertEquals(Team.Connection("u", "n", Team.LinkMode.TALK, null), team.connection("n", "u"))
        assertEquals(Team.Connection("u", "n", Team.LinkMode.TALK, null), team.connection("u", "n"))
        // A talk pair with the main bubble is fine.
        assertEquals(Team.Connection("r", "b", Team.LinkMode.TALK, null), team.connection("b", "r"))
        assertNull(team.connection("u", "b"))
        assertNull(team.connection("u", "u"))
        assertNull(team.connection("u", "missing"))
        assertTrue(Team.LinkMode.BOTH.controls && Team.LinkMode.BOTH.talks)
        assertFalse(Team.LinkMode.TALK.controls)
        assertFalse(Team.LinkMode.HIERARCHY.talks)
    }

    @Test
    fun connectionsOfOrder() {
        // Controllers first (parents order), then bubbles it controls (bubble order), then peers.
        assertEquals(listOf("r", "u", "b", "n"), team.connectionsOf("l").map { it.other("l") })
        assertEquals(listOf("l", "n"), team.connectionsOf("u").map { it.other("u") })
        assertEquals(listOf("l", "s", "r"), team.connectionsOf("b").map { it.other("b") })
        val shared = team.copy(bubbles = team.bubbles.map { if (it.id == "s") it.copy(parents = listOf("n", "b")) else it })
        assertEquals(listOf("n", "b"), shared.connectionsOf("s").map { it.other("s") })
        // Every connection once.
        assertEquals(7, team.connections.size)
        assertEquals(2, team.connections.count { it.mode == Team.LinkMode.TALK })
        assertEquals(listOf("l", "n"), team.talkPartners("u").map { it.id })
        assertEquals(listOf("u"), team.talkPartners("l").map { it.id })
    }

    @Test
    fun whyNotParentWording() {
        assertNull(team.whyNotParent("s", "u"))
        assertEquals("A bubble cannot report to itself.", team.whyNotParent("u", "u"))
        assertEquals("The main bubble takes requests from you. Make another bubble main first.", team.whyNotParent("r", "u"))
        assertEquals("That would create a loop: “Code Search” already reports to “Lead”.", team.whyNotParent("l", "s"))
        assertEquals("That bubble no longer exists.", team.whyNotParent("u", "gone"))
    }

    @Test
    fun talkNeverCountsAsHierarchy() {
        // Code Search talking with its controller's controller: allowed, and nothing below changes.
        val talking = team.withConnections("s", listOf(Team.Edge("b", Team.LinkMode.HIERARCHY, true), Team.Edge("l", Team.LinkMode.TALK, false)))
        assertEquals(Team.LinkMode.TALK, talking.connection("s", "l")!!.mode)
        for (b in team.bubbles) assertEquals(team.below(b.id), talking.below(b.id))
        assertEquals(team.whyNotParent("l", "s"), talking.whyNotParent("l", "s"))
    }

    @Test
    fun withoutAndWithConnections() {
        val apart = team.without("u", "l")
        assertNull(apart.connection("l", "u"))
        assertEquals(emptyList<String>(), apart.bubble("u")!!.parents)
        assertEquals(emptyList<String>(), apart.bubble("u")!!.talk)
        assertNull(team.without("u", "n").connection("u", "n"))
        // Reversing Lead → Backend is only possible once that link is gone.
        assertTrue(team.whyNotParent("l", "b")!!.contains("loop"))
        assertNull(team.without("l", "b").whyNotParent("l", "b"))

        val next = team.withConnections("u", listOf(
            Team.Edge("b", Team.LinkMode.BOTH, true), Team.Edge("l", Team.LinkMode.HIERARCHY, true), Team.Edge("s", Team.LinkMode.TALK, false),
        ))
        assertEquals(listOf("b", "l"), next.bubble("u")!!.parents)
        assertEquals(listOf("b"), next.bubble("u")!!.talk)
        assertEquals("b", next.bubble("u")!!.parent)
        assertEquals(Team.LinkMode.TALK, next.connection("u", "s")!!.mode)
        assertNull(next.connection("u", "n")) // left out: disconnected
        assertEquals(Team.Connection("r", "b", Team.LinkMode.TALK, null), next.connection("r", "b")) // others untouched
        val controlling = team.withConnections("u", listOf(Team.Edge("s", Team.LinkMode.HIERARCHY, false)))
        assertEquals(listOf("b", "u"), controlling.bubble("s")!!.parents)
    }
}
