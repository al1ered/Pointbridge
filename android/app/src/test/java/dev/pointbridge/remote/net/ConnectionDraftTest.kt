package dev.pointbridge.remote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionDraftTest {
    private fun bubble(id: String, name: String, vararg parents: String, talk: List<String> = emptyList()) =
        Bubble(id, name, parents.firstOrNull() ?: "", null, listOf("$id-agent"), 0f, 0f, parents.toList(), talk)

    // Main → Lead → Ui; Lead → Backend; Backend → Search. Ui ~ Render talk.
    private val team = Team(
        "m", false, emptyList(),
        listOf(
            bubble("m", "Main"), bubble("l", "Lead", "m"), bubble("u", "Ui", "l", talk = listOf("l")),
            bubble("b", "Backend", "l"), bubble("s", "Search", "b"), bubble("n", "Render"),
        ),
        listOf("n" to "u"),
    )

    @Test
    fun opensWithCurrentConnections() {
        val d = ConnectionDraft.of(team, "l")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["m"])
        assertEquals(Draft(true, Team.LinkMode.BOTH, false), d.rows["u"])
        assertEquals(listOf("m"), d.order)
        assertFalse(d.changed(team))
        assertEquals("Controls “Lead”", d.detail(team, "m")!!.text)
        assertEquals("Takes jobs from “Lead” · can ask each other", d.detail(team, "u")!!.text)
        assertEquals("Can ask each other for help", ConnectionDraft.of(team, "u").detail(team, "n")!!.text)
        assertNull(d.detail(team, "n"))
    }

    @Test
    fun tickPicksAnAllowedDirection() {
        // Render has no controller: it may control Search.
        val d = ConnectionDraft.of(team, "s").tick(team, "n")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["n"])
        assertEquals(listOf("b", "n"), d.order)
        assertEquals("Controls “Search” · main controller", d.detail(team, "b")!!.text)
        // Main can't be controlled, so ticking a bubble in Main's dialog makes Main control it.
        val main = ConnectionDraft.of(team, "m").tick(team, "n")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, false), main.rows["n"])
        // Search ticked in Lead's dialog: Search is below Lead, so Lead controls it.
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, false), ConnectionDraft.of(team, "l").tick(team, "s").rows["s"])
        // Unticking clears it and drops it from the controller order.
        val off = d.tick(team, "n")
        assertFalse(off.rows["n"]!!.on)
        assertEquals(listOf("b"), off.order)
    }

    @Test
    fun mainBubbleRows() {
        // Main ticked in Search's dialog: Main can control Search (a shared team), and Search can't control Main.
        val d = ConnectionDraft.of(team, "s").tick(team, "m")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["m"])
        assertEquals("The main bubble takes requests from you. Make another bubble main first.", d.swapReason(team, "m"))
        assertEquals(d, d.swap(team, "m")) // refused: unchanged
        assertNull(d.reason(team, "m", Team.LinkMode.BOTH)) // one direction works, so Both can be chosen
        assertEquals(Draft(true, Team.LinkMode.BOTH, true), d.choose(team, "m", Team.LinkMode.BOTH).rows["m"])
    }

    @Test
    fun pendingRowsCantLoopTogether() {
        // In Render's dialog: Search controls Render (pending), Lead controls Render (pending).
        var d = ConnectionDraft.of(team, "n").tick(team, "s").tick(team, "l")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["s"])
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["l"])
        assertEquals(listOf("s", "l"), d.order)
        // Render controlling Lead would loop only through the pending Search row: Lead → Backend → Search → Render.
        assertEquals("That would create a loop: “Render” already reports to “Lead”.", d.swapReason(team, "l"))
        assertNull(ConnectionDraft.of(team, "n").tick(team, "l").swapReason(team, "l"))
        // Render controlling Search is fine, and then Render controlling Lead is too.
        d = d.swap(team, "s")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, false), d.rows["s"])
        assertEquals(listOf("l"), d.order)
        assertNull(d.swapReason(team, "l"))
    }

    @Test
    fun chooseFlipsARefusedDirection() {
        // Render controls Lead, turned into talk; then Search controls Render. Back to Hierarchy, Render can't control
        // Lead any more (Lead → Backend → Search → Render), so Lead controls Render instead.
        var d = ConnectionDraft.of(team, "n").tick(team, "l").swap(team, "l").choose(team, "l", Team.LinkMode.TALK)
        assertEquals(Draft(true, Team.LinkMode.TALK, false), d.rows["l"])
        d = d.tick(team, "s")
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["s"])
        d = d.choose(team, "l", Team.LinkMode.HIERARCHY)
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["l"])
        assertEquals(listOf("s", "l"), d.order)
        assertEquals("Controls “Render” · main controller", d.detail(team, "s")!!.text)
    }

    @Test
    fun chooseKeepsOrFlipsDirection() {
        var d = ConnectionDraft.of(team, "u")
        // Lead → Ui BOTH to TALK and back keeps Lead in control.
        d = d.choose(team, "l", Team.LinkMode.TALK)
        assertEquals(emptyList<String>(), d.order)
        d = d.choose(team, "l", Team.LinkMode.HIERARCHY)
        assertEquals(Draft(true, Team.LinkMode.HIERARCHY, true), d.rows["l"])
        assertEquals(listOf("l"), d.order)
        // Render talk → Both: Render may control Ui; the remembered direction (Ui controls) is fine too, so it stays.
        d = d.choose(team, "n", Team.LinkMode.BOTH)
        assertEquals(Draft(true, Team.LinkMode.BOTH, false), d.rows["n"])
        assertTrue(d.changed(team))
    }

    @Test
    fun saveBody() {
        var d = ConnectionDraft.of(team, "s").tick(team, "n").tick(team, "u").choose(team, "u", Team.LinkMode.TALK)
        d = d.tick(team, "l")
        val body = d.body(team)
        assertEquals("s", body.getString("id"))
        val list = body.getJSONArray("connections")
        val items = List(list.length()) { list.getJSONObject(it) }.map { Triple(it.getString("id"), it.getString("mode"), it.getString("controls")) }
        // Controllers in tick order first (Backend already was, then Render, then Lead), then the rest in bubble order.
        assertEquals(listOf(Triple("b", "hierarchy", "them"), Triple("n", "hierarchy", "them"), Triple("l", "hierarchy", "them"), Triple("u", "talk", "this")), items)
        assertTrue(d.changed(team))
    }
}
