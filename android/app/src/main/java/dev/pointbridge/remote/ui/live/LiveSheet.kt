package dev.pointbridge.remote.ui.live

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ActivityRow
import dev.pointbridge.remote.net.Asks
import dev.pointbridge.remote.net.Changes
import dev.pointbridge.remote.net.Job
import dev.pointbridge.remote.net.Jobs
import dev.pointbridge.remote.net.Limits
import dev.pointbridge.remote.net.OutputLine
import dev.pointbridge.remote.net.Snapshot
import dev.pointbridge.remote.net.StopTarget
import dev.pointbridge.remote.net.Stops
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.chats.oneLine
import dev.pointbridge.remote.ui.common.AgentAvatar
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.explorer.badgeColor
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss")

private fun tag(kind: String): String = when (kind) {
    "read" -> "Read"; "edit" -> "Edit"; "command" -> "Run"; "search" -> "Search"; "message" -> "Note"
    "think" -> "Think"; "task" -> "Job"; "report" -> "Report"; "handoff" -> "Handoff"; "error" -> "Error"
    "ask" -> "Ask"; "workflow" -> "Flow"
    else -> ""
}

fun elapsed(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** The Live panel as a sheet at the bottom of the Nodes tab: run status when collapsed, Activity, Changes and Output when pulled up. */
@Composable
fun LiveSheet(nav: Nav, modifier: Modifier = Modifier) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val activity by nav.remote.activity.collectAsState()
    val snap = snapshot ?: return
    LaunchedEffect(Unit) { nav.remote.followLive() }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var progress by remember { mutableFloatStateOf(0f) }
    var tab by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(snap.run.busy) { while (snap.run.busy) { now = System.currentTimeMillis(); delay(1000) } }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val peek = 58.dp
        val full = maxHeight * .74f
        val travel = with(density) { (full - peek).toPx() }.coerceAtLeast(1f)
        fun settle(target: Float) = scope.launch { animate(progress, target, animationSpec = spring(dampingRatio = .9f, stiffness = 420f)) { v, _ -> progress = v } }
        val drag = rememberDraggableState { delta -> progress = (progress - delta / travel).coerceIn(0f, 1f) }
        val shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp)
        // The sheet keeps its full height and slides by fractional pixels; the part below the screen is clipped.
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(full).clipToBounds()
                .graphicsLayer { translationY = travel * (1 - progress) }
                .clip(shape).background(p.panel)
                .draggable(drag, Orientation.Vertical, onDragStopped = { v -> settle(if (v < -400 || (v < 400 && progress > .5f)) 1f else 0f) }),
        ) {
            Row(
                Modifier.fillMaxWidth().height(peek).clickable(remember { MutableInteractionSource() }, null) { settle(if (progress > .5f) 0f else 1f) }
                    .padding(start = 18.dp, end = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (snap.run.busy) {
                    Spinner(15.dp, p.green)
                    Spacer(Modifier.width(10.dp))
                    Txt(if (snap.run.jobs.size > 1) "${snap.run.jobs.size} jobs" else snap.run.status, Size.body, p.text, FontWeight.Medium, Modifier.weight(1f, fill = false))
                    if (snap.run.startedAt > 0) Txt("   " + elapsed(now - snap.run.startedAt), Size.secondary, p.text3, family = Mono)
                    Spacer(Modifier.weight(1f))
                    // Stop interrupts everything (the agents keep their sessions); a long press force stops.
                    StopChip(
                        Stops.allLabel(snap.caps, snap.run.jobs.size, snap.run.concurrent),
                        onClick = { nav.stop(StopTarget.Everything, snap.caps, snap.run.concurrent) },
                        onLongClick = { nav.forceStop(StopTarget.Everything) },
                    )
                } else {
                    Txt("Live", Size.body, p.text, FontWeight.Medium)
                    Spacer(Modifier.width(12.dp))
                    val last = activity.lastOrNull()
                    val line = last?.let { (snap.team.agent(it.agent)?.name ?: "Agent") + "  " + oneLine(it.detail) } ?: snap.run.status
                    Txt(line, Size.secondary, p.text3, modifier = Modifier.weight(1f))
                }
                Spacer(Modifier.width(8.dp))
                // Budget mode changes what every Claude turn runs as, so it stands next to the number it is there to protect.
                // Budget mode swaps a wrapped turn's model; it never touches a session's own CLI.
                if (snap.settings.budget && !snap.claudeMode) BudgetPill(Modifier.padding(end = 8.dp))
                snap.limits?.let { LimitsMeter(it, Modifier.padding(end = 8.dp)) }
                Icon(R.drawable.ic_chevron_down, p.text3, 18.dp, Modifier.rotate(180f * (1 - progress)))
            }
            if (progress > 0.01f) {
                Column(Modifier.fillMaxSize().alpha((progress * 1.6f).coerceAtMost(1f))) {
                    snap.limits?.let { LimitsLine(it) }
                    QuestionsBand(nav, snap)
                    // Jobs are a team surface: in Claude mode a message is one turn of one session (REMOTE.md, Claude mode).
                    if (!snap.claudeMode) JobsBand(nav, snap, now)
                    val count = snap.changes?.count ?: 0
                    Segmented(listOf("Activity", "Changes" + if (count > 0) "  $count" else "", "Output"), tab, Modifier.padding(horizontal = 14.dp), height = 38.dp) { tab = it }
                    Spacer(Modifier.height(8.dp))
                    Hairline(color = p.hairline)
                    when (tab) {
                        0 -> ActivityList(nav, snap, activity)
                        1 -> ChangesList(nav, snap, snap.changes)
                        else -> OutputList(nav, snap)
                    }
                }
            }
        }
    }
}

/** Stop, with a long press for the force stop behind it. */
@Composable
private fun StopChip(label: String, onClick: () -> Unit, onLongClick: () -> Unit) {
    val p = pal
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff262626))
            .rowPress(onLongClick = onLongClick, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(R.drawable.ic_square, p.text, 17.dp)
        Spacer(Modifier.width(8.dp))
        Txt(label, Size.secondary, p.text, FontWeight.Medium)
    }
}

/** Budget mode is on: answers are shorter and cheaper on purpose, which should never be a mystery. */
@Composable
private fun BudgetPill(modifier: Modifier = Modifier) {
    val p = pal
    Box(modifier.clip(RoundedCornerShape(7.dp)).background(p.c(0x33d9a441)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        Txt("Budget", Size.tiny, p.amber, FontWeight.Medium)
    }
}

/** How much of Claude's five-hour window is spent: the number that says whether the next prompt will land. */
@Composable
private fun LimitsMeter(limits: Limits, modifier: Modifier = Modifier) {
    val p = pal
    val pct = limits.pct ?: return
    val color = when {
        pct >= 90 -> p.red
        pct >= 75 -> p.amber
        else -> p.text3
    }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(34.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(p.c(0xff2a2a2a))) {
            Box(Modifier.fillMaxWidth(pct / 100f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(color))
        }
        Spacer(Modifier.width(6.dp))
        Txt("$pct%", Size.tiny, color, FontWeight.Medium, family = Mono)
    }
}

/** The same numbers spelled out, once the sheet is open. */
@Composable
private fun LimitsLine(limits: Limits) {
    val p = pal
    val resets = limits.resetsAt.takeIf { it > 0 }?.let { "  ·  resets " + TIME.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) } ?: ""
    // Only the windows the PC actually reported: a missing one is unknown, not zero.
    val parts = listOfNotNull(
        limits.fiveHourPct?.let { "$it% of 5 hours" },
        limits.sevenDayPct?.let { "$it% of 7 days" },
    )
    if (parts.isEmpty()) return
    val pct = limits.pct ?: 0
    Txt(
        "Claude usage  " + parts.joinToString("  ·  ") + resets,
        Size.small, if (pct >= 90) p.red else if (pct >= 75) p.amber else p.text3,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
    )
}

/** Questions the agents are waiting on the user for, across every chat (REMOTE.md, asks). */
@Composable
private fun QuestionsBand(nav: Nav, snap: Snapshot) {
    val p = pal
    val running by nav.remote.running.collectAsState()
    val asks = Asks.open(snap.asks)
    if (asks.isEmpty()) return
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(asks.size) { while (true) { delay(1000); now = System.currentTimeMillis() } }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
        for (ask in asks) {
            val who = snap.team.agent(ask.from)?.name ?: "An agent"
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.c(0xff1b1b1b))
                    .rowPress { nav.openChat(Asks.chatKey(ask, running)) }.padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(R.drawable.ic_messages_square, p.amber, 17.dp)
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Txt("$who is asking you", Size.secondary, p.text, FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    Txt(oneLine(ask.headline), Size.small, p.text3)
                }
                Asks.remaining(ask.deadlineAt, now)?.let {
                    Spacer(Modifier.width(8.dp))
                    Txt(it, Size.small, p.text3, family = Mono)
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}

/** The jobs running or waiting (REMOTE.md, Jobs): what each is, who works on it, how long it's been, and its own Stop. */
@Composable
private fun JobsBand(nav: Nav, snap: Snapshot, now: Long) {
    val p = pal
    val jobs = snap.run.jobs
    if (jobs.isEmpty()) return
    var all by remember { mutableStateOf(false) }
    val shown = if (all || jobs.size <= 3) jobs else jobs.take(2)
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
        shown.forEach { job ->
            JobRow(nav, snap, job, now)
            Spacer(Modifier.height(4.dp))
        }
        if (shown.size < jobs.size) {
            Txt("${jobs.size - shown.size} more jobs", Size.small, p.text2, FontWeight.Medium, Modifier.rowPress { all = true }.padding(horizontal = 8.dp, vertical = 8.dp))
        }
    }
}

@Composable
private fun JobRow(nav: Nav, snap: Snapshot, job: Job, now: Long) {
    val p = pal
    val chat = snap.chats.firstOrNull { it.key == job.key }
    val names = { id: String -> snap.team.agent(id)?.name ?: id }
    val lead = (job.working.firstOrNull() ?: job.queued.firstOrNull())?.let { snap.team.agent(it) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.c(0xff1b1b1b)).rowPress { nav.openChat(job.key) }
            .padding(start = 12.dp, end = 6.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AgentAvatar(lead, 28.dp)
        Spacer(Modifier.width(11.dp))
        Column(Modifier.weight(1f)) {
            Txt(job.title.ifBlank { chat?.title ?: "Request" }, Size.secondary, p.text, FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            // A direct chat is named after the agent already named in who works on it.
            val where = chat?.title?.takeIf { title -> job.title.isNotBlank() && (job.working + job.queued).none { names(it) == title } }
            Txt(listOfNotNull(where, Jobs.who(job, names)).joinToString("   "), Size.small, if (job.waiting) p.amber else p.text3)
        }
        if (job.startedAt > 0) Txt(elapsed(now - job.startedAt), Size.small, p.text3, family = Mono, modifier = Modifier.padding(horizontal = 6.dp))
        Box(
            Modifier.size(36.dp).clip(RoundedCornerShape(10.dp))
                .rowPress(onLongClick = { nav.forceStop(StopTarget.Job(job.id)) }) { nav.stop(StopTarget.Job(job.id), snap.caps) },
            contentAlignment = Alignment.Center,
        ) {
            Box(Modifier.size(11.dp).clip(RoundedCornerShape(2.5.dp)).background(p.text2))
        }
    }
}

@Composable
private fun ActivityList(nav: Nav, snap: Snapshot, rows: List<ActivityRow>) {
    if (rows.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No activity yet") }
        return
    }
    val reversed = remember(rows) { rows.asReversed() }
    LazyColumn(Modifier.fillMaxSize(), reverseLayout = true) {
        items(reversed, key = { it.seq }) { row -> ActivityItem(nav, snap, row) }
    }
}

@Composable
private fun ActivityItem(nav: Nav, snap: Snapshot, row: ActivityRow) {
    val p = pal
    val agent = snap.team.agent(row.agent)
    val relative = row.path?.let { path -> if (path.startsWith(snap.project.path + "/")) path.removePrefix(snap.project.path + "/") else path.takeIf { !it.startsWith("/") } }
    Row(
        Modifier.fillMaxWidth().then(if (relative != null) Modifier.rowPress { nav.openFile(relative) } else Modifier).padding(horizontal = 16.dp, vertical = 9.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AgentAvatar(agent, 30.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(agent?.name ?: row.agent, Size.secondary, p.text, FontWeight.Medium)
                Spacer(Modifier.width(8.dp))
                Txt(tag(row.kind), Size.small, if (row.kind == "error") p.red else p.text3, modifier = Modifier.weight(1f))
                Txt(TIME.format(Instant.ofEpochMilli(row.at).atZone(ZoneId.systemDefault())), Size.tiny, p.text4, family = Mono)
            }
            Spacer(Modifier.height(3.dp))
            val detail = oneLine(row.detail).take(600)
            val prose = when (row.kind) {
                "report" -> p.text
                "error" -> androidx.compose.ui.graphics.lerp(p.red, p.text, .35f)
                "think" -> p.text3
                else -> p.text2
            }
            val text = buildAnnotatedString {
                when {
                    row.kind == "command" && row.path == null -> {
                        withStyle(SpanStyle(color = p.text4, fontFamily = Mono)) { append("$ ") }
                        withStyle(SpanStyle(color = p.c(0xffc8c8c8), fontFamily = Mono)) { append(detail) }
                    }
                    row.path != null -> {
                        val shown = relative ?: row.path
                        val before = detail.substringBefore(row.path, detail).takeIf { detail.contains(row.path) }?.trimEnd()
                        if (!before.isNullOrEmpty()) withStyle(SpanStyle(color = p.text3)) { append("$before ") }
                        else if (!detail.contains(row.path) && detail.isNotBlank()) withStyle(SpanStyle(color = prose)) { append("$detail  ") }
                        val dir = shown.substringBeforeLast('/', "")
                        withStyle(SpanStyle(color = p.text3, fontFamily = Mono, fontSize = 12.5.sp)) { if (dir.isNotEmpty()) append("$dir/") }
                        withStyle(SpanStyle(color = p.text, fontFamily = Mono, fontSize = 12.5.sp)) { append(shown.substringAfterLast('/')) }
                    }
                    else -> withStyle(SpanStyle(color = prose)) { append(detail) }
                }
            }
            BasicText(text, style = style(Size.secondary), maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ChangesList(nav: Nav, snap: Snapshot, changes: Changes?) {
    val p = pal
    var all by remember { mutableStateOf<Changes?>(null) }
    val shown = all?.takeIf { changes != null && it.count == changes.count } ?: changes
    when {
        shown == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("Changes appear after the first scan") }
        shown.state != "READY" -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) { Pill(shown.message ?: "No git repository here", maxLines = 3) }
        else -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt(if (shown.count == 1) "1 changed file" else "${shown.count} changed files", Size.body, p.text, FontWeight.Medium)
                    Spacer(Modifier.height(2.dp))
                    BasicText(buildAnnotatedString {
                        withStyle(SpanStyle(color = p.gitAdded)) { append("+${shown.adds}") }
                        withStyle(SpanStyle(color = p.gitDeleted)) { append("  −${shown.dels}") }
                        shown.branch?.let { withStyle(SpanStyle(color = p.text3)) { append("   $it") } }
                    }, style = style(Size.small, family = Mono))
                }
                // Applying a run's worktree belongs to team runs; a session edits the project itself.
                if (shown.applyable && !snap.claudeMode) {
                    Button("Apply to project", kind = ButtonKind.PRIMARY, height = 38.dp) {
                        nav.dialog = Dialog.Confirm(
                            "Apply the run's changes?",
                            "Copies the worktree's changes into ${snap.project.name}. Your own uncommitted work there stays, but conflicting edits can fail to apply.",
                            "Apply",
                        ) { nav.run("/v1/changes/apply") }
                    }
                }
            }
            Hairline(color = p.hairline)
            if (shown.files.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No changes") }
            } else LazyColumn(Modifier.fillMaxSize()) {
                items(shown.files, key = { it.path }) { f ->
                    Row(Modifier.fillMaxWidth().height(46.dp).rowPress { nav.diff = f.path }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Txt(f.badge, Size.small, badgeColor(f.badge, p), FontWeight.SemiBold, Modifier.width(22.dp), family = Mono)
                        val dir = f.path.substringBeforeLast('/', "")
                        BasicText(buildAnnotatedString {
                            withStyle(SpanStyle(color = p.text)) { append(f.path.substringAfterLast('/')) }
                            if (dir.isNotEmpty()) withStyle(SpanStyle(color = p.text3, fontSize = Size.small)) { append("  $dir") }
                        }, style = style(Size.secondary), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        if (f.binary) Txt("binary", Size.small, p.text3)
                        else BasicText(buildAnnotatedString {
                            if (f.adds > 0) withStyle(SpanStyle(color = p.gitAdded)) { append("+${f.adds}") }
                            if (f.dels > 0) withStyle(SpanStyle(color = p.gitDeleted)) { append(" −${f.dels}") }
                        }, style = style(Size.small, family = Mono))
                    }
                }
                if (shown.truncated && all == null) item {
                    Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) {
                        Button("Show all ${shown.count}", height = 38.dp) { nav.launch { runCatching { all = nav.remote.changes() } } }
                    }
                }
            }
        }
    }
}

@Composable
private fun OutputList(nav: Nav, snap: Snapshot) {
    val p = pal
    val lines by nav.remote.output.collectAsState()
    if (lines.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No output yet") }
        return
    }
    val reversed = remember(lines) { lines.asReversed() }
    val names = remember(snap.team) { snap.team.agents.associate { it.id to it.name } }
    LazyColumn(Modifier.fillMaxSize().background(p.canvas), reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 6.dp)) {
        items(reversed, key = { it.seq }) { line: OutputLine ->
            BasicText(buildAnnotatedString {
                withStyle(SpanStyle(color = p.text3, fontWeight = FontWeight.Medium)) { append((names[line.agent] ?: line.agent) + "  ") }
                withStyle(SpanStyle(color = p.c(0xffc8c8c8), fontFamily = Mono, fontSize = 12.sp)) { append(line.text) }
            }, style = style(Size.small).copy(lineHeight = 17.sp), modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp))
        }
    }
}
