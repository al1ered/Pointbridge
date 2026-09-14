package dev.pointbridge.remote.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Attachment
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.Pending
import dev.pointbridge.remote.ui.Viewer
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.media.AttachmentImage
import dev.pointbridge.remote.ui.media.LocalImage
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

/** A message's files: pictures and videos as a grid (one picture keeps its shape), other files as rows. */
@Composable
fun MessageAttachments(nav: Nav, key: String, attachments: List<Attachment>, width: Dp, out: Boolean) {
    val visual = attachments.filter { it.visual }
    val files = attachments.filter { !it.visual }
    val px = with(LocalDensity.current) { width.roundToPx() }
    Column(Modifier.width(width), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (visual.size == 1) {
            val a = visual[0]
            val ratio = if (a.w > 0 && a.h > 0) (a.w / a.h.toFloat()).coerceIn(.62f, 2.2f) else 4 / 3f
            MediaTile(nav, key, a, visual, px, Modifier.fillMaxWidth().aspectRatio(ratio))
        } else visual.chunked(2).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                row.forEach { a -> MediaTile(nav, key, a, visual, if (row.size == 1) px else px / 2, Modifier.weight(1f).aspectRatio(if (row.size == 1) 2f else 1f)) }
            }
        }
        files.forEach { a -> FileRow(a, out) { nav.viewer = Viewer(key, listOf(a)) } }
    }
}

@Composable
private fun MediaTile(nav: Nav, key: String, a: Attachment, all: List<Attachment>, px: Int, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).pressable(pressedScale = .98f) { nav.viewer = Viewer(key, all, all.indexOf(a)) }, contentAlignment = Alignment.Center) {
        AttachmentImage(nav, a, px, Modifier.fillMaxSize())
        if (a.video) Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
            Icon(R.drawable.ic_play, Color.White, 20.dp)
        }
    }
}

@Composable
private fun FileRow(a: Attachment, out: Boolean, onClick: () -> Unit) {
    val p = pal
    Row(
        Modifier.fillMaxWidth().height(54.dp).clip(RoundedCornerShape(10.dp)).background(Color.Black.copy(alpha = if (out) .16f else .22f))
            .pressable(pressedScale = .98f, onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = .07f)), contentAlignment = Alignment.Center) {
            Icon(R.drawable.ic_file, p.text2, 19.dp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Txt(a.name, Size.secondary, p.text, FontWeight.Medium)
            Txt(formatSize(a.size), Size.small, p.text3)
        }
    }
}

/** Files waiting to go with the next message, above the composer's text. */
@Composable
fun PendingStrip(nav: Nav, key: String) {
    val list = nav.pending[key]
    if (list.isNullOrEmpty()) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 10.dp, end = 10.dp, top = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        list.forEach { item -> PendingTile(nav, key, item) }
    }
}

@Composable
private fun PendingTile(nav: Nav, key: String, item: Pending) {
    val p = pal
    val shape = RoundedCornerShape(10.dp)
    val a = item.attachment
    Box(Modifier.size(66.dp)) {
        Box(
            Modifier.padding(top = 6.dp, end = 6.dp).fillMaxSize().clip(shape).background(p.c(0xff222222))
                .pressable(enabled = a != null, pressedScale = .96f) { if (a != null) nav.viewer = Viewer(key, listOf(a), 0, item.local) },
            contentAlignment = Alignment.Center,
        ) {
            when {
                a != null && a.visual -> AttachmentImage(nav, a, 160, Modifier.fillMaxSize())
                item.uri != null && item.kind != "file" -> LocalImage(item.uri, 160, Modifier.fillMaxSize())
                else -> Column(Modifier.padding(6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(R.drawable.ic_file, p.text2, 18.dp)
                    Spacer(Modifier.height(4.dp))
                    Txt(item.name, Size.tiny, p.text3)
                }
            }
            if (item.kind == "video") Box(Modifier.size(24.dp).clip(RoundedCornerShape(6.dp)).background(Color.Black.copy(alpha = .55f)), contentAlignment = Alignment.Center) {
                Icon(R.drawable.ic_play, Color.White, 13.dp)
            }
            if (item.error != null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)), contentAlignment = Alignment.Center) {
                Icon(R.drawable.ic_circle_alert, p.red, 20.dp)
            } else if (a == null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .35f))) {
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 8.dp).fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)).background(Color.White.copy(alpha = .25f)))
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 8.dp).fillMaxWidth().height(3.dp)
                    .graphicsLayer { scaleX = item.progress; transformOrigin = TransformOrigin(0f, .5f) }.clip(RoundedCornerShape(2.dp)).background(Color.White))
            }
        }
        Box(
            Modifier.align(Alignment.TopEnd).size(22.dp).clip(RoundedCornerShape(7.dp)).background(p.c(0xff3a3a3a))
                .pressable(pressedScale = .9f) { nav.removePending(key, item.local) },
            contentAlignment = Alignment.Center,
        ) { Icon(R.drawable.ic_x, p.text, 13.dp) }
    }
}
