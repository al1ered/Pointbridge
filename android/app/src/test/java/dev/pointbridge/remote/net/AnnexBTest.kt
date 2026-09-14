package dev.pointbridge.remote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AnnexBTest {
    private val aud = byteArrayOf(0x09, 0xf0.toByte())
    private val sps = byteArrayOf(0x67, 0x42, 0x00, 0x1f)
    private val pps = byteArrayOf(0x68, 0xce.toByte(), 0x3c, 0x80.toByte())
    private fun idr() = byteArrayOf(0x65, 0x88.toByte(), 0x84.toByte(), 0x00, 0x33)
    private fun slice(first: Boolean) = byteArrayOf(0x41, if (first) 0x9a.toByte() else 0x1a, 0x02, 0x03)

    private fun stream(vararg nals: ByteArray, long: Boolean = true): ByteArray =
        nals.fold(ByteArray(0)) { acc, n -> acc + (if (long) byteArrayOf(0, 0, 0, 1) else byteArrayOf(0, 0, 1)) + n }

    @Test
    fun splitsAtDelimitersAcrossChunks() {
        val units = mutableListOf<AnnexB.AccessUnit>()
        val splitter = AnnexB { units += it }
        val bytes = stream(aud, sps, pps, idr(), aud, slice(true), aud, slice(true))
        // Feed one byte at a time: start codes split across reads must still be found.
        for (b in bytes) splitter.feed(byteArrayOf(b))
        splitter.finish()
        assertEquals(3, units.size)
        assertEquals(listOf(9, 7, 8, 5), units[0].types)
        assertTrue(units[0].idr)
        assertEquals(listOf(9, 1), units[1].types)
        assertEquals(listOf(0x41, 0x9a, 0x02, 0x03), units[2].nals[1].map { it.toInt() and 0xff })
    }

    @Test
    fun splitsWithoutDelimiters() {
        val units = mutableListOf<AnnexB.AccessUnit>()
        val splitter = AnnexB { units += it }
        // Two slices of one frame (the second doesn't start at macroblock 0), then a new frame.
        splitter.feed(stream(sps, pps, idr(), slice(false), slice(true), sps, pps, idr(), long = false))
        splitter.finish()
        assertEquals(listOf(listOf(7, 8, 5, 1), listOf(1), listOf(7, 8, 5)), units.map { it.types })
    }

    @Test
    fun bytesUseFourByteStartCodes() {
        val unit = AnnexB.AccessUnit(listOf(sps, pps))
        assertEquals(stream(sps, pps).toList(), unit.bytes().toList())
    }
}
