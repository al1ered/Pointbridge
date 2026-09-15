package dev.pointbridge.remote.ui.learn

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.togetherWith
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.CodePlace
import dev.pointbridge.remote.net.Exercise
import dev.pointbridge.remote.net.ExerciseFile
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.LearnDiagnostic
import dev.pointbridge.remote.net.LearnPlan
import dev.pointbridge.remote.net.RunResult
import dev.pointbridge.remote.net.VerifyResult
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.explorer.EditorAssist
import dev.pointbridge.remote.ui.explorer.EditorAssistLayer
import dev.pointbridge.remote.ui.explorer.EditorSupport
import dev.pointbridge.remote.ui.explorer.GhostCodeEditor
import dev.pointbridge.remote.ui.explorer.SymbolBar
import dev.pointbridge.remote.ui.explorer.createEditor
import dev.pointbridge.remote.ui.explorer.ghostColors
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticRegion
import io.github.rosemoe.sora.lang.diagnostic.DiagnosticsContainer
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.component.EditorDiagnosticTooltipWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An exercise: the task above the phone's code editor, run and checked on the PC. */
@Composable
fun ExerciseScreen(nav: Nav, id: String) {
    val learn = nav.learn
    val course = learn.course
    var attempt by remember { mutableIntStateOf(0) }
    val loaded by produceState<LearnAnswer<Exercise>?>(null, id, course?.version, attempt) {
        value = if (course == null) LearnAnswer.Failed("The course isn't loaded") else learn.repo.exercise(course.version, id)
    }
    val lesson = course?.lessonOfExercise(id)
    val number = lesson?.exercises?.indexOf(id)?.plus(1) ?: 0
    when (val l = loaded) {
        null -> Column(Modifier.fillMaxSize()) {
            LearnHeader("Exercise", null, onBack = { learn.back() })
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
        }
        is LearnAnswer.Failed -> Column(Modifier.fillMaxSize()) {
            LearnHeader("Exercise", null, onBack = { learn.back() })
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Pill(l.error, maxLines = 3)
                Spacer(Modifier.height(14.dp))
                Button("Try again", icon = R.drawable.ic_refresh_cw) { attempt++ }
            }
        }
        is LearnAnswer.Ok -> ExerciseBody(nav, l.value, if (lesson != null && lesson.exercises.size > 1) "Exercise $number of ${lesson.exercises.size}" else "Exercise")
    }
}

private enum class Sheet { NONE, RESULT, HINT }

/** The code to start from: the newer of this phone's draft and what the PC saved, else the starter files. */
private fun startingFiles(nav: Nav, exercise: Exercise): List<ExerciseFile> {
    val saved = nav.learn.progress?.exercises?.get(exercise.id)
    val local = nav.learn.localDraft(exercise.id)
    val chosen = when {
        local != null && (saved == null || saved.files.isEmpty() || local.first >= saved.at) -> local.second
        saved != null && saved.files.isNotEmpty() -> saved.files
        else -> null
    }
    return exercise.files.map { f -> chosen?.firstOrNull { it.name == f.name }?.let { f.copy(code = it.code) } ?: f }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExerciseBody(nav: Nav, exercise: Exercise, label: String) {
    val p = pal
    val learn = nav.learn
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val codeSize by nav.app.prefs.codeSize.collectAsState()
    val offline = offlineHint(nav)
    val progress = learn.progress
    val passedBefore = progress?.passed(exercise.id) == true
    val viaAi = progress?.exercises?.get(exercise.id)?.via == "ai"

    var tab by remember { mutableIntStateOf(0) }
    var promptOpen by remember { mutableStateOf(!passedBefore) }
    var sheet by remember { mutableStateOf(Sheet.NONE) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RunResult?>(null) }
    var runError by remember { mutableStateOf<String?>(null) }
    // The AI review lives here, not in the sheet: its fresh run replaces [result] without losing the review.
    var verifying by remember { mutableStateOf(false) }
    var verify by remember { mutableStateOf<VerifyResult?>(null) }
    var verifyError by remember { mutableStateOf<String?>(null) }
    var thorough by remember { mutableStateOf(false) }
    var version by remember { mutableLongStateOf(0L) }
    var savedVersion by remember { mutableLongStateOf(0L) }
    var menu by remember { mutableStateOf(false) }
    var streakBefore by remember { mutableIntStateOf(0) }
    var unitDoneBefore by remember { mutableStateOf(true) }

    val start = remember(exercise) { startingFiles(nav, exercise) }
    val editors: List<GhostCodeEditor> = remember(exercise) {
        start.map { f ->
            createEditor(context, "learn/${exercise.id}/${f.name}", nav.remote, p, codeSize, false).apply {
                setText(f.code)
                isEditable = f.editable
                // Problems are listed in the results; no popups over the code.
                getComponent(EditorDiagnosticTooltipWindow::class.java).isEnabled = false
                subscribeEvent(ContentChangeEvent::class.java) { _, _ ->
                    version++
                    if (diagnostics != null) setDiagnostics(null)
                }
            }
        }
    }
    fun files() = exercise.files.mapIndexed { i, f -> ExerciseFile(f.name, editors[i].text.toString(), f.editable) }
    // Completion sees only this exercise's files and the JDK; ghost text comes from the PC's local model.
    val assists = remember(editors) {
        exercise.files.mapIndexed { i, f -> EditorAssist(editors[i], nav.remote, CodePlace.Learn(f.name) { files() }, scope) { nav.app.prefs.inlineAi.value } }
    }
    DisposableEffect(editors) {
        onDispose {
            if (version != savedVersion) learn.saveDraft(exercise.id, files(), sendToPc = true)
            assists.forEach { it.release() }
            editors.forEach { it.release() }
        }
    }
    LaunchedEffect(p) {
        EditorSupport.applyTheme(p)
        editors.forEach { it.colorScheme = EditorSupport.colors(p); it.ghostColors(p) }
    }
    LaunchedEffect(codeSize) { editors.forEach { it.setTextSize(codeSize) } }
    // Drafts: a moment after typing stops.
    LaunchedEffect(version) {
        if (version == savedVersion) return@LaunchedEffect
        delay(1500)
        learn.saveDraft(exercise.id, files(), sendToPc = true)
        savedVersion = version
    }
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) { if (imeVisible) promptOpen = false }

    fun openSheet(to: Sheet) {
        assists.forEach { it.dismissAll() }
        if (to != Sheet.NONE) { promptOpen = false; editors.forEach { it.hideSoftInput() } }
        sheet = to
    }

    fun showDiagnostics(r: RunResult) {
        exercise.files.forEachIndexed { i, f ->
            val editor = editors[i]
            val mine = r.diagnostics.filter { it.file.substringAfterLast('/') == f.name || (exercise.files.size == 1 && it.file.isBlank()) }
            if (mine.isEmpty()) { editor.setDiagnostics(null); return@forEachIndexed }
            val container = DiagnosticsContainer()
            val content = editor.text
            mine.forEach { d ->
                val line = (d.line - 1).coerceIn(0, content.lineCount - 1)
                val startIndex = content.getCharIndex(line, 0)
                val endIndex = content.getCharIndex(line, content.getColumnCount(line))
                if (endIndex > startIndex) container.addDiagnostic(DiagnosticRegion(startIndex, endIndex, if (d.error) DiagnosticRegion.SEVERITY_ERROR else DiagnosticRegion.SEVERITY_WARNING))
            }
            editor.setDiagnostics(container)
        }
    }

    fun jump(d: LearnDiagnostic) {
        val index = exercise.files.indexOfFirst { it.name == d.file.substringAfterLast('/') }.takeIf { it >= 0 } ?: tab
        tab = index
        sheet = Sheet.NONE
        val editor = editors[index]
        val line = (d.line - 1).coerceIn(0, editor.text.lineCount - 1)
        val col = (d.col - 1).coerceIn(0, editor.text.getColumnCount(line))
        editor.post {
            editor.setSelection(line, col)
            editor.ensurePositionVisible(line, col)
            editor.requestFocus()
            if (exercise.files[index].editable) editor.showSoftInput()
        }
    }

    fun run() {
        if (running || verifying) return
        streakBefore = learn.progress?.streakDays ?: 0
        unitDoneBefore = unitDone(nav, exercise)
        running = true
        runError = null
        verify = null
        verifyError = null
        openSheet(Sheet.RESULT)
        val sent = files()
        learn.saveDraft(exercise.id, sent, sendToPc = false)
        scope.launch {
            when (val a = learn.repo.run(exercise.id, sent)) {
                is LearnAnswer.Ok -> {
                    result = a.value
                    showDiagnostics(a.value)
                    if (a.value.passed) learn.clearDraft(exercise.id)
                }
                is LearnAnswer.Failed -> { result = null; runError = a.error }
            }
            running = false
            // Every run is an attempt in progress (REMOTE.md, Learn).
            learn.reloadProgress()
        }
    }

    fun review() {
        if (running || verifying) return
        streakBefore = learn.progress?.streakDays ?: 0
        unitDoneBefore = unitDone(nav, exercise)
        verifying = true
        verifyError = null
        val sent = files()
        scope.launch {
            when (val a = learn.repo.verify(exercise.id, sent, thorough)) {
                is LearnAnswer.Ok -> {
                    verify = a.value
                    a.value.run?.let { result = it; showDiagnostics(it) }
                    if (a.value.accepted) learn.clearDraft(exercise.id)
                }
                is LearnAnswer.Failed -> verifyError = a.error
            }
            verifying = false
            learn.reloadProgress()
        }
    }

    val assist = assists[tab.coerceIn(0, assists.lastIndex)]
    LaunchedEffect(assists) { assists.forEach { it.onRun = { run() } } }
    LaunchedEffect(sheet, menu) { assists.forEach { it.suspended = sheet != Sheet.NONE || menu } }
    // Back closes what's on top first: the list or ghost text, the menu, a sheet, the task; only then the exercise.
    BackHandler(enabled = assist.visible || assist.ghostShown || menu || sheet != Sheet.NONE || promptOpen) {
        when {
            assist.back() -> {}
            menu -> menu = false
            sheet != Sheet.NONE -> sheet = Sheet.NONE
            else -> promptOpen = false
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
            LearnHeader(exercise.title, listOfNotNull(label, "${exercise.minutes} min", if (passedBefore) (if (viaAi) "Accepted by AI" else "Passed") else null).joinToString("   "),
                onBack = { learn.back() }) {
                IconButton(R.drawable.ic_ellipsis, tint = p.text2) { menu = true }
            }
            // The task, collapsible so the editor gets the room while typing.
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp).clip(RoundedCornerShape(12.dp)).background(p.panel)) {
                Row(Modifier.fillMaxWidth().rowPress { promptOpen = !promptOpen }.padding(horizontal = 14.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt("Task", Size.small, p.text3, FontWeight.Medium)
                    Spacer(Modifier.width(10.dp))
                    if (!promptOpen) Txt(exercise.prompt.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().replace(Regex("[*`#]"), ""), Size.secondary, p.text2, modifier = Modifier.weight(1f))
                    else Spacer(Modifier.weight(1f))
                    Icon(R.drawable.ic_chevron_down, p.text3, 18.dp, Modifier.rotate(if (promptOpen) 180f else 0f))
                }
                AnimatedVisibility(promptOpen, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                    Column(Modifier.fillMaxWidth().heightIn(max = 300.dp).verticalScroll(rememberScrollState()).padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) {
                        Markdown(exercise.prompt, color = p.text, size = Size.secondary)
                        if (exercise.checks.isNotEmpty()) {
                            Spacer(Modifier.height(12.dp))
                            Txt("Checks", Size.small, p.text3, FontWeight.Medium)
                            exercise.checks.forEach { c ->
                                Row(Modifier.padding(top = 6.dp)) {
                                    Txt("–", Size.secondary, p.text3, modifier = Modifier.width(16.dp))
                                    Txt(c.description.ifBlank { c.name }, Size.secondary, p.text2, maxLines = 4)
                                }
                            }
                        }
                    }
                }
            }
            if (exercise.files.size > 1) {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    exercise.files.forEachIndexed { i, f ->
                        Box(Modifier.height(34.dp).clip(RoundedCornerShape(9.dp)).background(if (i == tab) p.c(0xff262626) else p.c(0xff141414)).rowPress { tab = i }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                            Txt(f.name + if (!f.editable) "  read-only" else "", Size.small, if (i == tab) p.text else p.text3, FontWeight.Medium, family = Mono)
                        }
                    }
                }
            } else Spacer(Modifier.height(8.dp))
            Box(Modifier.weight(1f).fillMaxWidth().background(p.canvas)) {
                androidx.compose.runtime.key(tab) {
                    AndroidView({ editors[tab] }, Modifier.fillMaxSize())
                    if (sheet == Sheet.NONE) EditorAssistLayer(assists[tab])
                }
                androidx.compose.animation.AnimatedVisibility(sheet != Sheet.NONE, Modifier.align(Alignment.BottomCenter),
                    enter = slideInVertically { it / 3 } + fadeIn(), exit = slideOutVertically { it / 3 } + fadeOut()) {
                    Column(Modifier.fillMaxWidth().fillMaxHeight(.72f).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(p.c(0xff121212))
                        .clickable(remember { MutableInteractionSource() }, null) {}) {
                        when (sheet) {
                            Sheet.HINT -> HintSheet(nav, exercise, { files() }, result) { sheet = Sheet.NONE }
                            else -> ResultSheet(nav, exercise, running, result, runError, verify, verifying, verifyError, thorough, streakBefore, unitDoneBefore,
                                onThorough = { thorough = it }, onReview = ::review, onHint = { openSheet(Sheet.HINT) }, onClose = { sheet = Sheet.NONE }, onJump = ::jump)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().background(p.panel).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button("Hint", kind = if (sheet == Sheet.HINT) ButtonKind.SECONDARY else ButtonKind.GHOST, icon = R.drawable.ic_lightbulb, height = 40.dp) {
                    openSheet(if (sheet == Sheet.HINT) Sheet.NONE else Sheet.HINT)
                }
                if (result != null && sheet == Sheet.NONE) {
                    Button("Results", kind = ButtonKind.GHOST, height = 40.dp) { openSheet(Sheet.RESULT) }
                }
                Spacer(Modifier.weight(1f))
                if (offline != null) Txt(offline, Size.tiny, p.text3, modifier = Modifier.padding(end = 10.dp))
                Button(if (running) "Running" else "Run", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_play, height = 40.dp, enabled = !running && !verifying && offline == null) { run() }
            }
            if (exercise.files.getOrNull(tab)?.editable != false) SymbolBar { symbol -> assists[tab].symbol(symbol) }
        }
        LearnMenu(menu, listOfNotNull(
            if (exercise.hasSolution) MenuEntry(R.drawable.ic_eye, "Reveal solution") {
                nav.dialog = Dialog.Confirm("Show the solution?", "Trying a hint first usually teaches more. Your code stays as it is.", "Show solution") {
                    learn.saveDraft(exercise.id, files(), sendToPc = true)
                    savedVersion = version
                    learn.open(LearnPage.Solution(exercise.id))
                }
            } else null,
            MenuEntry(R.drawable.ic_undo_2, "Reset to starter code", danger = true) {
                nav.dialog = Dialog.Confirm("Start over?", "Your code for this exercise is replaced with the starter code.", "Reset", danger = true) {
                    exercise.files.forEachIndexed { i, f -> editors[i].setText(f.code) }
                    learn.saveDraft(exercise.id, exercise.files, sendToPc = true)
                    result = null
                    verify = null
                    sheet = Sheet.NONE
                }
            },
        )) { menu = false }
    }
}

@Composable
private fun SheetHeader(icon: Int?, tint: androidx.compose.ui.graphics.Color, title: String, detail: String?, spinning: Boolean = false, onClose: () -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        if (spinning) Spinner(18.dp, p.text2) else if (icon != null) Icon(icon, tint, 20.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Txt(title, Size.name, p.text, FontWeight.Medium)
            if (detail != null) Txt(detail, Size.small, p.text3, maxLines = 2)
        }
        IconButton(R.drawable.ic_x, tint = p.text3, iconSize = 18.dp, onClick = onClose)
    }
}

/** Whether the unit holding [exercise] counts as done in the current progress. */
private fun unitDone(nav: Nav, exercise: Exercise): Boolean {
    val course = nav.learn.course ?: return false
    val unit = course.lessonOfExercise(exercise.id)?.let { course.unitOf(it.id) } ?: return false
    return nav.learn.progress?.units?.get(unit.id) == "done"
}

@Composable
private fun ResultSheet(
    nav: Nav, exercise: Exercise, running: Boolean, result: RunResult?, error: String?,
    verify: VerifyResult?, verifying: Boolean, verifyError: String?, thorough: Boolean, streakBefore: Int, unitDoneBefore: Boolean,
    onThorough: (Boolean) -> Unit, onReview: () -> Unit, onHint: () -> Unit, onClose: () -> Unit, onJump: (LearnDiagnostic) -> Unit,
) {
    val p = pal
    when {
        running -> SheetHeader(null, p.text2, "Running on your PC", "Compiling and checking your code", spinning = true, onClose = onClose)
        // A run or review still going from before, the PC unreachable: calm, not an alarm.
        error != null -> SheetHeader(R.drawable.ic_info, p.text2, "Not run", error, onClose = onClose)
        result == null -> SheetHeader(null, p.text2, "No run yet", "Tap Run to check your code", onClose = onClose)
        else -> {
            val errors = result.diagnostics.count { it.error }
            val passedChecks = result.checks.count { it.passed }
            val accepted = verify?.accepted == true && verify.via == "ai"
            val (icon, tint, title) = when {
                result.passed -> Triple(R.drawable.ic_circle_check, p.green, "Passed!")
                accepted -> Triple(R.drawable.ic_sparkle, p.green, "Accepted by AI review")
                !result.compiled -> Triple(R.drawable.ic_circle_alert, p.red, "Didn't compile")
                result.timedOut -> Triple(R.drawable.ic_circle_alert, p.amber, "Took longer than 10 s")
                result.crashed -> Triple(R.drawable.ic_circle_alert, p.red, "Your code threw an exception")
                else -> Triple(R.drawable.ic_circle_alert, p.amber, if (result.checks.isEmpty()) "Didn't pass" else "$passedChecks of ${result.checks.size} checks passed")
            }
            val detail = when {
                !result.compiled -> if (errors == 1) "1 error" else "$errors errors"
                result.crashed && !result.passed -> "$passedChecks of ${result.checks.size} checks passed   ${result.ms} ms"
                else -> "Ran in ${result.ms} ms"
            }
            if (result.passed || accepted) PassHeader(nav, title, detail, result, onClose)
            else SheetHeader(icon, tint, title, detail, onClose = onClose)
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                if (result.passed || accepted) {
                    Celebrations(nav, exercise, streakBefore, unitDoneBefore)
                    // The next step first: one tap, no scrolling past the details.
                    NextStep(nav, exercise)
                }
                result.diagnostics.forEach { d ->
                    Row(Modifier.fillMaxWidth().rowPress { onJump(d) }.padding(horizontal = 16.dp, vertical = 9.dp), verticalAlignment = Alignment.Top) {
                        Icon(R.drawable.ic_circle_alert, if (d.error) p.red else p.amber, 15.dp, Modifier.padding(top = 2.dp))
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(d.file.substringAfterLast('/').ifBlank { "Main.java" } + ":" + d.line, Size.small, p.text2, family = Mono)
                            Txt(d.message, Size.secondary, p.text, maxLines = 6)
                        }
                    }
                }
                if (result.compiled && result.checks.isNotEmpty()) {
                    val behavior = result.failedBehavior
                    val style = result.failedOverridable
                    val passed = result.checks.filter { it.passed }
                    CheckGroup(exercise, if (style.isEmpty()) "Failed" else "Results that are wrong", behavior, verify)
                    CheckGroup(exercise, "Format and structure", style, verify)
                    CheckGroup(exercise, if (behavior.isEmpty() && style.isEmpty()) null else "Passed", passed, verify)
                } else if (result.checks.isNotEmpty()) {
                    Txt("Checks run once your code compiles.", Size.small, p.text3, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                }
                Output("Output", result.stdout, false)
                Output("Errors", result.stderr, true)

                ReviewCard(result, verify, verifying, verifyError, thorough, onThorough, onReview, onHint)
            }
        }
    }
}

/** The pass moment: a check that lands with a little spring and a haptic tick, once per result. */
@Composable
private fun PassHeader(nav: Nav, title: String, detail: String, result: RunResult, onClose: () -> Unit) {
    val p = pal
    val reduced = learnReducedMotion(nav)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val scale = remember(result) { androidx.compose.animation.core.Animatable(if (reduced) 1f else .4f) }
    val ring = remember(result) { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(result) {
        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        if (!reduced) {
            launch { ring.animateTo(1f, androidx.compose.animation.core.tween(420)) }
            scale.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = .45f, stiffness = 500f))
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(40.dp).graphicsLayer { scaleX = .6f + .4f * ring.value; scaleY = scaleX; alpha = 1f - .55f * ring.value }.clip(RoundedCornerShape(20.dp)).background(p.green.copy(alpha = .22f)))
            Box(Modifier.size(30.dp).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clip(RoundedCornerShape(15.dp)).background(p.green), contentAlignment = Alignment.Center) {
                Icon(R.drawable.ic_check, p.c(0xff0b0b0b), 18.dp)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Txt(title, Size.name, p.text, FontWeight.Medium)
            Txt(detail, Size.small, p.text3, maxLines = 2)
        }
        IconButton(R.drawable.ic_x, tint = p.text3, iconSize = 18.dp, onClick = onClose)
    }
}

/** The streak ticking up and a unit finishing, when this pass did that. */
@Composable
private fun Celebrations(nav: Nav, exercise: Exercise, streakBefore: Int, unitDoneBefore: Boolean) {
    val p = pal
    val learn = nav.learn
    val streak = learn.progress?.streakDays ?: 0
    val unitNow = unitDone(nav, exercise)
    val course = learn.course
    val unit = course?.lessonOfExercise(exercise.id)?.let { course.unitOf(it.id) }
    val reduced = learnReducedMotion(nav)
    if (streak > streakBefore && streak > 0) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(R.drawable.ic_flame, p.amber, 16.dp)
            Spacer(Modifier.width(8.dp))
            androidx.compose.animation.AnimatedContent(streak, label = "streak", transitionSpec = {
                if (reduced) androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(0)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(0))
                else (slideInVertically { it } + fadeIn()) togetherWith (slideOutVertically { -it } + fadeOut())
            }) { n -> Txt(if (n == 1) "1 day streak" else "$n day streak", Size.secondary, p.text2, FontWeight.Medium) }
        }
    }
    if (unitNow && !unitDoneBefore && unit != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(p.green.copy(alpha = .1f)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(R.drawable.ic_graduation_cap, p.green, 18.dp)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Txt("Unit complete", Size.secondary, p.text, FontWeight.Medium)
                Txt(unit.title, Size.small, p.text3, maxLines = 2)
            }
        }
    }
}

/** One group of check results, with a small heading; nothing when the group is empty. */
@Composable
private fun CheckGroup(exercise: Exercise, heading: String?, checks: List<dev.pointbridge.remote.net.CheckResult>, verify: VerifyResult?) {
    if (checks.isEmpty()) return
    val p = pal
    if (heading != null) Txt(heading, Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp))
    checks.forEach { c ->
        val judged = verify != null && c.name in verify.overridable
        val color = when { c.passed -> p.green; c.overridable -> p.amber; else -> p.red }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.Top) {
            Icon(if (c.passed) R.drawable.ic_check else if (c.error) R.drawable.ic_circle_alert else R.drawable.ic_x, color, 15.dp, Modifier.padding(top = 2.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Txt(exercise.checks.firstOrNull { it.name == c.name }?.description?.ifBlank { null } ?: c.name, Size.secondary, if (c.passed) p.text2 else p.text, maxLines = 4)
                if (!c.passed && !c.message.isNullOrBlank()) Txt(c.message, Size.small, if (c.error) p.c(0xffd8a0a0) else p.text3, family = Mono, maxLines = 8)
                if (judged) Txt("Judged by the AI review", Size.tiny, p.text3, modifier = Modifier.padding(top = 3.dp))
            }
        }
    }
}

/**
 * The AI review: on a pass, feedback only; when only format or structure checks failed, a review that may accept the
 * approach. A failed behavior check can't be overruled, so then it says so and points at hints instead.
 */
@Composable
private fun ReviewCard(
    result: RunResult, verify: VerifyResult?, verifying: Boolean, verifyError: String?, thorough: Boolean,
    onThorough: (Boolean) -> Unit, onReview: () -> Unit, onHint: () -> Unit,
) {
    val p = pal
    val plate = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp).clip(RoundedCornerShape(12.dp)).background(p.panel)
    if (verify != null) {
        Column(plate.padding(14.dp)) {
            val (label, color) = when {
                verify.via == "checks" || result.passed -> "AI feedback" to p.text3
                verify.accepted -> "Accepted by AI review" to p.green
                verify.verdict == "unsure" -> "The AI isn't sure" to p.amber
                else -> "Not accepted" to p.amber
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(R.drawable.ic_sparkle, color, 14.dp)
                Spacer(Modifier.width(8.dp))
                Txt(label, Size.small, color, FontWeight.Medium)
            }
            if (verify.summary.isNotBlank()) { Spacer(Modifier.height(6.dp)); Markdown(verify.summary, color = p.text, size = Size.secondary) }
            if (verify.feedback.isNotBlank()) { Spacer(Modifier.height(8.dp)); Markdown(verify.feedback, size = Size.secondary) }
            if (verify.overridable.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Txt("The review judged: " + verify.overridable.joinToString(", "), Size.small, p.text3, maxLines = 4)
            }
            if (!verify.accepted && verify.run?.failedBehavior?.isNotEmpty() == true) {
                Spacer(Modifier.height(8.dp))
                Txt("A check about your results still fails, and the AI can't overrule that.", Size.small, p.text3, maxLines = 3)
            }
        }
        return
    }
    val canReview = result.passed || result.reviewable
    Column(plate.padding(12.dp)) {
        when {
            verifying -> Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(16.dp, p.text2)
                Spacer(Modifier.width(10.dp))
                Txt("The AI is reviewing your approach, usually 5 to 60 s", Size.secondary, p.text2, maxLines = 2)
            }
            canReview -> {
                if (!result.passed) {
                    Txt("Only format or structure checks failed. Solved it another way? An AI review can accept your approach.", Size.small, p.text3, maxLines = 3)
                    Spacer(Modifier.height(10.dp))
                }
                Segmented(listOf("Quick", "Thorough (slower)"), if (thorough) 1 else 0, height = 36.dp) { onThorough(it == 1) }
                Spacer(Modifier.height(10.dp))
                Button(if (result.passed) "Get feedback on my approach" else "Ask AI to verify my approach", Modifier.fillMaxWidth(), icon = R.drawable.ic_sparkle, onClick = onReview)
            }
            else -> {
                val why = when {
                    !result.compiled -> "Fix the compile errors first, then run again."
                    result.timedOut -> "Your code ran past the 10 s limit. Look for a loop that never ends."
                    result.crashed || result.checks.any { it.error } -> "Your code threw an exception during a check. The message above names the line."
                    else -> "A check about your results failed. An AI review can't overrule that: the code has to produce the right results."
                }
                Txt(why, Size.small, p.text3, maxLines = 3)
                Spacer(Modifier.height(10.dp))
                Button("Show a hint", Modifier.fillMaxWidth(), icon = R.drawable.ic_lightbulb, onClick = onHint)
            }
        }
        verifyError?.let { Spacer(Modifier.height(8.dp)); Txt(it, Size.small, p.text2, maxLines = 4) }
    }
}

@Composable
private fun Output(label: String, text: String, err: Boolean) {
    if (text.isBlank()) return
    val p = pal
    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 6.dp)) {
        Txt(label, Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 2.dp, bottom = 6.dp))
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.codePlate).horizontalScroll(rememberScrollState()).padding(12.dp)) {
            Txt(text.trimEnd().take(20_000), Size.code, if (err) p.c(0xffd8a0a0) else p.c(0xffc8c8c8), family = Mono, maxLines = 400)
        }
    }
}

@Composable
private fun NextStep(nav: Nav, exercise: Exercise) {
    val learn = nav.learn
    val course = learn.course ?: return
    val progress = learn.progress ?: return
    val next = LearnPlan.afterExercise(course, progress, exercise.id)
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button("Back to the plan", Modifier.weight(1f)) { learn.home() }
        when (next?.first) {
            "exercise" -> Button("Next exercise", Modifier.weight(1f), kind = ButtonKind.PRIMARY) { learn.replace(LearnPage.Exercise(next.second)) }
            "lesson" -> Button("Next lesson", Modifier.weight(1f), kind = ButtonKind.PRIMARY) { learn.replace(LearnPage.Lesson(next.second)) }
            else -> {}
        }
    }
}

@Composable
private fun HintSheet(nav: Nav, exercise: Exercise, files: () -> List<ExerciseFile>, result: RunResult?, onClose: () -> Unit) {
    val p = pal
    val learn = nav.learn
    val scope = rememberCoroutineScope()
    // Everything revealed before comes back at once; opening the sheet shows at least the first hint.
    val saved = remember(exercise.id) { learn.hints(exercise.id) }
    var shown by remember(exercise.id) { mutableIntStateOf(maxOf(saved.first, if (exercise.hints.isEmpty()) 0 else 1).coerceAtMost(exercise.hints.size)) }
    var aiHints by remember(exercise.id) { mutableStateOf(saved.second) }
    var asking by remember { mutableStateOf(false) }
    var aiError by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    LaunchedEffect(exercise.id) { if (shown > saved.first) learn.saveHints(exercise.id, shown, aiHints) }
    // A new hint lands at the bottom: bring it into view (reopening starts at the latest one too).
    LaunchedEffect(shown, aiHints.size, asking) { scroll.animateScrollTo(scroll.maxValue) }
    SheetHeader(R.drawable.ic_lightbulb, p.amber, "Hints", if (exercise.hints.isEmpty()) null else "$shown of ${exercise.hints.size} written hints", onClose = onClose)
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(start = 14.dp, end = 14.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        exercise.hints.take(shown).forEachIndexed { i, h ->
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.panel).padding(14.dp)) {
                Txt("Hint ${i + 1}", Size.small, p.text3, FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Markdown(h, color = p.text, size = Size.secondary)
            }
        }
        if (shown < exercise.hints.size) Button("Show the next hint", Modifier.fillMaxWidth()) {
            shown++
            learn.saveHints(exercise.id, shown, aiHints)
        }
        else {
            aiHints.forEachIndexed { i, hint ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.panel).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(R.drawable.ic_sparkle, p.text3, 14.dp)
                        Spacer(Modifier.width(8.dp))
                        Txt(if (aiHints.size == 1) "AI hint about your code" else "AI hint ${i + 1}", Size.small, p.text3, FontWeight.Medium)
                    }
                    Spacer(Modifier.height(6.dp))
                    Markdown(hint, color = p.text, size = Size.secondary)
                }
            }
            if (asking) Row(Modifier.padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Spinner(16.dp, p.text2)
                Spacer(Modifier.width(10.dp))
                Txt("Looking at your code", Size.secondary, p.text2)
            } else Button(if (aiHints.isEmpty()) "Ask AI for a hint" else "Ask for another hint", Modifier.fillMaxWidth(), icon = R.drawable.ic_sparkle, enabled = offlineHint(nav) == null) {
                asking = true
                aiError = null
                scope.launch {
                    when (val a = learn.repo.hint(exercise.id, files(), result)) {
                        is LearnAnswer.Ok -> {
                            // The PC keeps the hint with the exercise too; this keeps it here right away.
                            aiHints = (aiHints + a.value.ifBlank { "No hint came back. Try running your code first." }).takeLast(10)
                            learn.saveHints(exercise.id, shown, aiHints)
                        }
                        is LearnAnswer.Failed -> aiError = a.error
                    }
                    asking = false
                }
            }
            aiError?.let { Txt(it, Size.small, p.amber, maxLines = 3) }
        }
    }
}
