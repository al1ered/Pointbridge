package dev.pointbridge.remote.ui.chats

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.AgentSession
import dev.pointbridge.remote.net.Native
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.theme.Inter
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

// The strip at the top of a native chat: what this Claude Code session brought with it (REMOTE.md, Native Claude mode).

/**
 * One calm line — the model, whether it asks before acting, its memory, skills, MCP servers and commands — that opens
 * into the lists. It sits under the chat's header, so the conversation below never moves when it is opened.
 */
@Composable
fun SessionCard(session: AgentSession, reducedMotion: Boolean, modifier: Modifier = Modifier) {
    val p = pal
    var open by remember(session.id) { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(if (reducedMotion) 0 else 180), label = "session")
    Column(modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(p.pill)) {
        Row(
            Modifier.fillMaxWidth().pressable(pressedScale = .99f) { open = !open }.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(R.drawable.ic_square_terminal, p.text2, 14.dp)
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Txt("Claude Code session", Size.small, p.text2, FontWeight.Medium)
                Spacer(Modifier.height(2.dp))
                Txt(Native.summary(session), Size.tiny, p.text3, maxLines = 2, lineHeight = 15.sp)
            }
            Spacer(Modifier.width(8.dp))
            Icon(R.drawable.ic_chevron_down, p.text4, 14.dp, Modifier.rotate(turn))
        }
        AnimatedVisibility(
            open,
            enter = if (reducedMotion) fadeIn(tween(0)) else fadeIn(tween(140)) + expandVertically(tween(160)),
            exit = if (reducedMotion) fadeOut(tween(0)) else fadeOut(tween(120)) + shrinkVertically(tween(140)),
        ) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 11.dp)) {
                Line("Model", Native.model(session))
                Line("Permissions", if (Native.asks(session)) "asks you before it acts" else "runs unattended (" + session.permissionMode + ")")
                if (session.outputStyle.isNotBlank() && session.outputStyle != "default") Line("Output style", session.outputStyle)
                Line("Project memory", if (session.memory) "loaded" else "none found")
                if (session.skills.isNotEmpty()) Tags("Skills", session.skills)
                if (session.mcp.isNotEmpty()) Tags("MCP", session.mcp)
                if (session.commands.isNotEmpty()) {
                    Line("Commands", session.commands.size.toString() + " — type / in the box below")
                }
                if (session.id.isNotBlank()) Line("Session", session.id.take(8), mono = true)
            }
        }
    }
}

@Composable
private fun Line(label: String, value: String, mono: Boolean = false) {
    val p = pal
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Txt(label, Size.tiny, p.text4, modifier = Modifier.width(96.dp))
        Txt(value, Size.tiny, p.text3, maxLines = 2, lineHeight = 15.sp, family = if (mono) Mono else Inter, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Tags(label: String, values: List<String>) {
    val p = pal
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Txt(label, Size.tiny, p.text4, modifier = Modifier.width(96.dp))
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            for (value in values) {
                Txt(value, Size.tiny, p.text3, modifier = Modifier.clip(RoundedCornerShape(7.dp)).background(p.c(0xff262626)).padding(horizontal = 7.dp, vertical = 3.dp), family = Mono)
            }
        }
    }
}
