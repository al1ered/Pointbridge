package dev.pointbridge.remote.ui.chats

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Message
import dev.pointbridge.remote.net.ProcessStep
import dev.pointbridge.remote.net.ProcessSummary
import dev.pointbridge.remote.net.Processes
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.AvatarFor
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.delay

/** Latest steps a live row shows while closed. */
private const val RECENT = 3

/** Which turns and steps are open in one conversation: `id` for a turn, `id#i` for a step. */
class ProcessOpen(private val map: SnapshotStateMap<String, Boolean>, private val expandedByDefault: () -> Boolean) {
    fun turn(id: String): Boolean = map[id] ?: expandedByDefault()
    fun toggleTurn(id: String) { map[id] = !turn(id) }
    /** Live rows start closed whatever the view setting: they show their latest steps. */
    fun live(id: String): Boolean = map["live:$id"] == true
    fun toggleLive(id: String) { map["live:$id"] = !live(id) }
    fun step(id: String, i: Int): Boolean = map["$id#$i"] == true
    fun toggleStep(id: String, i: Int) { map["$id#$i"] = !step(id, i) }
    /** The steps a subagent ran under step [i]; they start hidden, however the turn itself is shown. */
    fun kids(id: String, i: Int): Boolean = map["$id#kids$i"] == true
    fun toggleKids(id: String, i: Int) { map["$id#kids$i"] = !kids(id, i) }
}

private fun icon(look: String): Int = when (look) {
    "think" -> R.drawable.ic_sparkles
    "message" -> R.drawable.ic_message_square
    "read" -> R.drawable.ic_file_text
    "search" -> R.drawable.ic_search
    "web" -> R.drawable.ic_globe
    "edit" -> R.drawable.ic_pencil
    "command" -> R.drawable.ic_square_terminal
    "task" -> R.drawable.ic_network
    "ask" -> R.drawable.ic_messages_square
    "question" -> R.drawable.ic_circle_help
    "todo" -> R.drawable.ic_list_tree
    "workflow" -> R.drawable.ic_workflow
    "report" -> R.drawable.ic_circle_check
    "handoff" -> R.drawable.ic_refresh_cw
    "error" -> R.drawable.ic_circle_alert
    else -> R.drawable.ic_activity
}

private fun clean(text: String) = text.replace("**", "").replace("\t", "    ").trim()

private fun oneLineOf(step: ProcessStep): String = when (step.look) {
    "think", "message" -> clean(step.body).replace(Regex("\\s+"), " ")
    // A running workflow's latest totals say more than its name.
    "workflow" -> Processes.workflowTotals(step) ?: step.title
    else -> step.title
}

/** Whether motion is reduced: the PC's setting, or animations removed on the phone. */
@Composable
private fun reducedMotion(nav: Nav): Boolean {
    val snapshot by nav.remote.snapshot.collectAsState()
    val scale = remember { if (android.os.Build.VERSION.SDK_INT >= 33) android.animation.ValueAnimator.getDurationScale() else 1f }
    return snapshot?.settings?.reducedMotion == true || scale == 0f
}

/** A ticking clock while shown; nothing runs once it leaves the screen. */
@Composable
private fun now(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/** Text with a soft highlight sweeping across it, as the desktop's live rows; plain with reduced motion. */
@Composable
private fun Shimmer(text: String, reduced: Boolean, modifier: Modifier = Modifier) {
    val p = pal
    val base = style(Size.secondary)
    if (reduced) {
        BasicText(text, modifier, base.copy(color = p.text2), maxLines = 1, overflow = TextOverflow.Ellipsis)
        return
    }
    val transition = rememberInfiniteTransition(label = "shimmer")
    val phase by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(2200, easing = LinearEasing), RepeatMode.Restart), label = "phase")
    var width by remember { mutableStateOf(300f) }
    val band = 90f
    val x = -band + phase * (width + band * 2)
    val dim = lerp(p.text3, p.text, .35f)
    val brush = Brush.linearGradient(listOf(dim, p.text, dim), start = Offset(x - band, 0f), end = Offset(x + band, 0f))
    BasicText(text, modifier, base.copy(brush = brush), maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = { width = it.size.width.toFloat() })
}

// ── Live rows ─────────────────────────────────────────────────────────────

/** A turn still running for this chat: who, what it's doing now, for how long, and its latest steps (tap for all). */
@Composable
fun LiveTurn(nav: Nav, key: String, run: ProcessSummary, group: Boolean, team: Team, max: Dp, open: ProcessOpen) {
    val p = pal
    val data by remember(run.id) { nav.remote.process(key, run.id) }.collectAsState()
    val summary = data.summary ?: run
    val agent = team.agent(run.agent)
    val reduced = reducedMotion(nav)
    val seconds = summary.seconds(now())
    val expanded = open.live(run.id)
    // A consult runs next to the agent's own work, so the agent's status line would describe the other turn.
    val doing = (if (run.purpose == "consult") null else agent?.doing?.takeIf { it.isNotBlank() }?.let(::oneLine)) ?: run.label.ifBlank { "Working" }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.Bottom) {
        if (group) {
            AvatarFor(run.agent, team, 34.dp)
            Spacer(Modifier.width(6.dp))
        }
        Column(
            Modifier.widthIn(max = max).padding(start = 6.dp).clip(RoundedCornerShape(16.dp)).background(p.bubbleIn)
                .clickable(remember { MutableInteractionSource() }, null) { open.toggleLive(run.id) }
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            if (group) {
                Txt(agent?.name ?: "An agent", Size.secondary, p.text2, FontWeight.Medium)
                Spacer(Modifier.height(3.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Shimmer(doing, reduced, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(12.dp))
                Txt(Processes.clock(seconds), Size.tiny, p.text3, family = Mono)
            }
            if (expanded) {
                Spacer(Modifier.height(6.dp))
                Timeline(nav, key, summary, null, open, Modifier.fillMaxWidth())
            } else if (data.steps.isNotEmpty()) {
                Spacer(Modifier.height(5.dp))
                // A subagent's steps belong under the step that started it, not in the turn's latest few.
                for (step in data.steps.filter { it.parent == null }.takeLast(RECENT)) {
                    Row(Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(icon(step.look), if (step.look == "error" || step.failed) p.red else p.text3, 13.dp)
                        Spacer(Modifier.width(7.dp))
                        Txt(oneLineOf(step), if (step.look == "command") Size.tiny else Size.small, p.text3, family = if (step.look == "command") Mono else dev.pointbridge.remote.ui.theme.Inter)
                    }
                }
            }
        }
    }
}

// ── Under messages ────────────────────────────────────────────────────────

/** The "Worked for 1m 12s   14 steps" rows of a message and, when open, their timelines. */
@Composable
fun MessageProcesses(nav: Nav, key: String, message: Message, team: Team, open: ProcessOpen, centered: Boolean, onToggle: () -> Unit) {
    val p = pal
    val finished = message.processes.filter { !it.running }
    if (finished.isEmpty()) return
    val now = System.currentTimeMillis()
    Column(horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        for (run in finished) {
            val isOpen = open.turn(run.id)
            val name = team.agent(run.agent)?.name ?: "An agent"
            val label = Processes.label(run, message.author, name, now)
            val failed = run.status == "failed"
            Row(
                Modifier.clip(RoundedCornerShape(8.dp)).pressable(pressedScale = .98f) { open.toggleTurn(run.id); onToggle() }.padding(vertical = 4.dp, horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (isOpen) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right, p.text3, 13.dp)
                Spacer(Modifier.width(5.dp))
                Txt(label, Size.small, if (failed) lerp(p.red, p.text3, .35f) else p.text3, FontWeight.Medium, Modifier.weight(1f, fill = false))
                Spacer(Modifier.width(10.dp))
                Txt(Processes.stepsLabel(run), Size.small, p.text4)
            }
            if (isOpen) {
                val body = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 6.dp)
                if (centered) {
                    Box(body.clip(RoundedCornerShape(12.dp)).background(p.pill).padding(horizontal = 12.dp, vertical = 10.dp)) {
                        Timeline(nav, key, run, null, open, Modifier.fillMaxWidth())
                    }
                } else {
                    Timeline(nav, key, run, message.text, open, body)
                }
            }
        }
    }
}

/** Every kept step of a turn, read from the PC when the phone doesn't have them all. [echo] is the reply under it. */
@Composable
fun Timeline(nav: Nav, key: String, run: ProcessSummary, echo: String?, open: ProcessOpen, modifier: Modifier) {
    val p = pal
    val data by remember(run.id) { nav.remote.process(key, run.id) }.collectAsState()
    val snapshot by nav.remote.snapshot.collectAsState()
    val summary = data.summary ?: run
    val root = snapshot?.project?.path.orEmpty()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        when {
            data.error != null && data.steps.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(data.error!!, Size.small, p.text3, modifier = Modifier.weight(1f, fill = false), maxLines = 2)
                Spacer(Modifier.width(10.dp))
                Txt("Retry", Size.small, p.text2, FontWeight.Medium, Modifier.pressable { nav.remote.reloadProcess(key, run.id) })
            }
            data.steps.isEmpty() && (data.loading || (summary.kept && summary.steps > 0)) -> Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(14.dp)
                Spacer(Modifier.width(8.dp))
                Txt("Loading steps", Size.small, p.text3)
            }
            else -> {
                val steps = data.steps
                val skip = if (echo != null && steps.isNotEmpty() && Processes.echoes(steps.last(), echo)) steps.last().i else -1
                // Subagents and workflows hang their steps under the step that started them; a desktop that sends no
                // parents (or a parent this phone can't place) gives the flat list it always did.
                val tree = remember(steps) { Processes.tree(steps) }
                for (node in tree) if (node.step.i != skip) {
                    StepRow(nav, run.id, node.step, root, open)
                    if (node.children.isNotEmpty()) ChildSteps(nav, run.id, node, root, open)
                }
                val note = when {
                    !summary.kept -> "The steps of this turn are no longer kept."
                    summary.dropped > 0 -> summary.dropped.toString() + if (summary.dropped == 1) " more step wasn't kept." else " more steps weren't kept."
                    steps.isEmpty() -> if (summary.running) "No steps yet." else "No steps were recorded."
                    else -> null
                }
                note?.let { Txt(it, Size.small, p.text4, maxLines = 2) }
            }
        }
    }
}

/** What a subagent did, indented under the step that started it and hidden until asked for. */
@Composable
private fun ChildSteps(nav: Nav, id: String, node: dev.pointbridge.remote.net.StepTree, root: String, open: ProcessOpen) {
    val p = pal
    val shown = open.kids(id, node.step.i)
    val n = node.children.size + node.more
    Column(Modifier.padding(start = 22.dp)) {
        Txt(
            if (shown) "Hide ${if (n == 1) "step" else "$n steps"}" else "Show ${if (n == 1) "1 step" else "$n steps"}",
            Size.small, p.text3, FontWeight.Medium,
            Modifier.padding(top = 3.dp).pressable(pressedScale = .97f) { open.toggleKids(id, node.step.i) }.padding(vertical = 2.dp),
        )
        if (shown) Column(Modifier.padding(top = 5.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            for (child in node.children) StepRow(nav, id, child, root, open)
            if (node.more > 0) Txt("+${node.more} more", Size.small, p.text4)
        }
    }
}

@Composable
private fun StepRow(nav: Nav, id: String, step: ProcessStep, root: String, open: ProcessOpen) {
    val p = pal
    val look = step.look
    val isOpen = open.step(id, step.i)
    val error = p.red
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 2.dp)) { Icon(icon(look), if (look == "error" || step.failed) error else p.text3, 14.dp) }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            when (look) {
                "think", "message" -> Clamped(clean(step.body), if (look == "think") p.text3 else p.text2, 3, isOpen, Size.small) { open.toggleStep(id, step.i) }
                "error" -> Clamped(clean(step.body), lerp(error, p.text, .15f), 4, isOpen, Size.small) { open.toggleStep(id, step.i) }
                "command" -> {
                    val lines = if (step.output == null && !isOpen) 2 else if (isOpen) Int.MAX_VALUE else 2
                    Txt(step.body.trim(), Size.tiny, p.text2, family = Mono, maxLines = lines, lineHeight = 16.sp)
                    if (step.exit != null && step.exit != 0 && !step.title.contains("(exit ")) Txt("exit ${step.exit}", Size.tiny, error, FontWeight.Medium)
                    if (step.output != null) {
                        Toggle(if (isOpen) "Hide output" else "Show output") { open.toggleStep(id, step.i) }
                        if (isOpen) Output(Processes.lastLines(step.output, 60))
                    }
                }
                "workflow" -> {
                    // A Claude Code workflow: its phases and agents, replaced as it runs; the totals line comes last.
                    Txt(step.title, Size.small, p.text2)
                    val tree = step.output != null && step.output.trim().contains('\n')
                    // The totals close the tree too, so they show on their own only while it's hidden.
                    Processes.workflowTotals(step)?.takeIf { !(isOpen && tree) }?.let {
                        Txt(it.removePrefix(step.title + ": "), Size.tiny, if (step.failed) lerp(error, p.text, .15f) else p.text3, family = Mono, maxLines = 3, lineHeight = 16.sp)
                    }
                    if (step.output != null && tree) {
                        Toggle(if (isOpen) "Hide agents" else "Show agents") { open.toggleStep(id, step.i) }
                        if (isOpen) Output(Processes.lastLines(step.output, 80))
                    }
                }
                "ask" -> {
                    // Asking a teammate in a connected bubble: the reply is the step's output.
                    Txt(step.title, Size.small, p.text2, maxLines = if (isOpen) Int.MAX_VALUE else 2)
                    if (step.output != null) {
                        Toggle(if (isOpen) "Hide reply" else "Show reply") { open.toggleStep(id, step.i) }
                        if (isOpen) Box(Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(p.codePlate).padding(horizontal = 9.dp, vertical = 7.dp)) {
                            Txt(clean(step.output), Size.small, p.text2, maxLines = Int.MAX_VALUE, lineHeight = 17.sp)
                        }
                    }
                }
                "todo" -> {
                    // One step for the whole plan, replaced in place as the agent ticks items off.
                    val todos = remember(step.text, step.output) { Processes.todos(step.text ?: step.output) }
                    Txt(step.title.ifBlank { "Plan: " + Processes.todoLabel(todos) }, Size.small, p.text2)
                    if (todos.isEmpty()) Txt(clean(step.body), Size.small, p.text3, maxLines = if (isOpen) Int.MAX_VALUE else 4, lineHeight = 17.sp)
                    else Box(Modifier.padding(top = 3.dp)) { TodoList(todos) }
                }
                "question" -> QuestionStep(step.title, step.text, step.output)
                "task" -> {
                    Txt(step.title, Size.small, p.text2)
                    if (step.text != null) {
                        Toggle(if (isOpen) "Hide the brief" else "Show the brief") { open.toggleStep(id, step.i) }
                        if (isOpen) Txt(clean(step.text), Size.small, p.text3, maxLines = Int.MAX_VALUE, lineHeight = 17.sp)
                    }
                }
                else -> {
                    // Reads and edits name a file; a search's path is the folder it looked in.
                    val relative = if (look == "read" || look == "edit") Processes.projectPath(step.path, root) else null
                    val link = relative != null
                    Txt(step.title, Size.small, p.text2, modifier = if (link) Modifier.pressable(pressedScale = .98f) { nav.openFile(relative!!) } else Modifier)
                    if (step.output != null) {
                        Toggle(if (isOpen) "Hide results" else "Show results") { open.toggleStep(id, step.i) }
                        if (isOpen) Output(Processes.lastLines(step.output, 40))
                    }
                }
            }
        }
    }
}

/** Soft text cut to [keep] lines, with Show more / Show less when it runs longer. */
@Composable
private fun Clamped(text: String, color: Color, keep: Int, isOpen: Boolean, size: androidx.compose.ui.unit.TextUnit, onToggle: () -> Unit) {
    var overflows by remember(text) { mutableStateOf(false) }
    BasicText(
        text, style = style(size).copy(color = color, lineHeight = 17.sp),
        maxLines = if (isOpen) Int.MAX_VALUE else keep, overflow = TextOverflow.Ellipsis,
        onTextLayout = { if (!isOpen && it.hasVisualOverflow) overflows = true },
    )
    if (overflows || isOpen && text.lines().size > keep) Toggle(if (isOpen) "Show less" else "Show more", onToggle)
}

@Composable
private fun Toggle(label: String, onClick: () -> Unit) {
    Txt(label, Size.small, pal.text2, FontWeight.Medium, Modifier.padding(top = 3.dp).pressable(pressedScale = .97f, onClick = onClick).padding(vertical = 2.dp))
}

@Composable
private fun Output(text: String) {
    val p = pal
    Box(Modifier.padding(top = 4.dp).fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(p.codePlate).padding(horizontal = 9.dp, vertical = 6.dp)) {
        Txt(text, 10.5.sp, p.text3, family = Mono, maxLines = Int.MAX_VALUE, lineHeight = 15.sp)
    }
}
