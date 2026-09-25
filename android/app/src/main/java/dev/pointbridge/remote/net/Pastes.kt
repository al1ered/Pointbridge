package dev.pointbridge.remote.net

/**
 * Long pastes folded into a short placeholder in a chat's composer, the same way the PC does it: the draft shows
 * `[#1 pasted 412 lines]` and the message that goes out carries the text itself, in that place, exactly as it was
 * pasted. Pure logic, so it is unit-testable; one of these per chat, and a chunk lives only as long as the draft.
 */
class Pastes {
    /** One folded paste. [file] is set when the text went beside the message as a file; [local] is that upload's id. */
    data class Chunk(val id: Int, val text: String, val lines: Int, val file: String? = null, val local: Long = 0L) {
        val attached: Boolean get() = file != null
        val chars: Int get() = text.length
    }

    private val chunks = LinkedHashMap<Int, Chunk>()

    /** Ids never come back, so a placeholder left behind can't pick up another paste's text. */
    private var next = 1

    /** The last fold that wants its text uploaded as a file; the composer takes it and starts the upload. */
    private var upload: Chunk? = null

    fun isEmpty() = chunks.isEmpty()

    fun chunk(id: Int) = chunks[id]

    /** The chunks the draft still mentions, in the order they appear in it. */
    fun chunks(draft: String): List<Chunk> =
        TOKEN.findAll(draft).mapNotNull { chunks[it.groupValues[1].toInt()] }.distinct().toList()

    /** Where the placeholders sit in the draft, as start/end pairs. */
    fun spans(draft: String): List<Pair<Int, Int>> =
        TOKEN.findAll(draft).filter { chunks.containsKey(it.groupValues[1].toInt()) }.map { it.range.first to it.range.last + 1 }.toList()

    fun span(draft: String, id: Int): Pair<Int, Int>? =
        TOKEN.findAll(draft).firstOrNull { it.groupValues[1].toInt() == id }?.let { it.range.first to it.range.last + 1 }

    /**
     * One edit of the field, made safe for the chips in it. Android hands over the whole new text, so the change is
     * worked out by what its ends have in common: a big chunk arriving at once is a paste and folds, an edit that
     * clips a placeholder takes all of it, and typing in the middle of one lands after it instead.
     */
    fun edit(old: String, new: String): String {
        if (old == new) return new
        val max = minOf(old.length, new.length)
        var p = 0
        while (p < max && old[p] == new[p]) p++
        var s = 0
        while (s < max - p && old[old.length - 1 - s] == new[new.length - 1 - s]) s++
        var from = p
        var to = old.length - s
        val typed = new.substring(p, new.length - s)
        val inserted = if (folds(typed)) take(typed) else typed
        val spans = spans(old)
        if (from == to) {
            val inside = spans.firstOrNull { from > it.first && from < it.second }
            if (inside != null) return old.substring(0, inside.second) + inserted + old.substring(inside.second)
        }
        for (span in spans) if (span.first < to && from < span.second) {
            from = minOf(from, span.first)
            to = maxOf(to, span.second)
        }
        return old.substring(0, from) + inserted + old.substring(to)
    }

    /**
     * Folds [clipboard] and returns what goes in the field. Line endings are normalised, and nothing else is: tabs and
     * spacing survive all the way to the agent.
     */
    fun take(clipboard: String): String {
        val text = clipboard.replace("\r\n", "\n").replace('\r', '\n')
        if (!folds(text)) return text
        val id = next++
        val chunk = Chunk(id, text, lines(text), if (text.length > FILE_CHARS) "paste-$id.txt" else null)
        chunks[chunk.id] = chunk
        if (chunk.attached) upload = chunk
        return token(chunk)
    }

    /** The fold waiting to be uploaded as a file, taken once. */
    fun claimUpload(): Chunk? = upload.also { upload = null }

    /** Records the upload a file-sized paste ended up as, so removing its chip can take the file with it. */
    fun uploaded(id: Int, local: Long) {
        chunks[id]?.let { chunks[id] = it.copy(local = local) }
    }

    /** The uploads of pastes the draft no longer mentions, so a chip the user deleted takes its file with it. */
    fun orphans(draft: String): List<Long> {
        val kept = chunks(draft).map { it.id }.toSet()
        return chunks.values.filter { it.id !in kept && it.local != 0L }.map { it.local }
    }

    /** Forgets the pastes a sent draft carried, leaving anything folded since it went alone. */
    fun sent(draft: String) { for (chunk in chunks(draft)) chunks.remove(chunk.id) }

    fun clear() { chunks.clear() }

    /** The draft with every placeholder replaced by its text: what the message actually says. */
    fun expand(draft: String): String {
        if (draft.isEmpty()) return ""
        val out = StringBuilder()
        var at = 0
        for (m in TOKEN.findAll(draft)) {
            val chunk = chunks[m.groupValues[1].toInt()] ?: continue
            out.append(draft, at, m.range.first)
            // A paste that went as a file is named, not repeated: the agent opens the file.
            out.append(if (chunk.attached) "(pasted ${label(chunk)})" else chunk.text)
            at = m.range.last + 1
        }
        return out.append(draft, at, draft.length).toString()
    }

    companion object {
        /** A paste is folded once it is this many lines, or this many characters, whichever comes first. */
        const val FOLD_LINES = 6
        const val FOLD_CHARS = 600

        /** Beyond this the text goes as a file beside the message instead of inside it. */
        const val FILE_CHARS = 400_000

        /** A paste bigger than this isn't opened back out into the field. */
        const val UNFOLD_CHARS = 20_000

        const val PREVIEW_LINES = 8
        private const val PREVIEW_COLUMNS = 120

        /** A placeholder: never spans a line, so line starts and ends can't land inside one. */
        private val TOKEN = Regex("""\[#(\d+) pasted [^\[\]\n]{1,80}]""")

        fun folds(text: String?) = text != null && (text.length >= FOLD_CHARS || lines(text) >= FOLD_LINES)

        fun lines(text: String?): Int {
            if (text.isNullOrEmpty()) return 0
            // A trailing newline ends the last line rather than starting another: 412 copied lines read as 412.
            val end = text.length - if (text.last() == '\n') 1 else 0
            var count = 1
            for (i in 0 until end) if (text[i] == '\n') count++
            return count
        }

        fun token(chunk: Chunk) = "[#${chunk.id} pasted ${label(chunk)}]"

        /** "412 lines", "1,820 characters", or "5,120 lines as paste-3.txt" for one that went as a file. */
        fun label(chunk: Chunk): String {
            val size = if (chunk.lines > 1) "${count(chunk.lines)} lines"
            else count(chunk.chars) + if (chunk.chars == 1) " character" else " characters"
            return if (chunk.attached) "$size as ${chunk.file}" else size
        }

        fun meta(chunk: Chunk): String =
            count(chunk.lines) + (if (chunk.lines == 1) " line · " else " lines · ") + count(chunk.chars) + " characters"

        /** First lines of a chunk for its preview, cut so the sheet stays small. */
        fun preview(chunk: Chunk): List<String> =
            chunk.text.split("\n").take(PREVIEW_LINES).map { row ->
                val line = row.replace("\t", "    ")
                if (line.length > PREVIEW_COLUMNS) line.take(PREVIEW_COLUMNS - 1) + "…" else line
            }

        private fun count(n: Int) = String.format("%,d", n)
    }
}
