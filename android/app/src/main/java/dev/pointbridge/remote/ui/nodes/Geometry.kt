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
