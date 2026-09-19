package dev.pointbridge.remote.ui.chats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Ask
import dev.pointbridge.remote.net.AskOption
import dev.pointbridge.remote.net.Asks
import dev.pointbridge.remote.net.Native
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.theme.Inter
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import kotlinx.coroutines.delay

// Questions an agent puts to the user (REMOTE.md, asks): a card in the chat and a banner over the composer.

/** A clock that only ticks while a countdown is on screen. */
@Composable
private fun seconds(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000 - System.currentTimeMillis() % 1000)
            now = System.currentTimeMillis()
        }
    }
    return now
}

/**
 * One question, answerable here: its header, the question, the longer reason behind *Why?*, and the answers the agent
 * offered (checkboxes when it takes several, a text field when it offered none). An older PC that can't take an answer
 * from the phone shows the question and says where to answer it.
 */
@Composable
fun QuestionCard(nav: Nav, ask: Ask, who: String, caps: Set<String>, modifier: Modifier = Modifier) {
    val p = pal
    val answerable = Asks.answerable(caps)
    val answered = Asks.answered(ask, nav.answeredAsks[ask.id])
    val now = if (ask.deadlineAt > 0 && answered == null) seconds() else System.currentTimeMillis()
    val left = Asks.remaining(ask.deadlineAt, now)
    val expired = answered == null && Asks.expired(ask, now)
    var detail by remember(ask.id) { mutableStateOf(false) }
    var picked by remember(ask.id) { mutableStateOf(emptySet<String>()) }
    var text by remember(ask.id) { mutableStateOf("") }
    // Permission and plan cards come through as ordinary questions; what they offer is what tells them apart.
    val plan = Native.plan(ask)
    val permission = Native.permission(ask)
    val accent = when {
        permission -> p.amber
        plan -> p.blue
        ask.kind == "permission" -> p.amber
        ask.kind == "plan" -> p.blue
        else -> p.text2
    }
    val icon = when {
        permission -> R.drawable.ic_lock
        plan -> R.drawable.ic_list_tree
        else -> R.drawable.ic_messages_square
    }
    // A permission's command or file, or the plan itself, sits under the first line.
    val body = if (permission || plan) Native.body(ask) else ""
    val headline = if (permission || plan) Native.headline(ask) else ask.question
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.pill).padding(horizontal = 12.dp, vertical = 11.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, accent, 14.dp)
            Spacer(Modifier.width(7.dp))
            Txt(
                when {
                    // The chat already says which agent this is, so the title stays short enough to read whole.
                    permission -> "Wants to use " + (ask.header?.take(24) ?: "a tool")
                    plan -> ask.header?.take(24) ?: Native.PLAN_HEADER
                    else -> ask.header?.take(24) ?: "$who is asking you"
                },
                Size.small, accent, FontWeight.Medium, Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.weight(1f))
            if (left != null && answered == null) Txt(left, Size.tiny, p.text3)
        }
        Spacer(Modifier.height(6.dp))
        Txt(headline, Size.body, p.text, maxLines = Int.MAX_VALUE, lineHeight = 20.sp)
        if (body.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            // The command or file in mono, a plan as it was written; both scroll on their own so the card stays a card.
            Box(Modifier.fillMaxWidth().heightIn(max = if (plan) 260.dp else 150.dp).clip(RoundedCornerShape(9.dp)).background(p.c(0xff141414)).verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp)) {
                Txt(body, Size.small, p.text2, maxLines = Int.MAX_VALUE, lineHeight = 17.sp, family = if (plan) Inter else Mono)
            }
        }
        if (!ask.detail.isNullOrBlank()) {
            Txt(if (detail) "Hide why" else "Why?", Size.small, p.text2, FontWeight.Medium, Modifier.padding(top = 4.dp).pressable(pressedScale = .97f) { detail = !detail }.padding(vertical = 2.dp))
            if (detail) Txt(ask.detail, Size.small, p.text3, maxLines = Int.MAX_VALUE, lineHeight = 17.sp, modifier = Modifier.padding(top = 2.dp))
        }
        Spacer(Modifier.height(9.dp))
        when {
            answered != null -> Txt(answered, Size.small, p.text3, FontWeight.Medium, maxLines = 2)
            expired -> Txt("No answer — the agent carried on.", Size.small, p.text3, maxLines = 2)
            !answerable -> Txt("Answer on the PC.", Size.small, p.text3)
            ask.options.isEmpty() -> {
                Field(text, { text = it }, placeholder = "Your answer", singleLine = false, minHeight = 46.dp)
                Spacer(Modifier.height(8.dp))
                Button("Send", kind = ButtonKind.PRIMARY, height = 38.dp, enabled = text.isNotBlank()) { nav.answerAsk(ask.id, text = text.trim()) }
            }
            ask.multi -> {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (option in ask.options) OptionRow(option, picked = option.label in picked, multi = true) {
                        picked = if (option.label in picked) picked - option.label else picked + option.label
                    }
                }
                Spacer(Modifier.height(8.dp))
                Button("Send", kind = ButtonKind.PRIMARY, height = 38.dp, enabled = picked.isNotEmpty()) {
                    nav.answerAsk(ask.id, labels = ask.options.map { it.label }.filter { it in picked })
                }
            }
            else -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                for (option in ask.options) OptionRow(option, picked = false, multi = false) { nav.answerAsk(ask.id, labels = listOf(option.label)) }
            }
        }
    }
}

@Composable
private fun OptionRow(option: AskOption, picked: Boolean, multi: Boolean, onClick: () -> Unit) {
    val p = pal
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(if (picked) p.c(0xff2e2e2e) else p.c(0xff1f1f1f))
            .pressable(pressedScale = .98f, onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (multi) {
            Box(
                Modifier.size(17.dp).clip(RoundedCornerShape(5.dp)).background(if (picked) p.text else p.c(0xff2e2e2e)),
                contentAlignment = Alignment.Center,
            ) { if (picked) Icon(R.drawable.ic_check, p.c(0xff0a0a0a), 12.dp) }
            Spacer(Modifier.width(9.dp))
        }
        Column(Modifier.weight(1f)) {
            Txt(option.label, Size.secondary, p.text, FontWeight.Medium, maxLines = 2)
            if (!option.description.isNullOrBlank()) {
                Spacer(Modifier.height(2.dp))
                Txt(option.description, Size.small, p.text3, maxLines = 3, lineHeight = 16.sp)
            }
        }
    }
}

/** The row over the composer while a question in this chat is open; tapping it goes to the card. */
@Composable
fun QuestionBanner(nav: Nav, asks: List<Ask>, who: (String) -> String, onOpen: () -> Unit) {
    val p = pal
    val ask = asks.firstOrNull() ?: return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp)).background(p.c(0xff1f1f1f))
            .rowPress(onClick = onOpen).padding(start = 12.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(R.drawable.ic_messages_square, p.amber, 16.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Txt(Asks.asking(ask, who) + if (asks.size > 1) "  (${asks.size})" else "", Size.small, p.text2, FontWeight.Medium)
            Spacer(Modifier.height(2.dp))
            Txt(oneLine(ask.headline), Size.secondary, p.text)
        }
        Spacer(Modifier.width(10.dp))
        Txt("Answer", Size.secondary, p.text, FontWeight.Medium)
    }
}

/** A question the PC kept as a step of the turn: read-only, since the card above answers it. */
@Composable
fun QuestionStep(title: String, body: String?, answer: String?) {
    val p = pal
    Column {
        Txt(title, Size.small, p.text2, maxLines = Int.MAX_VALUE, lineHeight = 17.sp)
        if (!body.isNullOrBlank() && body != title) {
            Spacer(Modifier.height(2.dp))
            Txt(body, Size.small, p.text3, maxLines = Int.MAX_VALUE, lineHeight = 17.sp)
        }
        if (!answer.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Txt("You answered: " + answer.trim(), Size.small, p.text3, FontWeight.Medium, maxLines = 2)
        }
    }
}

/** A `todo` step's checklist, replaced in place as the agent works through it. */
@Composable
fun TodoList(todos: List<dev.pointbridge.remote.net.Todo>) {
    val p = pal
    Column {
        for (todo in todos) {
            Row(Modifier.padding(vertical = 1.dp), verticalAlignment = Alignment.Top) {
                val (glyph, color) = when (todo.state) {
                    "done" -> "✓" to p.text3
                    "doing" -> "▸" to p.text
                    else -> "·" to p.text4
                }
                Box(Modifier.width(14.dp)) { Txt(glyph, Size.small, color) }
                Txt(todo.text, Size.small, if (todo.state == "doing") p.text2 else p.text3, if (todo.state == "doing") FontWeight.Medium else FontWeight.Normal, maxLines = 2, lineHeight = 16.sp)
            }
        }
    }
}
