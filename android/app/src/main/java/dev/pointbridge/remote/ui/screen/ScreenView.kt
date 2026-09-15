package dev.pointbridge.remote.ui.screen

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.SurfaceTexture
import android.view.HapticFeedbackConstants
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ScreenInput
import dev.pointbridge.remote.net.ScreenStats
import dev.pointbridge.remote.net.ScreenStream
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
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

/** Landscape side columns: the touchpad on the left, buttons on the right. */
private val SIDE_PAD = 236.dp
private val SIDE_BUTTONS = 184.dp

/** What the viewer's parts send to the PC: raw events, clicks that use the latched modifiers, and haptics. */
private class Pointer(val send: (JSONObject) -> Unit, val haptic: () -> Unit, val latch: ModifierLatch, val latchChanged: () -> Unit) {
    fun keys(presses: List<Pair<String, Boolean>>) {
        for ((key, down) in presses) send(JSONObject().put("t", "key").put("key", key).put("down", down))
        if (presses.isNotEmpty()) latchChanged()
    }

    fun button(button: String, down: Boolean) = send(JSONObject().put("t", "button").put("b", button).put("down", down))

    /** A whole click; latched modifiers let go after it. */
    fun click(button: String) {
        haptic()
        button(button, true)
        button(button, false)
        keys(latch.consume())
    }

    fun wheel(dx: Float, dy: Float) = send(JSONObject().put("t", "wheel").put("dx", dx.toDouble()).put("dy", dy.toDouble()))

    fun to(fx: Float, fy: Float) = send(JSONObject().put("t", "to").put("x", fx.toDouble()).put("y", fy.toDouble()))
}

@Composable
private fun ScreenViewer(nav: Nav) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val pairing by nav.remote.pairing.collectAsState()
    val fps by nav.app.prefs.screenFps.collectAsState()
    val qualityId by nav.app.prefs.screenQuality.collectAsState()
    val quality = StreamQuality.of(qualityId)
    val screen = snapshot?.screen
    val view = LocalView.current
    val context = LocalContext.current
    val activity = context as? Activity
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var keyboard by remember { mutableStateOf(false) }
    var controls by remember { mutableStateOf(true) }
    var options by remember { mutableStateOf(false) }
    var inputError by remember { mutableStateOf<String?>(null) }
    val input = remember { ScreenInput(nav.remote) { inputError = it } }
    val latch = remember { ModifierLatch() }
    var latchVersion by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        input.start()
        val window = activity?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val orientation = activity?.requestedOrientation
        onDispose {
            // Leaving lets go of everything held on the PC (the input's release) and gives the phone its rotation back.
            input.stop()
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (orientation != null) activity.requestedOrientation = orientation
        }
    }
    BackHandler {
        when {
            options -> options = false
            keyboard -> keyboard = false
            else -> nav.screenOpen = false
        }
    }
    val pointer = remember {
        Pointer(send = { input.send(it) }, haptic = { view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY) }, latch = latch, latchChanged = { latchVersion++ })
    }

    /** The keyboard panel's keys: modifiers the buttons already hold stay out of its own list, and latched ones let go after. */
    fun keyboardSend(event: JSONObject) {
        when (event.optString("t")) {
            "key" -> if (!event.has("down")) {
                val held = ModifierLatch.names(latch.held())
                val mods = event.optJSONArray("mods")
                if (mods != null) event.put("mods", JSONArray((0 until mods.length()).map { mods.getString(it) }.filter { it !in held }))
                input.send(event)
                pointer.keys(latch.consume())
                return
            }
            "text" -> pointer.keys(latch.consume()) // typed text brings its own shift
        }
        input.send(event)
    }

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

    val ready = screen?.enabled == true && screen.ready
    val sides = ready && landscape && controls && !keyboard
    val speed = Touchpad.speedFactor(screen?.pointerSpeed)
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) {}) {
        // The picture keeps its place in the tree whatever the layout, so rotating or hiding controls doesn't restart it.
        Box(Modifier.fillMaxSize().padding(start = if (sides) SIDE_PAD else 0.dp, end = if (sides) SIDE_BUTTONS else 0.dp)) {
            when {
                screen == null -> Notice("Update Pointbridge on the PC to watch its screen.")
                !screen.enabled -> Notice("Screen sharing is off. On the PC, open Connect phone and turn on “Let the phone see and control this laptop”.")
                !screen.ready -> Notice(screen.reason ?: "Screen sharing isn't set up yet. On the PC, click “Set up screen sharing” in Connect phone once.")
                else -> Stream(nav, screen.width, screen.height, StreamOptions.query(quality, fps), onStats = { stats = it }, pointer = pointer)
            }
        }

        if (sides) {
            Box(Modifier.align(Alignment.CenterStart).width(SIDE_PAD).fillMaxHeight().navigationBarsPadding().padding(start = 14.dp, end = 10.dp, top = 70.dp, bottom = 14.dp)) {
                TouchpadArea(Modifier.fillMaxSize(), speed, pointer)
            }
            Column(
                Modifier.align(Alignment.CenterEnd).width(SIDE_BUTTONS).fillMaxHeight().navigationBarsPadding().padding(start = 8.dp, end = 14.dp, top = 70.dp, bottom = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Bottom), horizontalAlignment = Alignment.End,
            ) {
                ModifierGrid(pointer, latchVersion)
                KeyboardButton(pointer) { keyboard = true }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    MouseButton("Left", "left", pointer, Modifier.size(width = 78.dp, height = 70.dp))
                    MouseButton("Right", "right", pointer, Modifier.size(width = 78.dp, height = 70.dp))
                }
            }
        }

        // Top bar: close, which PC, how the link is doing, and the view's options.
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .65f), Color.Transparent)))
                    .statusBarsPadding().padding(start = 4.dp, end = 6.dp, top = 2.dp, bottom = 14.dp),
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
                IconButton(R.drawable.ic_sliders_horizontal, tint = Color.White.copy(alpha = if (options) 1f else .85f), iconSize = 20.dp, size = 44.dp) { options = !options }
                IconButton(R.drawable.ic_rotate_cw, tint = Color.White.copy(alpha = .85f), iconSize = 20.dp, size = 44.dp) {
                    activity?.requestedOrientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                }
                IconButton(if (controls) R.drawable.ic_eye_off else R.drawable.ic_eye, tint = Color.White.copy(alpha = .85f), iconSize = 20.dp, size = 44.dp) { controls = !controls }
            }
            AnimatedVisibility(options, Modifier.align(Alignment.End), enter = fadeIn(tween(140)), exit = fadeOut(tween(120))) {
                StreamPanel(fps, quality, onFps = { nav.app.prefs.setScreenFps(it) }, onQuality = { nav.app.prefs.setScreenQuality(it.id) })
            }
        }

        if (ready) {
            AnimatedVisibility(controls && !keyboard && !landscape, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
                PortraitControls(pointer, latchVersion, speed, onKeyboard = { keyboard = true })
            }
            AnimatedVisibility(keyboard, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(160)), exit = fadeOut(tween(140))) {
                Box(slideFrom(y = 40.dp)) { KeyboardPanel(send = ::keyboardSend, haptic = pointer.haptic, onClose = { keyboard = false }) }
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

/** Frame rate and quality, remembered on the phone; a change reopens the stream with them. */
@Composable
private fun StreamPanel(fps: Int, quality: StreamQuality, onFps: (Int) -> Unit, onQuality: (StreamQuality) -> Unit) {
    Column(
        Modifier.padding(horizontal = 10.dp).width(280.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black.copy(alpha = .78f))
            .clickable(remember { MutableInteractionSource() }, null) {}.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Txt("Frame rate", Size.small, Color.White.copy(alpha = .6f), FontWeight.Medium)
        ChipRow(StreamOptions.FPS.map { "$it fps" }, StreamOptions.FPS.indexOf(StreamOptions.fps(fps))) { onFps(StreamOptions.FPS[it]) }
        Spacer(Modifier.height(2.dp))
        Txt("Quality", Size.small, Color.White.copy(alpha = .6f), FontWeight.Medium)
        ChipRow(StreamQuality.entries.map { it.label }, quality.ordinal) { onQuality(StreamQuality.entries[it]) }
        Txt(
            when (quality) {
                StreamQuality.LOW -> "Up to 1280 px wide, about 2 Mb/s"
                StreamQuality.MEDIUM -> "Up to 1920 px wide, about 5 Mb/s"
                StreamQuality.HIGH -> "Up to 2560 px wide, about 10 Mb/s"
            },
            Size.tiny, Color.White.copy(alpha = .45f),
        )
    }
}

@Composable
private fun ChipRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        labels.forEachIndexed { i, label ->
            val on = i == selected
            Box(
                Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = if (on) .85f else .12f)).clickable { onSelect(i) },
                contentAlignment = Alignment.Center,
            ) { Txt(label, Size.secondary, if (on) Color.Black else Color.White, FontWeight.Medium) }
        }
    }
}

/**
 * The decoded screen, fitted and centred. A tap clicks there, holding still right-clicks there, one finger scrolls the
 * PC (with a fling), two fingers zoom and pan the picture on the phone only. A new [query] restarts the stream.
 */
@Composable
private fun Stream(nav: Nav, screenW: Int, screenH: Int, query: String, onStats: (ScreenStats) -> Unit, pointer: Pointer) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    var video by remember { mutableStateOf(IntSize(screenW.coerceAtLeast(16), screenH.coerceAtLeast(9))) }
    var playing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val fling = remember { arrayOfNulls<Job>(1) }
    // The stream a new frame rate or quality replaces: the PC only restarts its capture once that one has gone.
    val previous = remember { arrayOfNulls<ScreenStream>(1) }
    DisposableEffect(Unit) { onDispose { previous[0]?.stop() } }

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

        key(query) {
            AndroidView(
                factory = { ctx ->
                    TextureView(ctx).apply {
                        var stream: ScreenStream? = null
                        var surface: Surface? = null
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                                val s = Surface(texture)
                                surface = s
                                playing = false
                                val created = ScreenStream(nav.remote, s, query,
                                    onSize = { w, h -> post { video = IntSize(w, h) } },
                                    onStats = { st -> post { onStats(st) } },
                                    onState = { ok, err -> post { playing = ok; error = err } },
                                )
                                stream = created
                                val old = previous[0]
                                previous[0] = created
                                if (old == null) created.start()
                                else Thread {
                                    // Let the PC see the old stream leave (it notices on its next frame) before asking for new settings.
                                    old.stop()
                                    old.join(1500)
                                    Thread.sleep(300)
                                    if (stream === created) created.start()
                                }.apply { isDaemon = true }.start()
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
        }

        Box(
            Modifier.fillMaxSize().pointerInput(fit, video) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fling[0]?.cancel()
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var moved = false
                    var multi = false
                    var held = false
                    var carry = 0f
                    var carryX = 0f
                    val slop = viewConfiguration.touchSlop
                    var total = Offset.Zero
                    fun at(position: Offset) = tapFraction(position.x, position.y, boxW, boxH, shownW, shownH, zoom, pan.x, pan.y)
                    while (true) {
                        // Waiting still on the picture: past the long-press time it's a right click there.
                        val event = if (!moved && !multi && !held) {
                            val left = Touchpad.LONG_PRESS_MS - (android.os.SystemClock.uptimeMillis() - down.uptimeMillis)
                            withTimeoutOrNull(left.coerceAtLeast(1)) { awaitPointerEvent() }
                        } else awaitPointerEvent()
                        if (event == null) {
                            held = true
                            at(down.position)?.let { (fx, fy) ->
                                pointer.to(fx, fy)
                                pointer.click("right")
                            }
                            continue
                        }
                        val pressed = event.changes.count { it.pressed }
                        if (pressed > 1 || multi) {
                            multi = true
                            val z = (zoom * event.calculateZoom()).coerceIn(1f, 6f)
                            pan = clampPan(pan * (z / zoom) + event.calculatePan(), z)
                            zoom = z
                            event.changes.forEach(PointerInputChange::consume)
                        } else if (!held) {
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
                                    pointer.wheel(carryX, carry)
                                    carry = 0f
                                    carryX = 0f
                                }
                                change.consume()
                            }
                        }
                        if (event.changes.none { it.pressed }) break
                    }
                    if (zoom < 1.02f) { zoom = 1f; pan = Offset.Zero }
                    if (multi || held) return@awaitEachGesture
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
                                if (abs(vy * exp(-decay * t1)) < .6f && abs(vx * exp(-decay * t1)) < .6f) break
                                pointer.wheel(vx * (step1 - step0), vy * (step1 - step0))
                                last = now
                            }
                        }
                    } else {
                        // A tap clicks where it lands (through the zoom and pan).
                        at(down.position)?.let { (fx, fy) ->
                            pointer.to(fx, fy)
                            pointer.click("left")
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

/** Portrait: modifiers and the keyboard in a row, then the touchpad with the mouse buttons beside it. */
@Composable
private fun PortraitControls(pointer: Pointer, latchVersion: Int, speed: Float, onKeyboard: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .55f))))
            .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mod in Mod.entries) ModChip(mod, pointer, latchVersion, Modifier.weight(1f))
            Spacer(Modifier.width(4.dp))
            KeyboardButton(pointer, size = 44.dp, onClick = onKeyboard)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TouchpadArea(Modifier.weight(1f).height(154.dp), speed, pointer)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MouseButton("Left", "left", pointer, Modifier.size(width = 82.dp, height = 72.dp))
                MouseButton("Right", "right", pointer, Modifier.size(width = 82.dp, height = 72.dp))
            }
        }
    }
}

@Composable
private fun ModifierGrid(pointer: Pointer, latchVersion: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        for (row in Mod.entries.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (mod in row) ModChip(mod, pointer, latchVersion, Modifier.width(80.dp))
        }
    }
}

/** A modifier: tap to hold it for the next click or key, press and hold to lock it. */
@Composable
private fun ModChip(mod: Mod, pointer: Pointer, latchVersion: Int, modifier: Modifier) {
    val state = latchVersion.let { pointer.latch.state(mod) }
    val fill by animateFloatAsState(when (state) { ModifierLatch.State.LOCKED -> .85f; ModifierLatch.State.LATCHED -> .42f; else -> .14f }, tween(160), label = "mod")
    val ink = if (state == ModifierLatch.State.LOCKED) Color.Black else Color.White
    Box(
        modifier.height(44.dp).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = fill))
            .pointerInput(mod) {
                detectTapGestures(
                    onTap = { pointer.haptic(); pointer.keys(pointer.latch.tap(mod)) },
                    onLongPress = { pointer.haptic(); pointer.keys(pointer.latch.hold(mod)) },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (mod == Mod.SHIFT) Icon(R.drawable.ic_arrow_big_up, ink, 17.dp) else Txt(mod.label, Size.small, ink, FontWeight.Medium)
    }
}

@Composable
private fun KeyboardButton(pointer: Pointer, size: Dp = 52.dp, onClick: () -> Unit) {
    Box(Modifier.size(size).clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = .14f)).clickable { pointer.haptic(); onClick() }, contentAlignment = Alignment.Center) {
        Icon(R.drawable.ic_keyboard, Color.White, 21.dp)
    }
}

@Composable
private fun MouseButton(label: String, button: String, pointer: Pointer, modifier: Modifier) {
    var down by remember { mutableStateOf(false) }
    val fill by animateFloatAsState(if (down) .38f else .14f, tween(if (down) 40 else 160), label = "button")
    Box(
        modifier.clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = fill))
            .pointerInput(button) {
                awaitEachGesture {
                    awaitFirstDown().consume()
                    down = true
                    pointer.haptic()
                    pointer.button(button, true)
                    // Holding the button (a drag with the touchpad) keeps it pressed until the finger lifts.
                    do { val event = awaitPointerEvent() } while (event.changes.any { it.pressed })
                    down = false
                    pointer.button(button, false)
                    pointer.keys(pointer.latch.consume())
                }
            },
        contentAlignment = Alignment.Center,
    ) { Txt(label, Size.secondary, Color.White, FontWeight.Medium) }
}

/**
 * A laptop touchpad: one finger moves the pointer, a tap clicks, two fingers scroll, a two-finger tap right-clicks,
 * and tapping then touching again holds the button to drag. Movement goes out at a steady rate, coalesced.
 */
@Composable
private fun TouchpadArea(modifier: Modifier, speed: Float, pointer: Pointer) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val currentSpeed by rememberUpdatedState(speed)
    val move = remember { FloatArray(2) }
    val wheel = remember { FloatArray(2) }
    var active by remember { mutableStateOf(false) }
    var touching by remember { mutableStateOf(false) }
    val tap = remember { object { var upAt = 0L; var at = Offset.Zero; var pending: Job? = null } }
    LaunchedEffect(active) {
        while (active) {
            flush(move, wheel, pointer)
            delay(16)
        }
        flush(move, wheel, pointer)
    }
    val fill by animateFloatAsState(if (touching) .16f else .10f, tween(if (touching) 60 else 220), label = "pad")
    Box(
        modifier.clip(RoundedCornerShape(22.dp)).background(Color.White.copy(alpha = fill))
            .pointerInput(Unit) {
                val slop = viewConfiguration.touchSlop
                val notch = with(density) { NOTCH.toPx() }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    down.consume()
                    touching = true
                    active = true
                    val dragging = tap.pending?.isActive == true &&
                        Touchpad.startsDrag(down.uptimeMillis - tap.upAt, (down.position - tap.at).getDistance(), slop)
                    if (dragging) {
                        // The tap's click hasn't gone out: this touch holds the button instead.
                        tap.pending?.cancel()
                        pointer.haptic()
                        pointer.button("left", true)
                    }
                    var fingers = 1
                    var travel = 0f
                    var twoTravel = 0f
                    var moving = false
                    var scrolling = false
                    var upAt = down.uptimeMillis
                    while (true) {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.filter { it.pressed }
                        fingers = maxOf(fingers, pressed.size)
                        if (fingers >= 2 && !dragging) {
                            val panBy = event.calculatePan()
                            twoTravel += panBy.getDistance()
                            if (twoTravel > slop) scrolling = true
                            if (scrolling) synchronized(wheel) {
                                wheel[0] += -panBy.x / notch
                                wheel[1] += -panBy.y / notch
                            }
                        } else if (pressed.size == 1) {
                            val change = pressed.first()
                            val delta = change.positionChange()
                            travel += delta.getDistance()
                            if (travel > slop) moving = true
                            if (moving) {
                                val (dx, dy) = Touchpad.move(delta.x, delta.y, (change.uptimeMillis - change.previousUptimeMillis).toFloat(), density.density, currentSpeed)
                                synchronized(move) {
                                    move[0] += dx
                                    move[1] += dy
                                }
                            }
                        }
                        event.changes.forEach { it.consume() }
                        if (pressed.isEmpty()) {
                            upAt = event.changes.maxOf { it.uptimeMillis }
                            break
                        }
                    }
                    touching = false
                    active = false
                    val duration = upAt - down.uptimeMillis
                    when {
                        dragging -> {
                            pointer.button("left", false)
                            // Tap, tap: a double click (the first click became this press).
                            if (!moving && duration <= Touchpad.TAP_MS) pointer.click("left") else pointer.keys(pointer.latch.consume())
                            tap.upAt = 0
                        }
                        fingers >= 2 -> if (!scrolling && duration <= Touchpad.TAP_MS) pointer.click("right")
                        Touchpad.isTap(duration, travel, slop) -> {
                            tap.upAt = upAt
                            tap.at = down.position
                            tap.pending = scope.launch {
                                delay(Touchpad.DRAG_WINDOW_MS)
                                pointer.click("left")
                            }
                        }
                    }
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        Txt("Touchpad", Size.tiny, Color.White.copy(alpha = .28f), modifier = Modifier.padding(bottom = 8.dp))
    }
}

/** Sends the pointer movement and scrolling gathered since the last send. */
private fun flush(move: FloatArray, wheel: FloatArray, pointer: Pointer) {
    val (dx, dy) = synchronized(move) { (move[0] to move[1]).also { move[0] = 0f; move[1] = 0f } }
    if (dx != 0f || dy != 0f) pointer.send(JSONObject().put("t", "move").put("dx", dx.toDouble()).put("dy", dy.toDouble()))
    synchronized(wheel) {
        if (abs(wheel[0]) >= .05f || abs(wheel[1]) >= .05f) {
            pointer.wheel(wheel[0], wheel[1])
            wheel[0] = 0f
            wheel[1] = 0f
        }
    }
}
