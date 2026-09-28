package dev.pointbridge.remote.ui.terminal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.TermLine
import dev.pointbridge.remote.net.TermLink
import dev.pointbridge.remote.net.TermParse
import dev.pointbridge.remote.net.TerminalInput
import dev.pointbridge.remote.net.TerminalSession
import dev.pointbridge.remote.net.TerminalStream
import dev.pointbridge.remote.net.terminalScrollback
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import androidx.compose.foundation.layout.heightIn
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.common.rowPress
import androidx.compose.foundation.verticalScroll

@Composable
fun TerminalOverlay(nav: Nav) {
    AnimatedVisibility(nav.terminalOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
        Box(slideFrom(y = 36.dp)) { TerminalScreen(nav) }
    }
}

private const val MIN_SIZE = 7f
private const val MAX_SIZE = 22f

/** "/home/me/Projects/x" as "~/Projects/x". */
private fun tilde(path: String): String = path.replace(Regex("^/home/[^/]+"), "~")

/** A tab's label: the last folder of a path-like title ("~/a/b - fish" reads "b - fish"). */
private fun tabLabel(s: TerminalSession): String = s.title.ifBlank { tilde(s.cwd) }.substringAfterLast('/').ifBlank { s.title }.ifBlank { "Terminal" }

/** Shell sessions on the PC: tabs, the live screen, and a keyboard with the keys a phone keyboard lacks. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TerminalScreen(nav: Nav) {
    val p = pal
    val context = LocalContext.current
    val snapshot by nav.remote.snapshot.collectAsState()
    val terminals = snapshot?.terminals
    val sessions = terminals?.sessions.orEmpty()
    val current = sessions.firstOrNull { it.id == nav.terminalId } ?: sessions.firstOrNull()
    // The size a new session should start at: what fits the screen, as the grid last measured it.
    val fit = remember { intArrayOf(80, 24) }

    fun open() {
        nav.run("/v1/terminal/open", JSONObject().put("cols", fit[0]).put("rows", fit[1]), quiet = true) { r ->
            r.data?.optString("id")?.takeIf { it.isNotEmpty() }?.let { nav.terminalId = it }
        }
    }

    fun close(s: TerminalSession) {
        val go = {
            nav.run("/v1/terminal/close", JSONObject().put("id", s.id), quiet = true)
            if (nav.terminalId == s.id) nav.terminalId = null
        }
        if (!s.running) go()
        else nav.dialog = Dialog.Confirm("Close terminal?", "The shell in “${tabLabel(s)}” hangs up, along with anything still running in it.", "Close", danger = true, onConfirm = go)
    }

    Column(
        Modifier.fillMaxSize().background(p.bg).clickable(remember { MutableInteractionSource() }, null) {}
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars)),
    ) {
        // Sideways the rows are scarce: the tabs move up into the header.
        val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        val tabsInHeader = landscape && terminals?.enabled == true
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(if (tabsInHeader) 48.dp else 56.dp).padding(start = 4.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { nav.terminalOpen = false }
            if (tabsInHeader) {
                Tabs(sessions, current, onSelect = { nav.terminalId = it.id }, onClose = ::close, onNew = ::open, Modifier.weight(1f))
            } else {
                Column(Modifier.weight(1f)) {
                    Txt("Terminal", Size.name, p.text, FontWeight.Medium)
                    Txt(current?.let { tilde(it.cwd) } ?: (snapshot?.project?.name ?: ""), Size.small, p.text3)
                }
            }
        }
        when {
            terminals == null -> Notice(R.drawable.ic_square_terminal, "Terminals need a newer Pointbridge", "Update Pointbridge on the PC to run a shell from the phone.")
            !terminals.enabled -> Notice(
                R.drawable.ic_lock, "Terminals are off on the PC",
                "Turn on Let the phone use terminals on this laptop in Pointbridge's Connect phone dialog.",
            )
            else -> {
                if (!tabsInHeader) Tabs(sessions, current, onSelect = { nav.terminalId = it.id }, onClose = ::close, onNew = ::open)
                if (current == null) {
                    Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(R.drawable.ic_square_terminal, p.text3, 28.dp)
                        Spacer(Modifier.height(14.dp))
                        Txt("No terminals open", Size.title, p.text, FontWeight.Medium)
                        Spacer(Modifier.height(18.dp))
                        Button("New terminal", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_plus) { open() }
                    }
                } else {
                    androidx.compose.runtime.key(current.id) {
                        Session(nav, current, fit, onClose = { close(current) }, onNew = ::open, context = context)
                    }
                }
            }
        }
    }
}

@Composable
private fun Notice(icon: Int, title: String, text: String) {
    val p = pal
    Column(Modifier.fillMaxSize().padding(horizontal = 36.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, p.text3, 28.dp)
        Spacer(Modifier.height(14.dp))
        Txt(title, Size.title, p.text, FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Txt(text, Size.secondary, p.text3, maxLines = 4, style = style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
    }
}

@Composable
private fun Tabs(
    sessions: List<TerminalSession>, current: TerminalSession?, onSelect: (TerminalSession) -> Unit, onClose: (TerminalSession) -> Unit, onNew: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
) {
    val p = pal
    Row(modifier.height(44.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).padding(start = 10.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            for (s in sessions) {
                val on = s.id == current?.id
                Row(
                    Modifier.height(34.dp).clip(RoundedCornerShape(9.dp)).background(if (on) p.c(0xff242424) else Color.Transparent)
                        .pointerInput(s.id) { detectTapGestures(onTap = { onSelect(s) }, onLongPress = { onClose(s) }) }
                        .padding(start = 12.dp, end = if (on) 4.dp else 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Txt(tabLabel(s), Size.small, when { !s.running -> p.text4; on -> p.text; else -> p.text3 }, FontWeight.Medium, Modifier.widthIn(max = 170.dp))
                    if (on) {
                        Box(Modifier.padding(start = 4.dp).size(26.dp).clip(RoundedCornerShape(7.dp)).pressable(pressedScale = .9f) { onClose(s) }, contentAlignment = Alignment.Center) {
                            Icon(R.drawable.ic_x, p.text3, 14.dp)
                        }
                    }
                }
            }
        }
        IconButton(R.drawable.ic_plus, tint = p.text2, iconSize = 19.dp, enabled = sessions.size < 8) { onNew() }
        Spacer(Modifier.width(6.dp))
    }
}

private const val OFF = 0
private const val LATCHED = 1
private const val LOCKED = 2

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.Session(
    nav: Nav, session: TerminalSession, fit: IntArray, onClose: () -> Unit, onNew: () -> Unit, context: Context,
) {
    val p = pal
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val stream = remember { TerminalStream(nav.remote, session.id, scope) }
    val input = remember { TerminalInput(nav.remote, session.id, scope) { error -> nav.launch { nav.toast(error, ToastKind.WARN) } } }
    // The screen streams only while the app is on screen; input closes with the session view.
    LifecycleStartEffect(Unit) {
        stream.start()
        onStopOrDispose { stream.stop() }
    }
    DisposableEffect(Unit) { onDispose { input.close() } }
    val frame by stream.frame.collectAsState()
    val link by stream.link.collectAsState()
    LaunchedEffect(Unit) { stream.bells.collect { view.performHapticFeedback(HapticFeedbackConstants.CONFIRM) } }

    val savedSize by nav.app.prefs.termSize.collectAsState()
    var fontSp by remember { mutableFloatStateOf(savedSize) }
    val typeface = remember { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }
    val renderer = remember { TermRenderer(typeface) }
    val colors = remember(p.theme) { TermPalette(p.theme) }
    val textPx = with(density) { fontSp.sp.toPx() }
    remember(textPx) { renderer.setTextSize(textPx); textPx }
    val cellW = renderer.cellW
    val cellH = renderer.cellH

    val mods = remember { mutableStateMapOf<String, Int>() }
    fun active(): List<String> = mods.filterValues { it != OFF }.keys.sorted()
    fun releaseLatched() = mods.keys.toList().forEach { if (mods[it] == LATCHED) mods[it] = OFF }
    fun haptic() = view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

    // Scrollback above the live screen: lines [historyEnd - history.size, historyEnd) of the PC's scrollback.
    var history by remember { mutableStateOf<List<TermLine>>(emptyList()) }
    var historyEnd by remember { mutableIntStateOf(0) }
    var loadingOlder by remember { mutableStateOf(false) }
    var scrollPx by remember { mutableFloatStateOf(0f) }
    var panX by remember { mutableFloatStateOf(0f) }
    val fling = remember { arrayOfNulls<Job>(1) }

    fun toBottom() { scrollPx = 0f }

    fun type(text: String) {
        val on = active()
        if (on.isNotEmpty() && text.codePointCount(0, text.length) == 1) {
            input.key(if ("ctrl" in on) text.lowercase() else text, on)
            releaseLatched()
        } else {
            input.text(text)
        }
        toBottom()
    }

    fun press(key: String, extra: List<String> = emptyList()) {
        input.key(key, (active() + extra).distinct())
        releaseLatched()
        toBottom()
    }

    val inputView = remember {
        TerminalInputView(context).apply {
            onText = { type(it) }
            onKey = { key, m -> press(key, m) }
        }
    }

    suspend fun loadOlder() {
        val f = stream.frame.value ?: return
        if (loadingOlder || f.alt) return
        if (history.isEmpty()) historyEnd = f.scrollback
        val before = historyEnd - history.size
        if (before <= 0) return
        loadingOlder = true
        try {
            val (_, lines) = nav.remote.terminalScrollback(session.id, before, 200)
            history = lines + history
        } catch (_: Exception) {
        } finally {
            loadingOlder = false
        }
    }

    // New lines scrolling off the screen: at the bottom the cached scrollback is simply dropped; scrolled up, the
    // new lines are fetched and the view stays on what the reader was looking at.
    LaunchedEffect(Unit) {
        snapshotFlow { frame?.scrollback }.collect { total ->
            if (total == null) return@collect
            when {
                total < historyEnd || stream.frame.value?.alt == true -> { history = emptyList(); historyEnd = total; scrollPx = 0f }
                total == historyEnd -> Unit
                scrollPx <= 0f || history.isEmpty() -> { history = emptyList(); historyEnd = total }
                total - historyEnd > 500 -> { history = emptyList(); historyEnd = total; scrollPx = 0f }
                else -> try {
                    val (_, lines) = nav.remote.terminalScrollback(session.id, total, total - historyEnd)
                    history = history + lines
                    historyEnd = total
                    scrollPx += lines.size * renderer.cellH
                } catch (_: Exception) {
                }
            }
        }
    }

    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xff000000.toInt() or colors.background))) {
        val padPx = with(density) { 4.dp.toPx() }
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val fitCols = if (cellW > 0) floor((widthPx - 2 * padPx) / cellW).toInt().coerceIn(10, 500) else 80
        val fitRows = if (cellH > 0) floor(heightPx / cellH).toInt().coerceIn(4, 200) else 24
        fit[0] = fitCols
        fit[1] = fitRows

        // The phone takes the session's size when it opens it, and again whenever its own room changes (keyboard,
        // rotation, font size). A resize from the desktop afterwards is left alone; "Fit to phone" takes it back.
        LaunchedEffect(fitCols, fitRows) {
            delay(280)
            val f = stream.frame.value
            if ((f?.cols ?: session.cols) != fitCols || (f?.rows ?: session.rows) != fitRows) input.resize(fitCols, fitRows)
        }
        val f = frame
        val mismatch = f != null && (f.cols != fitCols || f.rows != fitRows)
        var showFit by remember { mutableStateOf(false) }
        LaunchedEffect(mismatch) { if (mismatch) { delay(1500); showFit = true } else showFit = false }

        val gridW = (f?.cols ?: fitCols) * cellW + 2 * padPx
        val maxPan = (gridW - widthPx).coerceAtLeast(0f)
        if (panX > maxPan) panX = maxPan
        val panLimit by rememberUpdatedState(maxPan)
        val latest by rememberUpdatedState(f)
        val focused = WindowInsets.isImeVisible

        Canvas(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    fling[0]?.cancel()
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var mode = 0 // 0 undecided, 1 vertical, 2 horizontal, 3 pinch
                    var moved = Offset.Zero
                    val decided = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        while (true) {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) { mode = 3; return@withTimeoutOrNull true }
                            val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                            if (!change.pressed) {
                                // A tap: bring up the keyboard.
                                inputView.showKeyboard()
                                return@withTimeoutOrNull false
                            }
                            moved += change.positionChange()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (moved.getDistance() > viewConfiguration.touchSlop) {
                                mode = if (abs(moved.x) > abs(moved.y) && panLimit > 0f) 2 else 1
                                return@withTimeoutOrNull true
                            }
                        }
                        false
                    }
                    if (decided == null) {
                        // A long press copies the row under the finger.
                        val fr = latest ?: return@awaitEachGesture
                        val base = if (fr.rows * renderer.cellH > size.height) ((fr.cursor.y + 1) * renderer.cellH - size.height).coerceIn(0f, fr.rows * renderer.cellH - size.height) else 0f
                        val row = floor((down.position.y + base - scrollPx) / renderer.cellH).toInt()
                        val text = if (row >= 0) fr.text(row) else history.getOrNull(history.size + row)?.let(TermParse::text).orEmpty()
                        if (text.isNotBlank()) {
                            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Terminal line", text))
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            nav.toast("Copied line", ToastKind.OK)
                        }
                        do { val e = awaitPointerEvent() } while (e.changes.any { it.pressed })
                        return@awaitEachGesture
                    }
                    if (decided == false) return@awaitEachGesture
                    var pinchSize = fontSp
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed == 0) break
                        if (pressed >= 2) mode = 3
                        when (mode) {
                            3 -> if (pressed >= 2) {
                                pinchSize = (pinchSize * event.calculateZoom()).coerceIn(MIN_SIZE, MAX_SIZE)
                                fontSp = pinchSize
                            }
                            1 -> {
                                val dy = event.calculatePan().y
                                val fr = latest
                                if (fr != null && !fr.alt) {
                                    scrollPx = (scrollPx + dy).coerceIn(0f, history.size * renderer.cellH)
                                    if (scrollPx > (history.size - fr.rows).coerceAtLeast(0) * renderer.cellH - 1f) scope.launch { loadOlder() }
                                }
                                event.changes.firstOrNull { it.id == down.id }?.let { tracker.addPosition(it.uptimeMillis, it.position) }
                            }
                            2 -> panX = (panX - event.calculatePan().x).coerceIn(0f, panLimit)
                        }
                        event.changes.forEach { if (it.positionChange() != Offset.Zero) it.consume() }
                    }
                    if (mode == 3) nav.app.prefs.setTermSize(fontSp)
                    if (mode == 1) {
                        val velocity = tracker.calculateVelocity().y
                        if (abs(velocity) > 300f) fling[0] = scope.launch {
                            var last = 0f
                            animateDecay(0f, velocity, androidx.compose.animation.core.FloatExponentialDecaySpec(frictionMultiplier = 1.4f)) { value, _ ->
                                val fr = latest
                                if (fr != null && !fr.alt) {
                                    scrollPx = (scrollPx + (value - last)).coerceIn(0f, history.size * renderer.cellH)
                                    if (scrollPx > (history.size - fr.rows).coerceAtLeast(0) * renderer.cellH - 1f) scope.launch { loadOlder() }
                                }
                                last = value
                            }
                        }
                    }
                }
            },
        ) {
            val fr = frame ?: return@Canvas
            val native = drawContext.canvas.nativeCanvas
            val ch = renderer.cellH
            val gridH = fr.rows * ch
            val base = if (gridH > size.height) ((fr.cursor.y + 1) * ch - size.height).coerceIn(0f, gridH - size.height) else 0f
            val x0 = padPx - panX
            val live = link is TermLink.Live
            for (r in 0 until fr.rows) {
                val y = r * ch - base + scrollPx
                if (y >= size.height) break
                if (y + ch <= 0f) continue
                val cursor = if (live && fr.cursor.visible && r == fr.cursor.y) fr.cursor.x else -1
                renderer.drawLine(native, fr.lines[r], x0, y, colors, cursor, if (focused) .9f else .4f)
            }
            if (scrollPx > 0f) {
                for (i in history.indices.reversed()) {
                    val y = (i - history.size) * ch - base + scrollPx
                    if (y + ch <= 0f) break
                    if (y >= size.height) continue
                    renderer.drawLine(native, history[i], x0, y, colors)
                }
            }
        }

        // The keyboard types into this; it draws nothing.
        AndroidView({ inputView }, Modifier.size(1.dp))

        when {
            f == null && link !is TermLink.Gone && link !is TermLink.Disabled -> Box(Modifier.align(Alignment.Center)) { Spinner(22.dp) }
            link is TermLink.Gone -> Box(Modifier.align(Alignment.Center)) { Pill("This terminal was closed on the PC") }
            link is TermLink.Disabled -> Box(Modifier.align(Alignment.Center).padding(24.dp)) { Pill("Terminals were turned off on the PC", maxLines = 2) }
        }
        (link as? TermLink.Down)?.let { down ->
            Row(Modifier.align(Alignment.TopCenter).padding(top = 8.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff1e1e1e)).padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Spinner(12.dp, p.amber)
                Spacer(Modifier.width(8.dp))
                Txt("Reconnecting", Size.small, p.amber, FontWeight.Medium)
            }
        }
        Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (showFit && f != null) FloatingChip("Fit to phone", R.drawable.ic_maximize) {
                haptic()
                input.resize(fitCols, fitRows)
            }
        }
        if (scrollPx > 0f) FloatingChip("Back to bottom", R.drawable.ic_arrow_down, Modifier.align(Alignment.BottomEnd).padding(10.dp)) { fling[0]?.cancel(); toBottom() }
    }

    val exited = link as? TermLink.Exited
    if (exited != null || !session.running) {
        val code = exited?.code ?: session.exit
        Row(Modifier.fillMaxWidth().background(p.panel).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt(if (code == null) "The shell ended" else "The shell exited with code $code", Size.secondary, p.text2, FontWeight.Medium, Modifier.weight(1f))
            Button("Close", height = 36.dp) { onClose() }
            Spacer(Modifier.width(8.dp))
            Button("New", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_plus, height = 36.dp) { onNew() }
        }
    } else {
        // Claude mode: the same wrapper the PC has, sized for a thumb. Every one of these presses a key
        // or types a command into the session below — there is no second channel, so what happens is
        // Claude Code's own command doing its own thing.
        val snap by nav.remote.snapshot.collectAsState()
        val claude = snap?.takeIf { "claudeTerminals" in it.caps }
            ?.takeIf { it.settings.sessionChrome != false }      // Settings → Session terminal → Plain
            ?.sessions?.firstOrNull { it.terminal == session.id }
        if (claude != null) {
            var commands by remember { mutableStateOf(false) }
            ClaudeBar(
                onChat = { nav.showSessionAs(claude, false) },
                onResume = { nav.dialog = Dialog.Resume(claude.id) },
                onCommands = { commands = true },
                onEsc = { haptic(); press("escape") },
                onPlan = { haptic(); input.key("tab", listOf("shift")) },
            )
            if (commands) CommandSheet(onDismiss = { commands = false }) { cmd ->
                commands = false
                haptic()
                input.text(cmd)
                input.key("enter", emptyList())
                toBottom()
            }
        }
        ExtraKeys(
            mods = mods,
            onKey = { key -> haptic(); press(key) },
            onText = { text -> haptic(); type(text) },
            onMod = { mod, hold ->
                haptic()
                mods[mod] = if (hold) LOCKED else if ((mods[mod] ?: OFF) == OFF) LATCHED else OFF
            },
            onPaste = {
                val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                if (text.isEmpty()) nav.toast("Nothing to paste", ToastKind.INFO) else { haptic(); input.text(text, paste = true); toBottom() }
            },
            onCopy = {
                val fr = frame
                val text = fr?.let { (0 until it.rows).joinToString("\n") { r -> it.text(r) }.trimEnd() }.orEmpty()
                if (text.isNotEmpty()) {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Terminal", text))
                    nav.toast("Copied the screen", ToastKind.OK)
                }
            },
            keyboard = WindowInsets.isImeVisible,
            onKeyboard = { if (it) inputView.showKeyboard() else inputView.hideKeyboard() },
        )
    }
}

@Composable
private fun FloatingChip(label: String, icon: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = pal
    Row(
        modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff242424)).pressable(onClick = onClick).padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, p.text2, 14.dp)
        Spacer(Modifier.width(6.dp))
        Txt(label, Size.small, p.text, FontWeight.Medium)
    }
}

/** Claude Code's own commands, as the phone offers them. The label, then what is typed. */
private val CLAUDE_COMMANDS = listOf(
    "Model…" to "/model", "Context" to "/context", "Cost" to "/cost", "Compact" to "/compact",
    "Clear" to "/clear", "Status" to "/status", "Memory…" to "/memory", "Subagents…" to "/agents",
    "MCP servers" to "/mcp", "Config…" to "/config", "Help" to "/help", "Exit the CLI" to "/exit",
)

/** The wrapper's row over a Claude session's terminal: resume, its commands, interrupt, permission mode. */
@Composable
private fun ClaudeBar(onChat: () -> Unit, onResume: () -> Unit, onCommands: () -> Unit, onEsc: () -> Unit, onPlan: () -> Unit) {
    val p = pal
    Row(
        Modifier.fillMaxWidth().background(p.panel).padding(start = 6.dp, end = 6.dp, top = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The same session as a chat — the other window on the same conversation.
        BarChip("Chat", R.drawable.ic_message_square, Modifier.weight(1f), onChat)
        BarChip("Resume", R.drawable.ic_history, Modifier.weight(1f), onResume)
        BarChip("Commands", R.drawable.ic_square_terminal, Modifier.weight(1f), onCommands)
        BarChip("Esc", R.drawable.ic_square, Modifier.weight(1f), onEsc)
        BarChip("Mode", R.drawable.ic_workflow, Modifier.weight(1f), onPlan)
    }
}

@Composable
private fun BarChip(label: String, icon: Int, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val p = pal
    Row(
        modifier.height(38.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff242424)).pressable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, p.text2, 15.dp)
        Spacer(Modifier.width(6.dp))
        Txt(label, Size.small, p.text, FontWeight.Medium)
    }
}

/** The command list, over the terminal. Picking one types it and presses Enter. */
@Composable
private fun CommandSheet(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val p = pal
    Box(Modifier.fillMaxWidth().background(p.panel).padding(horizontal = 6.dp, vertical = 6.dp)) {
        Column(Modifier.fillMaxWidth().heightIn(max = 260.dp).clip(RoundedCornerShape(12.dp)).background(p.c(0xff1b1b1b))
            .verticalScroll(rememberScrollState()).padding(vertical = 4.dp)) {
            Row(Modifier.fillMaxWidth().rowPress { onDismiss() }.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_chevron_down, p.text3, 15.dp)
                Spacer(Modifier.width(8.dp))
                Txt("Claude Code commands", Size.small, p.text3, FontWeight.Medium)
            }
            for ((label, cmd) in CLAUDE_COMMANDS) {
                Row(Modifier.fillMaxWidth().rowPress { onPick(cmd) }.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt(label, Size.body, p.text, FontWeight.Medium, Modifier.weight(1f))
                    Txt(cmd, Size.small, p.text4, family = Mono)
                }
            }
        }
    }
}

/** A key on the extra rows: what it shows, what it sends (a key name, or text when [text] is set), its width. */
private class Extra(val label: String, val key: String? = null, val text: String? = null, val mod: String? = null, val icon: Int = 0, val weight: Float = 1f, val repeat: Boolean = false)

private val ROW1 = listOf(
    Extra("Esc", key = "escape"), Extra("/", text = "/"), Extra("|", text = "|"), Extra("~", text = "~"), Extra("-", text = "-"),
    Extra("Home", key = "home"), Extra("", key = "up", icon = R.drawable.ic_arrow_up, repeat = true), Extra("End", key = "end"), Extra("PgUp", key = "pageup", repeat = true),
)
private val ROW2 = listOf(
    Extra("Tab", key = "tab"), Extra("Ctrl", mod = "ctrl", weight = 2f), Extra("Alt", mod = "alt", weight = 2f),
    Extra("", key = "left", icon = R.drawable.ic_arrow_left, repeat = true), Extra("", key = "down", icon = R.drawable.ic_arrow_down, repeat = true),
    Extra("", key = "right", icon = R.drawable.ic_arrow_right, repeat = true), Extra("PgDn", key = "pagedown", repeat = true),
)

@Composable
private fun ExtraKeys(
    mods: Map<String, Int>, onKey: (String) -> Unit, onText: (String) -> Unit, onMod: (String, Boolean) -> Unit,
    onPaste: () -> Unit, onCopy: () -> Unit, keyboard: Boolean, onKeyboard: (Boolean) -> Unit,
) {
    val p = pal
    Row(Modifier.fillMaxWidth().background(p.panel).padding(start = 4.dp, end = 4.dp, top = 5.dp, bottom = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            for (row in listOf(ROW1, ROW2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (k in row) ExtraKey(k, k.mod?.let { mods[it] } ?: OFF, onKey, onText, onMod)
                }
            }
        }
        Column(Modifier.padding(start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SideKey(R.drawable.ic_clipboard_paste, onPaste)
                SideKey(R.drawable.ic_copy, onCopy)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SideKey(if (keyboard) R.drawable.ic_keyboard_off else R.drawable.ic_keyboard, weight2 = true) { onKeyboard(!keyboard) }
            }
        }
    }
}

@Composable
private fun SideKey(icon: Int, onClick: () -> Unit) = SideKey(icon, false, onClick)

@Composable
private fun SideKey(icon: Int, weight2: Boolean, onClick: () -> Unit) {
    val p = pal
    Box(Modifier.height(38.dp).width(if (weight2) 80.dp else 38.dp).clip(RoundedCornerShape(8.dp)).background(p.c(0xff1f1f1f)).pressable(pressedScale = .9f, onClick = onClick),
        contentAlignment = Alignment.Center) { Icon(icon, p.text2, 16.dp) }
}

@Composable
private fun RowScope.ExtraKey(k: Extra, state: Int, onKey: (String) -> Unit, onText: (String) -> Unit, onMod: (String, Boolean) -> Unit) {
    val p = pal
    var pressed by remember { mutableStateOf(false) }
    val fill = when {
        state == LOCKED -> p.text
        state == LATCHED || pressed -> p.c(0xff3a3a3a)
        else -> p.c(0xff1f1f1f)
    }
    val ink = if (state == LOCKED) p.bg else p.text
    val scope = rememberCoroutineScope()
    Box(
        Modifier.weight(k.weight).height(38.dp).clip(RoundedCornerShape(8.dp)).background(fill)
            .pointerInput(k) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        // Arrows and pages repeat while held, like a hardware key.
                        val repeater = if (k.repeat && k.key != null) scope.launch {
                            delay(420)
                            while (true) { onKey(k.key); delay(70) }
                        } else null
                        tryAwaitRelease()
                        repeater?.cancel()
                        pressed = false
                    },
                    onTap = {
                        when {
                            k.mod != null -> onMod(k.mod, false)
                            k.key != null -> onKey(k.key)
                            k.text != null -> onText(k.text)
                        }
                    },
                    onLongPress = { if (k.mod != null) onMod(k.mod, true) },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (k.icon != 0) Icon(k.icon, ink, 16.dp)
        else Txt(k.label, when { k.label.length > 3 && k.weight <= 1f -> 10.5.sp; k.label.length > 1 -> Size.small; else -> Size.body }, ink, FontWeight.Medium, family = if (k.text != null) dev.pointbridge.remote.ui.theme.Mono else dev.pointbridge.remote.ui.theme.Inter)
    }
}
