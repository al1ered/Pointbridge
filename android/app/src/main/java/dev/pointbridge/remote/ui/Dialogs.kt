package dev.pointbridge.remote.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Choice
import dev.pointbridge.remote.net.ConnectionDraft
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.net.Pairing
import dev.pointbridge.remote.net.Provider
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.net.Unauthorized
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Label
import dev.pointbridge.remote.ui.common.ProviderLogo
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.settings.ThemeOption
import dev.pointbridge.remote.ui.theme.THEMES
import dev.pointbridge.remote.ui.theme.themeById
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import org.json.JSONObject

/** Draws [Nav.dialog] as a card rising from the bottom, over a dimmed screen. */
@Composable
fun DialogHost(nav: Nav) {
    val shown = remember { MutableTransitionState(false) }
    var last by remember { mutableStateOf<Dialog?>(null) }
    if (nav.dialog != null) last = nav.dialog
    shown.targetState = nav.dialog != null
    val dialog = last ?: return

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(shown, enter = fadeIn(tween(160)), exit = fadeOut(tween(180))) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable(remember { MutableInteractionSource() }, null) { nav.dialog = null })
        }
        AnimatedVisibility(shown, Modifier.align(Alignment.BottomCenter), enter = fadeIn(tween(160)), exit = fadeOut(tween(170))) {
            Box(slideFrom(y = 64.dp, enterMillis = 260, exitMillis = 200).imePadding().navigationBarsPadding().padding(12.dp)) {
                when (dialog) {
                    is Dialog.EditAgent -> AgentEditor(nav, dialog.id, null)
                    is Dialog.AddAgent -> AgentEditor(nav, null, dialog.bubble)
                    is Dialog.RenameBubble -> RenameBubble(nav, dialog.id)
                    is Dialog.Connections -> Connections(nav, dialog.id)
                    is Dialog.GroupAgents -> GroupAgents(nav, dialog.ids)
                    is Dialog.Confirm -> Card(dialog.title, dialog.text, dialog.action, nav, danger = dialog.danger, onSubmit = { dialog.onConfirm(); true }) {}
                    is Dialog.PairLink -> PairLink(nav, dialog.uri)
                    is Dialog.AskAgent -> AskAgent(nav, dialog.message)
                    is Dialog.ThemePicker -> ThemePicker(nav, dialog.phone)
                    is Dialog.CrashReport -> CrashReport(nav, dialog.report)
                    is Dialog.Attach -> AttachSheet(nav, dialog.key)
                    is Dialog.CaptureWeb -> CaptureWeb(nav, dialog.key)
                    Dialog.Projects -> ProjectPicker(nav)
                    is Dialog.SaveBuildShortcut -> SaveBuildShortcut(nav, dialog.command)
                    is Dialog.EditSession -> SessionEditor(nav, dialog.id)
                    is Dialog.Resume -> ResumePicker(nav, dialog.id)
                }
            }
        }
    }
    LaunchedEffect(shown.isIdle, shown.currentState) { if (shown.isIdle && !shown.currentState) last = null }
}

/** The desktop's modal: title, subtitle, body, then Cancel and the action under a hairline. */
@Composable
private fun Card(
    title: String, subtitle: String?, action: String, nav: Nav, danger: Boolean = false, enabled: Boolean = true,
    busy: Boolean = false, cancel: Boolean = true, cancelLabel: String = "Cancel", onCancel: (() -> Unit)? = null,
    onSubmit: () -> Boolean, body: @Composable ColumnScope.() -> Unit,
) {
    val p = pal
    val shape = RoundedCornerShape(16.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(p.c(0xff151515))
            .clickable(remember { MutableInteractionSource() }, null) {},
    ) {
        Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(20.dp)) {
            Txt(title, Size.title, p.text, FontWeight.SemiBold)
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(5.dp))
                Txt(subtitle, Size.secondary, p.text3, maxLines = 4)
            }
            Spacer(Modifier.height(18.dp))
            body()
        }
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) Spinner(18.dp)
            Spacer(Modifier.weight(1f))
            if (cancel) Button(cancelLabel, kind = ButtonKind.GHOST) { if (onCancel != null) onCancel() else nav.dialog = null }
            Button(action, kind = if (danger) ButtonKind.DANGER else ButtonKind.PRIMARY, enabled = enabled && !busy) {
                if (onSubmit()) nav.dialog = null
            }
        }
    }
}

/** Used when the PC is older and sends no provider list. */
private val FALLBACK_PROVIDERS = listOf(
    Provider("claude", "Claude Code", "claude", "Default (e.g. opus, sonnet)",
        listOf(Choice("Default", ""), Choice("Opus", "opus"), Choice("Sonnet", "sonnet"), Choice("Haiku", "haiku")), listOf(Choice("Default", ""))),
    Provider("codex", "Codex", "openai", "Default model", listOf(Choice("Default", "")), listOf(Choice("Default", ""))),
)

/** Why extra arguments can't be split like a shell would, or null when they can. */
private fun argsProblem(args: String): String? {
    var quote = 0.toChar()
    var i = 0
    while (i < args.length) {
        val c = args[i]
        when {
            c == '\\' && quote != '\'' -> { if (i + 1 >= args.length) return "Ends with a backslash"; i++ }
            quote != 0.toChar() -> if (c == quote) quote = 0.toChar()
            c == '"' || c == '\'' -> quote = c
        }
        i++
    }
    return if (quote != 0.toChar()) "Unclosed $quote quote" else null
}

/** Selectable chips that wrap onto more lines, like the desktop editor's presets. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chips(choices: List<Choice>, selected: String, leading: (@Composable (Choice, Boolean) -> Unit)? = null, onSelect: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        choices.forEach { choice ->
            val on = selected == choice.value
            val shape = RoundedCornerShape(9.dp)
            Row(
                Modifier.height(36.dp).clip(shape).background(if (on) pal.c(0xff383838) else pal.c(0xff1f1f1f)).pressable { onSelect(choice.value) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (leading != null) { leading(choice, on); Spacer(Modifier.width(7.dp)) }
                Txt(choice.label, Size.small, if (on) pal.text else pal.text3, FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun AgentEditor(nav: Nav, id: String?, bubble: String?) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val team = snapshot?.team
    val providers = snapshot?.providers?.takeIf { it.isNotEmpty() } ?: FALLBACK_PROVIDERS
    val agent = team?.agent(id)
    var name by remember { mutableStateOf(agent?.name ?: "New agent") }
    var providerId by remember { mutableStateOf(agent?.provider ?: providers.first().id) }
    var model by remember { mutableStateOf(agent?.model ?: "") }
    var effort by remember { mutableStateOf(agent?.effort ?: "") }
    var role by remember { mutableStateOf(agent?.role ?: "") }
    var args by remember { mutableStateOf(agent?.args ?: "") }
    var routes by remember { mutableStateOf(agent?.routes ?: false) }
    // New Claude agents follow the PC's default; an existing one keeps what it was saved with.
    var native by remember { mutableStateOf(agent?.native ?: (snapshot?.settings?.nativeDefault == true)) }
    var saving by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val jobs = snapshot?.run?.jobs.orEmpty()
    // The PC refuses edits to an agent that is running a turn or has one waiting (REMOTE.md, Jobs).
    val occupied = id != null && snapshot?.run?.concurrent == true && (dev.pointbridge.remote.net.Jobs.working(jobs, id) || dev.pointbridge.remote.net.Jobs.queued(jobs, id))
    val routerSeat = id != null && snapshot?.run?.concurrent == true && team?.routerSeat(id) == true
    // Older desktops have no native mode at all; they say so by leaving nativeDefault out of settings.
    val nativeCapable = snapshot?.settings?.nativeDefault != null
    val provider = providers.firstOrNull { it.id == providerId } ?: providers.first()
    val problem = argsProblem(args)
    val manager = team?.agent(agent?.parent)
    val subtitle = when {
        id == null -> team?.bubble(bubble)?.let { "Joins “${it.name}”." } ?: "Starts a new bubble under the main one."
        manager == null -> "Head of management. Receives every request first."
        else -> "Reports to ${manager.name}."
    }
    Card(if (id == null) "Add agent" else "Agent settings", subtitle, if (id == null) "Add" else "Save", nav, enabled = name.isNotBlank() && problem == null && !occupied, busy = saving, onSubmit = {
        val body = JSONObject().put("name", name.trim()).put("provider", provider.id).put("model", model.trim())
            .put("role", role.trim()).put("effort", effort).put("args", args.trim())
        if (routerSeat) body.put("routes", routes)
        if (nativeCapable && provider.id == "claude") body.put("native", native)
        saving = true
        // Close only once the PC took it: a refusal (the agent started working meanwhile) keeps the edits here to try again.
        val done = { result: dev.pointbridge.remote.net.CommandResult ->
            saving = false
            if (result.ok && (nav.dialog is Dialog.EditAgent || nav.dialog is Dialog.AddAgent)) nav.dialog = null
        }
        if (id == null) {
            if (bubble != null) body.put("bubble", bubble)
            nav.run("/v1/agent/add", body, then = done)
        } else {
            nav.run("/v1/agent/update", body.put("id", id), then = done)
        }
        false
    }) {
        if (occupied) {
            val working = dev.pointbridge.remote.net.Jobs.working(jobs, id!!)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(pal.c(0xff1f1f1f)).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner(13.dp, pal.amber)
                Spacer(Modifier.width(10.dp))
                Txt((agent?.name ?: "This agent") + (if (working) " is working" else " has work waiting") + ". You can save once it's free, or interrupt its turn first.",
                    Size.small, pal.text2, maxLines = 3, modifier = Modifier.weight(1f))
                if (working) {
                    Spacer(Modifier.width(8.dp))
                    // Interrupt, not kill: the agent keeps its session and its next turn carries on.
                    Button("Interrupt", height = 32.dp) { nav.stop(dev.pointbridge.remote.net.StopTarget.Agent(id), snapshot?.caps.orEmpty()) }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        Label("Name")
        Field(name, { name = it }, Modifier.focusRequester(focus), placeholder = "Agent name")
        Spacer(Modifier.height(16.dp))
        Label("Provider")
        Chips(providers.map { Choice(it.label, it.id) }, provider.id, leading = { choice, on ->
            ProviderLogo(providers.first { it.id == choice.value }.icon, 16.dp, Modifier.alpha(.55f + .45f * (if (on) 1f else 0f)))
        }) { next ->
            val nextProvider = providers.first { it.id == next }
            // A preset from the old CLI and an effort the new one lacks don't carry over.
            if (model.isNotBlank() && provider.models.any { it.value == model.trim() } && nextProvider.models.none { it.value == model.trim() }) model = ""
            if (nextProvider.efforts.none { it.value == effort }) effort = ""
            providerId = next
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Model", Modifier.weight(1f))
            Txt("Blank uses the CLI default", Size.tiny, pal.text4, modifier = Modifier.padding(bottom = 8.dp))
        }
        Field(model, { model = it }, placeholder = provider.modelHint)
        if (provider.models.size > 1) {
            Spacer(Modifier.height(10.dp))
            Chips(provider.models, model.trim()) { model = it }
        }
        if (provider.efforts.size > 1) {
            Spacer(Modifier.height(16.dp))
            Label("Effort")
            Chips(provider.efforts, effort) { effort = it }
        }
        // The PC's note on the saved settings (REMOTE.md, agents[].warning); hidden while those fields are being changed,
        // since it describes what is saved and nothing works it out here.
        val warning = agent?.warning?.takeIf {
            provider.id == agent.provider && model.trim() == agent.model && effort == agent.effort && args.trim() == agent.args.trim()
        }
        if (warning != null) {
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Top) {
                dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_triangle_alert, pal.amber, 14.dp, Modifier.padding(top = 1.dp))
                Spacer(Modifier.width(7.dp))
                Txt(warning, Size.tiny, dev.pointbridge.remote.ui.common.lerp(pal.amber, pal.text2, .25f), maxLines = 4, lineHeight = 15.sp)
            }
        }
        Spacer(Modifier.height(16.dp))
        Label("Role")
        Field(role, { role = it }, singleLine = false, minHeight = 104.dp, placeholder = "What this agent is responsible for")
        if (nativeCapable && provider.id == "claude") {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Claude Code", Modifier.weight(1f))
                Txt("Its own session, memory and commands", Size.tiny, pal.text4, modifier = Modifier.padding(bottom = 8.dp))
            }
            EditorSwitch(
                "Native Claude Code", native,
                if (native) "unwrapped: its memory, skills, MCP and / commands, and it asks before it acts"
                else "wrapped: Pointbridge sends the role and rules with every turn",
            ) { native = it }
            if (native && role.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.Top) {
                    dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_info, pal.text4, 13.dp, Modifier.padding(top = 1.dp))
                    Spacer(Modifier.width(7.dp))
                    Txt("The role above is kept, but a native chat doesn't send it. Its CLAUDE.md does that job.", Size.tiny, pal.text4, maxLines = 3, lineHeight = 15.sp)
                }
            }
        }
        if (routerSeat) {
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Label("Routing", Modifier.weight(1f))
                Txt("A quick turn picks who takes each request", Size.tiny, pal.text4, modifier = Modifier.padding(bottom = 8.dp))
            }
            EditorSwitch("Routes requests", routes, if (routes) "small jobs to an agent, big ones to a team" else "plans every request itself") { routes = it }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Extra arguments", Size.small, if (problem != null) pal.amber else pal.text2, FontWeight.Medium, Modifier.weight(1f).padding(bottom = 8.dp))
            Txt(problem ?: "Added to the ${provider.label} command", Size.tiny, if (problem != null) pal.amber else pal.text4, modifier = Modifier.padding(bottom = 8.dp))
        }
        Field(args, { args = it }, placeholder = if (provider.id == "claude") "--dangerously-skip-permissions" else "--flag value", mono = true)
    }
    LaunchedEffect(Unit) { if (id == null) runCatching { focus.requestFocus() } }
}

/** A switch row in the agent editor: the title, what it means right now, and the knob. */
@Composable
private fun EditorSwitch(title: String, on: Boolean, subtitle: String, onChange: (Boolean) -> Unit) {
    val p = pal
    val knob by androidx.compose.animation.core.animateFloatAsState(if (on) 1f else 0f, spring(dampingRatio = .8f, stiffness = 600f), label = "switch")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.c(0xff1f1f1f)).pressable(pressedScale = .98f) { onChange(!on) }
            .padding(horizontal = 12.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Txt(title, Size.body, p.text)
            Spacer(Modifier.height(2.dp))
            Txt(subtitle, Size.small, p.text3, maxLines = 3, lineHeight = 16.sp)
        }
        Spacer(Modifier.width(10.dp))
        val track = androidx.compose.ui.graphics.lerp(p.c(0xff333333), p.c(0xffe6e6e6), knob)
        Box(Modifier.size(width = 38.dp, height = 22.dp).clip(RoundedCornerShape(11.dp)).background(track)) {
            Box(
                Modifier.graphicsLayer { translationX = (3.dp + 16.dp * knob).toPx(); translationY = 3.dp.toPx() }
                    .size(16.dp).clip(RoundedCornerShape(8.dp))
                    .background(androidx.compose.ui.graphics.lerp(p.c(0xffa1a1a1), p.c(0xff0a0a0a), knob)),
            )
        }
    }
}

@Composable
private fun RenameBubble(nav: Nav, id: String) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val bubble = snapshot?.team?.bubble(id)
    var name by remember { mutableStateOf(bubble?.name ?: "") }
    val focus = remember { FocusRequester() }
    Card("Rename bubble", "The name agents and chats use for this team.", "Rename", nav, enabled = name.isNotBlank(), onSubmit = {
        nav.run("/v1/bubble/rename", JSONObject().put("id", id).put("name", name.trim()))
        true
    }) {
        Field(name, { name = it }, Modifier.focusRequester(focus), placeholder = "Name")
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

@Composable
private fun GroupAgents(nav: Nav, ids: List<String>) {
    var name by remember { mutableStateOf("New team") }
    val focus = remember { FocusRequester() }
    Card("New bubble", "Group ${ids.size} " + (if (ids.size == 1) "agent" else "agents") + " into a named team.", "Create", nav, enabled = name.isNotBlank(), onSubmit = {
        nav.run("/v1/bubble/group", JSONObject().put("ids", org.json.JSONArray(ids)).put("name", name.trim()))
        true
    }) {
        Field(name, { name = it }, Modifier.focusRequester(focus), placeholder = "Name")
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}

/**
 * The Connections dialog (the desktop's Overlays.connections): tick the bubbles connected to [id] and pick how each
 * connects. Hierarchy hands jobs down, communication lets both sides' agents ask each other for help, Both does both.
 */
@Composable
private fun Connections(nav: Nav, id: String) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val team = snapshot?.team ?: return
    val bubble = team.bubble(id) ?: return
    var draft by remember { mutableStateOf(ConnectionDraft.of(team, id)) }
    // A disabled choice was tapped: its reason shows in that row's detail line for a moment.
    var flash by remember { mutableStateOf<Pair<String, String>?>(null) }
    LaunchedEffect(flash) { if (flash != null) { kotlinx.coroutines.delay(3000); flash = null } }
    val others = team.bubbles.filter { it.id != id }
    Card("Connections", "Tick a bubble to connect it to “${bubble.name}”, then choose how. Hierarchy hands jobs down; communication lets both sides' agents ask each other for help.", "Save", nav, onSubmit = {
        if (draft.changed(team)) nav.run("/v1/bubble/connections", draft.body(team))
        true
    }) {
        if (others.isEmpty()) Txt("Create another bubble first.", Size.secondary, pal.text3)
        others.forEach { b ->
            ConnectionRow(team, draft, b, flash?.takeIf { it.first == b.id }?.second, onChange = { draft = it }, onRefused = { flash = b.id to it })
        }
    }
}

@Composable
private fun ConnectionRow(team: Team, draft: ConnectionDraft, b: dev.pointbridge.remote.net.Bubble, flash: String?, onChange: (ConnectionDraft) -> Unit, onRefused: (String) -> Unit) {
    val p = pal
    val row = draft.rows[b.id]?.takeIf { it.on }
    val on = row != null
    val shape = RoundedCornerShape(10.dp)
    Column(Modifier.fillMaxWidth().padding(bottom = 6.dp).heightIn(min = 52.dp).clip(shape).background(if (on) p.c(0xff303030) else p.c(0xff1b1b1b))) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).pressable(pressedScale = .98f) { onChange(draft.tick(team, b.id)) }.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val boxShape = RoundedCornerShape(5.dp)
            Box(Modifier.size(20.dp).clip(boxShape).background(if (on) p.c(0xffe6e6e6) else p.c(0xff3a3a3a)), contentAlignment = Alignment.Center) {
                if (on) dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_check, p.c(0xff0a0a0a), 14.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Txt(b.name, Size.body, if (on) p.text else p.text2)
                val detail = if (flash != null) ConnectionDraft.Detail(flash, true) else draft.detail(team, b.id)
                if (detail != null) {
                    Spacer(Modifier.height(1.dp))
                    Txt(detail.text, Size.tiny, if (detail.warn) dev.pointbridge.remote.ui.common.lerp(p.amber, p.text3, .45f) else p.text3, maxLines = 2)
                }
            }
            if (!on) Txt("${b.members.size} " + if (b.members.size == 1) "agent" else "agents", Size.small, p.text3)
        }
        if (row != null) {
            Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(Team.LinkMode.HIERARCHY to "Hierarchy", Team.LinkMode.BOTH to "Both", Team.LinkMode.TALK to "Talk").forEach { (mode, label) ->
                    val selected = row.mode == mode
                    val reason = draft.reason(team, b.id, mode)
                    Box(
                        Modifier.weight(1f).height(30.dp).clip(RoundedCornerShape(8.dp)).background(if (selected) p.c(0xffe6e6e6) else p.c(0xff2a2a2a))
                            .alpha(if (reason != null) .45f else 1f)
                            .pressable(pressedScale = .97f) { if (reason != null) onRefused(reason) else if (!selected) onChange(draft.choose(team, b.id, mode)) },
                        contentAlignment = Alignment.Center,
                    ) { Txt(label, 12.sp, if (selected) p.c(0xff0a0a0a) else p.text2, FontWeight.Medium) }
                }
                if (row.mode.controls) {
                    val reason = draft.swapReason(team, b.id)
                    Box(
                        Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(p.c(0xff2a2a2a)).alpha(if (reason != null) .45f else 1f)
                            .pressable(pressedScale = .95f) { if (reason != null) onRefused(reason) else onChange(draft.swap(team, b.id)) },
                        contentAlignment = Alignment.Center,
                    ) { dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_arrow_up_down, p.text2, 15.dp) }
                } else {
                    // The swap button's room is kept on a Communication row too, so the three mode pills never resize or
                    // slide out from under the finger that just changed the mode.
                    Spacer(Modifier.size(30.dp))
                }
            }
        }
    }
}

@Composable
private fun PairLink(nav: Nav, uri: String) {
    val pairing = remember(uri) { Pairing.parse(uri) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    if (pairing == null) {
        Card("Not a pairing code", "That link isn't a Pointbridge pairing code.", "OK", nav, cancel = false, onSubmit = { true }) {}
        return
    }
    Card("Pair with ${pairing.name}?", "This phone will be able to run agents and change the team on that PC.", "Pair", nav, busy = busy, onSubmit = {
        busy = true
        error = null
        nav.launch {
            try {
                nav.remote.hello(pairing)
                nav.remote.pair(pairing)
                nav.app.syncService()
                nav.dialog = null
                nav.toast("Paired with ${pairing.name}", ToastKind.OK)
            } catch (e: Unauthorized) {
                error = "The PC rejected this code. Reset pairing on the PC and scan again."
            } catch (e: Exception) {
                error = Remote.describe(e)
            } finally {
                busy = false
            }
        }
        false
    }) {
        Txt(pairing.hosts.joinToString("  ") + "  port " + pairing.port, Size.small, pal.text3, family = dev.pointbridge.remote.ui.theme.Mono)
        error?.let {
            Spacer(Modifier.height(10.dp))
            Txt(it, Size.secondary, pal.amber, maxLines = 4)
        }
    }
}

@Composable
private fun AskAgent(nav: Nav, message: String) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val snap = snapshot ?: return
    var chosen by remember { mutableStateOf(snap.team.root?.let { "bubble:" + it.id } ?: snap.chats.firstOrNull()?.key) }
    Card("Ask an agent", "The code goes into the chat's message box so you can add your question.", "Write message", nav, enabled = chosen != null, onSubmit = {
        chosen?.let { nav.prefill(it, message) }
        true
    }) {
        snap.chats.forEach { chat ->
            val on = chosen == chat.key
            val shape = RoundedCornerShape(10.dp)
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp).height(52.dp).clip(shape)
                    .background(if (on) pal.c(0xff303030) else pal.c(0xff1b1b1b))
                    .pressable(pressedScale = .98f) { chosen = chat.key }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                dev.pointbridge.remote.ui.common.AvatarFor(chat.key, snap.team, 34.dp)
                Spacer(Modifier.width(12.dp))
                Txt(chat.title, Size.body, if (on) pal.text else pal.text2, modifier = Modifier.weight(1f))
                if (chat.group) Txt("group", Size.small, pal.text3)
            }
        }
    }
}

@Composable
private fun ThemePicker(nav: Nav, phone: Boolean) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val override by nav.app.prefs.theme.collectAsState()
    val pcTheme = snapshot?.settings?.theme
    val selected = if (phone) override else pcTheme
    val pc = nav.remote.pairing.collectAsState().value?.name ?: "the PC"
    Card(
        if (phone) "Theme on this phone" else "Theme on $pc",
        if (phone) "Follows the PC unless you pick one here." else "Changes Pointbridge's theme on the PC.",
        "Done", nav, cancel = false, onSubmit = { true },
    ) {
        if (phone) ThemeOption("Same as PC", themeById(pcTheme), selected == null) { nav.app.prefs.setTheme(null); nav.dialog = null }
        THEMES.forEach { t ->
            ThemeOption(t.name + if (t.light) "  light" else "", t, selected == t.id) {
                if (phone) nav.app.prefs.setTheme(t.id) else nav.run("/v1/settings", JSONObject().put("theme", t.id), quiet = true)
                nav.dialog = null
            }
        }
    }
}

@Composable
private fun CrashReport(nav: Nav, report: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    Card(
        "Pointbridge crashed last time",
        "Copy the details and send them over so it can be fixed.",
        "Copy details", nav, cancelLabel = "Close", onSubmit = {
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Pointbridge crash", report))
            nav.toast("Copied the crash details", ToastKind.OK)
            true
        },
    ) {
        val shape = RoundedCornerShape(10.dp)
        Box(Modifier.fillMaxWidth().heightIn(max = 300.dp).clip(shape).background(pal.codePlate)
            .horizontalScroll(rememberScrollState()).padding(12.dp)) {
            Txt(report.lines().take(40).joinToString("\n"), Size.tiny, pal.text2, family = dev.pointbridge.remote.ui.theme.Mono, maxLines = 40)
        }
    }
}

// ── Attachments ───────────────────────────────────────────────────────────

/** The composer's paperclip: files from the phone, or a screenshot taken on the PC. */
@Composable
private fun AttachSheet(nav: Nav, key: String) {
    val p = pal
    val shape = RoundedCornerShape(16.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.c(0xff151515)).clickable(remember { MutableInteractionSource() }, null) {}.padding(vertical = 8.dp)) {
        Txt("Attach", Size.title, p.text, FontWeight.SemiBold, Modifier.padding(start = 20.dp, top = 10.dp, bottom = 8.dp))
        AttachRow(R.drawable.ic_image, "Photos and videos", "From this phone") {
            nav.dialog = null
            nav.pickFor = key
            nav.pickers?.media?.invoke()
        }
        AttachRow(R.drawable.ic_file, "Files", "Any file on this phone") {
            nav.dialog = null
            nav.pickFor = key
            nav.pickers?.files?.invoke()
        }
        AttachRow(R.drawable.ic_monitor, "Screenshot of the PC", "What's on the PC's screen right now") {
            nav.dialog = null
            nav.toast("Taking a screenshot on the PC…")
            nav.run("/v1/capture/screen", quiet = true) { result ->
                result.data?.takeIf { result.ok }?.let { nav.attachReady(key, dev.pointbridge.remote.net.Parse.attachment(it)) }
            }
        }
        AttachRow(R.drawable.ic_globe, "Web page", "Opened in Chrome on the PC, ready to mark up") { nav.dialog = Dialog.CaptureWeb(key) }
    }
}

@Composable
private fun AttachRow(icon: Int, title: String, hint: String, onClick: () -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().height(62.dp).rowPress(onClick = onClick).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(10.dp)).background(p.c(0xff222222)), contentAlignment = Alignment.Center) {
            dev.pointbridge.remote.ui.common.Icon(icon, p.text2, 19.dp)
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Txt(title, Size.body, p.text, FontWeight.Medium)
            Txt(hint, Size.small, p.text3)
        }
    }
}

private val CAPTURE_SIZES = listOf(390 to 844, 820 to 1180, 1440 to 900)

@Composable
private fun CaptureWeb(nav: Nav, key: String) {
    var url by remember { mutableStateOf(nav.lastCaptureUrl) }
    var size by remember { mutableStateOf(nav.lastCaptureSize) }
    var whole by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    Card("Capture a web page", "Chrome on the PC opens it and the screenshot goes into your message, ready to mark up.", "Capture", nav,
        enabled = url.isNotBlank() && !busy, busy = busy, onSubmit = {
            // The PC picks https, or http for localhost and IP addresses, when there's no scheme.
            val address = url.trim()
            nav.lastCaptureUrl = url.trim()
            nav.lastCaptureSize = size
            busy = true
            val (w, h) = CAPTURE_SIZES[size]
            nav.run("/v1/capture", JSONObject().put("url", address).put("width", w).put("height", h).put("full", whole), quiet = true) { result ->
                busy = false
                val data = result.data
                if (result.ok && data != null) {
                    val attachment = dev.pointbridge.remote.net.Parse.attachment(data)
                    nav.attachReady(key, attachment)
                    nav.dialog = null
                    nav.markup = Markup(key, attachment, nav.pending[key]?.lastOrNull()?.local)
                }
            }
            false
        }) {
        Label("Address")
        Field(url, { url = it }, Modifier.focusRequester(focus), placeholder = "localhost:5173",
            keyboard = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri))
        Spacer(Modifier.height(16.dp))
        Label("Window")
        Segmented(listOf("Phone", "Tablet", "Desktop"), size) { size = it }
        Spacer(Modifier.height(10.dp))
        Segmented(listOf("First screen", "Whole page"), if (whole) 1 else 0) { whole = it == 1 }
    }
    LaunchedEffect(Unit) { if (url.isEmpty()) runCatching { focus.requestFocus() } }
}

// ── Projects ──────────────────────────────────────────────────────────────

/** The PC's project index. Opening one swaps the whole workspace: team, chats, files and builds. */
// ── Claude mode ───────────────────────────────────────────────────────────

/**
 * A Claude Code session (REMOTE.md, Claude mode): its name, the folder it runs in, and the model, effort and extra
 * arguments handed to the CLI. Blank means the CLI's own choice, and nothing here fills that in for the user.
 */
@Composable
private fun SessionEditor(nav: Nav, id: String?) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val snap = snapshot ?: return
    val session = snap.session(id)
    val home = remember(snap.project.path) { Regex("^/home/[^/]+").find(snap.project.path)?.value }
    var name by remember { mutableStateOf(session?.name ?: "Claude") }
    var dir by remember { mutableStateOf(session?.dir ?: "") }
    var command by remember { mutableStateOf(session?.command?.trim().orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val problem = argsProblem(command)
    // The PC refuses a change to a session that is mid-turn; its own status says so in both modes.
    val working = session?.busy == true

    if (picking) {
        FolderPicker(nav, dir.ifBlank { session?.folder ?: snap.project.path }, home, onBack = { picking = false }) { picked ->
            dir = picked
            nav.app.prefs.rememberFolder(picked)
            picking = false
        }
        return
    }

    val follows = dir.isBlank()
    Card(
        if (id == null) "New session" else "Session settings",
        if (id == null) "Claude Code, running in a folder you pick. Nothing is wrapped around it." else null,
        if (id == null) "Start" else "Save", nav,
        enabled = name.isNotBlank() && problem == null && !working, busy = saving,
        onSubmit = {
            saving = true
            val trimmed = JSONObject().put("name", name.trim()).put("dir", dir.trim())
            if (id == null) {
                nav.run("/v1/session/new", trimmed, quiet = true) { made ->
                    val newId = made.text ?: made.data?.optString("id")?.takeIf { it.isNotBlank() }
                    if (!made.ok || newId == null) { saving = false; return@run }
                    // The name and folder make the session; the command follows in one update. Then it opens
                    // where the project is looking — its chat, or its terminal (Settings → Sessions).
                    fun open() {
                        saving = false
                        if (nav.dialog is Dialog.EditSession) nav.dialog = null
                        if (snapshot?.settings?.sessionView != "terminal") { nav.openChat("agent:$newId"); return }
                        nav.run("/v1/session/terminal", JSONObject().put("id", newId), quiet = true) { started ->
                            val terminal = started.text ?: started.data?.optString("id")?.takeIf { it.isNotBlank() }
                            if (started.ok && terminal != null) {
                                nav.terminalId = terminal
                                nav.terminalOpen = true
                            }
                        }
                    }
                    if (command.isBlank()) open()
                    else nav.run("/v1/session/update", JSONObject().put("id", newId).put("command", command.trim()), quiet = true) { open() }
                }
            } else {
                val body = trimmed.put("id", id).put("command", command.trim())
                nav.run("/v1/session/update", body) { result ->
                    saving = false
                    if (result.ok && nav.dialog is Dialog.EditSession) nav.dialog = null
                }
            }
            false
        },
    ) {
        if (working) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(pal.c(0xff1f1f1f)).padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner(13.dp, pal.amber)
                Spacer(Modifier.width(10.dp))
                Txt("${session.name} is working. Stop it first, or wait for the turn to end.", Size.small, pal.text2, maxLines = 3, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                // Interrupt, not kill: the session keeps its conversation and the next message carries on.
                Button("Stop", height = 32.dp) { id?.let { nav.stop(dev.pointbridge.remote.net.StopTarget.Agent(it), snap.caps) } }
            }
            Spacer(Modifier.height(16.dp))
        }
        Label("Name")
        Field(name, { name = it }, Modifier.focusRequester(focus), placeholder = "Claude")
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label("Folder", Modifier.weight(1f))
            if (!follows) Txt("Follow the project", Size.tiny, pal.text3, modifier = Modifier.rowPress { dir = "" }.padding(bottom = 8.dp))
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).clip(RoundedCornerShape(10.dp)).background(pal.c(0xff0b0b0b))
                .pressable(pressedScale = .99f) { picking = true }.padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_folder, pal.text3, 16.dp)
            Spacer(Modifier.width(10.dp))
            Txt(
                dev.pointbridge.remote.net.Sessions.trail(if (follows) session?.folder ?: snap.project.path else dir, home),
                Size.body, if (follows) pal.text3 else pal.text, modifier = Modifier.weight(1f), family = dev.pointbridge.remote.ui.theme.Mono,
            )
            Spacer(Modifier.width(8.dp))
            dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_chevron_right, pal.text3, 16.dp)
        }
        if (follows) {
            Spacer(Modifier.height(6.dp))
            Txt("Follows the project, so it moves when the project does.", Size.tiny, pal.text4, maxLines = 2)
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt("Command", Size.small, if (problem != null) pal.amber else pal.text2, FontWeight.Medium, Modifier.weight(1f).padding(bottom = 8.dp))
            Txt(problem ?: "Run as written, in that folder", Size.tiny, if (problem != null) pal.amber else pal.text4, modifier = Modifier.padding(bottom = 8.dp))
        }
        Field(command, { command = it }, placeholder = dev.pointbridge.remote.net.Sessions.DEFAULT_COMMAND, mono = true)
        Spacer(Modifier.height(6.dp))
        Txt("Pointbridge starts this in a terminal and shows it. It adds no prompt, no skills, no model and no effort of its own.",
            Size.tiny, pal.text4, maxLines = 3)
        if (id != null) {
            Spacer(Modifier.height(18.dp))
            Txt(
                "Run it again", Size.secondary, pal.text2, FontWeight.Medium,
                Modifier.rowPress {
                    nav.run("/v1/session/restart", JSONObject().put("id", id)) { result ->
                        val terminal = result.text ?: result.data?.optString("id")?.takeIf { it.isNotBlank() }
                        if (result.ok) {
                            if (nav.dialog is Dialog.EditSession) nav.dialog = null
                            if (terminal != null) {
                                nav.terminalId = terminal
                                nav.terminalOpen = true
                            }
                        }
                    }
                }.padding(vertical = 6.dp),
            )
        }
        if (id != null) {
            Spacer(Modifier.height(18.dp))
            Hairline(color = pal.hairline)
            Spacer(Modifier.height(14.dp))
            Txt(
                "Close this session", Size.secondary, if (working) pal.text4 else pal.dangerText, FontWeight.Medium,
                Modifier.rowPress {
                    if (!working) nav.dialog = Dialog.Confirm(
                        "Close ${session?.name ?: "this session"}?",
                        "It moves to Closed and can be reopened. Its terminal keeps running, and the folder stays as it is.",
                        "Close session", danger = true,
                    ) { nav.run("/v1/session/close", JSONObject().put("id", id)) }
                }.padding(vertical = 6.dp),
            )
        }
    }
    LaunchedEffect(Unit) { if (id == null) runCatching { focus.requestFocus() } }
}

/**
 * The conversations Claude Code already has for a session's folder — started here, or in any terminal.
 * Picking one runs the session's command again with `--resume <id>`, which is what you would type;
 * Pointbridge only reads the CLI's own store to find them and never writes to it.
 */
@Composable
private fun ResumePicker(nav: Nav, id: String) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val session = snapshot?.session(id)
    var rows by remember { mutableStateOf<List<dev.pointbridge.remote.net.Conversation>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(id) {
        try { rows = nav.remote.conversations(id) } catch (e: Exception) { error = Remote.describe(e) }
    }
    fun start(cli: String?) {
        busy = true
        val body = JSONObject().put("id", id)
        if (cli != null) body.put("cli", cli)
        // The PC does whichever the view needs — a chat carries the conversation on where it is, a
        // terminal is started again on it. Only the second one has a terminal to open afterwards.
        nav.run("/v1/session/restart", body) { result ->
            busy = false
            if (!result.ok) return@run
            nav.dialog = null
            val terminal = result.text ?: result.data?.optString("id")?.takeIf { it.isNotBlank() }
            if (terminal != null) {
                nav.terminalId = terminal
                nav.terminalOpen = true
            } else {
                nav.openChat("agent:$id")
            }
        }
    }
    Card(
        "Continue a conversation", session?.name?.let { "$it · ${dev.pointbridge.remote.net.Sessions.short(session.folder)}" },
        "New conversation", nav, busy = busy, onSubmit = { start(null); false },
    ) {
        when {
            error != null -> Txt(error!!, Size.secondary, p.amber, maxLines = 3)
            rows == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(14.dp, p.text3)
                Spacer(Modifier.width(10.dp))
                Txt("Reading Claude Code's own conversations…", Size.secondary, p.text3)
            }
            rows!!.isEmpty() -> Txt("Claude Code has no conversations for this folder yet — “New conversation” starts one.",
                Size.secondary, p.text3, maxLines = 3)
            else -> Column(Modifier.fillMaxWidth()) {
                for (c in rows!!) {
                    Column(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                            .rowPress { if (!busy) start(c.id) }.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt(c.first.ifBlank { "(no message yet)" }, Size.body, p.text, maxLines = 2, modifier = Modifier.weight(1f))
                            if (c.current) {
                                Spacer(Modifier.width(8.dp))
                                dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_check, p.text2, 15.dp)
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        Txt("${c.messages}${if (c.more) "+" else ""} messages · ${dev.pointbridge.remote.net.Sessions.ago(c.whenMillis)}", Size.small, p.text4)
                    }
                }
            }
        }
    }
}

/** How many folders the picker lists before it asks for a narrower search; a folder can hold thousands. */
private const val FOLDER_ROWS = 40

/**
 * Walking the PC's folders (REMOTE.md, `GET /v1/folders`), inside the session editor so the edits behind it survive:
 * the trail across the top, recents, type-ahead, and a path typed in full.
 */
@Composable
private fun FolderPicker(nav: Nav, start: String, home: String?, onBack: () -> Unit, onPick: (String) -> Unit) {
    val p = pal
    val recents by nav.app.prefs.folderRecents.collectAsState()
    var path by remember { mutableStateOf(dev.pointbridge.remote.net.Sessions.normalize(start) ?: home.orEmpty()) }
    var typed by remember { mutableStateOf("") }
    var listing by remember { mutableStateOf<dev.pointbridge.remote.net.FolderList?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(path) {
        loading = true
        error = null
        try {
            listing = nav.remote.folders(path)
            listing?.path?.let { if (it.isNotBlank()) path = it }
        } catch (e: Exception) {
            error = Remote.describe(e)
        }
        loading = false
    }
    fun go(next: String) {
        typed = ""
        path = next
    }
    val entries = listing?.entries.orEmpty()
    val shown = remember(entries, typed) { dev.pointbridge.remote.net.Sessions.filter(entries, typed) }
    val crumbs = remember(path, home, listing?.home) { dev.pointbridge.remote.net.Sessions.crumbs(path, listing?.home ?: home) }
    val jump = dev.pointbridge.remote.net.Sessions.resolve(typed, path, listing?.home ?: home)?.takeIf { typed.trim().let { t -> t.startsWith("/") || t.startsWith("~") } }

    Card("Folder", dev.pointbridge.remote.net.Sessions.short(path, listing?.home ?: home), "Use this folder", nav,
        enabled = !loading && error == null, cancelLabel = "Back", onCancel = onBack, onSubmit = { onPick(path); false }) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
            crumbs.forEachIndexed { i, crumb ->
                if (i > 0) dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_chevron_right, p.text4, 13.dp)
                val last = i == crumbs.lastIndex
                Txt(crumb.name, Size.small, if (last) p.text else p.text3, FontWeight.Medium,
                    Modifier.rowPress { if (!last) go(crumb.path) }.padding(horizontal = 6.dp, vertical = 6.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Field(typed, { typed = it }, placeholder = "Type to narrow, or a path", mono = true)
        if (typed.isBlank() && recents.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Chips(recents.map { Choice(dev.pointbridge.remote.net.Sessions.leaf(it), it) }, path) { go(it) }
        }
        Spacer(Modifier.height(12.dp))
        when {
            loading -> Row(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalArrangement = Arrangement.Center) { Spinner(18.dp) }
            error != null -> Txt(error!!, Size.secondary, p.amber, maxLines = 3)
            else -> Column(Modifier.fillMaxWidth()) {
                if (jump != null && jump != path) FolderRow(jump, dev.pointbridge.remote.net.Sessions.short(jump, listing?.home ?: home), R.drawable.ic_arrow_right) { go(jump) }
                listing?.parent?.let { FolderRow(it, dev.pointbridge.remote.net.Sessions.leaf(it), R.drawable.ic_arrow_up) { go(it) } }
                shown.take(FOLDER_ROWS).forEach { folder -> FolderRow(folder.path, folder.name, R.drawable.ic_folder) { go(folder.path) } }
                if (shown.size > FOLDER_ROWS) {
                    Spacer(Modifier.height(6.dp))
                    Txt("${shown.size - FOLDER_ROWS} more folders   type to narrow", Size.tiny, p.text4)
                }
                val nothing = if (entries.isEmpty()) "Nothing inside this folder" else if (shown.isEmpty()) "No folder matches" else null
                if (nothing != null) Txt(nothing, Size.secondary, p.text3, modifier = Modifier.padding(vertical = 10.dp))
            }
        }
    }
}

@Composable
private fun FolderRow(key: String, label: String, icon: Int, onClick: () -> Unit) {
    androidx.compose.runtime.key(key) {
        Row(Modifier.fillMaxWidth().height(44.dp).rowPress(onClick = onClick).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            dev.pointbridge.remote.ui.common.Icon(icon, pal.text3, 16.dp)
            Spacer(Modifier.width(12.dp))
            Txt(label, Size.body, pal.text2, family = dev.pointbridge.remote.ui.theme.Mono)
        }
    }
}

@Composable
private fun ProjectPicker(nav: Nav) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val snap = snapshot ?: return
    var other by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    fun open(path: String, name: String) {
        busy = true
        nav.run("/v1/project/open", JSONObject().put("path", path), quiet = true) { result ->
            busy = false
            if (result.ok) {
                nav.dialog = null
                nav.toast("Opened $name", ToastKind.OK)
            }
        }
    }
    Card("Projects", "Each project has its own team, chats and builds. Switching changes them on the PC too.", "Open", nav,
        enabled = other.isNotBlank() && !busy, busy = busy, cancelLabel = "Close", onSubmit = {
            // "~" means the PC's home folder, which the open project's path tells.
            val home = Regex("^/home/[^/]+").find(snap.project.path)?.value
            val path = other.trim().let { if (home != null && (it == "~" || it.startsWith("~/"))) home + it.substring(1) else it }
            open(path, path.trimEnd('/').substringAfterLast('/'))
            false
        }) {
        snap.projects.forEach { project ->
            Row(
                Modifier.fillMaxWidth().padding(bottom = 6.dp).height(58.dp).clip(RoundedCornerShape(10.dp))
                    .background(if (project.current) pal.c(0xff303030) else pal.c(0xff1b1b1b))
                    .pressable(enabled = !project.current && !busy, pressedScale = .98f) { open(project.path, project.name) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(26.dp)) { if (project.current) dev.pointbridge.remote.ui.common.Icon(R.drawable.ic_check, p.text, 16.dp) }
                Column(Modifier.weight(1f)) {
                    Txt(project.name, Size.body, if (project.current) p.text else p.text2, FontWeight.Medium)
                    Txt(project.path.replace(Regex("^/home/[^/]+"), "~"), Size.small, p.text3, family = dev.pointbridge.remote.ui.theme.Mono)
                }
                project.tool?.let { Txt(it, Size.small, p.text3) }
            }
        }
        Spacer(Modifier.height(10.dp))
        Label("Another folder on the PC")
        Field(other, { other = it }, placeholder = "~/Projects/something", mono = true)
    }
}

@Composable
private fun SaveBuildShortcut(nav: Nav, command: String) {
    val tasks = command.removePrefix("./gradlew").trim()
    var name by remember { mutableStateOf(tasks.split(' ').firstOrNull { !it.startsWith("-") }?.substringAfterLast(':')?.replaceFirstChar { it.uppercase() } ?: "Command") }
    var busy by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    Card("Save shortcut", command, "Save", nav, enabled = name.isNotBlank() && !busy, busy = busy, onSubmit = {
        busy = true
        nav.run("/v1/build/config/add", JSONObject().put("name", name.trim()).put("command", command)) { result ->
            busy = false
            if (result.ok) nav.dialog = null
        }
        false
    }) {
        Label("Name")
        Field(name, { name = it }, Modifier.focusRequester(focus), placeholder = "Run client")
    }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
}
