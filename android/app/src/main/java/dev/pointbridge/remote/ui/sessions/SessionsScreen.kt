package dev.pointbridge.remote.ui.sessions

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Image
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ClaudeSession
import dev.pointbridge.remote.net.Sessions
import dev.pointbridge.remote.net.Snapshot
import dev.pointbridge.remote.net.StopTarget
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.AgentAvatar
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.live.LiveSheet
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

/**
 * Claude mode's home (REMOTE.md, Claude mode): the project as a list of Claude Code sessions, in place of the canvas.
 * Each row is one `claude` running in a folder; tapping it opens that session's terminal — the CLI itself, with nothing
 * of Pointbridge's in between.
 */
@Composable
fun SessionsScreen(nav: Nav) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val snap = snapshot ?: return
    val home = remember(snap.project.path) { Regex("^/home/[^/]+").find(snap.project.path)?.value }
    val sessions = remember(snap.sessions) { Sessions.ordered(snap.sessions) }
    val marks by nav.app.prefs.readMarks.collectAsState()
    val running by nav.remote.running.collectAsState()
    // Sessions whose CLI is waiting on a permission, a plan or a question get a dot, unread or not.
    val asking = remember(snap.asks, running) { dev.pointbridge.remote.net.Asks.chats(snap.asks, running) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Header(nav, snap)
            if (sessions.isEmpty()) Empty(nav) else LazyColumn(Modifier.fillMaxSize()) {
                items(sessions, key = { it.id }) { session ->
                    val chat = snap.chats.firstOrNull { it.key == session.chatKey }
                    val unread = chat?.let { c -> marks[c.markKey]?.let { (c.lastSeq - it).coerceAtLeast(0) } ?: 0L } ?: 0L
                    SessionRow(nav, snap, session, home, unread, session.chatKey in asking)
                }
                // Clear of the Live sheet's peek.
                item { Spacer(Modifier.height(76.dp)) }
            }
        }
        LiveSheet(nav, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun Header(nav: Nav, snap: Snapshot) {
    val p = pal
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(start = 18.dp, end = 10.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(R.drawable.logo), "Pointbridge", Modifier.size(40.dp), colorFilter = ColorFilter.tint(p.text))
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Txt(snap.project.name, Size.body, p.text, FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            val n = snap.sessions.size
            Txt(if (n == 1) "1 session" else "$n sessions", Size.small, p.text3)
        }
        if (snap.run.busy) Chip(R.drawable.ic_square, "Stop", p.text) { nav.stop(StopTarget.Everything, snap.caps, snap.run.concurrent) }
        if (snap.build != null) Chip(R.drawable.ic_hammer, null, if (snap.build.running != null) p.green else p.text2) { nav.buildOpen = true }
        if (snap.screen != null) Chip(R.drawable.ic_monitor, null, if (snap.screen.live) p.green else p.text2) { nav.screenOpen = true }
        if (snap.terminals != null) Chip(R.drawable.ic_square_terminal, null, p.text2) { nav.terminalOpen = true }
        // Back to the workspace: the same bubbles the PC shows, with what each session is doing on them.
        Chip(R.drawable.ic_network, null, p.text2) { nav.showSessionBubbles(true) }
        Chip(R.drawable.ic_plus, null, p.text) { nav.dialog = Dialog.EditSession(null) }
    }
}

@Composable
private fun Empty(nav: Nav) {
    Column(Modifier.fillMaxSize().padding(bottom = 58.dp, start = 32.dp, end = 32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(R.drawable.ic_layers, pal.text3, 28.dp)
        Spacer(Modifier.height(14.dp))
        Txt("No sessions yet", Size.title, pal.text, FontWeight.Medium)
        Spacer(Modifier.height(6.dp))
        Txt("A session is Claude Code running in a folder you pick.", Size.secondary, pal.text3, maxLines = 2,
            style = dev.pointbridge.remote.ui.theme.style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        Spacer(Modifier.height(18.dp))
        Button("New session", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_plus) { nav.dialog = Dialog.EditSession(null) }
    }
}

@Composable
private fun SessionRow(nav: Nav, snap: Snapshot, session: ClaudeSession, home: String?, unread: Long, asking: Boolean) {
    val p = pal
    Row(
        Modifier.fillMaxWidth().height(74.dp)
            .rowPress(onLongClick = { nav.dialog = Dialog.EditSession(session.id) }) { nav.openSession(session) }
            .padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentAvatar(snap.team.agent(session.id), 48.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(session.name, Size.name, p.text, FontWeight.Medium, Modifier.weight(1f, fill = false))
                if (session.running) {
                    Spacer(Modifier.width(9.dp))
                    Box(Modifier.size(7.dp).clip(CircleShape).background(p.green))
                }
            }
            Spacer(Modifier.height(4.dp))
            // What the CLI itself says it is doing, read off its terminal on the PC, or where it runs.
            val doing = session.doing?.takeIf { it.isNotBlank() }
            if (doing != null) Txt(doing, Size.secondary, p.text2)
            else Txt(Sessions.folderLabel(session, home), Size.secondary, p.text3, family = Mono)
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (session.terminalView) R.drawable.ic_square_terminal else R.drawable.ic_message_square, p.text4, 12.dp)
                Spacer(Modifier.width(5.dp))
                Txt(if (doing != null) Sessions.folderLabel(session, home) else Sessions.detail(session), Size.small, p.text4,
                    family = Mono, modifier = Modifier.weight(1f, fill = false))
            }
        }
        if (asking) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.size(9.dp).clip(CircleShape).background(p.amber))
        }
        if (unread > 0) {
            Spacer(Modifier.width(8.dp))
            Box(Modifier.height(20.dp).clip(RoundedCornerShape(10.dp)).background(p.badge).padding(horizontal = 7.dp), contentAlignment = Alignment.Center) {
                Txt(if (unread > 99) "99+" else unread.toString(), Size.tiny, p.text, FontWeight.SemiBold)
            }
        }
        Spacer(Modifier.width(4.dp))
        dev.pointbridge.remote.ui.common.IconButton(R.drawable.ic_sliders_horizontal, tint = p.text3, size = 40.dp, iconSize = 18.dp) {
            nav.dialog = Dialog.EditSession(session.id)
        }
    }
}

@Composable
private fun Chip(icon: Int, label: String?, tint: Color, onClick: () -> Unit) {
    val p = pal
    Row(
        Modifier.padding(start = 8.dp).height(38.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff222222))
            .pressable(onClick = onClick).padding(horizontal = if (label == null) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, tint, 17.dp)
        if (label != null) { Spacer(Modifier.width(7.dp)); Txt(label, Size.secondary, tint, FontWeight.Medium) }
    }
}
