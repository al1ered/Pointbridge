package dev.pointbridge.remote.ui.learn

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownTest {
    private val bold = SpanStyle(fontWeight = FontWeight.Bold)
    private val italic = SpanStyle(fontStyle = FontStyle.Italic)
    private val code = SpanStyle(fontWeight = FontWeight.Light)
    private val styles = MdStyles(bold, italic, code)

    private fun spans(text: String) = mdInline(text, styles).let { a -> a.text to a.spanStyles.map { a.text.substring(it.start, it.end) to it.item } }

    @Test
    fun blocks() {
        val b = mdBlocks("""
            ### Why generics
            A list of
            strings.

            - one
            - two
              continued
            1. first
            2. second

            ```
            int x;
            ```
        """.trimIndent())
        assertEquals(MdBlock.Heading("Why generics"), b[0])
        assertEquals(MdBlock.Paragraph("A list of strings."), b[1])
        assertEquals(MdBlock.Bullets(listOf("one", "two continued"), false), b[2])
        assertEquals(MdBlock.Bullets(listOf("first", "second"), true), b[3])
        assertEquals(MdBlock.Code("int x;"), b[4])
        assertEquals(5, b.size)
    }

    @Test
    fun inlineSpans() {
        assertEquals("Use final here" to listOf("final" to code), spans("Use `final` here"))
        assertEquals("a strong word" to listOf("strong" to bold), spans("a **strong** word"))
        assertEquals("an aside" to listOf("aside" to italic), spans("an *aside*"))
        assertEquals("an aside" to listOf("aside" to italic), spans("an _aside_"))
        // Nested: italic inside bold.
        val (text, list) = spans("**very *much***")
        assertEquals("very much", text)
        assertEquals(listOf("very much" to bold, "much" to italic), list)
    }

    @Test
    fun leavesUnmatchedMarkersAlone() {
        assertEquals("2 * 3 = 6" to emptyList<Pair<String, SpanStyle>>(), spans("2 * 3 = 6"))
        assertEquals("snake_case_name" to emptyList<Pair<String, SpanStyle>>(), spans("snake_case_name"))
        assertEquals("a `tick" to emptyList<Pair<String, SpanStyle>>(), spans("a `tick"))
        assertEquals("*literal*" to emptyList<Pair<String, SpanStyle>>(), spans("\\*literal\\*"))
    }

    @Test
    fun quizRestore() {
        assertEquals(2, quizShown(2, false, 1))
        assertEquals(1, quizShown(null, true, 1))
        assertEquals(null, quizShown(null, false, 1))
        assertEquals(null, quizShown(null, null, 1))
    }

    @Test
    fun numberedListsAfterText() {
        val b = mdBlocks("Steps:\n1. read\n2. write\n\nDone.")
        assertEquals(listOf(MdBlock.Paragraph("Steps:"), MdBlock.Bullets(listOf("read", "write"), true), MdBlock.Paragraph("Done.")), b)
    }

    @Test
    fun diffLines() {
        val d = lineDiff("int a = 1;\nprint(a);\n", "int a = 1;\nint b = 2;\nprint(a + b);")
        assertEquals(listOf(DiffKind.SAME, DiffKind.MINE, DiffKind.THEIRS, DiffKind.THEIRS), d.map { it.first })
        assertEquals(listOf(DiffKind.SAME), lineDiff("x  ", "x").map { it.first })
    }
}
