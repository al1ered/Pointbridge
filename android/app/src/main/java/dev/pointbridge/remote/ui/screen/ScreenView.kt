package dev.pointbridge.remote.ui.screen

import android.app.Activity
import android.graphics.SurfaceTexture
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ScreenInput
import dev.pointbridge.remote.net.ScreenStats
import dev.pointbridge.remote.net.ScreenStream
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/** The PC's screen over everything else, with its mouse and keyboard controls. */
@Composable
fun ScreenOverlay(nav: Nav) {
    AnimatedVisibility(nav.screenOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
        Box(slideFrom(y = 28.dp)) { ScreenViewer(nav) }
    }
}

/** One wheel notch per this much finger travel. */
private val NOTCH = 44.dp

@Composable
private fun ScreenViewer(nav: Nav) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val pairing by nav.remote.pairing.collectAsState()
    val screen = snapshot?.screen
    val view = LocalView.current
    val context = LocalContext.current
    var keyboard by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var inputError by remember { mutableStateOf<String?>(null) }
    val input = remember { ScreenInput(nav.remote) { inputError = it } }
    DisposableEffect(Unit) {
        input.start()
        val window = (context as? Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            input.stop()
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
    BackHandler { if (keyboard) keyboard = false else nav.screenOpen = false }
    fun send(event: JSONObject) = input.send(event)
    fun haptic() = view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

    var stats by remember { mutableStateOf<ScreenStats?>(null) }
    var rtt by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        while (true) {
            val started = System.nanoTime()
            val ok = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { nav.remote.connection()?.get("/v1/hello", readTimeout = 4000) } }.isSuccess
            rtt = if (ok) ((System.nanoTime() - started) / 1_000_000).toInt() else null
            delay(2000)
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) {}) {
        when {
            screen == null -> Notice("Update Pointbridge on the PC to watch its screen.")
            !screen.enabled -> Notice("Screen sharing is off. On the PC, open Connect phone and turn on “Let the phone see and control this laptop”.")
            !screen.ready -> Notice(screen.reason ?: "Screen sharing isn't set up yet. On the PC, click “Set up screen sharing” in Connect phone once.")
            else -> Stream(nav, screen.width, screen.height, onStats = { stats = it }, send = ::send, haptic = ::haptic)
        }

        // Top bar: close, which PC, and how the link is doing.
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .65f), Color.Transparent)))
                .statusBarsPadding().padding(start = 4.dp, end = 8.dp, top = 2.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(R.drawable.ic_x, tint = Color.White, iconSize = 22.dp, size = 46.dp) { nav.screenOpen = false }
            Column(Modifier.weight(1f)) {
                Txt(pairing?.name ?: "PC", Size.name, Color.White, FontWeight.Medium)
                val s = stats
                val line = listOfNotNull(
                    rtt?.let { "$it ms" },
                    s?.let { String.format(java.util.Locale.US, "%.1f Mb/s", it.megabits) },
                    s?.let { "${it.fps} fps" },
                    s?.takeIf { it.decodeMs > 0 }?.let { "decode ${it.decodeMs} ms" },
                ).joinToString("   ")
                Txt(inputError ?: line.ifEmpty { "Connecting…" }, Size.small, if (inputError != null) Color(0xfffbbf24) else Color.White.copy(alpha = .6f), family = Mono)
            }
            IconButton(if (controls) R.drawable.ic_eye_off else R.drawable.ic_eye, tint = Color.White.copy(alpha = .85f), iconSize = 20.dp, size = 44.dp) { controls = !controls }
        }

        if (screen?.ready == true) {
            AnimatedVisibility(controls && !keyboard, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
                Controls(send = ::send, haptic = ::haptic, onKeyboard = { keyboard = true })
            }
            AnimatedVisibility(keyboard, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
                Box(slideFrom(y = 40.dp)) { KeyboardPanel(send = ::send, haptic = ::haptic, onClose = { keyboard = false }) }
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Column(Modifier.fillMaxSize().padding(36.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(R.drawable.ic_monitor, Color.White.copy(alpha = .5f), 30.dp)
        Spacer(Modifier.height(14.dp))
        Txt(text, Size.secondary, Color.White.copy(alpha = .75f), maxLines = 5,
            style = dev.pointbridge.remote.ui.theme.style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
    }
}

/**
 * The decoded screen, fitted and centred. One finger scrolls the PC (with a fling), a tap puts the pointer there,
 * two fingers zoom and pan the picture on the phone only.
 */
@Composable
private fun Stream(nav: Nav, screenW: Int, screenH: Int, onStats: (ScreenStats) -> Unit, send: (JSONObject) -> Unit, haptic: () -> Unit) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf(IntSize(screenW.coerceAtLeast(16), screenH.coerceAtLeast(9))) }
    var playing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val fling = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }

    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds(), contentAlignment = Alignment.Center) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()
        val fit = minOf(boxW / video.width, boxH / video.height)
        val shownW = video.width * fit
        val shownH = video.height * fit
        fun clampPan(p: Offset, z: Float) = Offset(
            p.x.coerceIn(-((shownW * z - boxW) / 2).coerceAtLeast(0f), ((shownW * z - boxW) / 2).coerceAtLeast(0f)),
            p.y.coerceIn(-((shownH * z - boxH) / 2).coerceAtLeast(0f), ((shownH * z - boxH) / 2).coerceAtLeast(0f)),
        )
        val notch = with(density) { NOTCH.toPx() }

        AndroidView(
            factory = { ctx ->
                TextureView(ctx).apply {
                    var stream: ScreenStream? = null
                    var surface: Surface? = null
                    surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                            val s = Surface(texture)
                            surface = s
                            stream = ScreenStream(nav.remote, s, null,
                                onSize = { w, h -> post { video = IntSize(w, h) } },
                                onStats = { st -> post { onStats(st) } },
                                onState = { ok, err -> post { playing = ok; error = err } },
                            ).also { it.start() }
                        }
                        override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
                        override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                            stream?.stop()
                            stream = null
                            surface?.release()
                            return true
                        }
                        override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
                    }
                }
            },
            modifier = Modifier.size(with(density) { shownW.toDp() }, with(density) { shownH.toDp() })
                .graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y; transformOrigin = TransformOrigin.Center },
        )

        Box(
            Modifier.fillMaxSize().pointerInput(fit, video) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fling[0]?.cancel()
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var moved = false
                    var multi = false
                    var carry = 0f
                    var carryX = 0f
                    val slop = viewConfiguration.touchSlop
                    var total = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed > 1 || multi) {
                            multi = true
                            val z = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                            pan = clampPan(pan * (z / zoom) + event.calculatePan(), z)
                            zoom = z
                            event.changes.forEach(PointerInputChange::consume)
                        } else {
                            val change = event.changes.first()
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val delta = change.positionChange()
                            total += delta
                            if (!moved && total.getDistance() > slop) moved = true
                            if (moved) {
                                // Finger up scrolls the content down, as on the phone itself.
                                carry += -delta.y / notch
                                carryX += -delta.x / notch
                                if (abs(carry) >= .05f || abs(carryX) >= .05f) {
                                    send(JSONObject().put("t", "wheel").put("dx", carryX.toDouble()).put("dy", carry.toDouble()))
                                    carry = 0f
                                    carryX = 0f
                                }
                                change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                    if (zoom < 1.02f) { zoom = 1f; pan = Offset.Zero }
                    if (multi) return@awaitEachGesture
                    if (moved) {
                        val v = tracker.calculateVelocity()
                        val vx = -v.x / notch
                        val vy = -v.y / notch
                        if (sqrt(vx * vx + vy * vy) > 3f) fling[0] = scope.launch {
                            // Coast and slow down like a phone list, sending what each frame travels.
                            var last = withFrameNanos { it }
                            val start = last
                            while (true) {
                                val now = withFrameNanos { it }
                                val t0 = (last - start) / 1e9f
                                val t1 = (now - start) / 1e9f
                                val decay = 2.6f
                                val step0 = (1 - exp(-decay * t0)) / decay
                                val step1 = (1 - exp(-decay * t1)) / decay
                                val dy = vy * (step1 - step0)
                                val dx = vx * (step1 - step0)
                                if (abs(vy * exp(-decay * t1)) < .6f && abs(vx * exp(-decay * t1)) < .6f) break
                                send(JSONObject().put("t", "wheel").put("dx", dx.toDouble()).put("dy", dy.toDouble()))
                                last = now
                            }
                        }
                    } else {
                        // A tap puts the pointer there (inverse of the zoom and pan about the centre).
                        val c = Offset(boxW / 2, boxH / 2)
                        val base = c + (down.position - c - pan) / zoom
                        val fx = (base.x - (boxW - shownW) / 2) / shownW
                        val fy = (base.y - (boxH - shownH) / 2) / shownH
                        if (fx in 0f..1f && fy in 0f..1f) {
                            haptic()
                            send(JSONObject().put("t", "to").put("x", fx.toDouble()).put("y", fy.toDouble()))
                        }
                    }
                }
            },
        )

        // The last frame stays on the texture; dim it so a frozen picture never passes for live.
        if (!playing) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)))
        if (!playing) Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (error == null) Spinner(24.dp, Color.White.copy(alpha = .7f))
            Spacer(Modifier.height(12.dp))
            Txt(error ?: "Starting the screen stream…", Size.secondary, Color.White.copy(alpha = .7f), maxLines = 4,
                style = dev.pointbridge.remote.ui.theme.style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                modifier = Modifier.padding(horizontal = 36.dp))
        }
    }
}

/** Joystick on the left; left and right buttons and the keyboard on the right. */
@Composable
private fun Controls(send: (JSONObject) -> Unit, haptic: () -> Unit, onKeyboard: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .45f))))
            .navigationBarsPadding().padding(start = 18.dp, end = 18.dp, top = 24.dp, bottom = 16.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        Joystick(send)
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(52.dp).clip(RoundedCornerShape(14.dp)).background(Color.White.copy(alpha = .14f)).clickable { haptic(); onKeyboard() }, contentAlignment = Alignment.Center) {
                Icon(R.drawable.ic_keyboard, Color.White, 22.dp)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MouseButton("Left", "left", send, haptic)
                MouseButton("Right", "right", send, haptic)
            }
        }
    }
}

@Composable
private fun MouseButton(label: String, button: String, send: (JSONObject) -> Unit, haptic: () -> Unit) {
    var down by remember { mutableStateOf(false) }
    val fill by animateFloatAsState(if (down) .38f else .14f, tween(if (down) 40 else 160), label = "button")
    Box(
        Modifier.size(width = 78.dp, height = 64.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = fill))
            .pointerInput(button) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    down = true
                    haptic()
                    send(JSONObject().put("t", "button").put("b", button).put("down", true))
                    // Holding the button down (a drag with the joystick) keeps it pressed until the finger lifts.
                    do { val event = awaitPointerEvent() } while (event.changes.any { it.pressed })
                    down = false
                    send(JSONObject().put("t", "button").put("b", button).put("down", false))
                }
            },
        contentAlignment = Alignment.Center,
    ) { Txt(label, Size.secondary, Color.White, FontWeight.Medium) }
}

/** A square pad with a knob that springs back; deflection is sent as `stick` events while held. */
@Composable
private fun Joystick(send: (JSONObject) -> Unit) {
    val density = LocalDensity.current
    val pad = 132.dp
    val knob = 56.dp
    val radius = with(density) { ((pad - knob) / 2).toPx() }
    var held by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf(Offset.Zero) }
    val x by animateFloatAsState(target.x, if (held) spring(stiffness = 4000f) else spring(dampingRatio = .6f, stiffness = 900f), label = "stickX")
    val y by animateFloatAsState(target.y, if (held) spring(stiffness = 4000f) else spring(dampingRatio = .6f, stiffness = 900f), label = "stickY")
    LaunchedEffect(held) {
        while (held) {
            send(JSONObject().put("t", "stick").put("x", (target.x / radius).toDouble()).put("y", (target.y / radius).toDouble()))
            delay(50)
        }
    }
    Box(
        Modifier.size(pad).clip(RoundedCornerShape(30.dp)).background(Color.White.copy(alpha = .10f))
            .pointerInput(radius) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val center = Offset(size.width / 2f, size.height / 2f)
                    fun place(p: Offset) {
                        val v = p - center
                        val d = v.getDistance()
                        target = if (d > radius) v * (radius / d) else v
                    }
                    place(down.position)
                    held = true
                    down.consume()
                    do {
                        val event = awaitPointerEvent()
                        event.changes.firstOrNull()?.let { place(it.position); it.consume() }
                    } while (event.changes.any { it.pressed })
                    held = false
                    target = Offset.Zero
                    send(JSONObject().put("t", "stick").put("x", 0).put("y", 0))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.graphicsLayer { translationX = x; translationY = y }.size(knob).clip(RoundedCornerShape(18.dp)).background(Color.White.copy(alpha = if (held) .7f else .45f)))
    }
}
