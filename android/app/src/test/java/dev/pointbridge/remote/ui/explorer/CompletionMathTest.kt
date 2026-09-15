package dev.pointbridge.remote.ui.explorer

import dev.pointbridge.remote.net.Completion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompletionMathTest {
    private fun item(label: String, kind: String = "method", insert: String = label) = Completion(label, insert, kind, null, null)

    @Test
    fun prefixIsTheIdentifierBeforeTheCaret() {
        assertEquals("getNa", CompletionMath.prefixAt("    player.getNa", 16))
        assertEquals("", CompletionMath.prefixAt("    player.", 11))
        assertEquals("x1", CompletionMath.prefixAt("int x1", 6))
        assertEquals("", CompletionMath.prefixAt("", 3))
    }

    @Test
    fun scoresExactPrefixAndHumps() {
        assertEquals(100, CompletionMath.score("size", "size"))
        assertEquals(80, CompletionMath.score("get", "getName"))
        assertEquals(60, CompletionMath.score("GET", "getName"))
        assertEquals(30, CompletionMath.score("gN", "getName"))
        assertEquals(30, CompletionMath.score("sb", "StringBuilder"))
        assertEquals(-1, CompletionMath.score("xyz", "getName"))
    }

    @Test
    fun filterKeepsThePcOrderWithinPrefixMatchesAndDropsTemplatesThatDontStartThat() {
        val items = listOf(item("getName()"), item("gridSize", "field"), item("geometry()"), item("sout", "template"), item("GameState", "class"))
        assertEquals(listOf("getName()", "geometry()"), CompletionMath.filter(items, "ge").map { it.label })
        assertEquals(listOf("gridSize", "GameState"), CompletionMath.filter(items, "GS").map { it.label })
        assertEquals(listOf("sout"), CompletionMath.filter(items, "so").map { it.label })
        // Humps come after real prefixes.
        assertEquals(listOf("gridSize"), CompletionMath.filter(items, "gS").map { it.label }.take(1))
    }

    @Test
    fun nothingLeftToCompleteHidesTheList() {
        assertTrue(CompletionMath.filter(listOf(item("count", "variable")), "count").isEmpty())
        assertEquals(1, CompletionMath.filter(listOf(item("sout", "template")), "sout").size)
    }

    @Test
    fun enterOnlyAcceptsMidWordWhenItWouldChangeSomething() {
        val name = item("name", "variable")
        assertTrue(CompletionMath.enterAccepts(visible = true, typing = true, prefix = "na", selected = name))
        assertFalse(CompletionMath.enterAccepts(visible = true, typing = true, prefix = "name", selected = name))
        assertFalse(CompletionMath.enterAccepts(visible = true, typing = false, prefix = "na", selected = name))
        assertFalse(CompletionMath.enterAccepts(visible = false, typing = true, prefix = "na", selected = name))
        assertTrue(CompletionMath.enterAccepts(visible = true, typing = true, prefix = "sout", selected = item("sout", "template", "System.out.println();")))
    }

    @Test
    fun ghostOnlyWhereTheRestOfTheLineIsBlankOrClosers() {
        assertTrue(CompletionMath.ghostEligible("    return ", 11))
        assertTrue(CompletionMath.ghostEligible("    foo(", 8))
        assertTrue(CompletionMath.ghostEligible("    call(a, );", 12))
        assertFalse(CompletionMath.ghostEligible("    int x = y;", 8))
    }

    @Test
    fun acceptingWordByWord() {
        assertEquals("return", CompletionMath.nextWord("return a + b;"))
        assertEquals(" a", CompletionMath.nextWord(" a + b;"))
        assertEquals(" +", CompletionMath.nextWord(" + b;"))
        assertEquals("\n    ", CompletionMath.nextWord("\n    x++;"))
    }

    @Test
    fun badgesAndNames() {
        assertEquals("heal", CompletionMath.nameOf("heal(int amount)"))
        assertEquals("List", CompletionMath.nameOf("List<String>"))
        assertEquals("m", CompletionMath.badge("method"))
        assertEquals("t", CompletionMath.badge("template"))
        assertEquals(2, CompletionMath.matchLength("getName()", "GE"))
        assertEquals(0, CompletionMath.matchLength("getName()", "nm"))
    }
}
