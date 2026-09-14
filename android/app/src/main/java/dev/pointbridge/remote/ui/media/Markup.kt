package dev.pointbridge.remote.ui.media

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GeoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.ui.Markup
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Inter
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** The markup colour: loud enough to read on any screenshot. */
val MARK = Color(0xffff4f3f)

/** How the picture sits in its box: fitted and centred, then zoomed about the centre and panned. */
private data class Fitting(val boxW: Float, val boxH: Float, val iw: Float, val ih: Float) {
    val fit = minOf(boxW / iw, boxH / ih)
    private val left = (boxW - iw * fit) / 2
    private val top = (boxH - ih * fit) / 2
    private val center = Offset(boxW / 2, boxH / 2)

    /** A screen point in image pixels, clamped to the picture. */
    fun toImage(s: Offset, zoom: Float, pan: Offset): Offset {
        val base = center + (s - center - pan) / zoom
        return Offset(((base.x - left) / fit).coerceIn(0f, iw), ((base.y - top) / fit).coerceIn(0f, ih))
    }

    fun toScreen(i: Offset, zoom: Float, pan: Offset): Offset = center + (Offset(left + i.x * fit, top + i.y * fit) - center) * zoom + pan

    fun clampPan(pan: Offset, zoom: Float): Offset {
        val mx = ((iw * fit * zoom - boxW) / 2).coerceAtLeast(0f)
        val my = ((ih * fit * zoom - boxH) / 2).coerceAtLeast(0f)
        return Offset(pan.x.coerceIn(-mx, mx), pan.y.coerceIn(-my, my))
    }
}

/** One marked region in the image's own pixels, with what should change there. */
class Mark(val number: Int, rect: Rect) {
    var rect by mutableStateOf(rect)
    var note by mutableStateOf("")
}

/**
 * Visual feedback: drag over the parts of a screenshot that need work, write a note for each, and send the
 * picture with numbered boxes plus the notes to the chat (REMOTE.md `/v1/feedback`). Two fingers zoom and pan.
 */
@Composable
fun MarkupScreen(nav: Nav, m: Markup) {
    val p = pal
    val context = LocalContext.current
    var full by remember(m.attachment.id) { mutableStateOf<FullImage?>(null) }
    var failed by remember(m.attachment.id) { mutableStateOf(false) }
    LaunchedEffect(m.attachment.id) {
        full = runCatching { MediaCache.full(context, nav.remote, m.attachment) }.getOrNull()
        failed = full == null
    }
    val marks = remember(m.attachment.id) { mutableStateListOf<Mark>() }
    var selected by remember(m.attachment.id) { mutableStateOf<Mark?>(null) }
    var message by remember(m.attachment.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var numbers by remember(m.attachment.id) { mutableStateOf(0) }

    fun send() {
        if (full == null) return
        sending = true
        val list = JSONArray()
        marks.forEach { mark ->
            val r = mark.rect
            list.put(JSONObject().put("x", r.left.roundToInt()).put("y", r.top.roundToInt())
                .put("w", r.width.roundToInt().coerceAtLeast(1)).put("h", r.height.roundToInt().coerceAtLeast(1)).put("note", mark.note.trim()))
        }
        val body = JSONObject().put("key", m.key).put("attachment", m.attachment.id).put("marks", list).put("text", message.trim())
        nav.run("/v1/feedback", body, quiet = true) { result ->
            sending = false
            if (result.ok) {
                m.pending?.let { nav.removePending(m.key, it) }
                nav.markup = null
                nav.viewer = null
                nav.openChat(m.key)
                nav.toast("Feedback sent", ToastKind.OK)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, null) {}.imePadding()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 4.dp, end = 12.dp, top = 4.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_x, tint = Color.White, iconSize = 22.dp, size = 48.dp) { nav.markup = null }
            Column(Modifier.weight(1f).padding(start = 2.dp)) {
                Txt("Mark up", Size.name, Color.White, FontWeight.Medium)
                Txt(if (marks.isEmpty()) "Drag over what needs work" else "${marks.size} " + (if (marks.size == 1) "mark" else "marks") + " on " + m.attachment.name,
                    Size.small, Color.White.copy(alpha = .6f))
            }
            if (sending) Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) { Spinner(18.dp, Color.White) }
            Button("Send", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_send, height = 38.dp, enabled = marks.isNotEmpty() && full != null && !sending) { send() }
        }

        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds(), contentAlignment = Alignment.Center) {
            val image = full
            if (image == null) {
                if (failed) Txt("Couldn't load the picture.", Size.secondary, Color.White.copy(alpha = .7f)) else Spinner(22.dp, Color.White.copy(alpha = .7f))
                return@BoxWithConstraints
            }
            // Read through a state so a gesture that outlives a resize (the keyboard opening) maps with the new size.
            val fitting by rememberUpdatedState(Fitting(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat(), image.size.width.toFloat(), image.size.height.toFloat()))
            var zoom by remember { mutableFloatStateOf(1f) }
            var pan by remember { mutableStateOf(Offset.Zero) }
            fun toImage(s: Offset): Offset = fitting.toImage(s, zoom, pan)
            fun toScreen(i: Offset): Offset = fitting.toScreen(i, zoom, pan)
            fun clampPan(pn: Offset, z: Float): Offset = fitting.clampPan(pn, z)
            val slop = 8.dp.value * context.resources.displayMetrics.density

            Box(
                Modifier.fillMaxSize().pointerInput(image) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        val start = down.position
                        var drawing: Mark? = null
                        var moved = false
                        var multi = false
                        do {
                            val event = awaitPointerEvent()
                            val pressed = event.changes.count { it.pressed }
                            if (pressed > 1 || multi) {
                                if (!multi) {
                                    multi = true
                                    // A second finger turns the stroke into a zoom; the half-drawn box goes.
                                    drawing?.let { marks.remove(it); if (selected == it) selected = null }
                                    drawing = null
                                }
                                val z = (zoom * event.calculateZoom()).coerceIn(1f, 8f)
                                pan = clampPan(pan * (z / zoom) + event.calculatePan(), z)
                                zoom = z
                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                            } else {
                                val at = event.changes.first().position
                                if (!moved && (at - start).getDistance() > slop) moved = true
                                if (moved) {
                                    val a = toImage(start)
                                    val b = toImage(at)
                                    val rect = Rect(minOf(a.x, b.x), minOf(a.y, b.y), maxOf(a.x, b.x), maxOf(a.y, b.y))
                                    val current = drawing
                                    if (current == null) {
                                        numbers++
                                        drawing = Mark(numbers, rect).also { marks += it }
                                    } else current.rect = rect
                                    event.changes.forEach { it.consume() }
                                }
                            }
                        } while (event.changes.any { it.pressed })
                        val done = drawing
                        if (done != null) {
                            // A box too small to mean anything on screen is a slip, not a mark.
                            if (done.rect.width * fitting.fit * zoom < 14f || done.rect.height * fitting.fit * zoom < 14f) marks.remove(done) else selected = done
                        } else if (!moved && !multi) {
                            val tapped = toImage(start)
                            selected = marks.lastOrNull { it.rect.inflate(12f / (fitting.fit * zoom)).contains(tapped) }
                        }
                        if (zoom < 1.02f) { zoom = 1f; pan = Offset.Zero }
                    }
                },
            ) {
                Image(
                    image.bitmap, m.attachment.name,
                    Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = pan.x; translationY = pan.y; transformOrigin = TransformOrigin.Center },
                    contentScale = ContentScale.Fit, filterQuality = FilterQuality.High,
                )
                val measurer = rememberTextMeasurer()
                Canvas(Modifier.fillMaxSize()) {
                    val stroke = 2.dp.toPx()
                    val tag = 20.dp.toPx()
                    marks.forEach { mark ->
                        val tl = toScreen(mark.rect.topLeft)
                        val br = toScreen(mark.rect.bottomRight)
                        val size = GeoSize(br.x - tl.x, br.y - tl.y)
                        if (mark == selected) drawRect(MARK.copy(alpha = .14f), tl, size)
                        drawRect(MARK, tl, size, style = Stroke(stroke))
                        val label = measurer.measure(mark.number.toString(), TextStyle(fontFamily = Inter, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White))
                        val w = maxOf(tag, label.size.width + 10.dp.toPx())
                        // The number sits above the box's corner, or inside it when the box touches the top.
                        val tagTop = if (tl.y - tag >= 0) tl.y - tag else tl.y
                        drawRoundRect(MARK, Offset(tl.x - stroke / 2, tagTop), GeoSize(w, tag), CornerRadius(4.dp.toPx()))
                        drawText(label, topLeft = Offset(tl.x - stroke / 2 + (w - label.size.width) / 2, tagTop + (tag - label.size.height) / 2))
                    }
                }
            }
        }

        // A fixed height, so adding a mark never resizes the picture under the finger.
        Column(Modifier.fillMaxWidth().background(p.panel).navigationBarsPadding().height(196.dp).verticalScroll(rememberScrollState()).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (marks.isEmpty()) Txt("Drag a box over each part you're not happy with, then say what should change. Pinch to zoom.", Size.secondary, p.text3, maxLines = 3)
            marks.forEach { mark -> MarkRow(mark, mark == selected, onFocus = { selected = mark }) { marks.remove(mark); if (selected == mark) selected = null } }
            Field(message, { message = it }, placeholder = if (marks.isEmpty()) "Message (optional)" else "Anything else (optional)", singleLine = false)
        }
    }
}

@Composable
private fun MarkRow(mark: Mark, selected: Boolean, onFocus: () -> Unit, onRemove: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(selected) { if (selected && mark.note.isEmpty()) runCatching { focus.requestFocus() } }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(if (selected) MARK else MARK.copy(alpha = .55f)).clickable(onClick = onFocus), contentAlignment = Alignment.Center) {
            Txt(mark.number.toString(), Size.small, Color.White, FontWeight.SemiBold)
        }
        Spacer(Modifier.width(10.dp))
        Field(mark.note, { mark.note = it }, Modifier.weight(1f).focusRequester(focus), placeholder = "What should change here?", singleLine = false)
        IconButton(R.drawable.ic_trash_2, tint = pal.text3, iconSize = 18.dp, size = 40.dp, onClick = onRemove)
    }
}
