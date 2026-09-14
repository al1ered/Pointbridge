package dev.pointbridge.remote.ui.media

import android.net.Uri
import android.widget.VideoView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Attachment
import dev.pointbridge.remote.ui.Markup
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.Viewer
import dev.pointbridge.remote.ui.chats.formatSize
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import kotlinx.coroutines.launch

/** The full-screen attachment viewer and the markup editor, over everything but dialogs and toasts. */
@Composable
fun MediaOverlay(nav: Nav) {
    var lastViewer by remember { mutableStateOf<Viewer?>(null) }
    if (nav.viewer != null) lastViewer = nav.viewer
    AnimatedVisibility(nav.viewer != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(160))) {
        Box(slideFrom(y = 24.dp)) { lastViewer?.let { ViewerScreen(nav, it) } }
    }
    var lastMarkup by remember { mutableStateOf<Markup?>(null) }
    if (nav.markup != null) lastMarkup = nav.markup
    AnimatedVisibility(nav.markup != null, enter = fadeIn(tween(180)), exit = fadeOut(tween(160))) {
        Box(slideFrom(y = 24.dp)) { lastMarkup?.let { MarkupScreen(nav, it) } }
    }
}

@Composable
private fun ViewerScreen(nav: Nav, v: Viewer) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(v.index.coerceIn(0, (v.items.size - 1).coerceAtLeast(0))) { v.items.size }
    var zoomed by remember { mutableStateOf(false) }
    var sharing by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) {}) {
        HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = !zoomed, key = { v.items[it].id }) { page ->
            val a = v.items[page]
            when {
                a.image -> ZoomableImage(nav, a) { if (page == pager.currentPage) zoomed = it }
                a.video -> VideoPlayer(nav, a, active = page == pager.currentPage)
                else -> FileCard(nav, a)
            }
        }
        val a = v.items.getOrNull(pager.currentPage) ?: return@Box
        Row(
            Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .7f), Color.Transparent)))
                .statusBarsPadding().padding(start = 4.dp, end = 10.dp, top = 4.dp, bottom = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(R.drawable.ic_x, tint = Color.White, iconSize = 22.dp, size = 48.dp) { nav.viewer = null }
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Txt(a.name, Size.name, Color.White, FontWeight.Medium)
                val count = if (v.items.size > 1) "${pager.currentPage + 1} of ${v.items.size}   " else ""
                Txt(count + formatSize(a.size) + (if (a.w > 0 && a.h > 0) "   ${a.w} × ${a.h}" else ""), Size.small, Color.White.copy(alpha = .6f))
            }
            if (sharing) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(18.dp, Color.White) }
            else IconButton(R.drawable.ic_share_2, tint = Color.White, iconSize = 20.dp, size = 44.dp) {
                sharing = true
                scope.launch { handOff(nav, context, a, share = true); sharing = false }
            }
            if (a.image && v.key != null) {
                Spacer(Modifier.width(4.dp))
                Button("Mark up", icon = R.drawable.ic_square_dashed_mouse_pointer, height = 38.dp) { nav.markup = Markup(v.key, a, v.pending) }
            }
        }
    }
}

/** Pinch and double-tap zoom with a pan that stops at the picture's edges; one-finger swipes go to the pager. */
@Composable
private fun ZoomableImage(nav: Nav, a: Attachment, onZoom: (Boolean) -> Unit) {
    val context = LocalContext.current
    var full by remember(a.id) { mutableStateOf<FullImage?>(null) }
    var failed by remember(a.id) { mutableStateOf(false) }
    LaunchedEffect(a.id) {
        full = runCatching { MediaCache.full(context, nav.remote, a) }.getOrNull()
        failed = full == null
    }
    var scale by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val boxW = constraints.maxWidth.toFloat()
        val boxH = constraints.maxHeight.toFloat()
        val iw = full?.size?.width?.toFloat() ?: a.w.toFloat().takeIf { it > 0 } ?: boxW
        val ih = full?.size?.height?.toFloat() ?: a.h.toFloat().takeIf { it > 0 } ?: boxH
        val fit = minOf(boxW / iw, boxH / ih)
        fun clamp(p: Offset, s: Float): Offset {
            val mx = ((iw * fit * s - boxW) / 2).coerceAtLeast(0f)
            val my = ((ih * fit * s - boxH) / 2).coerceAtLeast(0f)
            return Offset(p.x.coerceIn(-mx, mx), p.y.coerceIn(-my, my))
        }
        val gestures = Modifier
            .pointerInput(a.id, fit) {
                detectTapGestures(onDoubleTap = { at ->
                    if (scale > 1.01f) {
                        scale = 1f
                        pan = Offset.Zero
                    } else {
                        val target = 2.5f
                        pan = clamp((at - Offset(boxW / 2, boxH / 2)) * (1 - target), target)
                        scale = target
                    }
                    onZoom(scale > 1.01f)
                })
            }
            .pointerInput(a.id, fit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        val pressed = event.changes.count { it.pressed }
                        if (pressed > 1 || scale > 1.01f) {
                            val zoom = event.calculateZoom()
                            val move = event.calculatePan()
                            val next = (scale * zoom).coerceIn(1f, 8f)
                            pan = clamp(pan * (next / scale) + move, next)
                            scale = next
                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                            onZoom(scale > 1.01f)
                        }
                    } while (event.changes.any { it.pressed })
                    if (scale < 1.02f) {
                        scale = 1f
                        pan = Offset.Zero
                        onZoom(false)
                    }
                }
            }
        val layer = Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale
            scaleY = scale
            translationX = pan.x
            translationY = pan.y
            transformOrigin = TransformOrigin.Center
        }
        Box(Modifier.fillMaxSize().then(gestures)) {
            // The thumbnail holds the place until the full picture has downloaded.
            if (full == null) AttachmentImage(nav, a, 1080, layer, ContentScale.Fit)
            full?.let { Image(it.bitmap, a.name, layer, contentScale = ContentScale.Fit, filterQuality = FilterQuality.High) }
        }
        if (full == null && !failed) Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 28.dp)) { Spinner(20.dp, Color.White.copy(alpha = .7f)) }
    }
}

@Composable
private fun VideoPlayer(nav: Nav, a: Attachment, active: Boolean) {
    val context = LocalContext.current
    val view = remember(a.id) { VideoView(context) }
    var prepared by remember(a.id) { mutableStateOf(false) }
    var playing by remember(a.id) { mutableStateOf(false) }
    var duration by remember(a.id) { mutableIntStateOf(0) }
    var position by remember(a.id) { mutableIntStateOf(0) }
    var error by remember(a.id) { mutableStateOf<String?>(null) }
    DisposableEffect(a.id) {
        view.setOnPreparedListener { player ->
            prepared = true
            duration = player.duration
            view.start()
            playing = true
        }
        view.setOnCompletionListener { playing = false; position = duration }
        view.setOnErrorListener { _, _, _ -> error = "This video can't play here. Share it to open it in another app."; playing = false; true }
        val stream = nav.remote.attachmentStream(a.id)
        if (stream == null) error = "Not paired with a PC." else view.setVideoURI(Uri.parse(stream.first), stream.second)
        onDispose { view.stopPlayback() }
    }
    LaunchedEffect(active) { if (!active && view.isPlaying) { view.pause(); playing = false } }
    LaunchedEffect(playing) {
        // Only while it really plays: a finished player can report 0 before the completion callback lands.
        while (playing) withFrameMillis { if (view.isPlaying) position = view.currentPosition }
    }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        val ratio = if (a.w > 0 && a.h > 0) a.w / a.h.toFloat() else 16 / 9f
        AndroidView({ view }, Modifier.fillMaxWidth().aspectRatio(ratio))
        if (!prepared && error == null) {
            AttachmentImage(nav, a, 1080, Modifier.fillMaxWidth().aspectRatio(ratio), ContentScale.Fit)
            Spinner(24.dp, Color.White.copy(alpha = .8f))
        }
        error?.let { Txt(it, Size.secondary, Color.White.copy(alpha = .75f), maxLines = 3, modifier = Modifier.padding(32.dp)) }
        if (prepared) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .7f))))
                .navigationBarsPadding().padding(start = 8.dp, end = 18.dp, top = 24.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(if (playing) R.drawable.ic_pause else R.drawable.ic_play, tint = Color.White, iconSize = 22.dp, size = 48.dp) {
                if (playing) view.pause() else {
                    if (duration > 0 && position >= duration - 50) view.seekTo(0)
                    view.start()
                }
                playing = !playing
            }
            Txt(clock(position), Size.small, Color.White, modifier = Modifier.width(44.dp))
            SeekBar(if (duration > 0) position / duration.toFloat() else 0f, Modifier.weight(1f)) { f ->
                position = (f * duration).toInt()
                view.seekTo(position)
            }
            Txt(clock(duration), Size.small, Color.White.copy(alpha = .6f), modifier = Modifier.padding(start = 12.dp))
        }
    }
}

@Composable
private fun SeekBar(fraction: Float, modifier: Modifier, onSeek: (Float) -> Unit) {
    BoxWithConstraints(
        modifier.height(36.dp)
            .pointerInput(Unit) { detectTapGestures { onSeek((it.x / size.width).coerceIn(0f, 1f)) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> onSeek((change.position.x / size.width).coerceIn(0f, 1f)) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        val shape = RoundedCornerShape(2.dp)
        Box(Modifier.fillMaxWidth().height(3.dp).clip(shape).background(Color.White.copy(alpha = .22f)))
        // Scaled rather than resized so the bar moves by fractions of a pixel.
        Box(Modifier.fillMaxWidth().height(3.dp).graphicsLayer { scaleX = fraction.coerceIn(0f, 1f); transformOrigin = TransformOrigin(0f, .5f) }.clip(shape).background(Color.White))
    }
}

private fun clock(ms: Int): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return "${s / 60}:" + (s % 60).toString().padStart(2, '0')
}

@Composable
private fun FileCard(nav: Nav, a: Attachment) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var opening by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(RoundedCornerShape(16.dp)).background(Color.White.copy(alpha = .08f)), contentAlignment = Alignment.Center) {
            Icon(R.drawable.ic_file, Color.White.copy(alpha = .8f), 30.dp)
        }
        Spacer(Modifier.height(16.dp))
        Txt(a.name, Size.title, Color.White, FontWeight.Medium, maxLines = 2)
        Spacer(Modifier.height(4.dp))
        Txt(formatSize(a.size) + "   " + a.type, Size.small, Color.White.copy(alpha = .55f))
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(if (opening) "Downloading…" else "Open", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_external_link, enabled = !opening) {
                opening = true
                scope.launch { handOff(nav, context, a, share = false); opening = false }
            }
        }
    }
}
