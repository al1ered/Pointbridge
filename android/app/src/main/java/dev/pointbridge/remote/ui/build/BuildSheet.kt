package dev.pointbridge.remote.ui.build

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.BuildConfig
import dev.pointbridge.remote.net.BuildProblem
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.ToastKind
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.Field
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import kotlinx.coroutines.delay
import org.json.JSONObject

@Composable
fun BuildOverlay(nav: Nav) {
    AnimatedVisibility(nav.buildOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
        Box(slideFrom(y = 36.dp)) { BuildScreen(nav) }
    }
}

private fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 60) "${s / 60}:" + (s % 60).toString().padStart(2, '0') else "$s s"
}

/** Build configurations on the PC: run or stop one, follow its output, read its problems, hand failures to agents. */
@Composable
private fun BuildScreen(nav: Nav) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val lines by nav.remote.buildLines.collectAsState()
    val problems by nav.remote.buildProblems.collectAsState()
    val build = snapshot?.build
    LaunchedEffect(Unit) { nav.remote.followBuild() }
    // A new build's output replaces the last one's.
    var seenStart by remember { mutableLongStateOf(build?.running?.startedAt ?: 0L) }
    LaunchedEffect(build?.running?.startedAt) {
        val started = build?.running?.startedAt ?: return@LaunchedEffect
        if (started != seenStart) { seenStart = started; nav.remote.clearBuildOutput() }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (build?.running != null) LaunchedEffect(build.running.startedAt) { while (true) { now = System.currentTimeMillis(); delay(1000) } }
    var tab by remember { mutableStateOf(0) }
    val last = build?.last

    Column(Modifier.fillMaxSize().background(p.bg).clickable(remember { MutableInteractionSource() }, null) {}) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp) { nav.buildOpen = false }
            Column(Modifier.weight(1f)) {
                Txt("Build", Size.name, p.text, FontWeight.Medium)
                Txt(listOfNotNull(build?.tool?.replaceFirstChar { it.uppercase() }, build?.jdk?.substringAfterLast('/')).joinToString("   ").ifEmpty { "No build tool found" }, Size.small, p.text3)
            }
        }
        if (build == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("Update Pointbridge on the PC to run builds") }
            return@Column
        }

        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val running = build.running
            // Status: what's running, or how the last build went.
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.panel).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                when {
                    running != null -> {
                        Spinner(16.dp, p.green)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(running.name, Size.body, p.text, FontWeight.Medium)
                            Txt("Running for " + duration(now - running.startedAt), Size.small, p.text3)
                        }
                        Button("Stop", kind = ButtonKind.DANGER, icon = R.drawable.ic_square, height = 38.dp) { nav.run("/v1/build/stop", quiet = true) }
                    }
                    last != null -> {
                        Icon(if (last.ok) R.drawable.ic_circle_check else if (last.stopped) R.drawable.ic_square else R.drawable.ic_circle_alert, if (last.ok) p.green else if (last.stopped) p.text3 else p.red, 18.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Txt(last.name + if (last.ok) " succeeded" else if (last.stopped) " stopped" else " failed", Size.body, p.text, FontWeight.Medium)
                            val detail = if (last.ok) "in " + duration(last.endedAt - last.startedAt)
                            else (if (last.problems > 0) "${last.problems} " + (if (last.problems == 1) "problem" else "problems") else "exit code ${last.exit}") + " after " + duration(last.endedAt - last.startedAt)
                            Txt(detail, Size.small, p.text3)
                        }
                    }
                    else -> Txt("Nothing has been built yet.", Size.secondary, p.text3)
                }
            }
            // Configurations, one tap to run.
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                build.configs.forEach { c ->
                    ConfigChip(c, running?.config == c.id, enabled = running == null,
                        onRemove = if (c.custom) ({
                            nav.dialog = Dialog.Confirm("Remove “${c.name}”?", c.command, "Remove", danger = true) {
                                nav.run("/v1/build/config/remove", JSONObject().put("id", c.id))
                            }
                        }) else null,
                    ) {
                        nav.run("/v1/build/run", JSONObject().put("config", c.id), quiet = true) { if (it.ok) { nav.remote.clearBuildOutput(); tab = 0 } }
                    }
                }
            }
            // A one-off command, e.g. ./gradlew clean build, run like a configuration.
            var command by remember { mutableStateOf("") }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Field(command, { command = it }, Modifier.weight(1f), placeholder = if (build.tool == "gradle") "Gradle tasks, e.g. clean build --info" else "A command to run", mono = true)
                Spacer(Modifier.width(6.dp))
                IconButton(R.drawable.ic_save, tint = if (command.isNotBlank()) p.text2 else p.text4, iconSize = 18.dp, enabled = command.isNotBlank()) {
                    nav.dialog = Dialog.SaveBuildShortcut(command.trim())
                }
                Spacer(Modifier.width(2.dp))
                Button("Run", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_play, enabled = command.isNotBlank() && running == null) {
                    val text = command.trim()
                    nav.run("/v1/build/run", JSONObject().put("command", text), quiet = true) { if (it.ok) { nav.remote.clearBuildOutput(); tab = 0; command = "" } }
                }
            }
            val (resolved, problem) = remember(command, build.prefix) { dev.pointbridge.remote.net.BuildCommand.resolve(command, build.prefix) }
            if (command.isNotBlank()) Txt(problem ?: ("runs " + resolved), Size.small, if (problem != null) p.red else p.text3, family = Mono, maxLines = 2, modifier = Modifier.padding(horizontal = 4.dp))
            Segmented(listOf("Output", if (problems.isEmpty()) "Problems" else "Problems  ${problems.size}"), tab, height = 38.dp) { tab = it }
        }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (tab == 0) Output(lines.map { it.text to it.err }) else Problems(nav, problems)
        }
        Spacer(Modifier.navigationBarsPadding())
    }
}

@Composable
private fun ConfigChip(c: BuildConfig, running: Boolean, enabled: Boolean, onRemove: (() -> Unit)?, onRun: () -> Unit) {
    val p = pal
    Row(
        Modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(if (running) p.c(0xff2a2a2a) else p.c(0xff1c1c1c))
            .then(if (enabled) Modifier.rowPress(onLongClick = onRemove, onClick = onRun) else Modifier).padding(start = 12.dp, end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (running) Spinner(14.dp, p.green) else Icon(R.drawable.ic_play, if (enabled) p.text2 else p.text4, 15.dp)
        Spacer(Modifier.width(9.dp))
        Column {
            Txt(c.name, Size.secondary, if (enabled || running) p.text else p.text3, FontWeight.Medium)
            Txt(c.command, Size.tiny, p.text3, family = Mono)
        }
    }
}

@Composable
private fun Output(lines: List<Pair<String, Boolean>>) {
    val p = pal
    val state = rememberLazyListState()
    // Follow the end while the reader is near it.
    LaunchedEffect(lines.size) {
        val lastVisible = state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        if (lines.isNotEmpty() && lastVisible >= state.layoutInfo.totalItemsCount - 3) state.scrollToItem(lines.lastIndex)
    }
    if (lines.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No output yet") }
        return
    }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 12.dp).clip(RoundedCornerShape(12.dp)).background(p.codePlate), state = state,
        contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp)) {
        items(lines.size) { i ->
            val (text, err) = lines[i]
            val color = when {
                text.startsWith("BUILD SUCCESSFUL") -> p.green
                text.startsWith("BUILD FAILED") || text.startsWith("FAILURE") || text.contains(": error:") || text.startsWith("e: ") -> p.red
                text.contains("warning:") || text.startsWith("w: ") -> p.amber
                text.startsWith("> Task") -> p.text2
                err -> p.c(0xffd8a0a0)
                else -> p.c(0xffc8c8c8)
            }
            Txt(text.ifEmpty { " " }, Size.code, color, family = Mono, maxLines = 6)
        }
    }
}

@Composable
private fun Problems(nav: Nav, problems: List<BuildProblem>) {
    val p = pal
    if (problems.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("No problems") }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        items(problems) { pr ->
            Row(
                Modifier.fillMaxWidth().rowPress { pr.path?.let { nav.buildOpen = false; nav.openFile(it) } }.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(if (pr.severity == "error") R.drawable.ic_circle_alert else R.drawable.ic_info, if (pr.severity == "error") p.red else p.amber, 16.dp, Modifier.padding(top = 2.dp))
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    if (pr.path != null) Txt(pr.path + (if (pr.line > 0) ":${pr.line}" else ""), Size.small, p.text2, family = Mono)
                    Txt(pr.message, Size.secondary, p.text, maxLines = 8)
                }
            }
        }
    }
}
