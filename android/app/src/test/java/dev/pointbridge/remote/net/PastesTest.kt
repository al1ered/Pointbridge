package dev.pointbridge.remote.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone composer's paste wrapper: when a paste folds into a chip, how the chip survives editing around it, and what
 * the message says when it goes out.
 */
class PastesTest {
    /** [lines] lines of code with a tab in each, the kind of thing that gets pasted. */
    private fun code(lines: Int) = buildString { for (i in 0 until lines) append("\tint x$i = $i;\n") }

    @Test
    fun `short pastes go in as they are`() {
        val pastes = Pastes()
        assertEquals("hello", pastes.edit("", "hello"))
        assertEquals("a\nb\nc\nd\ne", pastes.edit("", "a\nb\nc\nd\ne"))
        assertTrue(pastes.isEmpty())
    }

    @Test
    fun `a long paste folds to a chip`() {
        val pastes = Pastes()
        val draft = pastes.edit("look at ", "look at " + code(412))
        assertEquals("look at [#1 pasted 412 lines]", draft)
        assertEquals(1, pastes.spans(draft).size)

        // One very long line is counted in characters instead.
        val long = Pastes()
        assertEquals("[#1 pasted 1,820 characters]", long.edit("", "x".repeat(1820)))
    }

    @Test
    fun `typing carries on around a chip`() {
        val pastes = Pastes()
        var draft = pastes.edit("", code(20))
        draft = pastes.edit(draft, draft + " please")
        assertEquals("[#1 pasted 20 lines] please", draft)
        draft = pastes.edit(draft, "hey $draft")
        assertEquals("hey [#1 pasted 20 lines] please", draft)
    }

    @Test
    fun `a backspace anywhere in a chip takes all of it`() {
        val pastes = Pastes()
        val draft = pastes.edit("a ", "a " + code(20)) + " b"
        // Android reports the whole new text: this is what a backspace at the chip's right edge looks like.
        val start = draft.indexOf('[')
        val end = draft.indexOf(']') + 1
        assertEquals("a  b", pastes.edit(draft, draft.substring(0, end - 1) + draft.substring(end)))
        // And a delete at its left edge.
        assertEquals("a  b", pastes.edit(draft, draft.substring(0, start) + draft.substring(start + 1)))
        // Selecting part of it and typing over that takes the whole chip too.
        assertEquals("aZ b", pastes.edit(draft, draft.substring(0, 1) + "Z" + draft.substring(start + 4)))
    }

    @Test
    fun `typing inside a chip lands after it`() {
        val pastes = Pastes()
        val draft = pastes.edit("", code(20)) + "b"
        val at = 5
        val typed = draft.substring(0, at) + "Z" + draft.substring(at)
        assertEquals("[#1 pasted 20 lines]Zb", pastes.edit(draft, typed))
    }

    @Test
    fun `several pastes each get their own chip`() {
        val pastes = Pastes()
        var draft = pastes.edit("", code(10))
        draft = pastes.edit(draft, draft + " then ")
        draft = pastes.edit(draft, draft + code(20))
        assertEquals("[#1 pasted 10 lines] then [#2 pasted 20 lines]", draft)
        assertEquals(2, pastes.chunks(draft).size)

        // Losing the second leaves the first untouched.
        val shorter = pastes.edit(draft, draft.dropLast(1))
        assertEquals("[#1 pasted 10 lines] then ", shorter)
        assertEquals(code(10) + " then ", pastes.expand(shorter))
    }

    @Test
    fun `what goes out is the paste exactly as it came in`() {
        val pasted = code(50) + "\t\tif (x) {\n\t\t\treturn;\n\t\t}\n"
        val pastes = Pastes()
        var draft = pastes.edit("fix this: ", "fix this: $pasted")
        draft = pastes.edit(draft, draft + "\nthanks")
        assertEquals("fix this: $pasted\nthanks", pastes.expand(draft))
        assertTrue("tabs survive — nothing is reformatted", pastes.expand(draft).contains("\t\t\treturn;"))

        // A message that is nothing but a paste keeps its own first tab and last newline.
        val alone = Pastes()
        val only = alone.edit("", pasted)
        assertEquals(pasted, alone.expand(only.trim()))

        // Line endings are the only thing normalised.
        val crlf = Pastes()
        val folded = crlf.edit("", "a\r\nb\r\nc\r\nd\r\ne\r\nf\r\n")
        assertEquals("a\nb\nc\nd\ne\nf\n", crlf.expand(folded))
    }

    @Test
    fun `a chip can be opened back out or dropped`() {
        val pastes = Pastes()
        val draft = pastes.edit("here: ", "here: " + code(10))
        val span = pastes.span(draft, 1)!!
        val shown = draft.substring(0, span.first) + pastes.chunk(1)!!.text + draft.substring(span.second)
        assertEquals("here: " + code(10), shown)
        assertTrue(pastes.spans(shown).isEmpty())
        assertEquals("here: " + code(10), pastes.expand(draft)) // undone in the field, the chip still carries its text

        val other = Pastes()
        val second = other.edit("x ", "x " + code(10))
        val at = other.span(second, 1)!!
        val dropped = second.substring(0, at.first) + second.substring(at.second)
        assertEquals("x ", dropped)
        assertEquals("x ", other.expand(dropped))
        assertEquals("x " + code(10), other.expand(second)) // and comes back whole if the field undoes it
    }

    @Test
    fun `a paste too big for a message goes as a file`() {
        val pastes = Pastes()
        val huge = "y".repeat(Pastes.FILE_CHARS + 1)
        val draft = pastes.edit("read this: ", "read this: $huge")
        assertEquals("read this: [#1 pasted 400,001 characters as paste-1.txt]", draft)
        val upload = pastes.claimUpload()!!
        assertEquals("paste-1.txt", upload.file)
        assertEquals(huge, upload.text)
        assertEquals("read this: (pasted 400,001 characters as paste-1.txt)", pastes.expand(draft))

        pastes.uploaded(upload.id, 7L)
        assertTrue(pastes.orphans(draft).isEmpty())
        // Take the chip out and its file doesn't go either.
        assertEquals(listOf(7L), pastes.orphans("read this: "))
    }

    @Test
    fun `a sent draft is forgotten and a failed one is not`() {
        val pastes = Pastes()
        val draft = pastes.edit("", code(10))
        pastes.sent(draft)
        assertTrue(pastes.isEmpty())
        assertEquals(draft, pastes.expand(draft)) // nothing left to put back: the placeholder is just text now

        val kept = Pastes()
        val second = kept.edit("", code(10))
        assertEquals(code(10), kept.expand(second)) // the send failed, the draft goes back with its chip working
    }

    @Test
    fun `ids never come back`() {
        val pastes = Pastes()
        val first = pastes.edit("", code(10))
        pastes.sent(first)
        val second = pastes.edit("", code(20))
        assertEquals("[#2 pasted 20 lines]", second)
        assertTrue(pastes.chunks(first).isEmpty())
    }
}
