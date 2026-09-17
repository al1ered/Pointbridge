package dev.pointbridge.remote.ui.nodes

import dev.pointbridge.remote.net.Bubble
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sqrt

/** CanvasView and TeamPhysics constants, in world units unless noted. */
internal object K {
    const val LOGO = 18f
    const val HIT = 17f
    const val MELT = 14f
    const val GLASS_RADIUS = 23f
    const val NEW_BUBBLE_DISTANCE = 52f
    const val LINK_INSET = GLASS_RADIUS * .6f
    const val SOLO_INSET = GLASS_RADIUS - (LOGO / 2 + 6)
    const val GLASS_BLEND = .10f
    const val MENU_HALF = 84f
    /** Render2D.SMOOTHING: squircle corner smoothing. */
    const val SMOOTHING = .6f
    const val LINE = 0xffd8d8d8.toInt()

    // The menu card, in dp: sized for touch rather than the desktop's 30 px rows.
    const val CARD_PAD = 6f
    const val CARD_STRIP = 58f
    const val CARD_RADIUS = 28f
    const val SLOT_RADIUS = 16f
    const val SLOT_LOGO = 22f
    const val ITEM = 46f
    const val SEPARATOR = 13f
    const val MENU_PAD = 6f
    const val HEADER = 50f

    fun estimatedExtent(members: Int): Float = (if (members <= 1) 0f else 13.2f * sqrt(members.toFloat()) - 1) + GLASS_RADIUS
}

internal fun clamp(v: Float, lo: Float, hi: Float) = if (v < lo) lo else if (v > hi) hi else v
internal fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t
internal fun easeOut(t: Float): Float { val u = 1 - t; return 1 - u * u * u }
internal fun easeOutBack(t: Float): Float { val c1 = 1.4f; val c3 = c1 + 1; val u = t - 1; return 1 + c3 * u * u * u + c1 * u * u }
/** CanvasView.smoothstep: 0..1 over [0, edge]. */
internal fun ramp(edge: Float, value: Float): Float { val t = clamp(value / max(1e-4f, edge), 0f, 1f); return t * t * (3 - 2 * t) }
internal fun smooth(e0: Float, e1: Float, v: Float): Float { val u = clamp((v - e0) / (e1 - e0), 0f, 1f); return u * u * (3 - 2 * u) }

internal fun smin(a: Float, b: Float, k: Float): Float {
    if (k < .001f) return min(a, b)
    val h = clamp(.5f + .5f * (b - a) / k, 0f, 1f)
    return lerp(b, a, h) - k * h * (1 - h)
}

/** Render2D.smoothingFor / cornerRadius: squircle corners on rounded rects, true arcs on pills. */
internal fun smoothingFor(r: Float, w: Float, h: Float) = if (r >= min(w, h) / 2 - .01f) 0f else K.SMOOTHING
internal fun cornerRadius(r: Float, sm: Float, maxR: Float) = min(max(0f, r) * (1 + .45f * sm), maxR)

/** Premultiplied-free ARGB with its alpha scaled. */
internal fun alpha(argb: Int, a: Float): Int = ((((argb ushr 24) and 255) * clamp(a, 0f, 1f)).toInt().coerceIn(0, 255) shl 24) or (argb and 0xffffff)

/** One bubble's geometry this frame, in world units (CanvasView.Blob). */
internal class Blob(val bubble: Bubble?, val id: String) {
    val ids = ArrayList<String>()
    var circles = FloatArray(30)
    var count = 0
    var glass = 0f
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE

    fun add(agent: String, cx: Float, cy: Float, r: Float) {
        if ((count + 1) * 3 > circles.size) circles = circles.copyOf(circles.size * 2)
        circles[count * 3] = cx; circles[count * 3 + 1] = cy; circles[count * 3 + 2] = r
        ids += agent
        count++
    }

    fun include(cx: Float, cy: Float, r: Float) {
        minX = min(minX, cx - r); maxX = max(maxX, cx + r)
        minY = min(minY, cy - r); maxY = max(maxY, cy + r)
    }

    fun cx() = (minX + maxX) / 2
    fun cy() = (minY + maxY) / 2

    fun solid(): Int { var n = 0; for (i in 0 until count) if (circles[i * 3 + 2] > K.GLASS_RADIUS * .3f) n++; return n }

    fun inset() = lerp(K.SOLO_INSET, K.LINK_INSET, glass)

    fun sdf(px: Float, py: Float, skip: Set<String> = emptySet()): Float {
        var d = 1e9f
        for (i in 0 until count) {
            if (circles[i * 3 + 2] < .5f || (skip.isNotEmpty() && ids[i] in skip)) continue
            val di = hypot(px - circles[i * 3], py - circles[i * 3 + 1]) - circles[i * 3 + 2]
            d = smin(d, di, K.MELT)
        }
        return d
    }
}

internal fun bezier(a: Float, b: Float, c: Float, d: Float, t: Float): Float {
    val u = 1 - t
    return u * u * u * a + 3 * u * u * t * b + 3 * u * t * t * c + t * t * t * d
}

/**
 * CanvasView.linkCurve: a cubic from centre to centre with tangents along the dominant axis, trimmed where it
 * comes within each blob's inset of its edge. Returns world points, or null when too short.
 */
internal fun linkCurve(from: Blob, to: Blob): FloatArray? {
    val ax = from.cx(); val ay = from.cy(); val bx = to.cx(); val by = to.cy()
    val dx = bx - ax; val dy = by - ay
    var c1x = ax; var c1y = ay; var c2x = bx; var c2y = by
    if (abs(dy) >= abs(dx) * .45f) {
        val k = sign(dy) * max(30f, abs(dy) * .55f)
        c1y += k; c2y -= k
    } else {
        val k = sign(dx) * max(30f, abs(dx) * .55f)
        c1x += k; c2x -= k
    }
    val c = floatArrayOf(ax, ay, c1x, c1y, c2x, c2y, bx, by)
    val t0 = trim(c, from, 0f, 1f)
    val t1 = trim(c, to, 1f, 0f)
    if (t0.isNaN() || t1.isNaN() || t1 - t0 < .02f) return null
    val n = 40
    val out = FloatArray((n + 1) * 2)
    for (i in 0..n) {
        val t = lerp(t0, t1, i / n.toFloat())
        out[i * 2] = bezier(c[0], c[2], c[4], c[6], t)
        out[i * 2 + 1] = bezier(c[1], c[3], c[5], c[7], t)
    }
    return out
}

private fun trim(c: FloatArray, blob: Blob, start: Float, end: Float): Float {
    val steps = 64
    var prev = start
    val inset = blob.inset()
    for (i in 0..steps) {
        val t = lerp(start, end, i / steps.toFloat())
        val d = blob.sdf(bezier(c[0], c[2], c[4], c[6], t), bezier(c[1], c[3], c[5], c[7], t))
        if (d > -inset) {
            if (i == 0) return t
            var lo = prev; var hi = t
            repeat(12) {
                val mid = (lo + hi) / 2
                val md = blob.sdf(bezier(c[0], c[2], c[4], c[6], mid), bezier(c[1], c[3], c[5], c[7], mid))
                if (md > -inset) hi = mid else lo = mid
            }
            return hi
        }
        prev = t
    }
    return Float.NaN
}

/** Ui.ease: exponential approach toward a target, snapping when within a hair. */
internal class Eased {
    private val values = HashMap<String, Float>()
    var animating = false

    fun ease(key: String, target: Float, speed: Float, dt: Float): Float {
        val v = values[key]
        if (v == null) { values[key] = target; return target }
        var next = v + (target - v) * (1 - exp(-speed * dt))
        if (abs(target - next) < .0015f * max(1f, abs(target))) next = target else animating = true
        values[key] = next
        return next
    }

    fun ease(key: String, on: Boolean, dt: Float) = ease(key, if (on) 1f else 0f, 18f, dt)

    fun snap(key: String, value: Float) { values[key] = value }

    fun prune(keep: (String) -> Boolean) { values.keys.retainAll(keep) }
}

// ── Polylines (x, y pairs): arc length, dashes, hit tests ─────────────────

/** The length of a polyline. */
internal fun polylineLength(points: FloatArray): Float {
    var total = 0f
    for (k in 1 until points.size / 2) total += hypot(points[k * 2] - points[k * 2 - 2], points[k * 2 + 1] - points[k * 2 - 1])
    return total
}

/**
 * The point at arc length [s] along a polyline and the unit tangent there: (x, y, tx, ty). [s] is clamped to the line;
 * a line of one point (or none) has the tangent (1, 0).
 */
internal fun arcPoint(points: FloatArray, s: Float): FloatArray {
    val n = points.size / 2
    if (n == 0) return floatArrayOf(0f, 0f, 1f, 0f)
    if (n == 1) return floatArrayOf(points[0], points[1], 1f, 0f)
    var left = max(0f, s)
    var lastTx = 1f; var lastTy = 0f
    for (k in 1 until n) {
        val dx = points[k * 2] - points[k * 2 - 2]
        val dy = points[k * 2 + 1] - points[k * 2 - 1]
        val len = hypot(dx, dy)
        if (len < 1e-6f) continue
        lastTx = dx / len; lastTy = dy / len
        if (left <= len) {
            val t = left / len
            return floatArrayOf(points[k * 2 - 2] + dx * t, points[k * 2 - 1] + dy * t, lastTx, lastTy)
        }
        left -= len
    }
    return floatArrayOf(points[(n - 1) * 2], points[(n - 1) * 2 + 1], lastTx, lastTy)
}

/** The part of a polyline between arc lengths [from] and [to] (clamped), keeping its corners; null when empty. */
internal fun slice(points: FloatArray, from: Float, to: Float): FloatArray? {
    val n = points.size / 2
    if (n < 2) return null
    val total = polylineLength(points)
    val a = clamp(from, 0f, total)
    val b = clamp(to, 0f, total)
    if (b - a < 1e-4f) return null
    val out = ArrayList<Float>()
    val start = arcPoint(points, a)
    out += start[0]; out += start[1]
    var along = 0f
    for (k in 1 until n) {
        along += hypot(points[k * 2] - points[k * 2 - 2], points[k * 2 + 1] - points[k * 2 - 1])
        if (along <= a) continue
        if (along >= b) break
        out += points[k * 2]; out += points[k * 2 + 1]
    }
    val end = arcPoint(points, b)
    out += end[0]; out += end[1]
    return out.toFloatArray()
}

/**
 * A polyline cut into dashes [on] long with [off] gaps, starting with a dash at its first point; the last dash may be
 * cut short. Dash k starts at arc length k × (on + off).
 */
internal fun dashes(points: FloatArray, on: Float, off: Float): List<FloatArray> {
    val n = points.size / 2
    if (n < 2) return emptyList()
    if (on <= 0f) return listOf(points)
    val gap = max(0f, off)
    val out = ArrayList<FloatArray>()
    var piece = FloatArray(16)
    var used = 0
    fun add(x: Float, y: Float) {
        if (used >= 2 && piece[used - 2] == x && piece[used - 1] == y) return
        if (used + 2 > piece.size) piece = piece.copyOf(piece.size * 2)
        piece[used++] = x; piece[used++] = y
    }
    fun close() {
        if (used >= 4) out += piece.copyOf(used)
        used = 0
    }
    var inDash = true
    var edge = on
    var start = 0f
    add(points[0], points[1])
    for (k in 1 until n) {
        val ax = points[k * 2 - 2]; val ay = points[k * 2 - 1]
        val bx = points[k * 2]; val by = points[k * 2 + 1]
        val len = hypot(bx - ax, by - ay)
        val end = start + len
        while (len > 0f && edge <= end) {
            val t = (edge - start) / len
            val x = ax + (bx - ax) * t; val y = ay + (by - ay) * t
            if (inDash) { add(x, y); close() } else add(x, y)
            inDash = !inDash
            edge += if (inDash) on else gap
        }
        if (inDash) add(bx, by)
        start = end
    }
    if (inDash) close()
    return out
}

/** The distance from (x, y) to the nearest point of a polyline. */
internal fun distanceToPolyline(points: FloatArray, x: Float, y: Float): Float {
    val n = points.size / 2
    if (n == 0) return Float.MAX_VALUE
    if (n == 1) return hypot(x - points[0], y - points[1])
    var best = Float.MAX_VALUE
    for (k in 1 until n) {
        val ax = points[k * 2 - 2]; val ay = points[k * 2 - 1]
        val dx = points[k * 2] - ax; val dy = points[k * 2 + 1] - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 < 1e-9f) 0f else clamp(((x - ax) * dx + (y - ay) * dy) / len2, 0f, 1f)
        best = min(best, hypot(x - (ax + dx * t), y - (ay + dy * t)))
    }
    return best
}

/** Ease-in-out (smoothstep-like cubic) for pulses travelling a link. */
internal fun easeInOut(t: Float): Float {
    val u = clamp(t, 0f, 1f)
    return if (u < .5f) 4 * u * u * u else 1 - (-2 * u + 2).let { it * it * it } / 2
}
