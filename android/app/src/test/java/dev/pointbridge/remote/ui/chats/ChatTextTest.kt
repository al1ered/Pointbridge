package dev.pointbridge.remote.ui.chats

import dev.pointbridge.remote.net.Attachment
import dev.pointbridge.remote.net.Message
import org.junit.Assert.assertEquals
import org.junit.Test

class ChatTextTest {
    private fun file(kind: String, name: String = "x") = Attachment("id$name", name, "", kind, 10, 0, 0)

    @Test
    fun attachmentLabels() {
        assertEquals("", attachmentsLabel(emptyList()))
        assertEquals("Photo", attachmentsLabel(listOf(file("image"))))
        assertEquals("3 photos", attachmentsLabel(List(3) { file("image", "$it") }))
        assertEquals("Video", attachmentsLabel(listOf(file("video"))))
        assertEquals("notes.pdf", attachmentsLabel(listOf(file("file", "notes.pdf"))))
        assertEquals("2 files", attachmentsLabel(listOf(file("image"), file("file", "a.zip"))))
    }

    @Test
    fun previewPrefersText() {
        val shot = listOf(file("image"))
        assertEquals("Look at this", preview(Message(1, "planner", "Planner", "TEXT", 0, "**Look** at this", shot)))
        assertEquals("Photo", preview(Message(1, "planner", "Planner", "TEXT", 0, "  ", shot)))
    }

    @Test
    fun sizes() {
        assertEquals("512 B", formatSize(512))
        assertEquals("2 KB", formatSize(2048))
        assertEquals("12.4 MB", formatSize((12.4 * 1024 * 1024).toLong()))
    }
}
