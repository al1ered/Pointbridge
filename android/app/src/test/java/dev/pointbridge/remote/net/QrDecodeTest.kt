package dev.pointbridge.remote.net

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

class QrDecodeTest {
    private val pairing = "pointbridge://pair?host=100.68.249.104&port=47821&token=Zk3vQ9mLx2PaT7wE1rYcB5nH0sJ4uD6g&name=copland"

    /** A camera-like Y plane: the code scaled up, off-centre, grey levels with noise, and padded rows. */
    private fun frame(text: String, width: Int, height: Int, rowStride: Int, inverted: Boolean): ByteBuffer {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 420, 420,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4))
        val random = Random(7)
        val plane = ByteArray(rowStride * height)
        val left = 170
        val top = 90
        for (y in 0 until height) {
            for (x in 0 until width) {
                val mx = x - left
                val my = y - top
                val dark = mx in 0 until matrix.width && my in 0 until matrix.height && matrix[mx, my]
                val base = if (dark != inverted) 40 else 210
                plane[y * rowStride + x] = (base + random.nextInt(-18, 19)).coerceIn(0, 255).toByte()
            }
            for (x in width until rowStride) plane[y * rowStride + x] = 0x7f
        }
        return ByteBuffer.wrap(plane)
    }

    @Test
    fun readsAPairingCodeFromAPaddedFrame() {
        val width = 760
        val height = 600
        val y = QrDecode.luminance(frame(pairing, width, height, rowStride = 776, inverted = false), width, height, 776)
        assertEquals(pairing, QrDecode.decode(y, width, height))
    }

    @Test
    fun readsLightOnDarkCodes() {
        val width = 760
        val height = 600
        val y = QrDecode.luminance(frame(pairing, width, height, rowStride = width, inverted = true), width, height, width)
        assertEquals(pairing, QrDecode.decode(y, width, height))
    }

    @Test
    fun returnsNullWithoutACode() {
        val width = 320
        val height = 240
        val y = ByteArray(width * height) { (it % 251).toByte() }
        assertNull(QrDecode.decode(y, width, height))
    }
}
