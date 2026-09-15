package dev.pointbridge.remote.ui.learn

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.LearnCourse
import dev.pointbridge.remote.net.LearnPlan
import dev.pointbridge.remote.net.LearnProgress
import dev.pointbridge.remote.net.LearnTarget
import dev.pointbridge.remote.net.LearnUnit
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import org.json.JSONObject

private fun levelLabel(level: String) = when (level) {
    "basics" -> "Basics"
    "core" -> "Core"
    "advanced" -> "Advanced"
    "modding" -> "Modding"
    else -> level.replaceFirstChar { it.uppercase() }
}

/** The teaching plan: what to do next, the streak, every unit with its lessons, the placement check and the playground. */
@Composable
fun LearnHome(nav: Nav) {
    val p = pal
    val learn = nav.learn
    val course = learn.course
    val progress = learn.progress ?: LearnProgress.EMPTY
    var menu by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            LearnHeader("Learn Java", LearnPlan.summary(course, learn.progress), onBack = { nav.learnOpen = false }) {
                if (course != null) IconButton(R.drawable.ic_ellipsis, tint = p.text2) { menu = true }
            }
            when {
                course == null && learn.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
                course == null -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Pill(learn.error ?: "The course couldn't be loaded", maxLines = 3)
                    Spacer(Modifier.height(14.dp))
                    Button("Try again", icon = R.drawable.ic_refresh_cw) { learn.refresh(force = true) }
                }
                else -> Plan(nav, course, progress)
            }
        }
        LearnMenu(menu, listOf(
            MenuEntry(R.drawable.ic_graduation_cap, if (progress.placementDone) "Retake placement" else "Take placement check") { learn.open(LearnPage.Placement) },
            MenuEntry(R.drawable.ic_square_terminal, "Playground") { learn.open(LearnPage.Playground) },
            MenuEntry(R.drawable.ic_refresh_cw, "Reset progress", danger = true) {
                nav.dialog = Dialog.Confirm("Reset your Java progress?", "Lessons, exercises, drafts and the streak start over. The course stays.", "Reset", danger = true) {
                    learn.update(JSONObject().put("reset", true))
                    learn.waivePlacement(false)
                }
            },
        )) { menu = false }
    }
}

@Composable
private fun Plan(nav: Nav, course: LearnCourse, progress: LearnProgress) {
    val p = pal
    val learn = nav.learn
    val target = LearnPlan.next(course, progress, learn.placementWaived)
    val expanded = remember { mutableStateMapOf<String, Boolean>() }
    // The unit the user is in starts open.
    val current = when (target) { is LearnTarget.ReadLesson -> target.unit.id; is LearnTarget.DoExercise -> target.unit.id; else -> null }
    val saved = learn.scroll["home"]
    val state = androidx.compose.foundation.lazy.rememberLazyListState(saved?.first ?: 0, saved?.second ?: 0)
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { learn.scroll["home"] = state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset } }
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = androidx.compose.foundation.layout.PaddingValues(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { ContinueCard(nav, course, progress, target) }
        item {
            val (exDone, exTotal, lessonsDone, lessonsTotal) = LearnPlan.totals(course, progress).let { listOf(it[0], it[1], it[2], it[3]) }
            Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("$exDone of $exTotal exercises", Size.small, p.text2, FontWeight.Medium, Modifier.weight(1f))
                    Txt("$lessonsDone of $lessonsTotal lessons", Size.small, p.text3)
                }
                Spacer(Modifier.height(6.dp))
                val fraction by androidx.compose.animation.core.animateFloatAsState(if (exTotal == 0) 0f else exDone / exTotal.toFloat(), androidx.compose.animation.core.tween(500), label = "plan")
                ProgressBar(fraction)
            }
        }
        if (progress.streakDays > 0 || learn.error != null) item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (progress.streakDays > 0) {
                    Icon(R.drawable.ic_flame, p.amber, 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt(if (progress.streakDays == 1) "1 day streak" else "${progress.streakDays} day streak", Size.secondary, p.text2, FontWeight.Medium)
                }
                Spacer(Modifier.weight(1f))
                learn.error?.let { Txt("Offline, showing saved lessons", Size.small, p.text3) }
            }
        }
        item { Txt("Your plan", Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp, top = 8.dp)) }
        items(course.units, key = { it.id }) { unit ->
            val index = course.units.indexOf(unit)
            val open = expanded[unit.id] ?: (unit.id == current)
            UnitCard(nav, index, unit, progress, open) { expanded[unit.id] = !open }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(14.dp)).background(p.panel).rowPress { learn.open(LearnPage.Playground) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_square_terminal, p.text2, 20.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Txt("Playground", Size.body, p.text, FontWeight.Medium)
                    Txt("Write any Java and run it on your PC", Size.small, p.text3)
                }
                Icon(R.drawable.ic_chevron_right, p.text3, 18.dp)
            }
        }
        item { Spacer(Modifier.navigationBarsPadding()) }
    }
}

@Composable
private fun ContinueCard(nav: Nav, course: LearnCourse, progress: LearnProgress, target: LearnTarget) {
    val p = pal
    val learn = nav.learn
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(p.panel).padding(16.dp)) {
        when (target) {
            LearnTarget.Placement -> {
                Txt("Find your level", Size.small, p.text3, FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Txt("A quick placement check", Size.title, p.text, FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                val count = course.placement?.questions ?: 0
                Txt((if (count == 1) "One question" else if (count > 0) "$count questions" else "A few questions") + " to skip the units you already know.", Size.secondary, p.text2, maxLines = 3)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button("Start", Modifier.weight(1f), kind = ButtonKind.PRIMARY) { learn.open(LearnPage.Placement) }
                    Button("Start from the beginning", Modifier.weight(1.4f)) { learn.waivePlacement(true) }
                }
            }
            LearnTarget.Finished -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(R.drawable.ic_circle_check, p.green, 20.dp)
                    Spacer(Modifier.width(10.dp))
                    Txt("You finished the course", Size.title, p.text, FontWeight.Medium)
                }
                Spacer(Modifier.height(6.dp))
                Txt("Keep going in the playground, or revisit any lesson below.", Size.secondary, p.text2, maxLines = 3)
            }
            is LearnTarget.ReadLesson, is LearnTarget.DoExercise -> {
                val unit = if (target is LearnTarget.ReadLesson) target.unit else (target as LearnTarget.DoExercise).unit
                val lesson = if (target is LearnTarget.ReadLesson) target.lesson else (target as LearnTarget.DoExercise).lesson
                val unitNumber = course.units.indexOf(unit) + 1
                Txt("Continue   Unit $unitNumber", Size.small, p.text3, FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Txt(lesson.title, Size.title, p.text, FontWeight.Medium, maxLines = 2)
                Spacer(Modifier.height(4.dp))
                val detail = if (target is LearnTarget.DoExercise) "Exercise ${target.number} of ${lesson.exercises.size}" else "Lesson   ${lesson.minutes} min"
                Txt(detail, Size.secondary, p.text2)
                Spacer(Modifier.height(14.dp))
                Button(if (target is LearnTarget.DoExercise) "Open exercise" else if (progress.lessons.isEmpty()) "Start" else "Continue", Modifier.fillMaxWidth(), kind = ButtonKind.PRIMARY,
                    icon = if (target is LearnTarget.DoExercise) R.drawable.ic_play else R.drawable.ic_book_open) {
                    if (target is LearnTarget.DoExercise) learn.open(LearnPage.Exercise(target.exercise)) else learn.open(LearnPage.Lesson(lesson.id))
                }
            }
        }
    }
}

@Composable
private fun UnitCard(nav: Nav, index: Int, unit: LearnUnit, progress: LearnProgress, open: Boolean, onToggle: () -> Unit) {
    val p = pal
    val learn = nav.learn
    val (done, total) = LearnPlan.unitCount(progress, unit)
    val skipped = progress.skipped(unit.id)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(p.panel)) {
        Row(Modifier.fillMaxWidth().rowPress(onClick = onToggle).padding(16.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Txt("Unit ${index + 1}   ${levelLabel(unit.level)}", Size.small, p.text3, FontWeight.Medium)
                    if (skipped) { Spacer(Modifier.width(10.dp)); Txt("Skipped", Size.small, p.amber, FontWeight.Medium) }
                    else if (done == total && total > 0) { Spacer(Modifier.width(10.dp)); Txt("Done", Size.small, p.green, FontWeight.Medium) }
                }
                Spacer(Modifier.height(4.dp))
                Txt(unit.title, Size.name, if (skipped) p.text2 else p.text, FontWeight.Medium, maxLines = 2)
                if (unit.summary.isNotBlank()) {
                    Spacer(Modifier.height(3.dp))
                    Txt(unit.summary, Size.secondary, p.text3, maxLines = if (open) 6 else 2)
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProgressBar(if (total == 0) 0f else done.toFloat() / total, Modifier.weight(1f), color = if (skipped && done < total) p.text3 else p.green)
                    Spacer(Modifier.width(12.dp))
                    Txt("$done of $total", Size.small, p.text3)
                }
            }
            Spacer(Modifier.width(8.dp))
            Icon(R.drawable.ic_chevron_down, p.text3, 18.dp, Modifier.padding(top = 2.dp).rotate(if (open) 180f else 0f))
        }
        AnimatedVisibility(open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
            Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                unit.lessons.forEach { lesson ->
                    val lessonDone = LearnPlan.lessonDone(progress, lesson)
                    val read = progress.read(lesson.id)
                    val left = lesson.exercises.count { !progress.passed(it) }
                    val ai = lesson.exercises.any { progress.exercises[it]?.via == "ai" }
                    Row(Modifier.fillMaxWidth().rowPress { learn.open(LearnPage.Lesson(lesson.id)) }.padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.width(26.dp)) {
                            if (lessonDone) Icon(R.drawable.ic_check, p.green, 17.dp)
                        }
                        Column(Modifier.weight(1f)) {
                            Txt(lesson.title, Size.body, if (lessonDone) p.text2 else p.text, maxLines = 2)
                            val detail = when {
                                lessonDone && ai -> "Done   AI reviewed"
                                lessonDone -> "Done"
                                read && left > 0 -> if (left == 1) "1 exercise left" else "$left exercises left"
                                else -> "${lesson.minutes} min" + if (lesson.exercises.isNotEmpty()) "   " + (if (lesson.exercises.size == 1) "1 exercise" else "${lesson.exercises.size} exercises") else ""
                            }
                            Txt(detail, Size.small, if (read && left > 0 && !lessonDone) p.amber else p.text3)
                        }
                    }
                }
            }
        }
    }
}
