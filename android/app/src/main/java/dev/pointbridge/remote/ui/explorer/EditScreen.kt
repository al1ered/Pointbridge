package dev.pointbridge.remote.ui.explorer

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.CodePlace
import dev.pointbridge.remote.net.FileView
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import kotlinx.coroutines.launch

/** Keys a phone keyboard buries: shown above it while editing. */
private val SYMBOLS = listOf("\t", "{", "}", "(", ")", "[", "]", ";", "=", "\"", "'", "<", ">", ".", ",", ":", "/", "\\", "|", "&", "!", "?", "_", "-", "+", "*", "#", "@", "$", "%")

/**
 * A project file in a real code editor: syntax colours from the app's theme, completion from the PC, undo and redo,
 * and saving back with a check that nobody changed the file on the PC meanwhile.
 */
@Composable
fun EditScreen(nav: Nav, path: String, file: FileView, onReload: () -> Unit) {
    val p = pal
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val codeSize by nav.app.prefs.codeSize.collectAsState()
    val wrap by nav.app.prefs.wrapCode.collectAsState()
    var hash by remember(file) { mutableStateOf(file.hash!!) }
    var savedVersion by remember(file) { mutableLongStateOf(-1L) }
    var version by remember(file) { mutableLongStateOf(0L) }
    var canUndo by remember { mutableStateOf(false) }
    var canRedo by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<IntRange?>(null) }
    var caret by remember(file) { mutableStateOf(0 to 0) }
    var locked by remember(path) { mutableStateOf(false) }
    val indent = remember(file) { Indentation.detect(file.lines) }
    val snapshot by nav.remote.snapshot.collectAsState()
    val dirty = savedVersion >= 0 && version != savedVersion
    val editor = remember(file) {
        createEditor(context, path, nav.remote, p, codeSize, wrap).apply {
            setText(file.text())
            savedVersion = text.documentVersion
            version = savedVersion
            subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                version = text.documentVersion
                canUndo = canUndo()
                canRedo = canRedo()
            }
            subscribeEvent(SelectionChangeEvent::class.java) { e, _ ->
                val c = e.editor.cursor
                selection = if (c.isSelected) c.leftLine..c.rightLine else null
                caret = c.rightLine to c.rightColumn
            }
        }
    }
    val assist = remember(editor) {
        EditorAssist(editor, nav.remote, if (EditorSupport.scope(path) != null) CodePlace.Project(path) else null, scope) { nav.app.prefs.inlineAi.value }
    }
    DisposableEffect(editor) { onDispose { assist.release(); editor.release() } }
    LaunchedEffect(p) {
        EditorSupport.applyTheme(p)
        editor.colorScheme = EditorSupport.colors(p)
    }
    LaunchedEffect(codeSize) { editor.setTextSize(codeSize) }
    LaunchedEffect(wrap) { editor.isWordwrap = wrap }
    LaunchedEffect(locked) {
        editor.isEditable = !locked
        if (locked) editor.hideSoftInput()
    }

    fun save(force: Boolean) {
        if (saving) return
        saving = true
        val version0 = editor.text.documentVersion
        var text = editor.text.toString()
        // New lines typed on the phone are \n; keep a CRLF file CRLF.
        if (file.eol == "\r\n") text = text.replace("\r\n", "\n").replace("\n", "\r\n")
        scope.launch {
            val result = nav.remote.saveFile(path, text, hash, force)
            saving = false
            val data = result.data
            when {
                result.ok -> {
                    data?.optString("hash")?.takeIf { it.isNotEmpty() }?.let { hash = it }
                    savedVersion = version0
                    nav.toast("Saved " + path.substringAfterLast('/'), ToastKind.OK)
                }
                data?.optBoolean("conflict") == true -> nav.dialog = Dialog.Confirm(
                    "Changed on the PC",
                    "Someone changed ${path.substringAfterLast('/')} on the PC since you opened it. Overwrite their version with yours, or cancel and reload to get theirs.",
                    "Overwrite", danger = true,
                ) { save(force = true) }
                else -> nav.toast(result.error ?: "Couldn't save.", ToastKind.WARN)
            }
        }
    }

    fun leave() {
        if (!dirty) { nav.file = null; return }
        nav.dialog = Dialog.Confirm("Discard changes?", "Your edits to ${path.substringAfterLast('/')} haven't been saved.", "Discard", danger = true) { nav.file = null }
    }
    BackHandler(enabled = dirty && nav.dialog == null) { leave() }
    // Registered after leaving, so back closes the suggestion list or ghost text first.
    BackHandler(enabled = (assist.visible || assist.ghostShown) && nav.dialog == null) { assist.back() }

    /** A breadcrumb tapped: back to the Explorer at that folder. */
    fun openFolder(folder: String) {
        val go = { nav.file = null; nav.folder = folder }
        if (!dirty) go() else nav.dialog = Dialog.Confirm("Discard changes?", "Your edits to ${path.substringAfterLast('/')} haven't been saved.", "Discard", danger = true, onConfirm = go)
    }

    val name = path.substringAfterLast('/')
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { leave() }
            Column(Modifier.weight(1f)) {
                Txt(name, Size.name, p.text, FontWeight.Medium)
                Txt(if (dirty) "Edited" else listOfNotNull(path.substringBeforeLast('/', "").ifEmpty { null }, file.langName).joinToString("   "),
                    Size.tiny, if (dirty) p.amber else p.text3)
            }
            IconButton(R.drawable.ic_arrow_left, tint = p.text2, iconSize = 18.dp, enabled = canUndo) { editor.undo() }
            IconButton(R.drawable.ic_arrow_right, tint = p.text2, iconSize = 18.dp, enabled = canRedo) { editor.redo() }
            IconButton(R.drawable.ic_refresh_cw, tint = p.text3, iconSize = 17.dp) {
                if (dirty) nav.dialog = Dialog.Confirm("Reload from the PC?", "Your unsaved edits to $name will be lost.", "Reload", danger = true, onConfirm = onReload) else onReload()
            }
            Spacer(Modifier.width(4.dp))
            if (saving) Box(Modifier.padding(horizontal = 14.dp)) { Spinner(16.dp) }
            else Button("Save", kind = if (dirty) ButtonKind.PRIMARY else ButtonKind.SECONDARY, height = 36.dp, enabled = dirty) { save(force = false) }
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(p.canvas)) {
            AndroidView({ editor }, Modifier.fillMaxSize())
            EditorAssistLayer(assist)
            AskBar(nav, path, file, editor, selection, Modifier.align(Alignment.BottomCenter))
        }
        StatusStrip(snapshot?.project?.name.orEmpty(), path.substringBeforeLast('/', ""), name, onFolder = ::openFolder) {
            StatusText("${caret.first + 1}:${caret.second + 1}")
            StatusText(if (file.eol == "\r\n") "CRLF" else "LF")
            StatusText("UTF-8")
            StatusText(indent.label)
            StatusIcon(if (locked) R.drawable.ic_lock else R.drawable.ic_lock_open, if (locked) p.amber else p.text3) {
                locked = !locked
                nav.toast(if (locked) "Read-only on this phone" else "Editable again", ToastKind.INFO)
            }
        }
        if (!locked) SymbolBar { symbol ->
            if (symbol == "\t" && (assist.visible || editor.ghost != null)) assist.tab()
            else {
                val text = if (symbol == "\t") indent.unit else symbol
                editor.insertText(text, text.length)
            }
        }
    }
}

@Composable
internal fun SymbolBar(onSymbol: (String) -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().background(p.panel).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SYMBOLS.forEach { s ->
            Box(Modifier.height(38.dp).widthIn(min = 38.dp).clip(RoundedCornerShape(8.dp)).background(p.c(0xff1f1f1f)).pressable(pressedScale = .9f) { onSymbol(s) }.padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center) {
                Txt(if (s == "\t") "Tab ↹" else s, if (s == "\t") Size.small else Size.body, p.text, FontWeight.Medium, family = if (s == "\t") dev.pointbridge.remote.ui.theme.Inter else Mono)
            }
        }
    }
}

/** With text selected: send those lines to an agent's chat. */
@Composable
private fun AskBar(nav: Nav, path: String, file: FileView, editor: CodeEditor, lines: IntRange?, modifier: Modifier) {
    val p = pal
    AnimatedVisibility(lines != null, modifier, enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
        val s = lines ?: return@AnimatedVisibility
        val reference = path + ":" + (s.first + 1) + (if (s.last > s.first) "-" + (s.last + 1) else "")
        Row(slideFrom(y = 24.dp).fillMaxWidth().background(p.panel).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (s.first == s.last) "Line ${s.first + 1}" else "Lines ${s.first + 1}–${s.last + 1}", Size.secondary, p.text2, FontWeight.Medium, Modifier.weight(1f))
            Button("Ask an agent", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_message_square, height = 36.dp) {
                val c = editor.cursor
                val code = editor.text.subContent(c.leftLine, c.leftColumn, c.rightLine, c.rightColumn).toString().lines().take(200).joinToString("\n")
                nav.dialog = Dialog.AskAgent("In `$reference`:\n```" + file.lang.lowercase().let { if (it == "plain") "" else it } + "\n" + code + "\n```\n")
            }
        }
    }
}
