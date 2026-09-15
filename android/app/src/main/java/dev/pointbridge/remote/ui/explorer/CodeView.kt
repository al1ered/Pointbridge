package dev.pointbridge.remote.ui.explorer

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.rememberScrollableState
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import dev.pointbridge.remote.ui.common.slideFrom
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.FileView
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlin.math.roundToInt

private const val TAB = "    "

/** A line with its syntax spans coloured, tabs expanded to four spaces. */
private fun annotate(line: String, spans: IntArray, p: Palette): AnnotatedString {
    val kinds = IntArray(line.length)
    var i = 0
    while (i + 2 < spans.size) {
        val start = spans[i].coerceIn(0, line.length)
        val end = spans[i + 1].coerceIn(start, line.length)
        for (c in start until end) kinds[c] = spans[i + 2]
        i += 3
    }
    return buildAnnotatedString {
        var c = 0
        while (c < line.length) {
            val kind = kinds[c]
            var e = c
            while (e < line.length && kinds[e] == kind) e++
            withStyle(SpanStyle(color = p.syntax(kind))) { append(line.substring(c, e).replace("\t", TAB)) }
            c = e
        }
    }
}

private fun fence(lang: String): String = when (lang) {
    "PLAIN" -> ""
    "SHELL" -> "bash"
    else -> lang.lowercase()
}

@Composable
fun CodeScreen(nav: Nav, path: String) {
    val p = pal
    val context = LocalContext.current
    var file by remember(path) { mutableStateOf<FileView?>(null) }
    var image by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    val codeSize by nav.app.prefs.codeSize.collectAsState()
    val wrap by nav.app.prefs.wrapCode.collectAsState()
    var selection by remember(path) { mutableStateOf<IntRange?>(null) }
    var loads by remember(path) { mutableStateOf(0) }

    LaunchedEffect(path, loads) {
        try {
            val view = nav.remote.file(path)
            file = view
            if (view.image) image = nav.remote.raw(path).let { BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap()
        } catch (e: Exception) {
            error = Remote.describe(e)
        }
    }

    val editable = file?.let { it.editable && !it.binary && !it.image && !it.truncated } == true
    if (editable) {
        EditScreen(nav, path, file!!) { file = null; loads++ }
        return
    }
    val name = path.substringAfterLast('/')
    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.navigationBars)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { nav.file = null }
            Icon(fileIcon(name), p.text3, 17.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Txt(name, Size.name, p.text, FontWeight.Medium)
                Txt(listOfNotNull(path.substringBeforeLast('/', "").ifEmpty { null }, file?.langName).joinToString("   "), Size.tiny, p.text3)
            }
            if (file?.binary == false) {
                IconButton(R.drawable.ic_corner_down_left, tint = if (wrap) p.text else p.text3, iconSize = 17.dp) { nav.app.prefs.setWrapCode(!wrap) }
                IconButton(R.drawable.ic_zoom_out, tint = p.text3, iconSize = 18.dp, enabled = codeSize > 9f) { nav.app.prefs.setCodeSize((codeSize - 1f).coerceAtLeast(9f)) }
                IconButton(R.drawable.ic_zoom_in, tint = p.text3, iconSize = 18.dp, enabled = codeSize < 20f) { nav.app.prefs.setCodeSize((codeSize + 1f).coerceAtMost(20f)) }
            }
        }
        Hairline(color = p.hairline)
        val view = file
        Box(Modifier.weight(1f).fillMaxWidth().background(p.canvas)) {
            when {
                error != null -> Txt(error!!, Size.secondary, p.text3, modifier = Modifier.align(Alignment.Center).padding(32.dp), maxLines = 4)
                view == null -> Box(Modifier.align(Alignment.Center)) { Spinner(22.dp) }
                view.image -> image?.let { Image(it, name, Modifier.fillMaxSize().padding(16.dp), contentScale = ContentScale.Fit) }
                    ?: Box(Modifier.align(Alignment.Center)) { Spinner(22.dp) }
                view.binary -> Box(Modifier.align(Alignment.Center)) { Pill("Binary file, not shown") }
                else -> {
                    val lines = remember(view, p) { view.lines.mapIndexed { i, l -> annotate(l, view.spans[i], p) } }
                    MonoLines(
                        lines = lines, size = codeSize, wrap = wrap,
                        gutter = { (it + 1).toString() }, gutterDigits = view.lines.size.toString().length,
                        marker = { i -> when (view.markers.getOrElse(i) { 0 }) { 1 -> p.gitAdded; 2 -> p.gitModified; else -> null } },
                        selected = selection,
                        onLongPress = { i -> selection = selection?.let { s -> if (i in s && s.first == s.last) null else minOf(s.first, i)..maxOf(s.last, i) } ?: (i..i) },
                        onTap = { i -> selection?.let { s -> selection = if (i in s) null else minOf(s.first, i)..maxOf(s.last, i) } },
                    )
                    if (view.truncated) Box(Modifier.align(Alignment.TopCenter).padding(10.dp)) { Pill("Showing the first ${view.lines.size} lines") }
                }
            }
            SelectionBar(nav, path, view, selection, Modifier.align(Alignment.BottomCenter)) { selection = null }
        }
        val project = nav.remote.snapshot.collectAsState().value?.project?.name.orEmpty()
        StatusStrip(project, path.substringBeforeLast('/', ""), name, onFolder = { nav.file = null; nav.folder = it }) {
            if (view != null && !view.binary && !view.image) {
                StatusText(if (view.eol == "\r\n") "CRLF" else "LF")
                StatusText("UTF-8")
            }
            if (view != null) StatusIcon(R.drawable.ic_lock) {
                nav.toast(when {
                    view.image || view.binary -> "Binary files can't be edited from the phone"
                    view.truncated -> "Too long to edit from the phone"
                    else -> "The PC doesn't allow editing this file"
                })
            }
        }
    }
}

/** The bar under selected lines: copy them, or hand them to an agent's chat. */
@Composable
private fun SelectionBar(nav: Nav, path: String, view: FileView?, sel: IntRange?, modifier: Modifier, clear: () -> Unit) {
    val p = pal
    val context = LocalContext.current
    AnimatedVisibility(sel != null && view != null, modifier, enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
        val s = sel ?: return@AnimatedVisibility
        val lines = view?.lines ?: return@AnimatedVisibility
        val reference = path + ":" + (s.first + 1) + (if (s.last > s.first) "-" + (s.last + 1) else "")
        Row(slideFrom(y = 24.dp).fillMaxWidth().background(p.panel).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (s.first == s.last) "Line ${s.first + 1}" else "Lines ${s.first + 1}–${s.last + 1}", Size.secondary, p.text2, FontWeight.Medium, Modifier.weight(1f))
            Button("Copy", height = 38.dp) {
                val code = lines.subList(s.first, s.last + 1).joinToString("\n")
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(reference, code))
                nav.toast("Copied $reference", ToastKind.OK)
            }
            Spacer(Modifier.width(8.dp))
            Button("Ask an agent", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_message_square, height = 38.dp) {
                val code = lines.subList(s.first, minOf(s.last + 1, s.first + 200)).joinToString("\n")
                nav.dialog = Dialog.AskAgent("In `$reference`:\n```" + fence(view.lang) + "\n" + code + "\n```\n")
                clear()
            }
        }
    }
}

/** A unified diff for one changed file, coloured like the Live panel's diff. */
@Composable
fun DiffScreen(nav: Nav, path: String) {
    val p = pal
    var text by remember(path) { mutableStateOf<String?>(null) }
    var error by remember(path) { mutableStateOf<String?>(null) }
    val codeSize by nav.app.prefs.codeSize.collectAsState()
    LaunchedEffect(path) {
        try { text = nav.remote.diff(path) } catch (e: Exception) { error = Remote.describe(e) }
    }
    Column(Modifier.fillMaxSize().background(p.bg).windowInsetsPadding(WindowInsets.navigationBars)) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { nav.diff = null }
            Icon(R.drawable.ic_file_diff, p.text3, 17.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Txt(path.substringAfterLast('/'), Size.name, p.text, FontWeight.Medium)
                Txt(path, Size.tiny, p.text3)
            }
            Button("Open file", height = 36.dp) { val f = path; nav.diff = null; nav.openFile(f) }
        }
        Hairline(color = p.hairline)
        Box(Modifier.weight(1f).fillMaxWidth().background(p.canvas)) {
            val body = text
            when {
                error != null -> Txt(error!!, Size.secondary, p.text3, modifier = Modifier.align(Alignment.Center).padding(32.dp), maxLines = 4)
                body == null -> Box(Modifier.align(Alignment.Center)) { Spinner(22.dp) }
                body.isBlank() -> Box(Modifier.align(Alignment.Center)) { Pill("No differences") }
                else -> {
                    val raw = remember(body) { body.trimEnd('\n').split('\n') }
                    val lines = remember(raw, p) {
                        raw.map { l ->
                            val color = when {
                                l.startsWith("+++") || l.startsWith("---") || l.startsWith("diff ") || l.startsWith("index ") -> p.text3
                                l.startsWith("@@") -> p.blue
                                l.startsWith("+") -> p.c(0xffa8c98f)
                                l.startsWith("-") -> p.c(0xffe39a9a)
                                else -> p.c(0xffc8c8c8)
                            }
                            AnnotatedString(l.replace("\t", TAB), listOf(AnnotatedString.Range(SpanStyle(color = color), 0, l.replace("\t", TAB).length)))
                        }
                    }
                    MonoLines(
                        lines = lines, size = codeSize, wrap = false, gutter = { null }, gutterDigits = 0,
                        background = { i ->
                            val l = raw[i]
                            when {
                                l.startsWith("+") && !l.startsWith("+++") -> p.gitAdded.copy(alpha = .13f)
                                l.startsWith("-") && !l.startsWith("---") -> p.gitDeleted.copy(alpha = .13f)
                                else -> null
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Monospace lines with a fixed gutter. Unwrapped, the code pans sideways as one block (a single horizontal
 * offset shared by every line) while the gutter stays put.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MonoLines(
    lines: List<AnnotatedString>,
    size: Float,
    wrap: Boolean,
    gutter: (Int) -> String?,
    gutterDigits: Int,
    marker: (Int) -> Color? = { null },
    background: (Int) -> Color? = { null },
    selected: IntRange? = null,
    onTap: (Int) -> Unit = {},
    onLongPress: (Int) -> Unit = {},
) {
    val p = pal
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val textStyle = style(size.sp, family = Mono).copy(lineHeight = (size * 1.55f).sp)
    val charWidth = remember(size) { measurer.measure("0000000000", textStyle).size.width / 10f }
    val widest = remember(lines) { lines.maxOfOrNull { it.length } ?: 0 }
    var offset by remember(lines) { mutableFloatStateOf(0f) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutterWidth = if (gutterDigits == 0) 0.dp else with(density) { (charWidth * gutterDigits).toDp() } + 22.dp
        val codeViewport = with(density) { (maxWidth - gutterWidth - 16.dp).toPx() }
        val maxOffset = if (wrap) 0f else (widest * charWidth + with(density) { 24.dp.toPx() } - codeViewport).coerceAtLeast(0f)
        val horizontal = rememberScrollableState { delta ->
            val old = offset
            offset = (offset - delta).coerceIn(0f, maxOffset)
            old - offset
        }
        LazyColumn(
            Modifier.fillMaxSize().then(if (wrap) Modifier else Modifier.scrollable(horizontal, Orientation.Horizontal)),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
        ) {
            itemsIndexed(lines) { i, line ->
                val isSelected = selected != null && i in selected
                Row(
                    Modifier.fillMaxWidth().background(if (isSelected) p.c(0xff2c3a4c) else background(i) ?: Color.Transparent)
                        .combinedClickable(remember { MutableInteractionSource() }, null, onClick = { onTap(i) }, onLongClick = { onLongPress(i) }),
                ) {
                    if (gutterDigits > 0) {
                        Box(Modifier.width(gutterWidth - 6.dp).padding(end = 12.dp), contentAlignment = Alignment.TopEnd) {
                            BasicText(gutter(i) ?: "", style = textStyle.copy(color = if (isSelected) p.text2 else p.text4))
                        }
                        Box(Modifier.width(2.5.dp).height(with(density) { (size * 1.55f).sp.toDp() }).background(marker(i) ?: Color.Transparent))
                        Spacer(Modifier.width(3.5.dp))
                    } else {
                        Spacer(Modifier.width(10.dp))
                    }
                    if (wrap) {
                        BasicText(line, style = textStyle.copy(color = p.syntax(0)), modifier = Modifier.weight(1f).padding(end = 10.dp))
                    } else {
                        Box(Modifier.weight(1f).clipToBounds()) {
                            BasicText(
                                line, style = textStyle.copy(color = p.syntax(0)), softWrap = false,
                                modifier = Modifier.layout { measurable, constraints ->
                                    val placeable = measurable.measure(Constraints(minHeight = constraints.minHeight, maxHeight = constraints.maxHeight))
                                    layout(constraints.maxWidth, placeable.height) { placeable.place(0, 0) }
                                }.graphicsLayer { translationX = -offset },
                            )
                        }
                    }
                }
            }
        }
    }
}
