package dev.pointbridge.remote.ui.explorer

import kotlin.math.abs

/** How a file indents: with tabs, or with [size] spaces per level. */
data class Indentation(val tabs: Boolean, val size: Int) {
    /** What the status strip shows, as IntelliJ does: "4 spaces" or "Tab". */
    val label: String get() = if (tabs) "Tab" else "$size spaces"

    /** One level of indentation, for the Tab key. */
    val unit: String get() = if (tabs) "\t" else " ".repeat(size)

    companion object {
        val DEFAULT = Indentation(false, 4)

        /**
         * Tells the indentation from the text: tabs when more lines start with a tab than with spaces, else the step
         * between neighbouring lines' indents that comes up most (1 is left out: it's the ` * ` of block comments).
         * Files without indented lines get [DEFAULT].
         */
        fun detect(lines: List<String>): Indentation {
            var tabLines = 0
            var spaceLines = 0
            val steps = IntArray(9)
            var previous = 0
            for (line in lines.asSequence().take(4000)) {
                if (line.isBlank()) continue
                if (line[0] == '\t') {
                    tabLines++
                    continue
                }
                val indent = line.indexOfFirst { it != ' ' }.let { if (it < 0) line.length else it }
                if (indent > 0) spaceLines++
                val step = abs(indent - previous)
                if (step in 2..8) steps[step]++
                previous = indent
            }
            if (tabLines > spaceLines) return Indentation(true, 4)
            if (spaceLines == 0) return if (tabLines > 0) Indentation(true, 4) else DEFAULT
            var best = 4
            for (step in 2..8) if (steps[step] > steps[best]) best = step
            return if (steps[best] == 0) DEFAULT else Indentation(false, best)
        }
    }
}
