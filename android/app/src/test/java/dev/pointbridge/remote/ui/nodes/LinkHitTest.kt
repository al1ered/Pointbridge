package dev.pointbridge.remote.ui.nodes

import dev.pointbridge.remote.net.Team
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Tapping a connection: which link a touch picks, and how far it may sit from the line (NodesScreen's tap). */
class LinkHitTest {
    private fun conn(a: String, b: String) = Team.Connection(a, b, Team.LinkMode.TALK, null)

    // An X: one link along y = 50, one down x = 50, crossing at (50, 50).
    private val across = LinkHit(floatArrayOf(0f, 50f, 100f, 50f), conn("a", "b"))
    private val down = LinkHit(floatArrayOf(50f, 0f, 50f, 100f), conn("c", "d"))
    private val hits = listOf(across, down)
    private val slop = CanvasController.LINK_SLOP

    @Test
    fun nearestWins() {
        // Right on one line and far along it: that link, not the one it crosses.
        assertEquals(across.conn, nearestLink(hits, 10f, 50f, slop))
        assertEquals(down.conn, nearestLink(hits, 50f, 10f, slop))
        // Near the crossing, the closer line wins either way round.
        assertEquals(across.conn, nearestLink(hits, 44f, 52f, slop))
        assertEquals(down.conn, nearestLink(hits, 52f, 44f, slop))
        assertEquals(across.conn, nearestLink(hits.reversed(), 44f, 52f, slop))
    }

    @Test
    fun onlyWithinAFingersReach() {
        // Just inside the slop, and just outside it.
        assertEquals(across.conn, nearestLink(hits, 10f, 50f + slop - 1f, slop))
        assertNull(nearestLink(hits, 10f, 50f + slop + 1f, slop))
        // Past a link's end it is measured from the end point, not the infinite line.
        assertNull(nearestLink(listOf(across), 120f, 50f, slop))
        assertEquals(across.conn, nearestLink(listOf(across), 100f + slop - 1f, 50f, slop))
        assertEquals(14f, slop, 1e-4f)
    }

    @Test
    fun noLinksNoHit() {
        assertNull(nearestLink(emptyList(), 50f, 50f, slop))
    }
}
