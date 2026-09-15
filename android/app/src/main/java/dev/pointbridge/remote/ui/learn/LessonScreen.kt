package dev.pointbridge.remote.ui.learn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.LearnPlan
import dev.pointbridge.remote.net.LearnProgress
import dev.pointbridge.remote.net.Lesson
import dev.pointbridge.remote.net.LessonBlock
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
import org.json.JSONObject

/** A lesson: prose, code, notes and quizzes, then the way into its exercises. Reaching the end marks it read. */
@Composable
fun LessonScreen(nav: Nav, id: String) {
    val p = pal
    val learn = nav.learn
    val course = learn.course
    val ref = course?.lesson(id)
    val unit = course?.unitOf(id)
    var attempt by remember { mutableStateOf(0) }
    val lesson by produceState<LearnAnswer<Lesson>?>(null, id, course?.version, attempt) {
        value = if (course == null) LearnAnswer.Failed("The course isn't loaded") else learn.repo.lesson(course.version, id)
    }
    val subtitle = listOfNotNull(unit?.let { "Unit ${course.units.indexOf(it) + 1}" }, ref?.let { "${it.minutes} min" }).joinToString("   ")
    Column(Modifier.fillMaxSize()) {
        LearnHeader(ref?.title ?: "Lesson", subtitle, onBack = { learn.back() })
        when (val l = lesson) {
            null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
            is LearnAnswer.Failed -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Pill(l.error, maxLines = 3)
                Spacer(Modifier.height(14.dp))
                Button("Try again", icon = R.drawable.ic_refresh_cw) { attempt++ }
            }
            is LearnAnswer.Ok -> LessonBody(nav, l.value, learn.progress ?: LearnProgress.EMPTY)
        }
    }
}

@Composable
private fun LessonBody(nav: Nav, lesson: Lesson, progress: LearnProgress) {
    val p = pal
    val learn = nav.learn
    val saved = learn.scroll["lesson:" + lesson.id]
    val state = rememberLazyListState(saved?.first ?: 0, saved?.second ?: 0)
    androidx.compose.runtime.DisposableEffect(lesson.id) { onDispose { learn.scroll["lesson:" + lesson.id] = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset } }
    val atEnd by remember { derivedStateOf { state.layoutInfo.visibleItemsInfo.lastOrNull()?.index == state.layoutInfo.totalItemsCount - 1 } }
    LaunchedEffect(atEnd) {
        if (atEnd && !progress.read(lesson.id)) learn.update(JSONObject().put("lesson", JSONObject().put("id", lesson.id).put("read", true)))
    }
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(start = 18.dp, end = 18.dp, top = 6.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item { Txt(lesson.title, 21.sp, p.text, FontWeight.SemiBold, maxLines = 4) }
        itemsIndexed(lesson.blocks) { _, block ->
            when (block) {
                is LessonBlock.Text -> Markdown(block.md)
                is LessonBlock.Code -> CodeBlock(block.code, block.lang, block.caption)
                is LessonBlock.Note -> NoteBlock(block.tone, block.md)
                is LessonBlock.Quiz -> QuizBlock(nav, block, progress.quizzes[block.id])
            }
        }
        item { LessonEnd(nav, lesson, progress) }
        item { Spacer(Modifier.navigationBarsPadding()) }
    }
}

@Composable
private fun NoteBlock(tone: String, md: String) {
    val p = pal
    val (label, accent) = when (tone) {
        "warn" -> "Watch out" to p.amber
        "modding" -> "In a Fabric mod" to p.blue
        else -> "Tip" to p.green
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.panel)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Txt(label, Size.small, accent, FontWeight.Medium)
            Spacer(Modifier.height(6.dp))
            Markdown(md, size = Size.secondary)
        }
    }
}

/** What a quiz shows as chosen: this phone's remembered option, else the right one when the PC says it was answered right. */
internal fun quizShown(local: Int?, correctBefore: Boolean?, answer: Int): Int? = when {
    local != null -> local
    correctBefore == true -> answer
    else -> null
}

@Composable
private fun QuizBlock(nav: Nav, quiz: LessonBlock.Quiz, before: Boolean?) {
    val p = pal
    val learn = nav.learn
    // Restored: the option chosen before, or, when only "answered wrong" is known, the answer and why with no pick marked.
    var chosen by remember(quiz.id) { mutableStateOf(quizShown(learn.quizChoice(quiz.id), before, quiz.answer)) }
    var retrying by remember(quiz.id) { mutableStateOf(false) }
    val wrongUnknown = chosen == null && before == false && !retrying
    val answered = chosen != null || wrongUnknown
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel).padding(vertical = 14.dp)) {
        Txt("Quick check", Size.small, p.text3, FontWeight.Medium, Modifier.padding(horizontal = 16.dp))
        Spacer(Modifier.height(8.dp))
        Markdown(quiz.question, Modifier.padding(horizontal = 16.dp), color = p.text)
        Spacer(Modifier.height(10.dp))
        quiz.options.forEachIndexed { i, option ->
            val right = i == quiz.answer
            val fill = when {
                !answered -> p.c(0xff1a1a1a)
                right -> p.green.copy(alpha = .16f)
                i == chosen -> p.red.copy(alpha = .16f)
                else -> p.c(0xff1a1a1a)
            }
            Row(
                Modifier.padding(horizontal = 10.dp, vertical = 3.dp).fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(fill)
                    .then(if (answered) Modifier else Modifier.rowPress {
                        chosen = i
                        retrying = false
                        learn.rememberQuiz(quiz.id, i)
                        learn.update(JSONObject().put("quiz", JSONObject().put("id", quiz.id).put("correct", i == quiz.answer)))
                    }).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(24.dp)) {
                    if (answered && right) Icon(R.drawable.ic_check, p.green, 16.dp)
                    else if (answered && i == chosen) Icon(R.drawable.ic_x, p.red, 16.dp)
                }
                Markdown(option, Modifier.weight(1f), color = if (answered && !right && i != chosen) p.text3 else p.text, size = Size.secondary)
            }
        }
        AnimatedVisibility(answered, enter = expandVertically() + fadeIn()) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val good = chosen == quiz.answer
                    Txt(if (good) "Right" else if (wrongUnknown) "Not quite last time" else "Not quite", Size.secondary, if (good) p.green else p.amber, FontWeight.Medium, Modifier.weight(1f))
                    if (!good) Txt("Try again", Size.small, p.text2, FontWeight.Medium, Modifier.clip(RoundedCornerShape(8.dp)).rowPress {
                        chosen = null
                        retrying = true
                        learn.rememberQuiz(quiz.id, null)
                    }.padding(horizontal = 8.dp, vertical = 4.dp))
                }
                if (quiz.why.isNotBlank()) { Spacer(Modifier.height(4.dp)); Markdown(quiz.why, size = Size.secondary) }
            }
        }
    }
}

@Composable
private fun LessonEnd(nav: Nav, lesson: Lesson, progress: LearnProgress) {
    val p = pal
    val learn = nav.learn
    val course = learn.course ?: return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val allPassed = lesson.exercises.all { progress.passed(it) }
        if (progress.read(lesson.id)) {
            val unit = course.unitOf(lesson.id)
            val unitDone = unit != null && progress.units[unit.id] == "done"
            val reduced = learnReducedMotion(nav)
            val pop = remember(lesson.id) { androidx.compose.animation.core.Animatable(if (reduced) 1f else .6f) }
            LaunchedEffect(lesson.id) { if (!reduced) pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = .5f, stiffness = 500f)) }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.green.copy(alpha = .1f)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(26.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }.clip(RoundedCornerShape(13.dp)).background(p.green), contentAlignment = Alignment.Center) {
                    Icon(if (unitDone) R.drawable.ic_graduation_cap else R.drawable.ic_check, p.c(0xff0b0b0b), 15.dp)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Txt(when { unitDone -> "Unit complete"; allPassed || lesson.exercises.isEmpty() -> "Lesson complete"; else -> "Lesson read" }, Size.secondary, p.text, FontWeight.Medium)
                    Txt(when {
                        unitDone -> unit!!.title
                        allPassed || lesson.exercises.isEmpty() -> "Nicely done. The next lesson is ready"
                        else -> "Now try it: the practice below makes it stick"
                    }, Size.small, p.text3, maxLines = 2)
                }
            }
        }
        if (lesson.exercises.isNotEmpty()) {
            Txt(if (lesson.exercises.size == 1) "Practice" else "Practice   ${lesson.exercises.size} exercises", Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp))
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel)) {
                lesson.exercises.forEachIndexed { i, ex ->
                    val done = progress.passed(ex)
                    val ai = progress.exercises[ex]?.via == "ai"
                    Row(Modifier.fillMaxWidth().rowPress { learn.open(LearnPage.Exercise(ex)) }.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(26.dp)) { if (done) Icon(R.drawable.ic_check, p.green, 17.dp) else Icon(R.drawable.ic_play, p.text2, 15.dp) }
                        val title by produceState<String?>(null, ex, course.version) { value = (learn.repo.exercise(course.version, ex) as? LearnAnswer.Ok)?.value?.title }
                        Column(Modifier.weight(1f)) {
                            Txt(title ?: "Exercise ${i + 1}", Size.body, p.text, maxLines = 2)
                            if (title != null) Txt("Exercise ${i + 1}", Size.small, p.text3)
                        }
                        if (ai) Txt("AI", Size.tiny, p.text3, FontWeight.Medium, Modifier.padding(end = 10.dp))
                        Txt(if (done) "Passed" else "Open", Size.small, if (done) p.green else p.text3)
                    }
                }
            }
            val firstOpen = lesson.exercises.firstOrNull { !progress.passed(it) }
            if (firstOpen != null) Button("Start exercise", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY, icon = R.drawable.ic_play) { learn.open(LearnPage.Exercise(firstOpen)) }
        }
        val next = LearnPlan.lessonAfter(course, lesson.id)
        if (next != null) Button("Next lesson: " + next.second.title, Modifier.fillMaxWidth(),
            kind = if (lesson.exercises.all { progress.passed(it) }) ButtonKind.PRIMARY else ButtonKind.SECONDARY) {
            learn.replace(LearnPage.Lesson(next.second.id))
        }
        else Button("Back to the plan", Modifier.fillMaxWidth()) { learn.home() }
    }
}
