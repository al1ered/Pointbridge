package dev.pointbridge.remote.ui.screen

import kotlin.math.sqrt

// The screen viewer's rules without Compose: stream presets, where taps land, touchpad gestures and held modifiers.

/** The stream presets the phone offers (REMOTE.md, Screen). */
enum class StreamQuality(val id: String, val label: String, val max: Int, val kbps: Int) {
    LOW("low", "Low", 1280, 2000),
    MEDIUM("medium", "Medium", 1920, 5000),
    HIGH("high", "High", 2560, 10_000);

    companion object {
        fun of(id: String?): StreamQuality = entries.firstOrNull { it.id == id } ?: MEDIUM
    }
}

object StreamOptions {
    val FPS = listOf(15, 30, 60)

    fun fps(value: Int): Int = FPS.minBy { kotlin.math.abs(it - value) }

    /** The stream request's query for [quality] at [fps]. */
    fun query(quality: StreamQuality, fps: Int): String = "quality=${quality.id}&fps=${fps(fps)}"
}

/**
 * Where a touch at [x],[y] on the viewer lands on the PC's screen, as fractions of it, or null outside the picture.
 * The picture is [shownW]×[shownH], centred in a [boxW]×[boxH] box, then zoomed by [zoom] about the box's centre and
 * moved by [panX],[panY].
 */
fun tapFraction(x: Float, y: Float, boxW: Float, boxH: Float, shownW: Float, shownH: Float, zoom: Float, panX: Float, panY: Float): Pair<Float, Float>? {
    if (shownW <= 0 || shownH <= 0 || zoom <= 0) return null
    val baseX = boxW / 2 + (x - boxW / 2 - panX) / zoom
    val baseY = boxH / 2 + (y - boxH / 2 - panY) / zoom
    val fx = (baseX - (boxW - shownW) / 2) / shownW
    val fy = (baseY - (boxH - shownH) / 2) / shownH
    return if (fx in 0f..1f && fy in 0f..1f) fx to fy else null
}

/** Touchpad gestures, the way a laptop's touchpad (libinput) tells them apart. */
object Touchpad {
    /** A touch shorter than this that barely moved is a tap. */
    const val TAP_MS = 250L
    /** After a tap, a new touch this soon holds the button for a drag; the tap's click waits this long for one. */
    const val DRAG_WINDOW_MS = 180L
    /** A touch held still this long on the picture is a right click. */
    const val LONG_PRESS_MS = 450L
    /** PC pixels per dp of finger travel when moving slowly. */
    const val BASE = 2.2f

    fun isTap(durationMs: Long, travelPx: Float, slopPx: Float): Boolean = durationMs <= TAP_MS && travelPx <= slopPx

    /** Whether a touch starting [sinceTapUpMs] after a tap, [distancePx] from it, holds the button for a drag. */
    fun startsDrag(sinceTapUpMs: Long, distancePx: Float, slopPx: Float): Boolean =
        sinceTapUpMs in 0..DRAG_WINDOW_MS && distancePx <= slopPx * 4

    /** How far the pointer goes per dp for a movement of [dp] over [dtMs]: faster strokes carry further. */
    fun gain(dp: Float, dtMs: Float, speed: Float): Float {
        val velocity = if (dtMs > 0) dp / dtMs else 0f // dp per ms
        val boost = ((velocity - .25f) / 1.25f).coerceIn(0f, 1f)
        return BASE * speed * (1f + 1.2f * boost * boost * (3 - 2 * boost))
    }

    /** The desktop's Pointer speed as a factor. */
    fun speedFactor(pointerSpeed: String?): Float = when (pointerSpeed) {
        "slow" -> .6f
        "fast" -> 1.6f
        else -> 1f
    }

    /** PC pixels for a finger movement of ([dxPx], [dyPx]) screen pixels over [dtMs] at [density]. */
    fun move(dxPx: Float, dyPx: Float, dtMs: Float, density: Float, speed: Float): Pair<Float, Float> {
        val dx = dxPx / density
        val dy = dyPx / density
        val g = gain(sqrt(dx * dx + dy * dy), dtMs, speed)
        return dx * g to dy * g
    }
}

/** The modifiers the viewer's buttons hold on the PC. */
enum class Mod(val label: String, val key: String) {
    SHIFT("Shift", "KEY_LEFTSHIFT"),
    CTRL("Ctrl", "KEY_LEFTCTRL"),
    ALT("Alt", "KEY_LEFTALT"),
    SUPER("Super", "KEY_LEFTMETA"),
}

/**
 * Shift, Ctrl, Alt and Super held on the PC from the phone. A tap latches one for the next click or key (tapping it
 * again lets go), a long press locks it until it's tapped again. Every change returns the key presses to send:
 * the key name and whether it goes down.
 */
class ModifierLatch {
    enum class State { OFF, LATCHED, LOCKED }

    private val states = java.util.EnumMap<Mod, State>(Mod::class.java)

    fun state(mod: Mod): State = states[mod] ?: State.OFF

    /** The modifiers down on the PC now. */
    fun held(): Set<Mod> = Mod.entries.filterTo(LinkedHashSet()) { state(it) != State.OFF }

    fun tap(mod: Mod): List<Pair<String, Boolean>> = when (state(mod)) {
        State.OFF -> { states[mod] = State.LATCHED; listOf(mod.key to true) }
        else -> { states[mod] = State.OFF; listOf(mod.key to false) }
    }

    fun hold(mod: Mod): List<Pair<String, Boolean>> {
        val was = state(mod)
        states[mod] = State.LOCKED
        return if (was == State.OFF) listOf(mod.key to true) else emptyList()
    }

    /** A click or key used the latched modifiers: they let go; locked ones stay. */
    fun consume(): List<Pair<String, Boolean>> = Mod.entries.filter { state(it) == State.LATCHED }.map {
        states[it] = State.OFF
        it.key to false
    }

    fun releaseAll(): List<Pair<String, Boolean>> = Mod.entries.filter { state(it) != State.OFF }.map {
        states[it] = State.OFF
        it.key to false
    }

    companion object {
        /** The keyboard panel's modifier names for [mods]. */
        fun names(mods: Set<Mod>): Set<String> = mods.mapTo(HashSet()) { if (it == Mod.SUPER) "super" else it.name.lowercase() }
    }
}
