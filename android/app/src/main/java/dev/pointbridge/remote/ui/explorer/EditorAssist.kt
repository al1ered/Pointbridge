package dev.pointbridge.remote.ui.explorer

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.net.CodePlace
import dev.pointbridge.remote.net.Completion
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.EditorKeyEvent
import io.github.rosemoe.sora.event.KeyBindingEvent
import io.github.rosemoe.sora.event.ScrollEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection

/** The pure rules behind the phone's completion list and ghost text (unit-tested). */
object CompletionMath {
    fun identifierPart(c: Char) = c == '_' || c == '$' || c.isLetterOrDigit()

    /** The identifier being typed right before [col] in [line]. */
    fun prefixAt(line: String, col: Int): String {
        val end = col.coerceIn(0, line.length)
        var start = end
        while (start > 0 && identifierPart(line[start - 1])) start--
        return line.substring(start, end)
    }

    /** An item's name: "getName()" gives "getName", "heal(int amount)" gives "heal". */
    fun nameOf(label: String): String = label.takeWhile { it != '(' && it != ' ' && it != '<' && it != '[' }

    /** How well [prefix] matches [name]: -1 not at all; exact 100, case-exact prefix 80, prefix 60, camel humps 30. */
    fun score(prefix: String, name: String): Int {
        if (prefix.isEmpty()) return 50
        if (name.length < prefix.length) return -1
        if (name == prefix) return 100
        if (name.startsWith(prefix)) return 80
        if (name.regionMatches(0, prefix, 0, prefix.length, ignoreCase = true)) return 60
        return if (humps(prefix, name)) 30 else -1
    }

    private fun humps(prefix: String, name: String): Boolean {
        if (prefix[0].lowercaseChar() != name[0].lowercaseChar()) return false
        var p = 1
        var n = 1
        while (p < prefix.length) {
            val want = prefix[p]
            if (n < name.length && name[n].lowercaseChar() == want.lowercaseChar() && !want.isUpperCase()) { p++; n++; continue }
            var next = -1
            for (k in n until name.length) {
                val ch = name[k]
                val wordStart = ch.isUpperCase() || (k > 0 && name[k - 1] == '_')
                if (wordStart && ch.lowercaseChar() == want.lowercaseChar()) { next = k; break }
            }
            if (next < 0) return false
            n = next + 1
            p++
        }
        return true
    }

    /**
     * The PC's items for what is typed now: better matches first, the PC's order within a match (it already puts locals
     * and the file's own names before the JDK). Templates show only for a prefix of their abbreviation. An item that is
     * exactly what's typed is dropped when it's the only one: there's nothing left to complete.
     */
    fun filter(items: List<Completion>, prefix: String): List<Completion> {
        val scored = items.mapIndexedNotNull { i, item ->
            val name = if (item.kind == "template") item.label else nameOf(item.label)
            val s = score(prefix, name)
            if (s < 0 || (item.kind == "template" && s < 60)) null else Triple(item, s, i)
        }
        val out = scored.sortedWith(compareByDescending<Triple<Completion, Int, Int>> { if (it.second >= 60) 1 else 0 }.thenBy { it.third }).map { it.first }
        return if (out.size == 1 && nameOf(out[0].insert) == prefix && out[0].kind != "template") emptyList() else out
    }

    /** The part of [label] that [prefix] matched, for highlighting (a prefix match only), else null. */
    fun matchLength(label: String, prefix: String): Int =
        if (prefix.isNotEmpty() && label.regionMatches(0, prefix, 0, prefix.length, ignoreCase = true)) prefix.length else 0

    /** Ghost text may be asked for: after the caret the line is blank or only closers (the desktop's rule). */
    fun ghostEligible(line: String, col: Int): Boolean {
        val rest = line.substring(col.coerceIn(0, line.length))
        return rest.isBlank() || rest.trim().all { it in ")]}>;,\"'`" }
    }

    /** A suggestion's next word, for accepting word by word: leading spaces, then an identifier or one other character. */
    fun nextWord(s: String): String {
        var i = 0
        while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
        if (i < s.length && s[i] == '\n') {
            i++
            while (i < s.length && (s[i] == ' ' || s[i] == '\t')) i++
            return s.substring(0, i)
        }
        if (i < s.length && Character.isJavaIdentifierPart(s[i])) {
            while (i < s.length && Character.isJavaIdentifierPart(s[i])) i++
        } else if (i < s.length) i++
        return s.substring(0, i)
    }

    /** Enter takes the selected item only while the user is mid-word and it would change what's there. */
    fun enterAccepts(visible: Boolean, typing: Boolean, prefix: String, selected: Completion?): Boolean =
        visible && typing && prefix.isNotEmpty() && selected != null && (selected.kind == "template" || nameOf(selected.insert) != prefix)

    /** A one- or two-letter badge for an item's kind. */
    fun badge(kind: String): String = when (kind) {
        "method", "function" -> "m"
        "class" -> "c"
        "interface" -> "i"
        "enum" -> "e"
        "field", "property" -> "f"
        "variable" -> "v"
        "constant" -> "k"
        "keyword" -> "kw"
        "template", "snippet" -> "t"
        "module" -> "p"
        else -> "ab"
    }
}

/** A suggestion drawn after the caret: [text] would be inserted at [line]:[col]. */
data class Ghost(val line: Int, val col: Int, val text: String)

/** Sora's editor with ghost text drawn in its own frame, so it scrolls, zooms and wraps with the code. */
class GhostCodeEditor(context: Context) : CodeEditor(context) {
    var ghost: Ghost? = null
        set(value) { field = value; invalidate() }
    var ghostColor: Int = android.graphics.Color.GRAY
    var plateColor: Int = android.graphics.Color.BLACK
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val platePaint = Paint()

    /** Where the first line of the ghost ends, in this view's pixels (for the accept chip), or null. */
    fun ghostEnd(): Pair<Float, Float>? {
        val g = ghost ?: return null
        if (g.line >= text.lineCount || g.col > text.getColumnCount(g.line)) return null
        prepare()
        val first = g.text.substringBefore('\n').replace("\t", "    ")
        return (getCharOffsetX(g.line, g.col) + ghostPaint.measureText(first)) to getCharOffsetY(g.line, g.col)
    }

    private fun prepare() {
        ghostPaint.typeface = typefaceText
        ghostPaint.textSize = textSizePx
        ghostPaint.color = ghostColor
        platePaint.color = plateColor
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val g = ghost ?: return
        if (g.line >= text.lineCount || g.col > text.getColumnCount(g.line)) return
        prepare()
        val lines = g.text.replace("\t", "    ").split('\n')
        val bottom = getCharOffsetY(g.line, g.col)
        val descent = (getRowBottom(0) - getRowBaseline(0)).toFloat()
        canvas.drawText(lines[0], getCharOffsetX(g.line, g.col), bottom - descent, ghostPaint)
        if (lines.size > 1) {
            val rowHeight = rowHeight.toFloat()
            val lineStart = getCharOffsetX(g.line, 0)
            // Later lines sit on a plate over the code below until accepted, so nothing shifts.
            canvas.drawRect(measureTextRegionOffset(), bottom, width.toFloat(), bottom + rowHeight * (lines.size - 1), platePaint)
            for (i in 1 until lines.size) canvas.drawText(lines[i], lineStart, bottom + rowHeight * i - descent, ghostPaint)
        }
    }
}

/**
 * Completion and ghost text for one editor: an IntelliJ-like list the phone draws itself (so it never floats over sheets
 * or the bottom bars) from the PC's `/v1/complete`, and grey AI suggestions from `/v1/complete/inline`.
 */
class EditorAssist(
    val editor: GhostCodeEditor,
    private val remote: Remote,
    private val place: CodePlace?,
    private val scope: CoroutineScope,
    private val inlineOn: () -> Boolean,
) {
    var items by mutableStateOf<List<Completion>>(emptyList())
        private set
    var selected by mutableIntStateOf(0)
    /** Bumps when the popup should be placed again (typing moved the caret, the editor scrolled to show it). */
    var layout by mutableIntStateOf(0)
        private set
    var ghostShown by mutableStateOf(false)
        private set
    /** Ctrl+Enter on a hardware keyboard. */
    var onRun: (() -> Unit)? = null

    /** Off while a sheet covers the editor: nothing pops up and nothing is asked. */
    var suspended = false
        set(value) {
            field = value
            if (value) dismissAll()
        }

    val visible get() = items.isNotEmpty()

    private var raw: List<Completion> = emptyList()
    private var prefix = ""
    private var typing = false
    private var applying = false
    private var listJob: Job? = null
    private var ghostJob: Job? = null
    private var generation = 0
    private var ghostGeneration = 0
    @Volatile private var listConn: HttpURLConnection? = null
    @Volatile private var ghostConn: HttpURLConnection? = null
    private val kotlin = (place as? CodePlace.Project)?.path?.let { it.endsWith(".kt") || it.endsWith(".kts") } ?: false

    init {
        editor.subscribeEvent(ContentChangeEvent::class.java) { e, _ -> onContent(e) }
        editor.subscribeEvent(SelectionChangeEvent::class.java) { e, _ ->
            if (applying) return@subscribeEvent
            when (e.cause) {
                SelectionChangeEvent.CAUSE_TEXT_MODIFICATION, SelectionChangeEvent.CAUSE_IME, SelectionChangeEvent.CAUSE_KEYBOARD_OR_CODE ->
                    if (e.isSelected) dismissAll()
                else -> dismissAll()
            }
        }
        editor.subscribeEvent(ScrollEvent::class.java) { e, _ ->
            if (e.cause == ScrollEvent.CAUSE_USER_DRAG || e.cause == ScrollEvent.CAUSE_USER_FLING) dismissList() else layout++
        }
        val keys: (EditorKeyEvent) -> Unit = { e -> onKey(e) }
        editor.subscribeEvent(EditorKeyEvent::class.java) { e, _ -> keys(e) }
        editor.subscribeEvent(KeyBindingEvent::class.java) { e, _ -> keys(e) }
    }

    // ── Typing ────────────────────────────────────────────────────────────

    private fun onContent(e: ContentChangeEvent) {
        if (applying) return
        if (e.isCausedByUndoManager || e.action == ContentChangeEvent.ACTION_SET_NEW_TEXT) { dismissAll(); return }
        clearGhost()
        if (suspended || place == null || !editor.isEditable) { dismissList(); return }
        val text = e.changedText.toString()
        if (e.action == ContentChangeEvent.ACTION_INSERT) {
            if (text.startsWith("\n") && CompletionMath.enterAccepts(visible, typing, prefix, items.getOrNull(selected))) {
                // Enter while choosing: take the item instead of the new line the keyboard just typed.
                val item = items[selected]
                val start = e.changeStart
                val end = e.changeEnd
                editor.post {
                    applying = true
                    try { editor.text.delete(start.line, start.column, end.line, end.column) } finally { applying = false }
                    accept(item)
                }
                return
            }
            when {
                text.length == 1 && CompletionMath.identifierPart(text[0]) -> typed(false)
                text == "." -> typed(true)
                text.length > 1 && text.all(CompletionMath::identifierPart) -> typed(false) // a keyboard committing a word
                else -> dismissList()
            }
        } else {
            val line = editor.text.getLineString(editor.cursor.leftLine)
            val now = CompletionMath.prefixAt(line, editor.cursor.leftColumn)
            if (visible && now.isNotEmpty()) { prefix = now; refilter(); request(40) } else dismissList()
        }
        scheduleGhost()
    }

    private fun typed(dot: Boolean) {
        val cursor = editor.cursor
        prefix = if (dot) "" else CompletionMath.prefixAt(editor.text.getLineString(cursor.leftLine), cursor.leftColumn)
        typing = !dot
        layout++
        if (!dot && visible) refilter()
        request(if (dot) 150 else 50)
    }

    private fun refilter() {
        val next = CompletionMath.filter(raw, prefix)
        items = next
        selected = 0
    }

    private fun request(wait: Long) {
        val where = place ?: return
        listJob?.cancel()
        abort(listConn)
        val gen = ++generation
        listJob = scope.launch {
            delay(wait)
            val cursor = editor.cursor
            val line = cursor.leftLine
            val col = cursor.leftColumn
            val text = editor.text.toString()
            val taken = where.snapshot()
            val answer = withContext(Dispatchers.IO) { remote.completeBlocking(taken, text, line, col) { listConn = it } }
            if (gen != generation || suspended) return@launch
            val lineText = editor.text.getLineString(editor.cursor.leftLine)
            prefix = CompletionMath.prefixAt(lineText, editor.cursor.leftColumn)
            raw = answer?.second?.takeIf { it.isNotEmpty() } ?: localItems(text, prefix)
            if (prefix.isEmpty() && !lineText.substring(0, editor.cursor.leftColumn.coerceAtMost(lineText.length)).trimEnd().endsWith(".")) { dismissList(); return@launch }
            refilter()
            if (visible) clearGhost()
        }
    }

    /** When the PC doesn't answer: words already in the file and the language's keywords. */
    private fun localItems(text: String, prefix: String): List<Completion> {
        if (prefix.length < 2) return emptyList()
        val words = Regex("[A-Za-z_$][A-Za-z0-9_$]{2,}").findAll(text).map { it.value }.filter { it != prefix }.toSet()
        return (words + JAVA_KEYWORDS).filter { CompletionMath.score(prefix, it) >= 0 }.take(40)
            .map { Completion(it, it, if (it in JAVA_KEYWORDS) "keyword" else "word", null, null) }
    }

    // ── Accepting ─────────────────────────────────────────────────────────

    fun accept(item: Completion) {
        val cursor = editor.cursor
        val line = cursor.leftLine
        val col = cursor.leftColumn
        val typed = CompletionMath.prefixAt(editor.text.getLineString(line), col).length
        applying = true
        try {
            applyCompletion(editor, item, item.replace ?: typed, line, col, kotlin)
        } finally {
            applying = false
        }
        dismissList()
    }

    /** Tab (the symbol bar's key or a keyboard's): the list's item, else the ghost text, else four spaces. */
    fun tab() {
        when {
            visible -> accept(items[selected.coerceIn(0, items.lastIndex)])
            editor.ghost != null -> acceptGhost()
            editor.isEditable -> editor.insertText("    ", 4)
        }
    }

    /** A key from the symbol bar. */
    fun symbol(s: String) {
        if (s == "\t") tab() else if (editor.isEditable) editor.insertText(s, s.length)
    }

    fun acceptGhost() {
        val g = editor.ghost ?: return
        insertAt(g.line, g.col, g.text)
        clearGhost()
    }

    fun acceptGhostWord() {
        val g = editor.ghost ?: return
        val word = CompletionMath.nextWord(g.text)
        if (word.isEmpty()) return
        insertAt(g.line, g.col, word)
        val rest = g.text.substring(word.length)
        val c = editor.cursor
        editor.ghost = if (rest.isBlank()) null else Ghost(c.leftLine, c.leftColumn, rest)
        ghostShown = editor.ghost != null
    }

    private fun insertAt(line: Int, col: Int, s: String) {
        applying = true
        try {
            editor.text.insert(line, col, s)
            val breaks = s.count { it == '\n' }
            val endCol = if (breaks == 0) col + s.length else s.length - s.lastIndexOf('\n') - 1
            editor.setSelection(line + breaks, endCol)
        } finally {
            applying = false
        }
    }

    // ── Ghost text ────────────────────────────────────────────────────────

    private fun scheduleGhost() {
        ghostJob?.cancel()
        abort(ghostConn)
        val where = place ?: return
        if (!inlineOn() || suspended || !editor.isEditable) return
        val gen = ++ghostGeneration
        ghostJob = scope.launch {
            delay(250)
            val c = editor.cursor
            if (c.isSelected || visible) return@launch
            val line = c.leftLine
            val col = c.leftColumn
            if (!CompletionMath.ghostEligible(editor.text.getLineString(line), col)) return@launch
            val text = editor.text.toString()
            val taken = where.snapshot()
            val answer = withContext(Dispatchers.IO) { remote.inlineBlocking(taken, text, line, col, null) { ghostConn = it } }
            val now = editor.cursor
            if (gen != ghostGeneration || suspended || visible || now.leftLine != line || now.leftColumn != col || now.isSelected) return@launch
            if (!answer.isNullOrBlank()) {
                editor.ghost = Ghost(line, col, answer)
                ghostShown = true
            }
        }
    }

    private fun clearGhost() {
        ghostJob?.cancel()
        abort(ghostConn)
        ghostGeneration++
        if (editor.ghost != null) editor.ghost = null
        ghostShown = false
    }

    // ── Keys, dismissing ──────────────────────────────────────────────────

    private fun onKey(e: EditorKeyEvent) {
        if (e.eventType != EditorKeyEvent.Type.DOWN) return
        fun take() { e.markAsConsumed(); e.intercept() }
        when {
            e.keyCode == KeyEvent.KEYCODE_ENTER && e.isCtrlPressed -> { onRun?.invoke(); take() }
            visible && e.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> { selected = (selected + 1) % items.size; typing = true; take() }
            visible && e.keyCode == KeyEvent.KEYCODE_DPAD_UP -> { selected = (selected - 1 + items.size) % items.size; typing = true; take() }
            visible && (e.keyCode == KeyEvent.KEYCODE_TAB || (e.keyCode == KeyEvent.KEYCODE_ENTER && CompletionMath.enterAccepts(true, typing, prefix, items.getOrNull(selected)))) -> { accept(items[selected]); take() }
            visible && e.keyCode == KeyEvent.KEYCODE_ESCAPE -> { dismissList(); take() }
            editor.ghost != null && e.keyCode == KeyEvent.KEYCODE_TAB -> { acceptGhost(); take() }
            editor.ghost != null && e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && e.isCtrlPressed -> { acceptGhostWord(); take() }
            editor.ghost != null && e.keyCode == KeyEvent.KEYCODE_ESCAPE -> { clearGhost(); take() }
        }
    }

    fun dismissList() {
        listJob?.cancel()
        abort(listConn)
        generation++
        if (items.isNotEmpty()) items = emptyList()
        typing = false
    }

    fun dismissAll() {
        dismissList()
        clearGhost()
    }

    /** Back: closes the list, then the ghost text; false when there was nothing to close. */
    fun back(): Boolean = when {
        visible -> { dismissList(); true }
        editor.ghost != null -> { clearGhost(); true }
        else -> false
    }

    fun release() {
        dismissAll()
    }

    private fun abort(conn: HttpURLConnection?) {
        if (conn == null) return
        scope.launch(Dispatchers.IO) { runCatching { conn.disconnect() } }
    }

    companion object {
        private val JAVA_KEYWORDS = setOf(
            "abstract", "boolean", "break", "byte", "case", "catch", "char", "class", "continue", "default", "double", "else", "enum",
            "extends", "final", "finally", "float", "for", "if", "implements", "import", "instanceof", "int", "interface", "long",
            "new", "null", "package", "private", "protected", "public", "record", "return", "short", "static", "super", "switch",
            "this", "throw", "throws", "try", "var", "void", "while", "yield",
        )
    }
}

/** Replaces [replace] characters before the caret with the item, puts the caret where the PC says and adds its import. */
fun applyCompletion(editor: CodeEditor, item: Completion, replace: Int, line: Int, column: Int, kotlin: Boolean) {
    val text = editor.text
    val start = (column - replace).coerceAtLeast(0)
    // A postfix template's expression may start on the line's beginning or earlier text on the same line only.
    if (column > start) text.delete(line, start, line, column)
    text.insert(line, start, item.insert)
    val at = (item.caret ?: item.insert.length).coerceIn(0, item.insert.length)
    val before = item.insert.substring(0, at)
    val breaks = before.count { it == '\n' }
    editor.setSelection(line + breaks, if (breaks == 0) start + at else at - before.lastIndexOf('\n') - 1)
    val import = item.import ?: return
    val statement = "import $import" + if (kotlin) "" else ";"
    var after = -1
    for (i in 0 until text.lineCount) {
        val l = text.getLineString(i).trim()
        if (l == statement || l == "import $import") return
        if (l.startsWith("package ") || l.startsWith("import ")) after = i
        else if (l.isNotEmpty() && !l.startsWith("//") && !l.startsWith("/*") && !l.startsWith("*") && after >= 0 && i > after + 1) break
    }
    text.insert(after + 1, 0, (if (after >= 0 && text.getLineString(after).trim().startsWith("package ")) "\n" else "") + statement + "\n")
}

/** The completion list and the ghost text's accept chip, drawn over the editor inside its own box. */
@Composable
fun EditorAssistLayer(assist: EditorAssist, modifier: Modifier = Modifier) {
    val p = pal
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize()) {
        val boxW = with(density) { maxWidth.toPx() }
        val boxH = with(density) { maxHeight.toPx() }
        val items = assist.items
        @Suppress("UNUSED_EXPRESSION") assist.layout
        if (items.isNotEmpty()) {
            val editor = assist.editor
            val c = editor.cursor
            val rowBottom = runCatching { editor.getCharOffsetY(c.leftLine, c.leftColumn) }.getOrDefault(0f)
            val rowTop = rowBottom - editor.rowHeight
            val caretX = runCatching { editor.getCharOffsetX(c.leftLine, c.leftColumn) }.getOrDefault(0f)
            val rowPx = with(density) { 38.dp.toPx() }
            val margin = with(density) { 6.dp.toPx() }
            val width = minOf(boxW - margin * 2, with(density) { 340.dp.toPx() })
            val below = boxH - rowBottom - margin * 2
            val above = rowTop - margin * 2
            val wanted = minOf(items.size, 6) * rowPx
            val putBelow = below >= wanted || below >= above
            val height = minOf(wanted, maxOf(rowPx * 2, if (putBelow) below else above)).coerceAtMost(boxH - margin * 2)
            val y = if (putBelow) (rowBottom + margin).coerceAtMost(boxH - height - margin) else (rowTop - margin - height).coerceAtLeast(margin)
            val x = (caretX - with(density) { 28.dp.toPx() }).coerceIn(margin, (boxW - width - margin).coerceAtLeast(margin))
            CompletionList(assist, items, Modifier.offset { IntOffset(x.toInt(), y.toInt()) }.width(with(density) { width.toDp() }).height(with(density) { height.toDp() }))
        }
        val ghostEnd = if (assist.ghostShown && items.isEmpty()) assist.editor.ghostEnd() else null
        AnimatedVisibility(ghostEnd != null, enter = fadeIn(tween(140)), exit = fadeOut(tween(100))) {
            val end = ghostEnd ?: return@AnimatedVisibility
            val chipW = with(density) { 64.dp.toPx() }
            val chipH = with(density) { 28.dp.toPx() }
            val x = (end.first + with(density) { 8.dp.toPx() }).coerceIn(0f, (boxW - chipW).coerceAtLeast(0f))
            val y = (end.second - assist.editor.rowHeight + (assist.editor.rowHeight - chipH) / 2).coerceIn(0f, (boxH - chipH).coerceAtLeast(0f))
            Box(
                Modifier.offset { IntOffset(x.toInt(), y.toInt()) }.height(28.dp).clip(RoundedCornerShape(8.dp)).background(p.c(0xff262626))
                    .pressable(pressedScale = .94f) { assist.acceptGhost() }.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Txt("Tab ↹", Size.small, p.text2, FontWeight.Medium) }
        }
    }
}

@Composable
private fun CompletionList(assist: EditorAssist, items: List<Completion>, modifier: Modifier) {
    val p = pal
    val state = rememberLazyListState()
    LaunchedEffect(assist.selected, items) { if (assist.selected in items.indices) state.scrollToItem(maxOf(0, assist.selected - 4)) }
    val line = assist.editor.text.getLineString(assist.editor.cursor.leftLine)
    val prefix = CompletionMath.prefixAt(line, assist.editor.cursor.leftColumn)
    LazyColumn(modifier.clip(RoundedCornerShape(10.dp)).background(p.c(0xff1c1c1c)), state = state) {
        itemsIndexed(items, key = { i, it -> it.kind + ":" + it.label + ":" + i }) { i, item ->
            Row(
                Modifier.fillMaxWidth().height(38.dp).background(if (i == assist.selected) p.c(0xff2a2a2a) else Color.Transparent)
                    .pressable(pressedScale = 1f) { assist.accept(item) }.padding(start = 8.dp, end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val tint = kindColor(p, item.kind)
                Box(Modifier.size(20.dp).clip(RoundedCornerShape(5.dp)).background(tint.copy(alpha = .16f)), contentAlignment = Alignment.Center) {
                    Txt(CompletionMath.badge(item.kind), Size.tiny, tint, FontWeight.Medium, family = Mono)
                }
                Spacer(Modifier.width(8.dp))
                BasicText(highlight(p, item.label, prefix), Modifier.weight(1f), style = style(Size.code, FontWeight.Normal, Mono), maxLines = 1, overflow = TextOverflow.Ellipsis)
                val detail = item.detail?.takeIf { it.isNotBlank() } ?: if (item.kind == "template") "template" else null
                if (detail != null) {
                    Spacer(Modifier.width(8.dp))
                    Txt(detail, Size.tiny, p.text3, maxLines = 1, modifier = Modifier.padding(start = 2.dp))
                }
            }
        }
    }
}

private fun kindColor(p: Palette, kind: String): Color = when (kind) {
    "method", "function" -> p.syntax(3)
    "class", "interface", "enum" -> p.syntax(2)
    "field", "property", "constant" -> p.syntax(12)
    "variable" -> p.syntax(16)
    "keyword" -> p.syntax(1)
    "template", "snippet" -> p.amber
    else -> p.text3
}

private fun highlight(p: Palette, label: String, prefix: String): AnnotatedString = buildAnnotatedString {
    val n = CompletionMath.matchLength(label, prefix)
    withStyle(SpanStyle(color = p.text, fontWeight = FontWeight.Medium)) { append(label.substring(0, n)) }
    withStyle(SpanStyle(color = p.text2)) { append(label.substring(n)) }
}

/** The ghost text's colours from the palette. */
fun GhostCodeEditor.ghostColors(p: Palette) {
    ghostColor = p.text3.copy(alpha = .85f).toArgb()
    plateColor = p.canvas.copy(alpha = .94f).toArgb()
}
