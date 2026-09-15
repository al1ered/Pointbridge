package dev.pointbridge.remote.ui.learn

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.CodePlace
import dev.pointbridge.remote.net.ExerciseFile
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.RunResult
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.explorer.EditorAssist
import dev.pointbridge.remote.ui.explorer.EditorAssistLayer
import dev.pointbridge.remote.ui.explorer.EditorSupport
import dev.pointbridge.remote.ui.explorer.ghostColors
import dev.pointbridge.remote.ui.explorer.SymbolBar
import dev.pointbridge.remote.ui.explorer.createEditor
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.Nav
import io.github.rosemoe.sora.event.ContentChangeEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A scratch Main.java to try anything: run it on the PC with optional input. Kept on this phone. */
@Composable
fun PlaygroundScreen(nav: Nav) {
    val p = pal
    val learn = nav.learn
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val codeSize by nav.app.prefs.codeSize.collectAsState()
    val offline = offlineHint(nav)
    var version by remember { mutableLongStateOf(0L) }
    var running by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<RunResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var showOutput by remember { mutableStateOf(false) }
    var stdinOpen by remember { mutableStateOf(learn.playgroundStdin.isNotEmpty()) }
    var stdin by remember { mutableStateOf(learn.playgroundStdin) }

    val editor = remember {
        createEditor(context, "learn/playground/Main.java", nav.remote, p, codeSize, false).apply {
            setText(learn.playground)
            subscribeEvent(ContentChangeEvent::class.java) { _, _ -> version++ }
        }
    }
    val assist = remember(editor) {
        EditorAssist(editor, nav.remote, CodePlace.Learn("Main.java") { listOf(ExerciseFile("Main.java", editor.text.toString())) }, scope) { nav.app.prefs.inlineAi.value }
    }
    DisposableEffect(editor) { onDispose { learn.playground = editor.text.toString(); assist.release(); editor.release() } }
    LaunchedEffect(p) { EditorSupport.applyTheme(p); editor.colorScheme = EditorSupport.colors(p); editor.ghostColors(p) }
    LaunchedEffect(codeSize) { editor.setTextSize(codeSize) }
    LaunchedEffect(version) { if (version > 0) { delay(800); learn.playground = editor.text.toString() } }
    LaunchedEffect(stdin) { learn.playgroundStdin = stdin }

    fun run() {
        if (running) return
        running = true
        error = null
        showOutput = true
        assist.dismissAll()
        editor.hideSoftInput()
        scope.launch {
            when (val a = learn.repo.playground(listOf(ExerciseFile("Main.java", editor.text.toString())), stdin)) {
                is LearnAnswer.Ok -> result = a.value
                is LearnAnswer.Failed -> { result = null; error = a.error }
            }
            running = false
        }
    }

    LaunchedEffect(assist) { assist.onRun = { if (offline == null) run() } }
    LaunchedEffect(showOutput) { assist.suspended = showOutput }
    // Back closes the list or ghost text, then the output, then the input field; only then the playground.
    BackHandler(enabled = assist.visible || assist.ghostShown || showOutput) {
        if (!assist.back()) showOutput = false
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))) {
        LearnHeader("Playground", "Main.java runs on your PC", onBack = { learn.back() }) {
            IconButton(R.drawable.ic_undo_2, tint = p.text3, iconSize = 18.dp) { editor.setText(dev.pointbridge.remote.ui.learn.LearnState.PLAYGROUND) }
        }
        if (stdinOpen) {
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
                Txt("Input", Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp, bottom = 4.dp))
                Field(stdin, { stdin = it }, Modifier.focusRequester(focus), placeholder = "What System.in reads, one value per line", singleLine = false, minHeight = 44.dp, mono = true)
            }
            LaunchedEffect(Unit) { if (stdin.isEmpty()) runCatching { focus.requestFocus() } }
        }
        Box(Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp).background(p.canvas)) {
            AndroidView({ editor }, Modifier.fillMaxSize())
            if (!showOutput) EditorAssistLayer(assist)
            androidx.compose.animation.AnimatedVisibility(showOutput, Modifier.align(Alignment.BottomCenter), enter = slideInVertically { it / 3 } + fadeIn(), exit = slideOutVertically { it / 3 } + fadeOut()) {
                Column(Modifier.fillMaxWidth().fillMaxHeight(.6f).clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(p.c(0xff121212))
                    .clickable(remember { MutableInteractionSource() }, null) {}) {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val r = result
                        when {
                            running -> { Spinner(18.dp, p.text2); Spacer(Modifier.width(10.dp)); Txt("Running on your PC", Size.name, p.text, FontWeight.Medium, Modifier.weight(1f)) }
                            error != null -> { Icon(R.drawable.ic_circle_alert, p.amber, 20.dp); Spacer(Modifier.width(10.dp)); Txt(error!!, Size.secondary, p.text, modifier = Modifier.weight(1f), maxLines = 3) }
                            r == null -> Spacer(Modifier.weight(1f))
                            !r.compiled -> { Icon(R.drawable.ic_circle_alert, p.red, 20.dp); Spacer(Modifier.width(10.dp)); Txt("Didn't compile", Size.name, p.text, FontWeight.Medium, Modifier.weight(1f)) }
                            r.timedOut -> { Icon(R.drawable.ic_circle_alert, p.amber, 20.dp); Spacer(Modifier.width(10.dp)); Txt("Stopped after 10 s", Size.name, p.text, FontWeight.Medium, Modifier.weight(1f)) }
                            else -> {
                                Icon(if (r.exitCode == 0 || r.exitCode == null) R.drawable.ic_circle_check else R.drawable.ic_circle_alert, if (r.exitCode == 0 || r.exitCode == null) p.green else p.amber, 20.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Txt(if (r.exitCode == 0 || r.exitCode == null) "Finished" else "Exited with ${r.exitCode}", Size.name, p.text, FontWeight.Medium)
                                    Txt("Ran in ${r.ms} ms", Size.small, p.text3)
                                }
                            }
                        }
                        IconButton(R.drawable.ic_x, tint = p.text3, iconSize = 18.dp) { showOutput = false }
                    }
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        result?.let { r ->
                            r.diagnostics.forEach { d ->
                                Txt("Main.java:${d.line}  ${d.message}", Size.small, if (d.error) p.red else p.amber, family = Mono, maxLines = 6, modifier = Modifier.padding(bottom = 6.dp))
                            }
                            val text = (r.stdout + (if (r.stderr.isNotBlank()) "\n" + r.stderr else "")).trimEnd()
                            if (text.isNotEmpty()) Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(p.codePlate).horizontalScroll(rememberScrollState()).padding(12.dp)) {
                                Txt(text.take(20_000), Size.code, p.c(0xffc8c8c8), family = Mono, maxLines = 400)
                            } else if (r.compiled) Txt("No output", Size.small, p.text3)
                        }
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().background(p.panel).padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(if (stdinOpen) "Hide input" else "Input", kind = ButtonKind.GHOST, height = 40.dp) { stdinOpen = !stdinOpen }
            if (result != null && !showOutput) Button("Output", kind = ButtonKind.GHOST, height = 40.dp) { showOutput = true }
            Spacer(Modifier.weight(1f))
            if (offline != null) Txt(offline, Size.tiny, p.text3, modifier = Modifier.padding(end = 10.dp))
            Button(if (running) "Running" else "Run", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_play, height = 40.dp, enabled = !running && offline == null) { run() }
        }
        SymbolBar { s -> assist.symbol(s) }
    }
}
