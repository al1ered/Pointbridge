package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalTest {
    private val screen = JSONObject(
        """{"cols":10,"rows":3,"cursor":{"x":2,"y":1,"visible":true},"alt":false,"title":"~/p - fish","scrollback":7,
           "lines":[[],[["ab",4,-1,1],["漢",-1,16777216,64],["cd",16777471,196,24]],[["x",-1,-1,128]]]}""",
    )

    @Test
    fun decodesRuns() {
        val f = TermParse.screen(screen)
        assertEquals(10, f.cols)
        assertEquals(3, f.lines.size)
        assertTrue(f.lines[0].isEmpty())
        val row = f.lines[1]
        assertEquals(TermRun("ab", 4, -1, TermRun.BOLD), row[0])
        assertEquals(2, row[0].cells)
        assertEquals(2, row[1].cells) // one wide character, two cells
        assertEquals(TermRun.TRUECOLOR, row[1].bg) // 24-bit black
        assertEquals(TermRun.UNDERLINE or TermRun.INVERSE, row[2].flags)
        assertEquals(TermCursor(2, 1, true), f.cursor)
        assertEquals(7, f.scrollback)
        assertEquals("ab漢cd", f.text(1))
        assertEquals("", f.text(2)) // invisible text copies as blanks, trimmed
    }

    @Test
    fun appliesChangedRowsOnly() {
        val f = TermParse.screen(screen)
        val next = f.apply(JSONObject("""{"cursor":{"x":0,"y":2,"visible":false},"scrollback":9,"lines":{"0":[["hi",2,-1,0]],"9":[["out of range",-1,-1,0]]}}"""))
        assertEquals("hi", next.text(0))
        assertSame(f.lines[1], next.lines[1])
        assertEquals(TermCursor(0, 2, false), next.cursor)
        assertEquals(9, next.scrollback)
        assertEquals("~/p - fish", next.title) // unchanged when absent
        assertEquals(3, next.lines.size)
    }

    @Test
    fun skipsMalformedRuns() {
        val line = TermParse.line(org.json.JSONArray("""[["ok",-1,-1,0], "junk", [], ["",1,1,0], ["z"]]"""))
        assertEquals(listOf(TermRun("ok", -1, -1, 0), TermRun("z", -1, -1, 0)), line)
    }

    @Test
    fun readsTerminalsState() {
        val t = TermParse.terminals(JSONObject("""{"enabled":true,"sessions":[{"id":"t1","title":"a","cwd":"/h","cols":90,"rows":25,"running":false,"exit":5,"created":3},{"id":"t2","exit":null}]}"""))
        assertTrue(t.enabled)
        assertEquals(TerminalSession("t1", "a", "/h", 90, 25, false, 5, 3), t.sessions[0])
        assertNull(t.sessions[1].exit)
        assertTrue(t.sessions[1].running)
        assertFalse(TermParse.terminals(JSONObject("{}")).enabled)
    }

    @Test
    fun xtermTable() {
        assertEquals(0x000000, TermColors.xterm(16))
        assertEquals(0xffffff, TermColors.xterm(231))
        assertEquals(0x5f87af, TermColors.xterm(67)) // 16 + 36*1 + 6*2 + 3
        assertEquals(0x080808, TermColors.xterm(232))
        assertEquals(0xeeeeee, TermColors.xterm(255))
        assertTrue(TermColors.isTrue(TermRun.TRUECOLOR + 0x123456))
        assertEquals(0x123456, TermColors.trueRgb(TermRun.TRUECOLOR + 0x123456))
    }
}
