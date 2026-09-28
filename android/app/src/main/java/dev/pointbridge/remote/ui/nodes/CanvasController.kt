package dev.pointbridge.remote.ui.nodes

import android.opengl.GLSurfaceView
import android.view.Choreographer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pointbridge.remote.net.AskEnded
import dev.pointbridge.remote.net.Snapshot
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.THEMES
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * A menu item; a null action is a divider. A [toggle] row shows a switch in that state and stays open when
 * tapped, calling [onToggle] with the new value; [enabled] false dims it (a plain row then keeps the menu open and
 * runs its action, which says why). A [radio] toggle is one of several choices: tapping an off one closes the menu and
 * calls [onToggle] with true, tapping the chosen one does nothing. An [info] row is dimmed text that can't be tapped.
 */
internal class MenuItem(
    val icon: Int, val label: String, val danger: Boolean = false,
    val toggle: Boolean? = null, val enabled: Boolean = true, val onToggle: ((Boolean) -> Unit)? = null,
    val radio: Boolean = false, val info: Boolean = false,
    val action: (() -> Unit)?,
)

/**
 * An open menu. [card] is the bubble whose glass swells into a card holding it (grouped agents and bubbles);
 * otherwise it is a flat menu at [x], [y] (dp), like the desktop's menus for solo agents and the empty canvas.
 */
internal class Menu(
    val card: String?, val x: Float, val y: Float, val title: String?, val subtitle: String?, val items: List<MenuItem>, val agent: String?,
    /** Space kept between the anchor and a flat menu, so it opens beside (not over) the agent it belongs to. */
    val gap: Float = 0f,
    /** The connection a link menu belongs to; it stays lit while the menu is open. */
    val link: Team.Connection? = null,
    /** A flat menu's widest size (dp); it narrows to fit the screen. */
    val width: Float = 280f,
) {
    val height: Float get() = K.MENU_PAD * 2 + (if (title != null) K.HEADER else 0f) + items.sumOf { (if (it.action == null) K.SEPARATOR else K.ITEM).toDouble() }.toFloat()
}

/** A label drawn over the canvas (bubble names). Centre x, top y in dp. */
internal class Label(val text: String, val x: Float, val y: Float, val alpha: Float)

/** One drawn connection's screen polyline (dp), kept so a touch can find it. */
internal class LinkHit(val points: FloatArray, val conn: Team.Connection)

/**
 * The connection whose line passes nearest (x, y), or null when none comes within [slop] dp. Links are tested in the
 * order they were drawn and the nearest wins, so two that cross are told apart by which one the finger is closer to.
 */
internal fun nearestLink(hits: List<LinkHit>, x: Float, y: Float, slop: Float): Team.Connection? {
    var best: Team.Connection? = null
    var bestD = slop
    for (hit in hits) {
        val d = distanceToPolyline(hit.points, x, y)
        if (d < bestD) { bestD = d; best = hit.conn }
    }
    return best
}

/**
 * The team canvas's state and motion, on the main thread: agent and bubble positions easing toward what the
 * desktop's physics reports, the camera, touches, and the menu card, turned into a [Frame] for the GL thread
 * each vsync. Ports CanvasView's frame logic (blobs, links, glass looks, labels, the card layout and curves).
 */
internal class CanvasController {
    var palette: Palette = Palette(THEMES[0])
    var density = 1f
    private var snapshot: Snapshot? = null

    // View, in dp. The chrome insets keep fits and the menu card clear of the header and the Live sheet.
    var w = 0f; private set
    var h = 0f; private set
    var topChrome = 90f
    var bottomChrome = 84f
    var zoom = 1f; private set
    var panX = 0f; private set
    var panY = 0f; private set
    private var targetZoom = 1f
    private var targetPanX = 0f
    private var targetPanY = 0f
    private var fitted = false
    private var flingX = 0f
    private var flingY = 0f

    private class Body(var x: Float, var y: Float) { var vx = 0f; var vy = 0f }
    private class Hold(val x: Float, val y: Float, val until: Double)

    private val agents = HashMap<String, Body>()
    private val anchors = HashMap<String, Body>()
    private val holds = HashMap<String, Hold>()
    private val born = HashMap<String, Double>()
    private val bubbleBorn = HashMap<String, Double>()
    private var knownAgents: Set<String>? = null
    private var knownBubbles: Set<String>? = null
    private val eased = Eased()
    private val startedAt = System.nanoTime()

    // Touch state.
    var pressedAgent: String? = null
    var pressedBubble: String? = null
    /** A connection under the finger, lit while pressed. */
    var pressedLink: Team.Connection? = null
    val selection = LinkedHashSet<String>()
    var selected: String? = null

    private class Carry(val ids: List<String>, val offsets: Map<String, FloatArray>, val home: String?, var wx: Float, var wy: Float)
    private var carry: Carry? = null
    private var dropTarget: String? = null
    private var dropNew = false
    /** What releasing a carried agent would do, shown by the finger. */
    var dropHint by mutableStateOf<String?>(null)
    var hintX = 0f; private set
    var hintY = 0f; private set

    private class BubbleDrag(val id: String, val grabX: Float, val grabY: Float, val startX: Float, val startY: Float, var x: Float, var y: Float)
    private var bubbleDrag: BubbleDrag? = null

    // Menu.
    var menu by mutableStateOf<Menu?>(null)
        private set
    /** A card menu that was closed and is still fading out (drawn without input). */
    var fadingMenu by mutableStateOf<Menu?>(null)
        private set
    var menuOpenedAt = 0.0; private set
    private var menuBubble: String? = null
    private var menuHeadingOpen = false
    private var menuAnimStart = 0.0
    private var menuAnimFrom = 0f
    var menuOpenT = 0f; private set
    var menuItemsT = 0f; private set
    var cardX = 0f; private set
    var cardY = 0f; private set
    var cardW = 0f; private set
    var cardH = 0f; private set
    private val slots = HashMap<String, FloatArray>()

    // Output.
    @Volatile var frame: Frame? = null
    /** The last frame GL finished drawing; overlays follow it so they stay in step on slow GPUs. */
    @Volatile var drawn: Frame? = null
    val tick = mutableLongStateOf(0L)
    var labels: List<Label> = emptyList(); private set
    var blobs: List<Blob> = emptyList(); private set
    private var ghost: Blob? = null

    /** Each drawn link's screen polyline (dp), for touches; rebuilt every frame. */
    private val linkHits = ArrayList<LinkHit>()
    /** When the phone first saw each open question, so its pulse keeps a steady phase. */
    private val askSeen = HashMap<Int, Long>()
    /** Answered questions whose answer is travelling back along the link (one pass). */
    private class Returning(val ended: AskEnded, val startMs: Long)
    private val returning = ArrayList<Returning>()
    private var pulsing = false

    private var view: GLSurfaceView? = null
    private var running = false
    private var lastNanos = 0L
    private var frames = 0L
    private var busyUntil = 0.0

    fun now(): Double = (System.nanoTime() - startedAt) / 1e9

    /** The system's animator duration scale (developer options, or 0 when animations are removed). */
    private fun animScale(): Double = if (android.os.Build.VERSION.SDK_INT >= 33) android.animation.ValueAnimator.getDurationScale().toDouble() else 1.0

    // ── Lifecycle ─────────────────────────────────────────────────────────

    fun attach(view: GLSurfaceView?) { this.view = view }

    fun start() {
        if (running) return
        running = true
        lastNanos = 0L
        Choreographer.getInstance().postFrameCallback(callback)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(callback)
    }

    /** Something changed: keep rendering at full rate for a moment. */
    fun wake(seconds: Double = .6) {
        busyUntil = max(busyUntil, now() + seconds)
    }

    private val callback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val dt = if (lastNanos == 0L) 1 / 60f else clamp((frameTimeNanos - lastNanos) / 1e9f, 0f, 1 / 15f)
            lastNanos = frameTimeNanos
            frames++
            val active = step(now(), dt)
            val drifting = snapshot?.settings?.let { !it.reducedMotion && it.backdrop != "plain" } ?: false
            // Full rate while anything moves; the drifting clouds alone get the desktop's 30 fps wake.
            if (active || now() < busyUntil || (drifting && frames % 2 == 0L)) {
                tick.longValue++
                view?.requestRender()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun resize(width: Float, height: Float) {
        if (width <= 0 || height <= 0) return
        val oldW = w; val oldH = h
        w = width; h = height
        if (fitted && oldW > 0) {
            val dx = (w - oldW) / 2; val dy = (h - oldH) / 2
            panX += dx; targetPanX += dx; panY += dy; targetPanY += dy
        }
        wake()
    }

    // ── Snapshot ──────────────────────────────────────────────────────────

    fun onSnapshot(s: Snapshot) {
        val t = now()
        val ids = s.team.agents.map { it.id }.toSet()
        val bubbleIds = s.team.bubbles.map { it.id }.toSet()
        knownAgents?.let { old -> for (id in ids) if (id !in old) born[id] = t }
        knownBubbles?.let { old -> for (id in bubbleIds) if (id !in old) bubbleBorn[id] = t }
        knownAgents = ids
        knownBubbles = bubbleIds
        for (a in s.team.agents) if (a.id !in agents) agents[a.id] = Body(a.x, a.y)
        for (b in s.team.bubbles) if (b.id !in anchors) anchors[b.id] = Body(b.x, b.y)
        agents.keys.retainAll(ids)
        anchors.keys.retainAll(bubbleIds)
        selection.retainAll(ids)
        if (menu?.card != null && menu?.card !in bubbleIds) closeMenu()
        if (menu?.agent != null && menu?.agent !in ids) closeMenu()
        // A link menu describes one connection as it was: close it once that connection changed or went away.
        menu?.link?.let { link -> if (s.team.connection(link.a, link.b) != link) closeMenu() }
        snapshot = s
        wake(.3)
    }

    // ── Frame ─────────────────────────────────────────────────────────────

    /** Advances one frame; true while something animates. */
    fun step(t: Double, dt: Float): Boolean {
        val s = snapshot ?: return false
        eased.animating = false
        var moving = integrate(t, dt, s)
        blobs = buildBlobs(t, dt, s)
        // Glass fades in at two members — except in Claude mode, where every session is a bubble of its
        // own and always will be, so "alone" is the only state it has. On the Team rule the workspace
        // came out as bare logos on a flat grid, which is the canvas nowhere else (CanvasView.easeGlass).
        val lone = if (s.claudeMode) 1 else 2
        for (b in blobs) b.glass = eased.ease("bubble.glass." + b.id, if (b.solid() >= lone) 1f else 0f, 14f, dt)
        ghost?.let { it.glass = eased.ease("bubble.glass.ghost", if (it.solid() >= 2) 1f else 0f, 14f, dt) }
        if (!fitted && w > 0 && blobs.isNotEmpty()) { fit(false); fitted = true }
        moving = easeCamera(dt) || moving
        layoutMenu(t)
        frame = buildFrame(t, dt, s)
        return moving || eased.animating || carry != null || bubbleDrag != null || menuAnimating(t) || pulsing
    }

    private fun menuAnimating(t: Double) = menuBubble != null && t - menuAnimStart < .5 * max(1.0, animScale()) || (menu != null && t - menuOpenedAt < .3)

    private fun integrate(t: Double, dt: Float, s: Snapshot): Boolean {
        var moving = false
        val omega = 10f
        val drag = bubbleDrag
        val dragged = drag?.let { s.team.bubble(it.id) }
        val dragDX = if (drag != null) drag.x - drag.startX else 0f
        val dragDY = if (drag != null) drag.y - drag.startY else 0f
        holds.entries.removeIf { it.value.until < t }
        for (a in s.team.agents) {
            val body = agents[a.id] ?: continue
            val c = carry
            if (c != null && a.id in c.offsets) {
                val o = c.offsets.getValue(a.id)
                val nx = c.wx + o[0]; val ny = c.wy + o[1]
                // DRAG_SPRING-like: a stiff, quick follow so the logo stays under the finger.
                val k = 1 - kotlin.math.exp(-28f * dt)
                body.x += (nx - body.x) * k; body.y += (ny - body.y) * k
                body.vx = 0f; body.vy = 0f
                moving = true
                continue
            }
            var tx = a.x; var ty = a.y
            if (dragged != null && a.id in dragged.members) { tx += dragDX; ty += dragDY }
            holds["a:" + a.id]?.let { hold ->
                if (hypot(a.x - hold.x, a.y - hold.y) < 14f) holds.remove("a:" + a.id) else { tx = hold.x; ty = hold.y }
            }
            moving = spring(body, tx, ty, omega, dt) || moving
        }
        for (b in s.team.bubbles) {
            val body = anchors[b.id] ?: continue
            var tx = b.x; var ty = b.y
            if (drag != null && drag.id == b.id) { tx = drag.x; ty = drag.y }
            holds["b:" + b.id]?.let { hold ->
                if (hypot(b.x - hold.x, b.y - hold.y) < 4f) holds.remove("b:" + b.id) else { tx = hold.x; ty = hold.y }
            }
            moving = spring(body, tx, ty, omega, dt) || moving
        }
        return moving
    }

    /** A critically damped spring toward (tx, ty); true while it still moves. */
    private fun spring(body: Body, tx: Float, ty: Float, omega: Float, dt: Float): Boolean {
        val dx = body.x - tx; val dy = body.y - ty
        if (abs(dx) < .02f && abs(dy) < .02f && abs(body.vx) < .05f && abs(body.vy) < .05f) {
            body.x = tx; body.y = ty; body.vx = 0f; body.vy = 0f
            return false
        }
        body.vx += (-omega * omega * dx - 2 * omega * body.vx) * dt
        body.vy += (-omega * omega * dy - 2 * omega * body.vy) * dt
        body.x += body.vx * dt
        body.y += body.vy * dt
        return true
    }

    private fun progress(start: Double, duration: Double, t: Double): Float = clamp(((t - start) / duration).toFloat(), 0f, 1f)

    private fun buildBlobs(t: Double, dt: Float, s: Snapshot): List<Blob> {
        val out = ArrayList<Blob>()
        val hover = pressedAgent ?: carry?.ids?.firstOrNull()
        val carried = carry?.offsets?.keys ?: emptySet()
        for (bubble in s.team.bubbles) {
            val blob = Blob(bubble, bubble.id)
            var anyStill = false
            val anchor = anchors[bubble.id]
            for (id in bubble.members) {
                val p = agents[id] ?: continue
                val bornAt = born[id]
                val pop = if (bornAt == null) 1f else easeOutBack(progress(bornAt, .45, t))
                var r = K.GLASS_RADIUS * lerp(.35f, 1f, pop) + 1.5f * eased.ease("glass.hover.$id", id == hover, dt)
                if (id in carried) {
                    // A dragged agent pulls a neck of glass with it, then pinches off once it is well clear.
                    val extent = K.estimatedExtent(bubble.members.size)
                    val ax = anchor?.x ?: bubble.x; val ay = anchor?.y ?: bubble.y
                    val away = hypot(p.x - ax, p.y - ay)
                    r *= 1 - clamp((away - extent - 6) / 60, 0f, 1f)
                } else {
                    anyStill = true
                }
                blob.add(id, p.x, p.y, r)
            }
            if (blob.count == 0) continue
            for (i in 0 until blob.count) {
                if (anyStill && blob.ids[i] in carried) continue
                blob.include(blob.circles[i * 3], blob.circles[i * 3 + 1], max(blob.circles[i * 3 + 2], K.GLASS_RADIUS * .6f))
            }
            out += blob
        }
        dropPreview(out, dt)
        return out
    }

    /** CanvasView.liquidDropPreview: carried agents melt into the target, or gather in a droplet of their own. */
    private fun dropPreview(out: List<Blob>, dt: Float) {
        ghost = null
        val c = carry
        val carrying = c != null
        for (b in out) {
            val mergeT = eased.ease("merge." + b.id, if (carrying && b.id == dropTarget) 1f else 0f, 14f, dt)
            if (mergeT < .01f || c == null) continue
            val cx = b.cx(); val cy = b.cy()
            for (id in c.ids) {
                val p = agents[id] ?: continue
                if (id in b.ids) continue
                b.add(id, p.x, p.y, K.GLASS_RADIUS * mergeT)
                b.include(lerp(cx, p.x, mergeT), lerp(cy, p.y, mergeT), K.GLASS_RADIUS * mergeT)
            }
        }
        val newT = eased.ease("canvas.droplet", if (carrying && dropNew) 1f else 0f, 14f, dt)
        if (c == null || newT < .01f) return
        val g = Blob(null, "ghost")
        for (id in c.ids) {
            val p = agents[id] ?: continue
            g.add(id, p.x, p.y, K.GLASS_RADIUS * newT)
            g.include(p.x, p.y, K.GLASS_RADIUS)
        }
        if (g.count > 0) ghost = g
    }

    private fun easeCamera(dt: Float): Boolean {
        if (abs(flingX) > 1f || abs(flingY) > 1f) {
            val decay = kotlin.math.exp(-5f * dt)
            targetPanX += flingX * dt; targetPanY += flingY * dt
            panX = targetPanX; panY = targetPanY
            flingX *= decay; flingY *= decay
            return true
        }
        flingX = 0f; flingY = 0f
        val k = 1 - kotlin.math.exp(-16f * dt)
        zoom += (targetZoom - zoom) * k
        panX += (targetPanX - panX) * k
        panY += (targetPanY - panY) * k
        if (abs(targetZoom - zoom) > .0005f || abs(targetPanX - panX) > .05f || abs(targetPanY - panY) > .05f) return true
        zoom = targetZoom; panX = targetPanX; panY = targetPanY
        return false
    }

    fun sx(wx: Float) = panX + wx * zoom
    fun sy(wy: Float) = panY + wy * zoom
    fun worldX(x: Float) = (x - panX) / zoom
    fun worldY(y: Float) = (y - panY) / zoom

    // ── Menu card ─────────────────────────────────────────────────────────

    private fun layoutMenu(t: Double) {
        val m = menu
        val open = m?.card != null && m.card == menuBubble
        if (open != menuHeadingOpen) {
            menuHeadingOpen = open
            menuAnimStart = t
            menuAnimFrom = menuOpenT
        }
        // Reduced motion (the desktop's setting) and removed animations (the phone's) open and close it instantly.
        val scale = if (snapshot?.settings?.reducedMotion == true) 0.0 else animScale()
        val p = if (scale <= 0) 1f else progress(menuAnimStart, (if (open) .38 else .44) * scale, t)
        if (open) {
            val k = 1 - (1 - p) * (1 - p) * (1 - p)
            menuOpenT = lerp(menuAnimFrom, 1f, k)
            menuItemsT = smooth(.5f, 1f, menuOpenT)
        } else {
            val delay = clamp((p - .18f) / .82f, 0f, 1f)
            val k = if (delay < .5f) 4 * delay * delay * delay else 1 - (-2 * delay + 2).pow(3) / 2
            menuOpenT = lerp(menuAnimFrom, 0f, k)
            menuItemsT = min(menuItemsT, 1 - smooth(0f, .36f, p))
        }
        val blob = blobs.firstOrNull { it.id == menuBubble }
        if (blob == null || (!open && menuOpenT < .01f)) {
            menuBubble = null
            menuOpenT = 0f
            menuItemsT = 0f
            slots.clear()
            if (fadingMenu != null) fadingMenu = null
            return
        }
        val shown = (if (open) m else fadingMenu) ?: return
        val mw = min(300f, w - 40f - K.CARD_PAD * 2)
        cardW = mw + K.CARD_PAD * 2
        cardH = K.CARD_STRIP + shown.height + K.CARD_PAD
        cardX = clamp(sx(blob.cx()) - cardW / 2, 10f, max(10f, w - 10 - cardW))
        val top = topChrome + 6
        cardY = clamp(sy(blob.cy()) - cardH / 2, top, max(top, h - bottomChrome - 10 - cardH))
        val n = blob.ids.size
        val step = min(40f, (cardW - 28) / max(1, n))
        slots.clear()
        for (i in 0 until n) slots[blob.ids[i]] = floatArrayOf(cardX + cardW / 2 + (i - (n - 1) / 2f) * step, cardY + K.CARD_STRIP / 2 + 2)
    }

    fun openMenu(next: Menu) {
        menu = next
        fadingMenu = null
        menuOpenedAt = now()
        if (next.card != null) menuBubble = next.card
        pressedAgent = null
        pressedBubble = null
        wake()
    }

    fun closeMenu() {
        val m = menu ?: return
        if (m.card != null) fadingMenu = m
        menu = null
        selection.clear()
        wake()
    }

    /** A member's slot in the open card's strip under (x, y) dp, or null. */
    fun slotAt(x: Float, y: Float): String? {
        var best: String? = null
        var bestD = 22f
        for ((id, slot) in slots) {
            val d = hypot(x - slot[0], y - slot[1])
            if (d < bestD) { bestD = d; best = id }
        }
        return best
    }

    /** True when (x, y) in dp lies on the open menu (card or flat). */
    fun onMenu(x: Float, y: Float): Boolean {
        val m = menu ?: return false
        if (m.card != null) return x in cardX..(cardX + cardW) && y in cardY..(cardY + cardH)
        val r = flatRect(m)
        return x in r[0]..(r[0] + r[2]) && y in r[1]..(r[1] + r[3])
    }

    /** A flat menu's rectangle: at its anchor, kept on screen and flipped above when it would run into the Live sheet. */
    fun flatRect(m: Menu): FloatArray {
        val mw = min(m.width, w - 24)
        val mh = m.height
        val x = clamp(m.x - 24, 12f, max(12f, w - 12 - mw))
        val below = m.y + m.gap
        val y = if (below + mh > h - bottomChrome - 6) max(topChrome, m.y - m.gap - mh) else below
        return floatArrayOf(x, y, mw, mh)
    }

    // ── Camera ────────────────────────────────────────────────────────────

    /** Frames every bubble (and its label) between the header and the Live sheet. */
    fun fit(animate: Boolean) {
        if (w <= 0 || blobs.isEmpty()) return
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (b in blobs) {
            minX = min(minX, b.minX); minY = min(minY, b.minY)
            maxX = max(maxX, b.maxX); maxY = max(maxY, b.maxY + 26)
        }
        val bw = max(1f, maxX - minX); val bh = max(1f, maxY - minY)
        val availH = h - topChrome - bottomChrome
        targetZoom = clamp(min((w - 56) / bw, (availH - 40) / bh), .35f, 1.6f)
        targetPanX = w / 2 - (minX + bw / 2) * targetZoom
        targetPanY = topChrome + availH / 2 - (minY + bh / 2) * targetZoom
        flingX = 0f; flingY = 0f
        if (!animate) { zoom = targetZoom; panX = targetPanX; panY = targetPanY }
        wake()
    }

    fun panBy(dx: Float, dy: Float) {
        flingX = 0f; flingY = 0f
        panX += dx; panY += dy
        targetPanX = panX; targetPanY = panY
        wake()
    }

    /** Pinch: scale about a focal point (dp) and move with it. */
    fun zoomAbout(fx: Float, fy: Float, factor: Float, dx: Float, dy: Float) {
        flingX = 0f; flingY = 0f
        val next = clamp(zoom * factor, .35f, 2.5f)
        val wx = worldX(fx); val wy = worldY(fy)
        zoom = next
        panX = fx + dx - wx * next
        panY = fy + dy - wy * next
        targetZoom = zoom; targetPanX = panX; targetPanY = panY
        wake()
    }

    fun fling(vx: Float, vy: Float) {
        if (hypot(vx, vy) < 300f) return
        flingX = vx; flingY = vy
        wake(1.5)
    }

    fun stopFling() { flingX = 0f; flingY = 0f }

    // ── Hit tests ─────────────────────────────────────────────────────────

    /**
     * The agent under a touch. Logos win within the desktop's hit radius; beyond it the bubble's own glass gets the
     * touch, and only then does a finger-sized radius pick up a nearby agent (solo agents have no glass).
     */
    fun hitAgent(x: Float, y: Float): String? = hitAgent(x, y, K.HIT) ?: if (hitBubble(x, y) == null) hitAgent(x, y, max(K.HIT, 24f / zoom)) else null

    private fun hitAgent(x: Float, y: Float, radius: Float): String? {
        val s = snapshot ?: return null
        val wx = worldX(x); val wy = worldY(y)
        var best: String? = null
        var bestDistance = radius
        for (a in s.team.agents) {
            val p = agents[a.id] ?: continue
            val d = hypot(wx - p.x, wy - p.y)
            if (d < bestDistance) { bestDistance = d; best = a.id }
        }
        return best
    }

    /** The bubble whose glass is under (x, y) dp; only grouped bubbles have glass to touch. */
    fun hitBubble(x: Float, y: Float): String? {
        val wx = worldX(x); val wy = worldY(y)
        var best: String? = null
        var bestD = 4f / zoom
        for (b in blobs) {
            if (b.glass < .5f) continue
            val d = b.sdf(wx, wy)
            if (d < bestD) { bestD = d; best = b.id }
        }
        return best
    }

    /** The connection whose line passes nearest (x, y) dp, within a finger's reach, or null. */
    fun hitLink(x: Float, y: Float): Team.Connection? = nearestLink(linkHits, x, y, LINK_SLOP)

    /** A question ended (the `ask` event): an answer travels back along its link once. */
    fun onAskEnded(e: AskEnded) {
        if (e.state != "answered") return
        returning += Returning(e, System.currentTimeMillis())
        wake()
    }

    /** An agent's position on screen (dp). */
    fun agentScreen(id: String): FloatArray? = agents[id]?.let { floatArrayOf(sx(it.x), sy(it.y)) }

    // ── Carrying agents and bubbles ───────────────────────────────────────

    fun startCarry(agent: String, x: Float, y: Float) {
        val s = snapshot ?: return
        closeMenu()
        pressedAgent = null
        carry = Carry(listOf(agent), mapOf(agent to floatArrayOf(0f, 0f)), s.team.groupOf(agent)?.id, worldX(x), worldY(y))
        updateDrop(x, y)
        wake()
    }

    fun moveCarry(x: Float, y: Float) {
        val c = carry ?: return
        c.wx = worldX(x); c.wy = worldY(y)
        updateDrop(x, y)
        wake()
    }

    /** CanvasView.updateAgentDrop: onto a bubble's glass (or its rim) moves there; far from every bubble starts a new one. */
    private fun updateDrop(x: Float, y: Float) {
        val c = carry ?: return
        val s = snapshot ?: return
        hintX = x; hintY = y
        val wx = c.wx; val wy = c.wy
        val carried = c.ids.toSet()
        val home = s.team.bubble(c.home)
        var over: Blob? = null
        var best = 10f
        for (b in blobs) {
            val d = b.sdf(wx, wy, carried)
            if (d < best) { best = d; over = b }
        }
        dropTarget = null
        dropNew = false
        val who = if (c.ids.size == 1) s.team.agent(c.ids[0])?.name ?: "agent" else "${c.ids.size} agents"
        if (over != null && over.id != home?.id) {
            dropTarget = over.id
            dropHint = "Move $who to ${over.bubble?.name}"
            return
        }
        if (over != null) { dropHint = null; return }
        var nearest = Float.MAX_VALUE
        for (b in blobs) if (b.id != home?.id || !carried.containsAll(home.members)) nearest = min(nearest, b.sdf(wx, wy, carried))
        if (nearest > K.NEW_BUBBLE_DISTANCE) {
            dropNew = true
            dropHint = if (home != null && carried.containsAll(home.members)) "Release to move ${home.name} here" else "Release to start a new bubble"
        } else {
            dropHint = null
        }
    }

    /** Ends a carry: returns (ids, target bubble or null, world x, y, new) when it lands somewhere, else null. */
    fun endCarry(): DropResult? {
        val c = carry ?: return null
        carry = null
        dropHint = null
        val target = dropTarget
        val new = dropNew
        dropTarget = null
        dropNew = false
        wake()
        if (target == null && !new) return null
        val until = now() + 2.5
        for (id in c.ids) agents[id]?.let { holds["a:$id"] = Hold(it.x, it.y, until) }
        return DropResult(c.ids, target, c.wx, c.wy)
    }

    class DropResult(val ids: List<String>, val bubble: String?, val x: Float, val y: Float)

    fun startBubbleDrag(id: String, x: Float, y: Float) {
        val body = anchors[id] ?: return
        closeMenu()
        pressedBubble = id
        bubbleDrag = BubbleDrag(id, body.x - worldX(x), body.y - worldY(y), body.x, body.y, body.x, body.y)
        wake()
    }

    fun moveBubbleDrag(x: Float, y: Float) {
        val d = bubbleDrag ?: return
        d.x = worldX(x) + d.grabX
        d.y = worldY(y) + d.grabY
        wake()
    }

    /** Ends a bubble drag, holding its members where they are until the desktop's physics catches up. */
    fun endBubbleDrag(): BubbleMove? {
        val d = bubbleDrag ?: return null
        val s = snapshot
        bubbleDrag = null
        pressedBubble = null
        val until = now() + 3.0
        holds["b:" + d.id] = Hold(d.x, d.y, until)
        s?.team?.bubble(d.id)?.members?.forEach { id -> agents[id]?.let { holds["a:$id"] = Hold(it.x, it.y, until) } }
        wake()
        return if (hypot(d.x - d.startX, d.y - d.startY) < 2f) null else BubbleMove(d.id, d.x, d.y)
    }

    class BubbleMove(val id: String, val x: Float, val y: Float)

    val carrying get() = carry != null
    val draggingBubble get() = bubbleDrag != null

    // ── Frame building ────────────────────────────────────────────────────

    private fun buildFrame(t: Double, dt: Float, s: Snapshot): Frame {
        val pal = palette
        val light = pal.light
        val team = s.team

        // Masses: every agent, heavier in bigger bubbles (CanvasView.gatherMasses).
        val masses = FloatArray(64 * 3)
        var massCount = 0
        for (a in team.agents) {
            if (massCount >= 64) break
            val p = agents[a.id] ?: continue
            val members = team.groupOf(a.id)?.members?.size ?: 1
            masses[massCount * 3] = p.x
            masses[massCount * 3 + 1] = p.y
            // A session pulls on the grid like the bubble it is, not like a stray agent.
            masses[massCount * 3 + 2] = if (members > 1) 1 + .12f * min(members - 1, 6) else if (s.claudeMode) 1.1f else .75f
            massCount++
        }

        val focus = pressedBubble ?: menuBubble
        val byId = blobs.associateBy { it.id }
        val links = ArrayList<LinkDraw>()
        val dots = ArrayList<DotDraw>()
        val pulses = ArrayList<LinkDraw>()
        linkHits.clear()
        val nowMs = System.currentTimeMillis()
        val reduced = s.settings.reducedMotion || animScale() <= 0.0
        // Only questions between agents travel along a connection; the user's are answered in the chat.
        val agentAsks = s.asks.filter { it.agentAsk }
        val openIds = agentAsks.mapTo(HashSet()) { it.id }
        askSeen.keys.retainAll(openIds)
        for (ask in agentAsks) askSeen.getOrPut(ask.id) { nowMs }
        returning.removeAll { nowMs - it.startMs > RETURN_MS }
        pulsing = false
        val line = pal.map(K.LINE)
        val menuLink = menu?.link
        // Every connection once (a shared team has a link from each controller): Hierarchy is a line with a chevron
        // while lit, Hierarchy + communication adds two dots at its middle, Communication is dashed.
        for (conn in team.connections) {
            val from = byId[conn.a] ?: continue
            val to = byId[conn.b] ?: continue
            if (from === to) continue
            val pts = linkCurve(from, to) ?: continue
            for (i in 0 until pts.size / 2) { pts[i * 2] = sx(pts[i * 2]); pts[i * 2 + 1] = sy(pts[i * 2 + 1]) }
            val asks = agentAsks.filter { conn.joins(it.fromBubble, it.toBubble) }
            val hot = conn.a == focus || conn.b == focus || pressedLink?.joins(conn.a, conn.b) == true ||
                menuLink?.joins(conn.a, conn.b) == true || asks.isNotEmpty()
            val hotT = eased.ease("link.hot." + Team.pair(conn.a, conn.b), hot, dt)
            val fade = K.LINK_INSET * zoom + 50
            val length = polylineLength(pts)
            linkHits += LinkHit(pts, conn)
            if (conn.mode == Team.LinkMode.TALK) {
                links += LinkDraw(pts, 1.1f, alpha(line, .26f + .29f * hotT), fade, 6f, 5f)
            } else {
                val lineAlpha = .3f + .3f * hotT
                links += LinkDraw(pts, 1.1f, alpha(line, lineAlpha), fade)
                if (hotT > .01f && length > 24f) {
                    // A chevron pointing from the controller to the team it hands jobs to.
                    val at = arcPoint(pts, length * .55f)
                    for (sign in intArrayOf(1, -1)) {
                        val angle = Math.toRadians(35.0 * sign)
                        val c = kotlin.math.cos(angle).toFloat(); val sn = kotlin.math.sin(angle).toFloat()
                        val wx = at[2] * c - at[3] * sn; val wy = at[2] * sn + at[3] * c
                        links += LinkDraw(floatArrayOf(at[0] - wx * 7f, at[1] - wy * 7f, at[0], at[1]), 1.1f, alpha(line, .8f * hotT), 0f)
                    }
                }
                if (conn.mode == Team.LinkMode.BOTH && length > 24f) {
                    for (offset in floatArrayOf(-6f, 6f)) {
                        val at = arcPoint(pts, length / 2 + offset)
                        dots += DotDraw(at[0], at[1], 1.6f, alpha(line, min(1f, lineAlpha * 1.5f)))
                    }
                }
            }
            // Questions travel from the asking bubble to the one answering; an answer comes back once.
            if (reduced || length < PULSE * 1.5f) continue
            val back = returning.filter { conn.joins(it.ended.fromBubble, it.ended.toBubble) }
            val shown = asks.take(3)
            val text = pal.map(0xffededed)
            for ((i, ask) in shown.withIndex()) {
                val phase = (((nowMs - (askSeen[ask.id] ?: nowMs)) % ASK_MS) / ASK_MS.toFloat() + i / shown.size.toFloat()) % 1f
                pulse(pts, length, easeInOut(phase), ask.fromBubble == conn.a, text)?.let { pulses += it }
            }
            for (r in back.take(3 - shown.size)) {
                val t = easeInOut((nowMs - r.startMs) / RETURN_MS.toFloat())
                pulse(pts, length, t, r.ended.toBubble == conn.a, text)?.let { pulses += it }
            }
            if (shown.isNotEmpty() || back.isNotEmpty()) pulsing = true
        }
        val bubbles = ArrayList<BubbleDraw>()
        val topBubbles = ArrayList<BubbleDraw>()
        val drawn = blobs.filter { it.glass > .01f } + listOfNotNull(ghost?.takeIf { it.glass > .01f })
        val hoverAgent = pressedAgent ?: carry?.ids?.firstOrNull()
        for (b in drawn) {
            val hovered = b.id == pressedBubble || (hoverAgent != null && hoverAgent in b.ids)
            val hoverT = eased.ease("bubble.hover." + b.id, hovered, dt)
            val dropT = eased.ease("bubble.drop." + b.id, dropTarget == b.id, dt)
            val bornAt = bubbleBorn[b.id]
            val appear = if (bornAt == null) 1f else easeOutBack(progress(bornAt, .42, t))
            val fade = (if (bornAt == null) 1f else progress(bornAt, .18, t)) * b.glass
            val cx = b.cx(); val cy = b.cy(); val grow = lerp(.6f, 1f, appear)
            val prims = FloatArray(b.count * 3)
            for (i in 0 until b.count) {
                prims[i * 3] = sx(cx + (b.circles[i * 3] - cx) * grow)
                prims[i * 3 + 1] = sy(cy + (b.circles[i * 3 + 1] - cy) * grow)
                prims[i * 3 + 2] = b.circles[i * 3 + 2] * grow * zoom
            }
            var box: FloatArray? = null
            if (b.id == menuBubble && menuOpenT > .01f) {
                // The whole bubble becomes the card; it starts and ends as a small core inside its own glass.
                val e = menuOpenT
                val core = K.GLASS_RADIUS * zoom
                val bx0 = sx(cx) - core / 2; val by0 = sy(cy) - core / 2
                box = floatArrayOf(lerp(bx0, cardX, e), lerp(by0, cardY, e), lerp(core, cardW, e), lerp(core, cardH, e), lerp(core / 2, K.CARD_RADIUS, e))
                for (i in 0 until b.count) {
                    val slot = slots[b.ids[i]] ?: continue
                    prims[i * 3] = lerp(prims[i * 3], slot[0], e)
                    prims[i * 3 + 1] = lerp(prims[i * 3 + 1], slot[1], e)
                    prims[i * 3 + 2] = lerp(prims[i * 3 + 2], K.SLOT_RADIUS, e)
                }
            }
            val selT = eased.ease("bubble.sel." + b.id, bubbleSelected(b), dt)
            val ringA = max(.42f * selT, .7f * dropT)
            val lift = hoverT + dropT
            val rim = if (light) alpha(pal.map(0xff6f6f6f), min(1f, .35f + .2f * lift)) else alpha(pal.map(0xffffffff), min(1f, .16f + .16f * lift))
            (if (b.id == menuBubble) topBubbles else bubbles) += BubbleDraw(
                prims, b.count, box, fade, alpha(pal.map(0xffffffff), ringA), 4 * max(.7f, zoom), rim,
                K.GLASS_RADIUS * zoom, K.MELT * zoom, .11f * K.MENU_HALF / K.GLASS_RADIUS,
            )
        }

        // Agents: idle ones fade back during a run; the carried and pressed ones draw last.
        val dimIdle = s.run.busy && team.agents.any { it.busy }
        val carriedIds = carry?.offsets?.keys ?: emptySet()
        val order = team.agents.sortedBy { if (it.id in carriedIds || it.id == hoverAgent) 1 else 0 }
        val agentDraws = ArrayList<AgentDraw>(order.size)
        val topAgents = ArrayList<AgentDraw>()
        val menuMembers = team.bubble(menuBubble)?.members?.toSet() ?: emptySet()
        val outlineColour = pal.map(0xffededed)
        for (a in order) {
            val p = agents[a.id] ?: continue
            var cx = sx(p.x); var cy = sy(p.y)
            val slot = if (menuOpenT > 0) slots[a.id] else null
            val home = team.groupOf(a.id)
            val homeBlob = home?.let { byId[it.id] }
            val bubbleSelected = homeBlob != null && homeBlob.glass > .5f && bubbleSelected(homeBlob)
            val hoverT = eased.ease("agent.hover." + a.id, a.id == hoverAgent, dt)
            val liftT = eased.ease("agent.lift." + a.id, a.id in carriedIds, dt)
            val selT = eased.ease("agent.sel." + a.id, a.id in selection && !bubbleSelected, dt)
            val focusT = eased.ease("agent.focus." + a.id, a.id == selected, dt)
            val bornAt = born[a.id]
            val pop = if (bornAt == null) 1f else easeOutBack(progress(bornAt + .06, .4, t))
            var size = K.LOGO * zoom * (1 + .08f * hoverT + .12f * liftT) * lerp(.4f, 1f, pop)
            if (slot != null) {
                cx = lerp(cx, slot[0], menuOpenT); cy = lerp(cy, slot[1], menuOpenT)
                size = lerp(size, K.SLOT_LOGO, menuOpenT)
            }
            val dim = dimIdle && !a.busy && a.id != hoverAgent && a.id !in carriedIds
            val alphaT = lerp(1f, .45f, eased.ease("agent.dim." + a.id, dim, dt))
            val tint = when (a.icon) {
                "openai", "opencode", "grok" -> pal.map(0xffededed)
                else -> 0xffffffff.toInt()
            }
            val z = if (slot != null) lerp(zoom, 1f, menuOpenT) else zoom
            val gap = (.3f + .5f * easeOut(selT)) * max(.8f, z)
            val outline = if (selT > .01f) alpha(outlineColour, (.6f + .3f * focusT) * selT) else 0
            (if (a.id in menuMembers) topAgents else agentDraws) += AgentDraw(a.icon, cx, cy, size, alphaT, tint, outline, gap, .95f * max(.8f, z))
        }

        labels = buildLabels(dt, s)

        val mode = when (s.settings.backdrop) {
            "plain" -> 0
            "grain" -> 1
            "contours" -> 2
            "smoke" -> 3
            else -> 4
        }
        val time = if (s.settings.reducedMotion) 0f else (t % 100_000).toFloat()
        return Frame(
            density, sx(0f), sy(0f), zoom, time, mode,
            pal.map(0xff161616), pal.map(0xffffffff), pal.map(0xff7ab8ff), light,
            if (light) pal.map(0xff262626) else pal.map(0xffffffff),
            masses, massCount, links, bubbles, agentDraws, topBubbles, topAgents,
            floatArrayOf(cardX, cardY, cardW, cardH), if (menuBubble != null) menuItemsT else 0f, labels, pal.map(0xffededed),
            dots, pulses,
        )
    }

    /** A bright stretch [PULSE] dp long at progress [t] along a link, travelling from its start when [forward]. */
    private fun pulse(pts: FloatArray, length: Float, t: Float, forward: Boolean, colour: Int): LinkDraw? {
        val room = length - PULSE
        val start = if (forward) t * room else (1 - t) * room
        return slice(pts, start, start + PULSE)?.let { LinkDraw(it, 1.6f, alpha(colour, .9f), 0f) }
    }

    internal companion object {
        /** How far a touch may sit from a link's line and still hit it (dp): a finger's reach. */
        const val LINK_SLOP = 14f
        const val PULSE = 16f
        const val ASK_MS = 1400L
        const val RETURN_MS = 700L
    }

    private fun bubbleSelected(b: Blob): Boolean {
        val members = b.bubble?.members ?: return false
        return selection.isNotEmpty() && selection.containsAll(members) && members.size > 1
    }

    /**
     * Bubble names while a bubble is in play: pressed, holding a pressed or carried agent, selected, or a
     * drop target — and in Claude mode ALWAYS, with what that session is doing under it. There the
     * bubbles are the list of open sessions, and a list you have to press to read is not a list. A lone
     * session has no glass either, so the glass test cannot gate it.
     */
    private fun buildLabels(dt: Float, s: Snapshot): List<Label> {
        val out = ArrayList<Label>()
        val hoverAgent = pressedAgent ?: carry?.ids?.firstOrNull()
        val claude = s.claudeMode
        for (b in blobs) {
            val bubble = b.bubble ?: continue
            val show = b.id != menuBubble && (claude || (b.glass > .5f && (b.id == pressedBubble ||
                (hoverAgent != null && hoverAgent in b.ids) || bubbleSelected(b) || b.id == dropTarget || bubbleDrag?.id == b.id)))
            val t = eased.ease("label." + b.id, show, dt)
            if (t < .01f) continue
            out += Label(bubble.name, sx(b.cx()), sy(b.maxY) + 8 - (1 - t) * 3, t)
            if (!claude) continue
            // What the CLI says it is doing, read off its own terminal on the PC.
            val doing = b.ids.firstNotNullOfOrNull { id -> s.team.agent(id)?.doing?.takeIf { it.isNotBlank() } } ?: continue
            out += Label(doing, sx(b.cx()), sy(b.maxY) + 26 - (1 - t) * 3, t * .75f)
        }
        return out
    }
}
