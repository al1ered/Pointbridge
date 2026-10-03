package dev.pointbridge.remote.ui.chats

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ChatSummary
import dev.pointbridge.remote.net.Message
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.AgentAvatar
import dev.pointbridge.remote.ui.common.AvatarFor
import dev.pointbridge.remote.ui.common.BubbleAvatar
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.providerLabel
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
fun ChatsScreen(nav: Nav) {
    AnimatedContent(
        targetState = nav.chat,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
        label = "chat",
    ) { key ->
        // The list sits to the left of a conversation, like the desktop's 12 unit slide.
        Box(slideFrom(x = if (key == null) (-28).dp else 28.dp)) {
            if (key == null) ChatList(nav) else Conversation(nav, key)
        }
    }
}

// ── List ──────────────────────────────────────────────────────────────────

private fun typingLine(chat: ChatSummary?, team: Team, group: Boolean): String? {
    if (chat == null || chat.typing.isEmpty()) return null
    val names = chat.typing.map { team.agent(it)?.name ?: "An agent" }
    val working = chat.working || chat.typing.any { team.agent(it)?.status == "Working" }
    val verb = if (working) "working" else "typing"
    if (!group) return "$verb…"
    return when (names.size) {
        1 -> "${names[0]} is $verb…"
        2 -> "${names[0]} and ${names[1]} are $verb…"
        else -> "${names.size} agents are $verb…"
    }
}

@Composable
private fun ChatList(nav: Nav) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val marks by nav.app.prefs.readMarks.collectAsState()
    val snap = snapshot ?: return
    val running by nav.remote.running.collectAsState()
    // Chats where an agent is waiting on an answer get a dot, whether or not they have unread messages.
    val asking = remember(snap.asks, running) { dev.pointbridge.remote.net.Asks.chats(snap.asks, running) }
    LaunchedEffect(snap.chats) { snap.chats.forEach { nav.app.prefs.seen(it.markKey, it.lastSeq) } }
    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Chats", Size.title, pal.text, FontWeight.Medium, Modifier.weight(1f))
            Txt(snap.project.name, Size.small, pal.text3)
            // Claude mode: a chat IS a session, so this is where one is added.
            if (snap.claudeMode) {
                Spacer(Modifier.width(6.dp))
                dev.pointbridge.remote.ui.common.IconButton(R.drawable.ic_plus, tint = pal.text, size = 40.dp, iconSize = 20.dp) {
                    nav.dialog = Dialog.EditSession(null)
                }
            }
        }
        if (snap.chats.isEmpty()) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Pill(if (snap.claudeMode) "No sessions yet" else "No chats yet")
                if (snap.claudeMode) {
                    Spacer(Modifier.height(14.dp))
                    dev.pointbridge.remote.ui.common.Button("New session", kind = dev.pointbridge.remote.ui.common.ButtonKind.PRIMARY,
                        icon = R.drawable.ic_plus) { nav.dialog = Dialog.EditSession(null) }
                }
            }
            return
        }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(snap.chats, key = { _, c -> c.key }) { i, chat ->
                if (i > 0 && chat.group) Hairline(Modifier.padding(start = 16.dp + 52.dp + 14.dp, end = 16.dp), pal.separator)
                ChatRow(nav, chat, snap.team, marks[chat.markKey], chat.key in asking)
            }
            item { Spacer(Modifier.height(12.dp)) }
        }
    }
}

@Composable
private fun ChatRow(nav: Nav, chat: ChatSummary, team: Team, mark: Long?, asking: Boolean = false) {
    val p = pal
    val agent = team.agent(chat.agent)
    Row(
        Modifier.fillMaxWidth().height(72.dp).rowPress { nav.chat = chat.key }.padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (chat.group) BubbleAvatar(team.bubble(chat.bubble), team, 52.dp) else AgentAvatar(agent, 52.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Txt(chat.title, Size.name, p.text, FontWeight.Medium, Modifier.weight(1f))
                chat.last?.let { Txt(listTime(it.at), Size.small, p.text3, modifier = Modifier.padding(start = 8.dp)) }
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val typing = typingLine(chat, team, chat.group)
                val last = chat.last
                Box(Modifier.weight(1f)) {
                    when {
                        typing != null -> Txt(typing, Size.secondary, p.text2)
                        !chat.group && agent?.busy == true -> Txt(agent.doing?.let(::oneLine)?.takeIf { it.isNotBlank() } ?: (agent.status!!.lowercase() + "…"), Size.secondary, p.text2)
                        last != null -> {
                            val prefix = when {
                                last.author == "system" -> ""
                                last.author == "user" -> "You: "
                                chat.group || last.author.startsWith("bubble:") -> last.authorName + ": "
                                else -> ""
                            }
                            BasicText(
                                buildAnnotatedString {
                                    withStyle(SpanStyle(color = p.text2)) { append(prefix) }
                                    withStyle(SpanStyle(color = p.text3)) { append(preview(last)) }
                                },
                                style = style(Size.secondary), maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                        chat.group -> {
                            val n = team.bubble(chat.bubble)?.members?.size ?: 0
                            Txt("$n " + if (n == 1) "member" else "members", Size.secondary, p.text3)
                        }
                        else -> Txt(agent?.role?.takeIf { it.isNotBlank() }?.let(::oneLine) ?: providerLabel(agent?.provider ?: ""), Size.secondary, p.text3)
                    }
                }
                if (asking) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.size(9.dp).clip(CircleShape).background(p.amber))
                }
                val unread = mark?.let { (chat.lastSeq - it).coerceAtLeast(0) } ?: 0
                if (unread > 0) {
                    Spacer(Modifier.width(8.dp))
                    Box(Modifier.height(20.dp).widthIn(min = 20.dp).clip(RoundedCornerShape(10.dp)).background(p.badge).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
                        Txt(if (unread > 99) "99+" else unread.toString(), Size.tiny, p.text, FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

// ── Conversation ──────────────────────────────────────────────────────────

private sealed interface Item {
    val key: String
    data class Date(val label: String, override val key: String) : Item
    data class Service(val message: Message, override val key: String) : Item
    data class Bubble(val message: Message, val out: Boolean, val first: Boolean, val last: Boolean, val header: String?, override val key: String) : Item
    /** An agent turn still running for this chat, under the newest message. */
    data class Live(val run: dev.pointbridge.remote.net.ProcessSummary, override val key: String) : Item
    /** A question an agent is waiting on the user for, under everything else (REMOTE.md, asks). */
    data class Question(val ask: dev.pointbridge.remote.net.Ask, override val key: String) : Item
}

private fun joins(a: Message?, b: Message?): Boolean =
    a != null && b != null && !a.service && !b.service && a.author == b.author && day(a.at) == day(b.at) &&
        kotlin.math.abs(b.at - a.at) < 5 * 60_000 && a.kind == "TEXT" && b.kind == "TEXT"

/** [self] is the chat's own agent (null for a group chat): anyone else gets their name on their messages. */
private fun items(messages: List<Message>, group: Boolean, self: String?): List<Item> {
    val out = ArrayList<Item>(messages.size + 8)
    var lastDay = Long.MIN_VALUE
    messages.forEachIndexed { i, m ->
        val d = day(m.at)
        if (d != lastDay) {
            lastDay = d
            out += Item.Date(dayLabel(m.at), "d$d")
        }
        if (m.service) {
            out += Item.Service(m, "m${m.seq}")
            return@forEachIndexed
        }
        val prev = messages.getOrNull(i - 1)
        val next = messages.getOrNull(i + 1)
        val mine = m.author == "user"
        val first = !joins(prev, m)
        val header = when (m.kind) {
            "TASK" -> "Job from " + m.authorName
            "REPORT" -> if (m.author == "system") "Report" else "Report from " + m.authorName
            else -> if (!mine && first && (group || m.author.startsWith("bubble:") || (self != null && m.author != self))) m.authorName else null
        }
        out += Item.Bubble(m, mine, first, !joins(m, next), header, "m${m.seq}")
    }
    return out
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Conversation(nav: Nav, key: String) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val history by remember(key) { nav.remote.chat(key) }.collectAsState()
    val snap = snapshot ?: return
    val team = snap.team
    val group = key.startsWith("bubble:")
    val id = key.substringAfter(':')
    val summary = snap.chats.firstOrNull { it.key == key }
    val exists = if (group) team.bubble(id) != null else team.agent(id) != null
    LaunchedEffect(exists) { if (!exists) nav.chat = null }

    DisposableEffect(key) {
        nav.app.openChat = key
        onDispose { if (nav.app.openChat == key) nav.app.openChat = null }
    }
    val newest = history.messages.lastOrNull()?.seq ?: -1
    LaunchedEffect(newest, summary?.lastSeq, summary?.epoch) { nav.app.prefs.markRead(summary?.markKey ?: key, maxOf(newest, summary?.lastSeq ?: -1)) }

    val running by nav.remote.running.collectAsState()
    // Follow-ups: what works in this chat, and the user's messages still waiting for a busy agent (REMOTE.md, Jobs).
    val jobs = snap.run.jobs
    val chatBusy = if (snap.run.concurrent) dev.pointbridge.remote.net.Jobs.inChat(jobs, running.values, key) else snap.run.busy
    val send = nav.queuedSends[key]
    var clock by remember(key) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(send) {
        clock = System.currentTimeMillis()
        if (send != null) while (System.currentTimeMillis() - send.at <= dev.pointbridge.remote.net.Jobs.SEND_GRACE_MS + 250) { kotlinx.coroutines.delay(500); clock = System.currentTimeMillis() }
    }
    val queued = remember(history.messages, jobs, running, send, clock) {
        dev.pointbridge.remote.net.Jobs.queuedMessages(history.messages, jobs, running.values, key, send, clock)
    }
    val view = snap.settings.processView ?: "collapsed"
    val showProcesses = view != "hidden"
    val expandedView by androidx.compose.runtime.rememberUpdatedState(view == "expanded")
    val open = remember(key) { ProcessOpen(mutableStateMapOf()) { expandedView } }
    val held = remember(history.messages) { history.messages.flatMapTo(HashSet()) { m -> m.processes.map { it.id } } }
    val live = if (showProcesses && history.loaded) dev.pointbridge.remote.net.Processes.live(running.values, key, held) else emptyList()
    // Questions this chat's agents are waiting on the user for; the newest sits closest to the composer.
    val questions = remember(snap.asks, running, key) { dev.pointbridge.remote.net.Asks.inChat(snap.asks, running, key) }
    val messageItems = remember(history.messages, group) { items(history.messages, group, if (group) null else id).asReversed() }
    val list = remember(messageItems, live, questions) {
        questions.asReversed().map { Item.Question(it, "ask:" + it.id) } + live.asReversed().map { Item.Live(it, "live:" + it.id) } + messageItems
    }
    val state = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val expanded = remember(key) { mutableStateMapOf<Long, Boolean>() }
    // Opening a turn's steps grows its message; keep the row that was tapped where it is instead of pushing it up.
    var anchor by remember(key) { mutableStateOf<String?>(null) }
    val heights = remember(key) { HashMap<String, Int>() }
    LaunchedEffect(anchor) { if (anchor != null) { kotlinx.coroutines.delay(1500); anchor = null } }

    LaunchedEffect(list.firstOrNull()?.key) { if (state.firstVisibleItemIndex <= 1) state.animateScrollToItem(0) }
    LaunchedEffect(state, key) {
        snapshotFlow { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0 }.collect { last ->
            if (history.hasMore && last >= list.size - 4) nav.remote.loadOlder(key)
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        Header(nav, key, group, id, team, summary)
        Hairline(color = p.hairline)
        // A native chat says what its Claude Code session loaded: its model, memory, skills, MCP servers and commands.
        val session = if (group) null else team.agent(id)?.session
        if (session != null) SessionCard(session, snap.settings.reducedMotion)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val inner = maxWidth - 24.dp
            val inMax = minOf(inner - (if (group) 40.dp else 0.dp) - 6.dp, inner * .86f)
            val outMax = minOf(inner - 6.dp, inner * .8f)
            when {
                !history.loaded && history.error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
                // A question or a running turn is content: a permission card in a chat with no messages must still show.
                history.loaded && list.isEmpty() ->
                    Empty(snap.team, key, group, id, summary?.title ?: "", nav, if (snap.claudeMode) snap.session(id) else null)
                else -> LazyColumn(Modifier.fillMaxSize(), state = state, reverseLayout = true, contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 10.dp, bottom = 12.dp)) {
                    itemsIndexed(list, key = { _, it -> it.key }) { index, item ->
                        val older = list.getOrNull(index + 1)
                        val gap = when {
                            older == null -> 0.dp
                            item is Item.Date -> 16.dp
                            item is Item.Service -> 8.dp
                            item is Item.Bubble && older is Item.Bubble -> if (item.first) 10.dp else 3.dp
                            else -> 10.dp
                        }
                        Box(Modifier.padding(top = gap).animateItem(fadeInSpec = tween(220), placementSpec = null, fadeOutSpec = null)
                            .onSizeChanged { size ->
                                val before = heights.put(item.key, size.height)
                                if (anchor == item.key && before != null && before != size.height && index > 0) {
                                    // The list is reversed: a grown row pushes its top up; scrolling toward older rows moves it back down.
                                    val delta = (size.height - before).toFloat()
                                    scope.launch { state.scrollBy(delta) }
                                }
                            }) {
                            val toggled = { anchor = item.key }
                            when (item) {
                                is Item.Date -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Pill(item.label) }
                                is Item.Service -> Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                    Box(Modifier.padding(horizontal = 16.dp)) { Pill(oneLine(item.message.text), maxLines = 6) }
                                    if (showProcesses && item.message.processes.isNotEmpty()) {
                                        Spacer(Modifier.height(4.dp))
                                        MessageProcesses(nav, key, item.message, team, open, centered = true, onToggle = toggled)
                                    }
                                }
                                is Item.Bubble -> MessageBubble(nav, key, item, group, team, if (item.out) outMax else inMax, expanded[item.message.seq] == true,
                                    if (showProcesses) open else null, toggled, queued = item.message.seq in queued) {
                                    expanded[item.message.seq] = expanded[item.message.seq] != true
                                }
                                is Item.Live -> LiveTurn(nav, key, item.run, group, team, inMax, open)
                                is Item.Question -> Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                                    QuestionCard(nav, item.ask, team.agent(item.ask.from)?.name ?: "An agent", snap.caps)
                                }
                            }
                        }
                    }
                }
            }
            val away by remember { derivedStateOf { state.firstVisibleItemIndex > 2 } }
            JumpToLatest(away, Modifier.align(Alignment.BottomEnd).padding(12.dp)) { scope.launch { state.animateScrollToItem(0) } }
        }
        // Scrolled up and away from the card: a row over the composer says a question is waiting.
        val awayFromLatest by remember { derivedStateOf { state.firstVisibleItemIndex > 0 } }
        if (questions.isNotEmpty() && awayFromLatest) {
            QuestionBanner(nav, questions, { who -> team.agent(who)?.name ?: "An agent" }) { scope.launch { state.animateScrollToItem(0) } }
            Spacer(Modifier.height(8.dp))
        }
        // Stop acts on what this chat is: the jobs working here, or — in an agent's own chat — that agent's turn alone.
        val solo = if (!group && !chatBusy && "stopModes" in snap.caps) running.values.any { it.running && it.agent == id } else false
        val stop = when {
            // A PC too old to report `jobs` never understood a per-chat stop: it only ever took the untargeted one.
            chatBusy && snap.run.concurrent -> dev.pointbridge.remote.net.StopTarget.Chat(key)
            chatBusy -> dev.pointbridge.remote.net.StopTarget.Everything
            solo -> dev.pointbridge.remote.net.StopTarget.Agent(id)
            else -> null
        }
        // "plan", not "questions": /v1/chat/send only honours {"plan":true} on a PC that says so, and none does yet.
        val canPlan = !group && team.agent(id)?.provider == "claude" && "plan" in snap.caps
        // The agent's real slash commands, when the PC read them from its CLI (a native session reports its own).
        val commands = if (group) emptyList() else team.agent(id)?.slashCommands.orEmpty()
        // Answers given here are remembered only while their question is still open on the PC.
        LaunchedEffect(snap.asks) {
            if (nav.answeredAsks.isNotEmpty()) nav.answeredAsks.keys.retainAll(snap.asks.mapTo(HashSet()) { it.id })
        }
        Composer(nav, key, group, snap.team.root?.id == id, summary?.title ?: "", chatBusy, snap.run.concurrent,
            history.messages.lastOrNull()?.seq ?: -1, stop, snap.caps, canPlan, commands)
    }
}

@Composable
private fun JumpToLatest(visible: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val p = pal
    AnimatedVisibility(visible, modifier, enter = fadeIn() + scaleIn(initialScale = .8f), exit = fadeOut() + scaleOut(targetScale = .8f)) {
        Box(Modifier.size(42.dp).clip(CircleShape).background(p.c(0xff262626))
            .pressable(onClick = onClick), contentAlignment = Alignment.Center) {
            Icon(R.drawable.ic_chevron_down, p.text2, 20.dp)
        }
    }
}

@Composable
private fun Header(nav: Nav, key: String, group: Boolean, id: String, team: Team, summary: ChatSummary?) {
    val p = pal
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { nav.chat = null }
        AvatarFor(key, team, 38.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(summary?.title ?: "", Size.name, p.text, FontWeight.Medium)
            var live = true
            val requests = summary?.team?.let { team.bubble(it) }
            val subtitle = typingLine(summary, team, group) ?: if (requests != null) {
                live = false
                "requests go to “${requests.name}”"
            } else if (group) {
                live = false
                val n = team.bubble(id)?.members?.size ?: 0
                "$n " + if (n == 1) "member" else "members"
            } else {
                val a = team.agent(id)
                if (a?.busy == true) a.status!!.lowercase() + "…" else {
                    live = false
                    if (a == null) "" else providerLabel(a.provider) + (if (a.model.isBlank()) "" else " " + a.model)
                }
            }
            Spacer(Modifier.height(1.dp))
            Txt(subtitle, Size.small, if (live) p.text2 else p.text3)
        }
        // A Claude session's own menus, as buttons: the conversations it can carry on, and the commands
        // the CLI has. Both send exactly what typing them would.
        val snapshot by nav.remote.snapshot.collectAsState()
        val session = snapshot?.takeIf { it.claudeMode }?.session(id)
        var commands by remember { mutableStateOf(false) }
        if (session != null) {
            IconButton(R.drawable.ic_history, tint = p.text3, iconSize = 18.dp) { nav.dialog = Dialog.Resume(id) }
            IconButton(R.drawable.ic_square_terminal, tint = p.text3, iconSize = 18.dp) { commands = true }
            IconButton(R.drawable.ic_sliders_horizontal, tint = p.text3, iconSize = 18.dp) { nav.dialog = Dialog.EditSession(id) }
            if (commands) CommandMenu(onDismiss = { commands = false }) { cmd ->
                commands = false
                nav.run("/v1/chat/send", JSONObject().put("key", "agent:$id").put("text", cmd), quiet = true)
            }
        } else {
            IconButton(R.drawable.ic_pencil, tint = p.text3, iconSize = 18.dp) {
                nav.dialog = if (group) Dialog.RenameBubble(id) else Dialog.EditAgent(id)
            }
        }
    }
}

/** Claude Code's own commands, over a session's chat. Picking one sends it as a message, as typing it would. */
@Composable
private fun CommandMenu(onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val p = pal
    androidx.compose.ui.window.Popup(alignment = Alignment.TopEnd, onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(top = 92.dp, end = 10.dp).widthIn(min = 240.dp).clip(RoundedCornerShape(12.dp))
                .background(p.c(0xff1b1b1b)).padding(vertical = 4.dp),
        ) {
            for ((label, cmd) in CLAUDE_COMMANDS) {
                Row(Modifier.fillMaxWidth().rowPress { onPick(cmd) }.padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Txt(label, Size.body, p.text, FontWeight.Medium, Modifier.weight(1f))
                    Spacer(Modifier.width(14.dp))
                    Txt(cmd, Size.small, p.text4, family = Mono)
                }
            }
        }
    }
}

/** The same list the PC and the terminal use (ClaudeSessions.COMMANDS). */
private val CLAUDE_COMMANDS = listOf(
    "Model…" to "/model", "Context" to "/context", "Cost" to "/cost", "Compact" to "/compact",
    "Clear" to "/clear", "Status" to "/status", "Memory…" to "/memory", "Subagents…" to "/agents",
    "MCP servers" to "/mcp", "Config…" to "/config", "Help" to "/help",
)

@Composable
private fun Empty(team: Team, key: String, group: Boolean, id: String, title: String, nav: Nav? = null, session: dev.pointbridge.remote.net.ClaudeSession? = null) {
    // A session's chat with nothing in it has not been pointed at a conversation yet, and the folder
    // almost certainly has one worth carrying on. Offering it here is the difference between "no
    // messages" and somewhere to start.
    val offer = session != null && session.cli.isNullOrBlank() && nav != null
    val text = when {
        group -> if (team.root?.id == id) "Requests you send here are split into jobs for the team." else "Jobs for $title show up here."
        session != null && !session.cli.isNullOrBlank() -> "Carrying on the conversation it was pointed at — type to continue it."
        session != null -> "Type to start a conversation with Claude Code here, or carry one on that this folder already has."
        else -> "Messages here go straight to $title."
    }
    Column(Modifier.fillMaxSize().padding(40.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Pill(if (offer) "Nothing carried on yet" else "No messages here yet")
        Spacer(Modifier.height(12.dp))
        Txt(text, Size.secondary, pal.text3, maxLines = 3, style = style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
        if (offer) {
            Spacer(Modifier.height(18.dp))
            dev.pointbridge.remote.ui.common.Button("Continue a conversation…",
                kind = dev.pointbridge.remote.ui.common.ButtonKind.PRIMARY, icon = R.drawable.ic_history) {
                nav!!.dialog = Dialog.Resume(id)
            }
        }
    }
}

private const val TAIL = 6f

/** Telegram's bubble: small corners inside a run, and a tail sweeping out of the last bubble's bottom corner. */
private fun bubbleShape(out: Boolean, first: Boolean, last: Boolean, density: Float) = GenericShape { size, _ ->
    val big = 16f * density
    val small = 5f * density
    val tail = TAIL * density
    val w = size.width
    val h = size.height
    // The body leaves room for the tail on its side.
    val left = if (out) 0f else tail
    val right = if (out) w - tail else w
    val tl = if (out) big else if (first) big else small
    val bl = if (out) big else if (last) 0f else small
    val tr = if (out) (if (first) big else small) else big
    val br = if (out) (if (last) 0f else small) else big
    moveTo(left + tl, 0f)
    lineTo(right - tr, 0f)
    if (tr > 0) arcTo(Rect(right - 2 * tr, 0f, right, 2 * tr), -90f, 90f, false)
    if (out && last) {
        lineTo(right, h - 12f * density)
        quadraticTo(right, h, right + tail, h)
        lineTo(right, h)
    } else {
        lineTo(right, h - br)
        if (br > 0) arcTo(Rect(right - 2 * br, h - 2 * br, right, h), 0f, 90f, false)
    }
    lineTo(left + bl, h)
    if (!out && last) {
        lineTo(0f, h)
        quadraticTo(left, h, left, h - 12f * density)
    } else if (bl > 0) {
        arcTo(Rect(left, h - 2 * bl, left + 2 * bl, h), 90f, 90f, false)
    }
    lineTo(left, tl)
    if (tl > 0) arcTo(Rect(left, 0f, left + 2 * tl, 2 * tl), 180f, 90f, false)
    close()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MessageBubble(
    nav: Nav, key: String, item: Item.Bubble, group: Boolean, team: Team, max: Dp, expanded: Boolean, open: ProcessOpen?, onProcessToggle: () -> Unit,
    queued: Boolean = false, onToggle: () -> Unit,
) {
    val p = pal
    val m = item.message
    val density = LocalDensity.current.density
    val context = LocalContext.current
    val shape = remember(item.out, item.first, item.last, density) { bubbleShape(item.out, item.first, item.last, density) }
    val blocks = remember(m.text) { blocks(m.text) }
    val job = m.kind == "TASK" || m.kind == "REPORT"
    val rowCount = remember(blocks) { blocks.sumOf { if (it is Block.Code) it.lines.size + 1 else 1 } }
    val collapseAt = if (job) 18 else 60
    val keep = if (job) 12 else 40
    val collapsible = rowCount > collapseAt
    val shown = if (collapsible && !expanded) visibleBlocks(blocks, keep) else blocks
    // A message waiting for a busy agent says so where its time is.
    val time = if (queued) "Queued  " + clock(m.at) else clock(m.at)
    val timeColor = if (item.out) p.c(0xff8f8f8f) else p.text3
    val endsInText = !collapsible && shown.lastOrNull().let { it is Block.Para || it is Block.Heading || it is Block.Bullet }

    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = if (item.out) Arrangement.End else Arrangement.Start, verticalAlignment = Alignment.Bottom) {
        if (!item.out && group) {
            Box(Modifier.size(34.dp)) { if (item.last && m.author != "system") AvatarFor(m.author, team, 34.dp) }
            Spacer(Modifier.width(6.dp))
        }
        Box(
            // Painted in the bubble's shape, not clipped to it: a clip to a custom path makes Compose hit-test every touch
            // against that path, which fails more than ~16 000 px down a tall message (a long turn's steps opened above
            // its videos), so nothing below that point could be tapped. Nothing inside draws outside the bubble anyway.
            Modifier.widthIn(max = max).background(if (item.out) p.bubbleOut else p.bubbleIn, shape)
                .combinedClickable(remember { MutableInteractionSource() }, null, onClick = {}, onLongClick = {
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("message", m.text))
                    nav.toast("Copied message", ToastKind.OK)
                })
                .padding(start = if (item.out) 11.dp else (11 + TAIL).dp, end = if (item.out) (11 + TAIL).dp else 11.dp, top = 7.dp, bottom = 7.dp),
        ) {
            Column {
                item.header?.let {
                    Txt(it, Size.secondary, p.text2, FontWeight.Medium)
                    Spacer(Modifier.height(3.dp))
                }
                if (open != null && m.processes.any { !it.running }) {
                    MessageProcesses(nav, key, m, team, open, centered = false, onToggle = onProcessToggle)
                    Spacer(Modifier.height(3.dp))
                }
                if (m.attachments.isNotEmpty()) {
                    MessageAttachments(nav, key, m.attachments, minOf(max - (22 + TAIL).dp, 300.dp), item.out)
                    if (shown.isNotEmpty()) Spacer(Modifier.height(6.dp))
                }
                MessageBlocks(shown, if (endsInText) time else null)
                if (collapsible) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                        Txt(if (expanded) "Show less" else "Show ${rowCount - keep} more lines", Size.secondary, p.text2, FontWeight.Medium, Modifier.pressable(onClick = onToggle).padding(vertical = 4.dp))
                        Spacer(Modifier.width(18.dp))
                        Spacer(Modifier.weight(1f, fill = false))
                    }
                }
                if (!endsInText) {
                    Spacer(Modifier.height(if (collapsible) 0.dp else 2.dp))
                    Box(Modifier.height(14.dp))
                }
            }
            Txt(time, Size.tiny, timeColor, modifier = Modifier.align(Alignment.BottomEnd).padding(bottom = 0.dp))
        }
    }
}

/** The first [keep] rows' worth of blocks, cutting a long code block short. */
private fun visibleBlocks(blocks: List<Block>, keep: Int): List<Block> {
    val out = mutableListOf<Block>()
    var rows = 0
    for (b in blocks) {
        if (rows >= keep) break
        if (b is Block.Code) {
            val room = keep - rows - 1
            if (room <= 0) break
            out += Block.Code(b.lines.take(room))
            rows += minOf(b.lines.size, room) + 1
        } else {
            out += b
            rows++
        }
    }
    return out
}

/** Message body. [timeSuffix] reserves room for the time on the last line, as Telegram does. */
@Composable
private fun MessageBlocks(blocks: List<Block>, timeSuffix: String?) {
    val p = pal
    val body = style(Size.body).copy(color = p.text, lineHeight = 21.sp)
    val codeInline = p.c(0xffd6d6d6)
    val codeBack = p.c(0xff111111)
    blocks.forEachIndexed { i, b ->
        val lastBlock = i == blocks.lastIndex
        fun withTime(text: androidx.compose.ui.text.AnnotatedString) = if (lastBlock && timeSuffix != null) buildAnnotatedString {
            append(text)
            withStyle(SpanStyle(color = Color.Transparent, fontSize = Size.tiny)) { append("  $timeSuffix") }
        } else text
        when (b) {
            is Block.Para -> BasicText(withTime(inline(b.text, codeInline, codeBack)), style = body)
            is Block.Heading -> BasicText(withTime(inline(b.text, codeInline, codeBack)), style = body.copy(fontWeight = FontWeight.SemiBold), modifier = Modifier.padding(top = if (i > 0) 4.dp else 0.dp, bottom = 1.dp))
            is Block.Bullet -> Row(Modifier.padding(start = (b.depth * 14).dp)) {
                BasicText(b.marker, style = body.copy(color = if (b.marker == "–") p.text2 else p.text), modifier = Modifier.padding(end = 7.dp))
                BasicText(withTime(inline(b.text, codeInline, codeBack)), style = body)
            }
            is Block.Code -> Box(Modifier.padding(vertical = 4.dp).fillMaxWidth().clip(RoundedCornerShape(7.dp)).background(p.codePlate)
                .horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 7.dp)) {
                BasicText(b.lines.joinToString("\n"), style = style(Size.code, family = Mono).copy(color = p.c(0xffc8c8c8), lineHeight = 18.sp), softWrap = false)
            }
            Block.Gap -> Spacer(Modifier.height(8.dp))
        }
    }
}

// ── Composer ──────────────────────────────────────────────────────────────

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Composer(
    nav: Nav, key: String, group: Boolean, root: Boolean, title: String, busy: Boolean, concurrent: Boolean, newest: Long,
    stop: dev.pointbridge.remote.net.StopTarget?, caps: Set<String>, canPlan: Boolean,
    commands: List<dev.pointbridge.remote.net.SlashCommand> = emptyList(),
) {
    val p = pal
    val drafts = nav.drafts
    val draft = drafts[key].orEmpty()
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(14.dp)
    val pending = nav.pending[key]
    val pastes = nav.pastes(key)
    val chips = pastes.spans(draft)
    // A paste whose chip is gone from the draft doesn't leave its uploaded file behind to be sent on its own.
    androidx.compose.runtime.LaunchedEffect(draft) {
        for (local in pastes.orphans(draft)) nav.removePending(key, local)
    }
    // A slash at the start of the draft searches what this agent's CLI actually has, as typing / does in a terminal.
    val typed = dev.pointbridge.remote.net.Native.typing(draft)
    val matches = when {
        typed != null -> dev.pointbridge.remote.net.Native.matches(commands, typed)
        else -> emptyList()
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp).clip(shape).background(p.composer)) {
        if (matches.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(start = 6.dp, end = 6.dp, top = 6.dp)) {
                for (command in matches) {
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(9.dp))
                            .rowPress { drafts[key] = dev.pointbridge.remote.net.Native.insert(command) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Txt("/" + command.name, Size.secondary, p.text, FontWeight.Medium, family = Mono)
                        command.argumentHint?.let { Spacer(Modifier.width(6.dp)); Txt(it, Size.small, p.text4, family = Mono) }
                        command.description?.let { Spacer(Modifier.width(10.dp)); Txt(it, Size.small, p.text3, maxLines = 2, modifier = Modifier.weight(1f)) }
                    }
                }
            }
        }
        PasteStrip(nav, key)
        PendingStrip(nav, key)
        BasicTextField(
            value = draft,
            // A long paste folds into a chip here rather than filling the field (and the character limit) with itself.
            onValueChange = { typed ->
                val next = pastes.edit(draft, typed)
                drafts[key] = next
                pastes.claimUpload()?.let { nav.attachPaste(key, it) }
            },
            visualTransformation = PasteChips(p.c(0xff26344a), p.c(0xffbed4f2), chips),
            interactionSource = source,
            textStyle = style(Size.body).copy(color = p.text, lineHeight = 21.sp), cursorBrush = SolidColor(p.text),
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp, max = 180.dp).padding(start = 14.dp, end = 14.dp, top = 13.dp),
            decorationBox = { inner ->
                Box {
                    if (draft.isEmpty()) Txt(if (group && root) "Do something (hopefully)..." else "Message $title…", Size.body, p.text4)
                    inner()
                }
            },
        )
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            // Claude Code's own Shift+Tab cycle, as a chip that sticks: what this session may do without
            // asking. It goes on the command line the CLI is started with, in both views.
            val snapshot by nav.remote.snapshot.collectAsState()
            val session = snapshot?.takeIf { it.claudeMode && "sessionPermissions" in it.caps }?.session(key.removePrefix("agent:"))
            if (session != null) {
                val loose = session.permission == "bypassPermissions"
                Row(
                    Modifier.padding(start = 4.dp).height(30.dp).clip(RoundedCornerShape(9.dp))
                        .background(if (loose) p.c(0xff2a2320) else p.c(0xff1c1c1c))
                        .pressable(pressedScale = .95f) {
                            nav.run("/v1/session/permission", JSONObject().put("id", session.id)
                                .put("mode", dev.pointbridge.remote.net.Sessions.nextPermission(session.permission)), quiet = true)
                        }.padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(if (session.permission == "plan") R.drawable.ic_list_tree else R.drawable.ic_lock,
                        if (loose) p.amber else p.text3, 14.dp)
                    Spacer(Modifier.width(6.dp))
                    Txt(dev.pointbridge.remote.net.Sessions.permissionLabel(session.permission), Size.small,
                        if (loose) p.amber else p.text3, FontWeight.Medium)
                }
                Spacer(Modifier.width(2.dp))
            }
            // Plan first: the next message runs in plan mode and comes back as a plan to approve.
            if (canPlan) {
                val planning = nav.planFirst[key] == true
                Row(
                    Modifier.padding(start = 4.dp).height(30.dp).clip(RoundedCornerShape(9.dp))
                        .background(if (planning) p.c(0xff2e2e2e) else p.c(0xff1c1c1c))
                        .pressable(pressedScale = .95f) { nav.planFirst[key] = !planning }.padding(horizontal = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(R.drawable.ic_list_tree, if (planning) p.text else p.text3, 14.dp)
                    Spacer(Modifier.width(6.dp))
                    Txt("Plan first", Size.small, if (planning) p.text else p.text3, FontWeight.Medium)
                }
                Spacer(Modifier.width(2.dp))
            }
            IconButton(R.drawable.ic_paperclip, tint = p.text3, size = 38.dp, iconSize = 19.dp) { nav.dialog = Dialog.Attach(key) }
            Spacer(Modifier.weight(1f))
            val size = 36.dp
            // Stop sits beside Send while something works here; sending stays possible (follow-ups wait their turn).
            // A tap interrupts — the agents keep their sessions — and a long press force stops after a confirm.
            AnimatedVisibility(stop != null, enter = fadeIn(tween(160)) + scaleIn(initialScale = .85f), exit = fadeOut(tween(140)) + scaleOut(targetScale = .85f)) {
                Row {
                    Box(
                        Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(p.c(0xff2e2e2e)).combinedClickable(
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                            onLongClick = { stop?.let(nav::forceStop) },
                            onClick = { stop?.let { nav.stop(it, caps) } },
                        ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(Modifier.size(11.dp).clip(RoundedCornerShape(2.5.dp)).background(p.text))
                    }
                    Spacer(Modifier.width(8.dp))
                }
            }
            val ready = pending.orEmpty().mapNotNull { it.attachment }
            val uploading = pending.orEmpty().any { it.attachment == null && it.error == null }
            // An older PC refuses sends while it runs: keep its single Stop instead of offering a Send that can't go through.
            val enabled = (draft.isNotBlank() || ready.isNotEmpty()) && !uploading && (concurrent || !busy)
            val fill by animateColorAsState(if (enabled) p.c(0xffe6e6e6) else p.c(0xff222222), label = "send")
            Box(Modifier.size(size).clip(RoundedCornerShape(10.dp)).background(fill).pressable(enabled, .92f) {
                // The folded pastes go back in, exactly as they were pasted, where their chips sit.
                val text = pastes.expand(draft.trim())
                val sent = pending?.toList().orEmpty()
                val folded = draft
                drafts[key] = ""
                pending?.clear()
                val body = JSONObject().put("key", key).put("text", text)
                if (ready.isNotEmpty()) body.put("attachments", org.json.JSONArray(ready.map { it.id }))
                val planning = nav.planFirst[key] == true
                if (planning) body.put("plan", true)
                nav.run("/v1/chat/send", body, quiet = true) { result ->
                    // Only once it is away: a send that failed puts the draft back with its chips intact.
                    if (result.ok) pastes.sent(folded)
                    if (result.ok && planning) nav.planFirst[key] = false
                    if (!result.ok) {
                        if (drafts[key].isNullOrEmpty()) drafts[key] = folded
                        nav.pendingFor(key).addAll(0, sent.filter { it.attachment != null })
                    } else if (result.data?.optBoolean("queued") == true) {
                        nav.queuedSends[key] = dev.pointbridge.remote.net.QueuedSend(newest, System.currentTimeMillis())
                    }
                }
            }, contentAlignment = Alignment.Center) {
                Icon(R.drawable.ic_arrow_up, if (enabled) p.c(0xff0a0a0a) else p.text4, 18.dp)
            }
        }
    }
}
