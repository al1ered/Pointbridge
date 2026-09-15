package dev.pointbridge.remote.ui.explorer

import org.junit.Assert.assertEquals
import org.junit.Test

class IndentationTest {
    @Test
    fun fourSpacesWithBlockComments() {
        val java = """
            package a;
            /**
             * Docs.
             */
            class A {
                void f() {
                    if (x) {
                        y();
                    }
                }
            }
        """.trimIndent().lines()
        assertEquals(Indentation(false, 4), Indentation.detect(java))
        assertEquals("4 spaces", Indentation.detect(java).label)
    }

    @Test
    fun twoSpaces() {
        val yaml = listOf("a:", "  b:", "    c: 1", "  d: 2", "e:", "  - f")
        assertEquals(Indentation(false, 2), Indentation.detect(yaml))
        assertEquals("  ", Indentation.detect(yaml).unit)
    }

    @Test
    fun tabs() {
        val go = listOf("func f() {", "\tif x {", "\t\treturn", "\t}", "}")
        assertEquals("Tab", Indentation.detect(go).label)
        assertEquals("\t", Indentation.detect(go).unit)
    }

    @Test
    fun flatFilesUseTheDefault() {
        assertEquals(Indentation.DEFAULT, Indentation.detect(listOf("one", "two", "")))
        assertEquals(Indentation.DEFAULT, Indentation.detect(emptyList()))
    }
}
