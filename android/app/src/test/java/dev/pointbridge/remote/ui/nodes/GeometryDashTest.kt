package dev.pointbridge.remote.ui.nodes

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryDashTest {
    private val eps = 1e-3f
    private val straight = FloatArray(22) { i -> if (i % 2 == 0) i / 2 * 10f else 0f } // (0,0) … (100,0), 11 points

    @Test
    fun dashesOnAStraightLine() {
        val pieces = dashes(straight, 6f, 5f)
        // Dash k starts at 11k: nine whole dashes (0…94), then one cut short at the end (99…100).
        assertEquals(10, pieces.size)
        for (k in 0 until 9) {
            assertEquals(6f, polylineLength(pieces[k]), eps)
            assertEquals(11f * k, pieces[k][0], eps)
        }
        assertEquals(1f, polylineLength(pieces[9]), eps)
        assertTrue(pieces.all { it.size >= 4 })
    }

    @Test
    fun dashesFollowCorners() {
        // An L: 10 across, 10 down. A 15-long dash turns the corner and keeps it.
        val l = floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f)
        val pieces = dashes(l, 15f, 2f)
        assertArrayEquals(floatArrayOf(0f, 0f, 10f, 0f, 10f, 5f), pieces[0], eps)
        assertArrayEquals(floatArrayOf(10f, 7f, 10f, 10f), pieces[1], eps)
        assertEquals(1, dashes(straight, 0f, 5f).size)
        assertEquals(0, dashes(floatArrayOf(1f, 1f), 6f, 5f).size)
    }

    @Test
    fun arcPoints() {
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f), arcPoint(straight, 0f), eps)
        assertArrayEquals(floatArrayOf(100f, 0f, 1f, 0f), arcPoint(straight, 100f), eps)
        assertArrayEquals(floatArrayOf(100f, 0f, 1f, 0f), arcPoint(straight, 500f), eps)
        assertArrayEquals(floatArrayOf(55f, 0f, 1f, 0f), arcPoint(straight, 55f), eps)
        val l = floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f)
        assertArrayEquals(floatArrayOf(10f, 5f, 0f, 1f), arcPoint(l, 15f), eps)
        assertEquals(20f, polylineLength(l), eps)
    }

    @Test
    fun slicesAndDistances() {
        val l = floatArrayOf(0f, 0f, 10f, 0f, 10f, 10f)
        assertArrayEquals(floatArrayOf(5f, 0f, 10f, 0f, 10f, 5f), slice(l, 5f, 15f)!!, eps)
        assertNull(slice(l, 7f, 7f))
        assertEquals(3f, distanceToPolyline(l, 5f, 3f), eps)
        assertEquals(2f, distanceToPolyline(l, 12f, 5f), eps)
        assertEquals(5f, distanceToPolyline(l, -3f, 4f), eps)
        assertEquals(0f, easeInOut(0f), eps)
        assertEquals(.5f, easeInOut(.5f), eps)
        assertEquals(1f, easeInOut(1f), eps)
    }
}
