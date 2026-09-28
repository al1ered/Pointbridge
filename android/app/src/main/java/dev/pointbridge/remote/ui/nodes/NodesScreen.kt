package dev.pointbridge.remote.ui.nodes

import android.opengl.GLSurfaceView
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.foundation.Image
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.ColorFilter
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Snapshot
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.providerLabel
import dev.pointbridge.remote.ui.live.LiveSheet
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap
import kotlin.math.hypot

/** One controller per Nav, so the camera and animations survive switching tabs. */
private val controllers = WeakHashMap<Nav, CanvasController>()

/** The team canvas: agents in liquid glass bubbles over the gravity grid, like the desktop's Team view. */
@Composable
fun NodesScreen(nav: Nav) {
    val controller = remember(nav) { controllers.getOrPut(nav) { CanvasController() } }
    val density = LocalDensity.current
    controller.density = density.density
    controller.palette = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    LaunchedEffect(snapshot) { snapshot?.let(controller::onSnapshot) }
    LaunchedEffect(controller) { nav.remote.askEnded.collect { if (it.agentAsk) controller.onAskEnded(it) } }
    val statusTop = with(density) { WindowInsets.statusBars.getTop(this).toDp().value }
    controller.topChrome = statusTop + 64f
    controller.bottomChrome = 84f

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val glView = remember { arrayOfNulls<GLSurfaceView>(1) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { glView[0]?.onResume(); controller.start() }
                Lifecycle.Event.ON_PAUSE -> { controller.stop(); glView[0]?.onPause() }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) controller.start()
        onDispose {
            lifecycle.removeObserver(observer)
            controller.stop()
            controller.attach(null)
        }
    }

    val palette = pal
    Box(Modifier.fillMaxSize().background(palette.canvas)) {
        AndroidView(
            factory = { context ->
                GLSurfaceView(context).apply {
                    setEGLContextClientVersion(3)
                    setEGLConfigChooser(8, 8, 8, 8, 0, 0)
                    preserveEGLContextOnPause = true
                    setRenderer(CanvasRenderer(context.applicationContext, frames = { controller.frame }, drawn = { controller.drawn = it }))
                    renderMode = GLSurfaceView.RENDERMODE_WHEN_DIRTY
                    glView[0] = this
                    controller.attach(this)
                }
            },
            modifier = Modifier.fillMaxSize().onSizeChanged { controller.resize(it.width / density.density, it.height / density.density) },
        )
        Box(Modifier.fillMaxSize().pointerInput(controller, nav) { gestures(controller, nav, view) })
        TopScrim(controller)
        Chrome(nav, controller, snapshot)
        DropHint(controller)
        MenuLayer(controller, nav)
        LiveSheet(nav, Modifier.align(Alignment.BottomCenter))
    }
}

// ── Gestures ──────────────────────────────────────────────────────────────

private enum class Gesture { PENDING, PAN, PINCH, CARRY, BUBBLE, DONE }

private suspend fun PointerInputScope.gestures(c: CanvasController, nav: Nav, view: View) {
    var lastTapAt = 0L
    var lastTapX = 0f
    var lastTapY = 0f
    val px = density
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        val sx = down.position.x / px
        val sy = down.position.y / px
        c.stopFling()
        var mode = Gesture.PENDING
        val onMenu = c.onMenu(sx, sy)
        if (c.menu == null) {
            c.pressedAgent = c.hitAgent(sx, sy)
            c.pressedBubble = if (c.pressedAgent == null) c.hitBubble(sx, sy) else null
            c.pressedLink = if (c.pressedAgent == null && c.pressedBubble == null) c.hitLink(sx, sy) else null
            c.wake()
        }
        val tracker = VelocityTracker()
        tracker.addPosition(down.uptimeMillis, down.position)
        val longPressAt = down.uptimeMillis + viewConfiguration.longPressTimeoutMillis
        val slop = viewConfiguration.touchSlop / px
        var lastX = sx
        var lastY = sy
        var lastSpan = 0f
        var lastCount = 1
        while (true) {
            val wait = if (mode == Gesture.PENDING) longPressAt - (currentEvent.changes.firstOrNull()?.uptimeMillis ?: down.uptimeMillis) else Long.MAX_VALUE
            val event = if (mode == Gesture.PENDING) withTimeoutOrNull(wait.coerceAtLeast(1)) { awaitPointerEvent() } else awaitPointerEvent()
            if (event == null) {
                // Long press: carry an agent or a bubble, or open the canvas menu.
                if (c.menu != null) { mode = Gesture.DONE; continue }
                val agent = c.hitAgent(sx, sy)
                val bubble = if (agent == null) c.hitBubble(sx, sy) else null
                when {
                    agent != null -> { c.startCarry(agent, lastX, lastY); mode = Gesture.CARRY }
                    bubble != null -> { c.startBubbleDrag(bubble, lastX, lastY); mode = Gesture.BUBBLE }
                    else -> { c.openMenu(canvasMenu(nav, c, lastX, lastY)); mode = Gesture.DONE }
                }
                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                continue
            }
            val pressed = event.changes.filter { it.pressed }
            event.changes.firstOrNull()?.let { tracker.addPosition(it.uptimeMillis, it.position) }
            if (pressed.isEmpty()) {
                val up = event.changes.firstOrNull()
                when (mode) {
                    Gesture.PENDING -> {
                        val time = up?.uptimeMillis ?: 0L
                        if (!onMenu) {
                            val twice = time - lastTapAt < 320 && hypot(sx - lastTapX, sy - lastTapY) < 40
                            tap(c, nav, sx, sy, twice)
                            lastTapAt = if (twice) 0L else time
                            lastTapX = sx; lastTapY = sy
                        }
                    }
                    Gesture.PAN -> {
                        val v = tracker.calculateVelocity()
                        c.fling(v.x / px, v.y / px)
                    }
                    Gesture.CARRY -> {
                        c.endCarry()?.let { drop ->
                            val body = JSONObject().put("ids", JSONArray(drop.ids)).put("x", drop.x.toDouble()).put("y", drop.y.toDouble())
                            if (drop.bubble != null) body.put("bubble", drop.bubble)
                            nav.run("/v1/agent/drop", body, quiet = true)
                            view.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                        }
                    }
                    Gesture.BUBBLE -> c.endBubbleDrag()?.let { move ->
                        nav.run("/v1/bubble/move", JSONObject().put("id", move.id).put("x", move.x.toDouble()).put("y", move.y.toDouble()), quiet = true)
                    }
                    else -> Unit
                }
                c.pressedAgent = null
                c.pressedBubble = null
                c.pressedLink = null
                c.wake()
                break
            }
            val cx = pressed.map { it.position.x }.average().toFloat() / px
            val cy = pressed.map { it.position.y }.average().toFloat() / px
            val span = if (pressed.size > 1) pressed.map { hypot(it.position.x / px - cx, it.position.y / px - cy) }.average().toFloat() else 0f
            if (pressed.size != lastCount) {
                lastX = cx; lastY = cy; lastSpan = span; lastCount = pressed.size
                if (pressed.size > 1 && (mode == Gesture.PENDING || mode == Gesture.PAN)) {
                    mode = Gesture.PINCH
                    c.pressedAgent = null; c.pressedBubble = null; c.pressedLink = null
                }
            }
            when (mode) {
                Gesture.PENDING -> if (hypot(cx - sx, cy - sy) > slop) {
                    if (c.menu != null && !onMenu) { c.closeMenu(); mode = Gesture.DONE }
                    else if (onMenu) mode = Gesture.DONE
                    else {
                        mode = Gesture.PAN
                        c.pressedAgent = null; c.pressedBubble = null; c.pressedLink = null
                        lastX = cx; lastY = cy
                    }
                }
                Gesture.PAN -> { c.panBy(cx - lastX, cy - lastY); lastX = cx; lastY = cy }
                Gesture.PINCH -> {
                    if (pressed.size > 1 && lastSpan > 1f) c.zoomAbout(lastX, lastY, span / lastSpan, cx - lastX, cy - lastY)
                    else c.panBy(cx - lastX, cy - lastY)
                    lastX = cx; lastY = cy; lastSpan = span
                }
                Gesture.CARRY -> c.moveCarry(cx, cy)
                Gesture.BUBBLE -> c.moveBubbleDrag(cx, cy)
                else -> Unit
            }
            if (mode != Gesture.PENDING) event.changes.forEach { it.consume() }
        }
    }
}

private fun tap(c: CanvasController, nav: Nav, x: Float, y: Float, twice: Boolean) {
    if (c.menu != null) { c.closeMenu(); return }
    val snap = nav.remote.snapshot.value ?: return
    val team = snap.team
    val agent = c.hitAgent(x, y)
    if (agent != null && snap.claudeMode) {
        // A session bubble opens the thing it IS: its terminal. Its menu is on a long press.
        c.selection.clear()
        c.selection += agent
        c.selected = agent
        snap.session(agent)?.let { nav.openSession(it) }
        return
    }
    if (agent != null) {
        c.selection.clear()
        c.selection += agent
        c.selected = agent
        val home = team.groupOf(agent)
        val glass = home != null && home.members.size > 1 && c.blobs.any { it.id == home.id && it.glass > .5f }
        val at = c.agentScreen(agent) ?: floatArrayOf(x, y)
        c.openMenu(agentMenu(nav, c, snap, agent, if (glass) home!!.id else null, at[0], at[1]))
        return
    }
    val bubble = c.hitBubble(x, y)
    if (bubble != null) {
        c.openMenu(bubbleMenu(nav, c, snap, bubble))
        return
    }
    val link = c.hitLink(x, y)
    if (link != null) {
        c.selection.clear()
        c.openMenu(linkMenu(nav, snap, link, x, y))
        return
    }
    c.selection.clear()
    if (twice) c.fit(true)
}

// ── Menus (CanvasView.contextMenu) ────────────────────────────────────────

private fun agentMenu(nav: Nav, c: CanvasController, snap: Snapshot, id: String, card: String?, x: Float, y: Float): Menu {
    val team = snap.team
    val a = team.agent(id)!!
    val home = team.groupOf(id)
    val items = ArrayList<MenuItem>()
    // Claude mode: the bubble is a session, so its menu is what a session can do. Nothing below this
    // applies — there is no team to lead, no bubble to move it to and no chat of ours to open.
    val session = if (snap.claudeMode) snap.session(id) else null
    if (session != null) {
        items += MenuItem(R.drawable.ic_message_square, "Open") { nav.openSession(session) }
        // The same conversation, the other window.
        items += MenuItem(
            if (session.terminalView) R.drawable.ic_message_square else R.drawable.ic_square_terminal,
            if (session.terminalView) "Show as chat" else "Show as terminal",
        ) { nav.showSessionAs(session, !session.terminalView) }
        items += MenuItem(R.drawable.ic_history, "Continue a conversation…") { nav.dialog = Dialog.Resume(id) }
        items += MenuItem(R.drawable.ic_refresh_cw, "Run it again") {
            nav.run("/v1/session/restart", JSONObject().put("id", id)) { result ->
                (result.text ?: result.data?.optString("id")?.takeIf { t -> t.isNotBlank() })?.let { t ->
                    nav.terminalId = t
                    nav.terminalOpen = true
                }
            }
        }
        items += MenuItem(R.drawable.ic_sliders_horizontal, "Session settings…") { nav.dialog = Dialog.EditSession(id) }
        items += MenuItem(R.drawable.ic_x, "Close session", danger = true) {
            nav.dialog = Dialog.Confirm(
                "Close ${a.name}?",
                "It moves to Closed and can be reopened. Its terminal keeps running, and the folder stays as it is.",
                "Close session", danger = true,
            ) { nav.run("/v1/session/close", JSONObject().put("id", id)) }
        }
        // The subtitle is what the CLI says it is doing, read off its own terminal on the PC.
        val doing = a.doing?.takeIf { it.isNotBlank() } ?: session.command.ifBlank { dev.pointbridge.remote.net.Sessions.DEFAULT_COMMAND }
        return Menu(card, x, y, a.name, doing, items, id, gap = 30f)
    }
    items += MenuItem(R.drawable.ic_message_square, "Chat with ${a.name}") { nav.openChat("agent:$id") }
    items += MenuItem(R.drawable.ic_pencil, "Edit agent") { nav.dialog = Dialog.EditAgent(id) }
    // Interrupts only the turn it's running (it keeps its session); its job carries on, and turns waiting for it go ahead.
    // Force stop ends the process outright, for a turn that's stuck.
    if (snap.run.concurrent && dev.pointbridge.remote.net.Jobs.working(snap.run.jobs, id)) {
        items += MenuItem(R.drawable.ic_square, "Interrupt ${a.name}") { nav.stop(dev.pointbridge.remote.net.StopTarget.Agent(id), snap.caps) }
        items += MenuItem(R.drawable.ic_x, "Force stop ${a.name}'s turn") {
            nav.run("/v1/run/stop", dev.pointbridge.remote.net.Stops.body(dev.pointbridge.remote.net.StopTarget.Agent(id), kill = true))
        }
    }
    if (home != null) {
        val lead = (home.lead ?: home.members.firstOrNull()) == id
        items += MenuItem(
            R.drawable.ic_crown, "Team lead",
            toggle = lead, enabled = home.members.size > 1,
            onToggle = { on -> nav.run("/v1/agent/lead", JSONObject().put("id", id).put("lead", on)) },
        ) {}
        items += MenuItem(R.drawable.ic_network, "Connections…") { nav.dialog = Dialog.Connections(home.id) }
    }
    // Questions from other bubbles this agent is answering now (REMOTE.md, Asking for help). A question put to the
    // user rides no connection and is answered in the chat, not here.
    for (ask in snap.asks.filter { it.agentAsk && it.by == id }) {
        val asker = team.agent(ask.from)?.name ?: "a teammate"
        items += MenuItem(R.drawable.ic_square, "Stop answering $asker") { nav.run("/v1/ask/stop", JSONObject().put("id", ask.id), quiet = true) }
    }
    if (home != null && home.members.size > 1) {
        items += MenuItem(R.drawable.ic_ungroup, "Move to new bubble") {
            val nx = home.x + K.estimatedExtent(home.members.size) + 110
            val ny = home.y + 40
            nav.run("/v1/agent/drop", JSONObject().put("ids", JSONArray(listOf(id))).put("x", nx.toDouble()).put("y", ny.toDouble()))
        }
    }
    items += MenuItem(0, "", action = null)
    items += MenuItem(R.drawable.ic_trash_2, "Remove agent", danger = true) {
        nav.dialog = Dialog.Confirm("Remove agent", "Remove ${a.name} from the team? Its chat goes with it.", "Remove", danger = true) {
            nav.run("/v1/agent/remove", JSONObject().put("id", id))
        }
    }
    val subtitle = when {
        a.status != null && !a.doing.isNullOrBlank() -> a.status + "  " + a.doing
        a.status != null -> a.status
        else -> providerLabel(a.provider) + if (a.model.isBlank()) "" else "  " + a.model
    }
    return Menu(card, x, y, a.name, subtitle, items, id, gap = 30f)
}

private fun bubbleMenu(nav: Nav, c: CanvasController, snap: Snapshot, id: String): Menu {
    val team = snap.team
    val b = team.bubble(id)!!
    val main = team.root
    val items = ArrayList<MenuItem>()
    items += MenuItem(R.drawable.ic_message_square, "Open group chat") { nav.openChat("bubble:$id") }
    items += MenuItem(R.drawable.ic_user_plus, "Add agent to bubble") { nav.dialog = Dialog.AddAgent(id) }
    items += MenuItem(R.drawable.ic_pencil, "Rename") { nav.dialog = Dialog.RenameBubble(id) }
    items += MenuItem(0, "", action = null)
    items += MenuItem(R.drawable.ic_network, "Connections…") { nav.dialog = Dialog.Connections(id) }
    if (main?.id != id) {
        items += MenuItem(R.drawable.ic_crown, "Make main bubble") { nav.run("/v1/bubble/main", JSONObject().put("id", id)) }
        if (b.parents.isNotEmpty())
            items += MenuItem(R.drawable.ic_ungroup, if (b.parents.size > 1) "Detach from all controllers" else "Detach from controller") {
                nav.run("/v1/bubble/parents", JSONObject().put("id", id).put("parents", org.json.JSONArray()))
            }
    }
    val n = b.members.size
    val subtitle = "$n " + (if (n == 1) "agent" else "agents") + if (main?.id == id) "  Main bubble" else ""
    return Menu(id, 0f, 0f, b.name, subtitle, items, null)
}

/** A connection's menu (CanvasView's link menu): switch its mode, reverse it or remove it. */
private fun linkMenu(nav: Nav, snap: Snapshot, link: Team.Connection, x: Float, y: Float): Menu {
    val team = snap.team
    val a = team.bubble(link.a)
    val b = team.bubble(link.b)
    val an = a?.name ?: "?"
    val bn = b?.name ?: "?"
    fun set(from: String, to: String, mode: Team.LinkMode?) = nav.run(
        "/v1/bubble/link",
        JSONObject().put("a", from).put("b", to).put("mode", mode?.wire ?: JSONObject.NULL),
    )
    // Directions are checked with this connection taken away, as the PC replaces it.
    val apart = team.without(link.a, link.b)
    fun refused(child: String, controller: String): String? = apart.whyNotParent(child, controller)
    val items = ArrayList<MenuItem>()
    if (link.mode.controls) {
        items += MenuItem(R.drawable.ic_network, "Hierarchy", toggle = link.mode == Team.LinkMode.HIERARCHY, radio = true,
            onToggle = { set(link.a, link.b, Team.LinkMode.HIERARCHY) }) {}
        items += MenuItem(R.drawable.ic_messages_square, "Hierarchy + communication", toggle = link.mode == Team.LinkMode.BOTH, radio = true,
            onToggle = { set(link.a, link.b, Team.LinkMode.BOTH) }) {}
        items += MenuItem(R.drawable.ic_message_square, "Communication only", toggle = false, radio = true,
            onToggle = { set(link.a, link.b, Team.LinkMode.TALK) }) {}
        items += MenuItem(0, "", action = null)
        val why = refused(link.a, link.b)
        items += MenuItem(R.drawable.ic_arrow_up_down, "Reverse: “$bn” controls “$an”", enabled = why == null) {
            if (why != null) nav.toast(why, dev.pointbridge.remote.ui.ToastKind.WARN) else set(link.b, link.a, link.mode)
        }
    } else {
        items += MenuItem(R.drawable.ic_message_square, "Communication only", toggle = true, radio = true, onToggle = {}) {}
        val aControls = refused(link.b, link.a)
        items += MenuItem(R.drawable.ic_network, "“$an” controls “$bn” (keeps communication)", enabled = aControls == null) {
            if (aControls != null) nav.toast(aControls, dev.pointbridge.remote.ui.ToastKind.WARN) else set(link.a, link.b, Team.LinkMode.BOTH)
        }
        val bControls = refused(link.a, link.b)
        items += MenuItem(R.drawable.ic_network, "“$bn” controls “$an” (keeps communication)", enabled = bControls == null) {
            if (bControls != null) nav.toast(bControls, dev.pointbridge.remote.ui.ToastKind.WARN) else set(link.b, link.a, Team.LinkMode.BOTH)
        }
    }
    items += MenuItem(0, "", action = null)
    items += MenuItem(R.drawable.ic_trash_2, "Remove connection", danger = true) { set(link.a, link.b, null) }
    val asks = snap.asks.filter { it.agentAsk && link.joins(it.fromBubble, it.toBubble) }
    if (asks.isNotEmpty()) {
        items += MenuItem(0, "", action = null)
        val now = System.currentTimeMillis()
        for (ask in asks) {
            val from = team.agent(ask.from)?.name ?: ask.from
            val by = team.agent(ask.by)?.name ?: ask.by
            val secs = ((now - ask.startedAt) / 1000).coerceAtLeast(0)
            items += MenuItem(R.drawable.ic_messages_square, "$from asking $by · " + dev.pointbridge.remote.net.Processes.duration(secs), enabled = false, info = true) {}
        }
    }
    val title = if (link.mode.controls) "$an → $bn" else "$an ↔ $bn"
    return Menu(null, x, y, title, link.mode.label, items, null, gap = 14f, link = link, width = 330f)
}

private fun canvasMenu(nav: Nav, c: CanvasController, x: Float, y: Float): Menu {
    val items = ArrayList<MenuItem>()
    items += MenuItem(R.drawable.ic_user_plus, "Add agent here") { nav.dialog = Dialog.AddAgent(null) }
    if (c.selection.isNotEmpty()) {
        val ids = c.selection.toList()
        items += MenuItem(R.drawable.ic_layers, "Group selection into bubble") { nav.dialog = Dialog.GroupAgents(ids) }
    }
    items += MenuItem(R.drawable.ic_maximize, "Fit team") { c.fit(true) }
    return Menu(null, x, y, null, null, items, null)
}

// ── Overlays ──────────────────────────────────────────────────────────────

/** Keeps the status bar and header readable over bright clouds. */
@Composable
private fun TopScrim(c: CanvasController) {
    val p = pal
    Box(Modifier.fillMaxWidth().height((c.topChrome + 8).dp).background(Brush.verticalGradient(listOf(p.canvas.copy(alpha = .82f), p.canvas.copy(alpha = 0f)))))
}

@Composable
private fun Chrome(nav: Nav, c: CanvasController, snapshot: Snapshot?) {
    val s = snapshot ?: return
    val p = pal
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    if (s.run.busy) LaunchedEffect(Unit) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 18.dp, end = 10.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.logo), "Pointbridge", Modifier.size(40.dp), colorFilter = ColorFilter.tint(p.text))
        Row(Modifier.weight(1f).padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.run.busy) {
                val secs = ((now - s.run.startedAt) / 1000).coerceAtLeast(0)
                // Several jobs keep their own clocks in the Live sheet.
                val elapsed = if (s.run.startedAt > 0 && s.run.jobs.size <= 1) "  " + secs / 60 + ":" + (secs % 60).toString().padStart(2, '0') else ""
                Spinner(12.dp, p.text2)
                Spacer(Modifier.width(7.dp))
                // Several jobs: the count reads shorter than the PC's "Running 2 jobs" beside the chips.
                Txt((if (s.run.jobs.size > 1) "${s.run.jobs.size} jobs" else s.run.status) + elapsed, Size.small, p.text2)
            }
        }
        // With both showing, their labels would push the last chips off the screen.
        val crowded = s.run.busy && s.team.unsaved
        // Stop interrupts every job: the agents keep their sessions and the next message carries on.
        if (s.run.busy) Chip(R.drawable.ic_square, if (crowded) null else "Stop", p.text) { nav.stop(dev.pointbridge.remote.net.StopTarget.Everything, s.caps, s.run.concurrent) }
        if (s.team.unsaved) Chip(R.drawable.ic_save, if (crowded) null else "Save", p.amber) { nav.run("/v1/team/save") }
        if (s.build != null) Chip(R.drawable.ic_hammer, null, if (s.build.running != null) p.green else p.text2) { nav.buildOpen = true }
        if (s.screen != null) Chip(R.drawable.ic_monitor, null, if (s.screen.live) p.green else p.text2) { nav.screenOpen = true }
        if (s.terminals != null) Chip(R.drawable.ic_square_terminal, null, p.text2) { nav.terminalOpen = true }
        // Claude mode: the same two views the PC has, one tap apart.
        if (s.claudeMode) Chip(R.drawable.ic_layers, null, p.text2) { nav.showSessionBubbles(false) }
        Chip(R.drawable.ic_maximize, null, p.text2) { c.fit(true) }
    }
}

@Composable
private fun Chip(icon: Int, label: String?, tint: Color, onClick: () -> Unit) {
    val p = pal
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.padding(start = 8.dp).height(38.dp).clip(shape).background(p.c(0xff222222))
            .pressable(onClick = onClick).padding(horizontal = if (label == null) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, tint, 17.dp)
        if (label != null) { Spacer(Modifier.width(7.dp)); Txt(label, Size.secondary, tint, FontWeight.Medium) }
    }
}

@Composable
private fun DropHint(c: CanvasController) {
    val hint = c.dropHint ?: return
    val p = pal
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.graphicsLayer {
            // Float translation on an offscreen layer: the pill follows the finger without snapping to whole pixels.
            c.tick.longValue
            compositingStrategy = CompositingStrategy.Offscreen
            translationX = kotlin.math.max(12f * density, (c.hintX - 90) * density)
            translationY = kotlin.math.max(0f, (c.hintY - 86) * density)
        }.clip(shape).background(p.c(0xff181818)).padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Txt(hint, Size.secondary, p.text, FontWeight.Medium) }
}

@Composable
private fun MenuLayer(c: CanvasController, nav: Nav) {
    val open = c.menu
    val shown = open ?: c.fadingMenu ?: return
    if (shown.card != null) CardItems(c, shown, live = open === shown) { x, y ->
        // The strip switches the card between the bubble's menu and each member's.
        val snap = nav.remote.snapshot.value ?: return@CardItems
        val agent = c.slotAt(x, y)
        c.selection.clear()
        if (agent != null) {
            c.selection += agent
            c.selected = agent
            c.openMenu(agentMenu(nav, c, snap, agent, shown.card, x, y))
        } else if (shown.agent != null) {
            c.openMenu(bubbleMenu(nav, c, snap, shown.card))
        }
    }
    else if (open != null) FlatMenu(c, open)
}

/** The in-bubble menu: items over the glass card, fading with it. */
@Composable
private fun CardItems(c: CanvasController, m: Menu, live: Boolean, onStrip: (Float, Float) -> Unit) {
    Box(
        Modifier
            .graphicsLayer {
                // The card drifts with its bubble: a float translation of an offscreen layer keeps the items on the
                // glass at subpixel positions, following the frame GL drew.
                c.tick.longValue
                val f = c.drawn ?: c.frame
                val r = f?.card ?: floatArrayOf(0f, 0f)
                compositingStrategy = CompositingStrategy.Offscreen
                translationX = r[0] * density
                translationY = r[1] * density
                alpha = f?.itemsT ?: 0f
            }
            // The card's size is worked out each frame (and changes when one menu replaces another), so measure it
            // there, reading the frame tick so a new size is laid out right away.
            .layout { measurable, _ ->
                c.tick.longValue
                val wPx = (c.cardW * density).roundToInt().coerceAtLeast(0)
                val hPx = (c.cardH * density).roundToInt().coerceAtLeast(0)
                val placeable = measurable.measure(androidx.compose.ui.unit.Constraints.fixed(wPx, hPx))
                layout(wPx, hPx) { placeable.place(0, 0) }
            }
            .then(if (live) Modifier.clickable(remember { MutableInteractionSource() }, null) {} else Modifier),
    ) {
        if (live) Box(
            Modifier.fillMaxWidth().height(K.CARD_STRIP.dp).pointerInput(m) {
                detectTapGestures { pos -> onStrip(c.cardX + pos.x / density, c.cardY + pos.y / density) }
            },
        )
        Column(Modifier.padding(start = K.CARD_PAD.dp, end = K.CARD_PAD.dp, top = K.CARD_STRIP.dp)) {
            MenuBody(c, m, glass = true, live = live)
        }
    }
}

@Composable
private fun FlatMenu(c: CanvasController, m: Menu) {
    val p = pal
    val shape = RoundedCornerShape(12.dp)
    Box(
        Modifier
            .graphicsLayer {
                c.tick.longValue
                val r = c.flatRect(m)
                val t = easeOut(clamp(((c.now() - c.menuOpenedAt) / .15).toFloat(), 0f, 1f))
                compositingStrategy = CompositingStrategy.Offscreen
                translationX = r[0] * density
                translationY = r[1] * density
                alpha = t
                val s = lerp(.95f, 1f, t)
                scaleX = s; scaleY = s
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f)
            }
            .size(width = c.flatRect(m)[2].dp, height = m.height.dp)
            .clip(shape).background(p.c(0xff1b1b1b))
            .clickable(remember { MutableInteractionSource() }, null) {},
    ) { Column { MenuBody(c, m, glass = false, live = true) } }
}

@Composable
private fun MenuBody(c: CanvasController, m: Menu, glass: Boolean, live: Boolean) {
    val p = pal
    Spacer(Modifier.height(K.MENU_PAD.dp))
    if (m.title != null) {
        Column(Modifier.height(K.HEADER.dp).padding(horizontal = 14.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            Txt(m.title, Size.body, p.text, FontWeight.SemiBold)
            if (!m.subtitle.isNullOrBlank()) { Spacer(Modifier.height(2.dp)); Txt(m.subtitle, Size.small, p.text3) }
        }
    }
    for (item in m.items) {
        if (item.action == null) {
            Box(Modifier.fillMaxWidth().height(K.SEPARATOR.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(0.6.dp).background(if (glass) Color.White.copy(alpha = .1f) else p.c(0xff2c2c2c)))
            }
            continue
        }
        MenuRow(c, item, glass, live, p)
    }
}

@Composable
private fun MenuRow(c: CanvasController, item: MenuItem, glass: Boolean, live: Boolean, p: Palette) {
    if (item.toggle != null) {
        ToggleRow(c, item, glass, live, p)
        return
    }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val plate = when {
        !pressed || item.info -> Color.Transparent
        glass -> (if (item.danger) p.red else Color.White).copy(alpha = if (item.danger) .16f else .09f)
        else -> if (item.danger) p.dangerPlate else p.c(0xff2a2a2a)
    }
    val colour = if (item.danger) (if (pressed) p.dangerText else p.red) else if (pressed) p.text else p.c(0xffd6d6d6)
    Row(
        Modifier.fillMaxWidth().height(K.ITEM.dp).padding(horizontal = K.MENU_PAD.dp).clip(RoundedCornerShape(8.dp)).background(plate)
            .then(
                when {
                    !live || item.info -> Modifier
                    // A disabled row stays open and says why (its action shows the reason).
                    !item.enabled -> Modifier.clickable(source, null) { item.action?.invoke() }
                    else -> Modifier.clickable(source, null) { c.closeMenu(); item.action?.invoke() }
                },
            )
            .graphicsLayer { alpha = if (item.enabled || item.info) 1f else .45f }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, if (item.danger) colour else if (pressed) p.text else if (item.info) p.text3 else p.text2, 19.dp)
        Spacer(Modifier.width(13.dp))
        // Long labels (a link menu's “A” controls “B” (keeps communication)) take a second, smaller line rather than a cut.
        val long = item.label.length > 32
        Txt(item.label, if (item.info || long) Size.secondary else Size.body, if (item.info) p.text3 else colour, maxLines = if (long) 2 else 1, lineHeight = if (long) 16.sp else androidx.compose.ui.unit.TextUnit.Unspecified)
    }
}

/** A menu row with a switch; it stays open so the switch can be seen flipping. */
@Composable
private fun ToggleRow(c: CanvasController, item: MenuItem, glass: Boolean, live: Boolean, p: Palette) {
    var on by remember(item) { androidx.compose.runtime.mutableStateOf(item.toggle == true) }
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val knob by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, androidx.compose.animation.core.spring(dampingRatio = .8f, stiffness = 600f), label = "switch")
    val plate = if (pressed && item.enabled) (if (glass) Color.White.copy(alpha = .09f) else p.c(0xff2a2a2a)) else Color.Transparent
    Row(
        Modifier.fillMaxWidth().height(K.ITEM.dp).padding(horizontal = K.MENU_PAD.dp).clip(RoundedCornerShape(8.dp)).background(plate)
            .then(
                when {
                    !live || !item.enabled -> Modifier
                    // One of several choices: picking another one applies it and closes the menu; the chosen one stays put.
                    item.radio -> Modifier.clickable(source, null) { if (!on) { on = true; c.closeMenu(); item.onToggle?.invoke(true) } }
                    else -> Modifier.clickable(source, null) { on = !on; item.onToggle?.invoke(on) }
                },
            )
            .graphicsLayer { alpha = if (item.enabled) 1f else .45f }
            .padding(horizontal = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(item.icon, if (on) p.amber else p.text2, 19.dp)
        Spacer(Modifier.width(13.dp))
        Txt(item.label, Size.body, p.c(0xffd6d6d6), modifier = Modifier.weight(1f))
        val track = androidx.compose.ui.graphics.lerp(if (glass) Color.White.copy(alpha = .16f) else p.c(0xff333333), p.c(0xffe6e6e6), knob)
        Box(Modifier.size(width = 36.dp, height = 21.dp).clip(RoundedCornerShape(11.dp)).background(track)) {
            Box(
                Modifier.graphicsLayer { translationX = (2.5.dp + 15.dp * knob).toPx(); translationY = 2.5.dp.toPx() }
                    .size(16.dp).clip(RoundedCornerShape(8.dp))
                    .background(androidx.compose.ui.graphics.lerp(p.c(0xffa1a1a1), p.c(0xff0a0a0a), knob)),
            )
        }
    }
}
