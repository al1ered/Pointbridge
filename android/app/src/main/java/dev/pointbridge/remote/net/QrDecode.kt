package dev.pointbridge.remote.net

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

/** Finds a QR code in a camera frame's brightness plane. Pure JVM, so it's unit tested without a device. */
object QrDecode {
    private val hints = mapOf(
        DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
        DecodeHintType.TRY_HARDER to true,
        DecodeHintType.CHARACTER_SET to "UTF-8",
    )

    /** The code's text, or null when the frame has no readable QR code. */
    fun decode(luminance: ByteArray, width: Int, height: Int): String? {
        val source = PlanarYUVLuminanceSource(luminance, width, height, 0, 0, width, height, false)
        val reader = QRCodeReader()
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            // Light modules on a dark background (a dark-themed screen) only read inverted.
            try {
                reader.reset()
                reader.decode(BinaryBitmap(HybridBinarizer(source.invert())), hints).text
            } catch (_: ReaderException) {
                null
            }
        }
    }

    /** Copies a YUV_420_888 Y plane into a tight width×height array, dropping any row padding. */
    fun luminance(plane: ByteBuffer, width: Int, height: Int, rowStride: Int, into: ByteArray? = null): ByteArray {
        val out = into?.takeIf { it.size == width * height } ?: ByteArray(width * height)
        val buffer = plane.duplicate()
        for (row in 0 until height) {
            buffer.position(row * rowStride)
            buffer.get(out, row * width, width)
        }
        return out
    }
}
