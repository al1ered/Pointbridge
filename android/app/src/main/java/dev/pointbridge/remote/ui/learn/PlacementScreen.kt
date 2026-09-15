package dev.pointbridge.remote.ui.learn

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.LearnProgress
import dev.pointbridge.remote.net.PlacementQuestion
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import kotlinx.coroutines.launch
import org.json.JSONObject

/** The placement check: one question at a time, then which units get skipped. */
@Composable
fun PlacementScreen(nav: Nav) {
    val learn = nav.learn
    var attempt by remember { mutableIntStateOf(0) }
    val questions by produceState<LearnAnswer<List<PlacementQuestion>>?>(null, attempt) { value = learn.repo.placement() }
    Column(Modifier.fillMaxSize()) {
        when (val q = questions) {
            null -> {
                LearnHeader("Placement check", null, onBack = { learn.back() })
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
            }
            is LearnAnswer.Failed -> {
                LearnHeader("Placement check", null, onBack = { learn.back() })
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Pill(q.error, maxLines = 3)
                    Spacer(Modifier.height(14.dp))
                    Button("Try again", icon = R.drawable.ic_refresh_cw) { attempt++ }
                }
            }
            is LearnAnswer.Ok -> if (q.value.isEmpty()) {
                LearnHeader("Placement check", null, onBack = { learn.back() })
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No placement questions yet") }
            } else Quiz(nav, q.value)
        }
    }
}

@Composable
private fun Quiz(nav: Nav, questions: List<PlacementQuestion>) {
    val p = pal
    val learn = nav.learn
    val scope = rememberCoroutineScope()
    var index by remember { mutableIntStateOf(0) }
    val answers = remember { mutableStateMapOf<String, Int>() }
    var sending by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<LearnProgress?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    result?.let { done ->
        Results(nav, questions, answers, done)
        return
    }
    val q = questions[index]
    val chosen = answers[q.id]
    LearnHeader("Placement check", "Question ${index + 1} of ${questions.size}", onBack = { if (index > 0) index-- else learn.back() })
    ProgressBar((index + (if (chosen != null) 1 else 0)).toFloat() / questions.size, Modifier.padding(horizontal = 18.dp), color = pal.text2)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val unit = learn.course?.units?.firstOrNull { it.id == q.unit }
        if (unit != null) Txt(unit.title, Size.small, p.text3, FontWeight.Medium)
        Markdown(q.question, color = p.text, size = Size.name)
        Spacer(Modifier.height(4.dp))
        q.options.forEachIndexed { i, option ->
            val right = i == q.answer
            val fill = when {
                chosen == null -> p.panel
                right -> p.green.copy(alpha = .16f)
                i == chosen -> p.red.copy(alpha = .16f)
                else -> p.panel
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(fill)
                    .then(if (chosen == null) Modifier.rowPress { answers[q.id] = i } else Modifier).padding(horizontal = 14.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(26.dp)) {
                    if (chosen != null && right) Icon(R.drawable.ic_check, p.green, 17.dp)
                    else if (chosen == i) Icon(R.drawable.ic_x, p.red, 17.dp)
                }
                Markdown(option, Modifier.weight(1f), color = if (chosen != null && !right && i != chosen) p.text3 else p.text, size = Size.body)
            }
        }
        if (chosen != null) {
            if (q.why.isNotBlank()) Markdown(q.why, Modifier.padding(top = 4.dp), size = Size.secondary)
            Spacer(Modifier.height(6.dp))
            if (index < questions.lastIndex) Button("Next question", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY) { index++ }
            else if (sending) Box(Modifier.fillMaxWidth().padding(12.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) }
            else Button("See my plan", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY) {
                sending = true
                error = null
                val body = JSONObject().put("placement", JSONObject().put("answers", JSONObject().apply { answers.forEach { (k, v) -> put(k, v) } }))
                scope.launch {
                    when (val a = learn.repo.updateProgress(body)) {
                        is LearnAnswer.Ok -> { learn.reloadProgress(); result = a.value }
                        is LearnAnswer.Failed -> error = a.error
                    }
                    sending = false
                }
            }
            error?.let { Txt(it, Size.small, p.amber, maxLines = 3) }
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun Results(nav: Nav, questions: List<PlacementQuestion>, answers: Map<String, Int>, progress: LearnProgress) {
    val p = pal
    val learn = nav.learn
    val course = learn.course
    val right = questions.count { answers[it.id] == it.answer }
    LearnHeader("Your plan", "$right of ${questions.size} right", onBack = { learn.home() })
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val skipped = course?.units?.count { progress.skipped(it.id) } ?: 0
        Txt(if (skipped == 0) "Every unit stays in your plan. Starting from the beginning is the fastest way from here."
            else if (skipped == 1) "You can skip 1 unit. It stays open if you want a refresher." else "You can skip $skipped units. They stay open if you want a refresher.", Size.body, p.text2, maxLines = 4, modifier = Modifier.padding(horizontal = 4.dp))
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel).padding(vertical = 6.dp)) {
            course?.units?.forEachIndexed { i, unit ->
                val skip = progress.skipped(unit.id)
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(26.dp)) { if (skip) Icon(R.drawable.ic_check, p.green, 16.dp) }
                    Column(Modifier.weight(1f)) {
                        Txt("Unit ${i + 1}", Size.small, p.text3)
                        Txt(unit.title, Size.body, if (skip) p.text2 else p.text, maxLines = 2)
                    }
                    Txt(if (skip) "Skipped" else "To learn", Size.small, if (skip) p.green else p.text3, FontWeight.Medium)
                }
            }
        }
        Button("Start learning", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY) { learn.home() }
        Spacer(Modifier.navigationBarsPadding())
    }
}
