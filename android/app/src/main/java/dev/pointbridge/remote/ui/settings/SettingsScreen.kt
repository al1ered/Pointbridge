package dev.pointbridge.remote.ui.settings

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.BuildConfig
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Link
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Segmented
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.theme.Mono
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.THEMES
import dev.pointbridge.remote.ui.theme.Theme
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.themeById
import org.json.JSONObject

private val BACKDROPS = listOf("gravity" to "Gravity", "smoke" to "Smoke", "grain" to "Grain", "contours" to "Contours", "plain" to "Plain")
private val SOUNDS = listOf("off" to "Off", "quiet" to "Quiet", "normal" to "Normal")
private val PROCESS_VIEWS = listOf("collapsed" to "Collapsed", "expanded" to "Expanded", "hidden" to "Hidden")

@Composable
fun SettingsScreen(nav: Nav) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val link by nav.remote.link.collectAsState()
    val pairing by nav.remote.pairing.collectAsState()
    val phoneTheme by nav.app.prefs.theme.collectAsState()
    val notifications by nav.app.prefs.notifications.collectAsState()
    val background by nav.app.prefs.background.collectAsState()
    val inlineAi by nav.app.prefs.inlineAi.collectAsState()

    // Values sent to the PC but not yet echoed back in a snapshot, so controls don't flick back.
    val pending = remember { mutableStateMapOf<String, Any>() }
    val settings = snapshot?.settings
    LaunchedEffect(settings) {
        if (settings == null) return@LaunchedEffect
        val current = mapOf("theme" to settings.theme, "backdrop" to settings.backdrop, "sounds" to settings.sounds,
            "reducedMotion" to settings.reducedMotion, "isolateRuns" to settings.isolateRuns, "discussionRounds" to settings.discussionRounds,
            "budget" to settings.budget, "nativeDefault" to settings.nativeDefault,
            "processView" to settings.processView, "sessionChrome" to settings.sessionChrome,
            "sessionView" to settings.sessionView)
        pending.keys.filter { current[it] == pending[it] }.forEach { pending.remove(it) }
    }
    fun set(key: String, value: Any) {
        pending[key] = value
        nav.run("/v1/settings", JSONObject().put(key, value), quiet = true) { if (!it.ok) pending.remove(key) }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Txt("Settings", Size.title, p.text, FontWeight.Medium)
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Section("Connection") {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(R.drawable.ic_monitor, p.text2, 22.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Txt(pairing?.name ?: "No PC", Size.name, p.text, FontWeight.Medium)
                        Spacer(Modifier.height(2.dp))
                        val (status, color) = when (val l = link) {
                            is Link.Online -> "Connected over " + l.host to p.green
                            is Link.Connecting -> (l.error ?: "Connecting…") to p.amber
                            is Link.Refused -> "Pairing was reset on the PC" to p.red
                            Link.Unpaired -> "Not paired" to p.text3
                        }
                        Txt(status, Size.small, color, maxLines = 2)
                    }
                }
                Hairline(color = p.hairline)
                Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (link !is Link.Online) Button("Reconnect", Modifier.weight(1f), icon = R.drawable.ic_refresh_cw) { nav.remote.retry() }
                    Button("Unpair", Modifier.weight(1f), kind = ButtonKind.DANGER, icon = R.drawable.ic_unplug) {
                        nav.dialog = Dialog.Confirm("Unpair this phone?", "You'll need to scan the code in Pointbridge again to reconnect.", "Unpair", danger = true) {
                            nav.remote.unpair()
                            nav.app.prefs.clearMarks()
                            nav.app.syncService()
                        }
                    }
                }
            }

            Section("This phone") {
                ThemeRow("Theme", phoneTheme, follow = settings?.theme?.let(::themeById)) { nav.dialog = Dialog.ThemePicker(phone = true) }
                Hairline(color = p.hairline)
                Setting("Notifications", "Agent replies and finished runs while the app is closed") {
                    Segmented(listOf("Off", "On"), if (notifications) 1 else 0) { nav.app.prefs.setNotifications(it == 1) }
                }
                Hairline(color = p.hairline)
                Setting("Stay connected in the background", "Keeps a quiet notification so updates keep arriving") {
                    Segmented(listOf("Off", "On"), if (background) 1 else 0) {
                        nav.app.prefs.setBackground(it == 1)
                        nav.app.syncService()
                    }
                }
                Hairline(color = p.hairline)
                Setting("AI code suggestions", "Grey text from your PC's local model while you type code. The PC's own AI completion setting still applies") {
                    Segmented(listOf("Off", "On"), if (inlineAi) 1 else 0) { nav.app.prefs.setInlineAi(it == 1) }
                }
            }

            val snap = snapshot
            // Claude mode: the project is a list of Claude Code sessions, so the team's own settings have nothing to act on.
            val claudeMode = snap?.claudeMode == true
            if (snap != null && snap.modeCapable) {
                Section(snap.project.name) {
                    Setting("Mode", if (claudeMode) "A list of Claude Code sessions, each one claude running in a folder. No coworking." else "A team of agents in bubbles, with jobs, plans and reports.") {
                        Segmented(listOf("Team", "Claude"), if (claudeMode) 1 else 0, icons = listOf(R.drawable.ic_network, R.drawable.ic_layers)) { picked ->
                            val want = if (picked == 1) "claude" else "team"
                            when {
                                want == snap.mode -> Unit
                                // The PC refuses the switch mid-turn, in these words.
                                snap.run.busy -> nav.toast("Something is running. Stop it or wait for it to finish before switching modes.", dev.pointbridge.remote.ui.ToastKind.WARN)
                                else -> nav.run("/v1/mode", JSONObject().put("mode", want))
                            }
                        }
                    }
                    Hairline(color = p.hairline)
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.Top) {
                        Icon(R.drawable.ic_info, p.text4, 15.dp, Modifier.padding(top = 1.dp))
                        Spacer(Modifier.width(10.dp))
                        Txt("A project keeps its team while it is in Claude mode, and its sessions while it is in Team mode.", Size.small, p.text3, maxLines = 3)
                    }
                }
            }

            if (settings != null) {
                Section("Pointbridge on " + (pairing?.name ?: "your PC")) {
                    ThemeRow("Theme", settings.theme, follow = null) { nav.dialog = Dialog.ThemePicker(phone = false) }
                    // No canvas in Claude mode, so nothing to put behind one.
                    if (!claudeMode) {
                        Hairline(color = p.hairline)
                        Setting("Canvas backdrop") {
                            val value = (pending["backdrop"] as? String) ?: settings.backdrop
                            Segmented(BACKDROPS.map { it.second }, BACKDROPS.indexOfFirst { it.first == value }.coerceAtLeast(0)) { set("backdrop", BACKDROPS[it].first) }
                        }
                    }
                    Hairline(color = p.hairline)
                    Setting("Sounds") {
                        val value = (pending["sounds"] as? String) ?: settings.sounds
                        Segmented(SOUNDS.map { it.second }, SOUNDS.indexOfFirst { it.first == value }.coerceAtLeast(0)) { set("sounds", SOUNDS[it].first) }
                    }
                    Hairline(color = p.hairline)
                    Setting("Motion") {
                        val reduced = (pending["reducedMotion"] as? Boolean) ?: settings.reducedMotion
                        Segmented(listOf("Full", "Reduced"), if (reduced) 1 else 0, icons = listOf(R.drawable.ic_sparkles, R.drawable.ic_square)) { set("reducedMotion", it == 1) }
                    }
                    if (!claudeMode) {
                        Hairline(color = p.hairline)
                        Setting("Team runs work in") {
                            val isolated = (pending["isolateRuns"] as? Boolean) ?: settings.isolateRuns
                            Segmented(listOf("Isolated worktree", "Project folder"), if (isolated) 0 else 1, icons = listOf(R.drawable.ic_git_branch, R.drawable.ic_folder)) { set("isolateRuns", it == 0) }
                        }
                    }
                    if (!claudeMode && settings.nativeDefault != null) {
                        Hairline(color = p.hairline)
                        Setting("New Claude agents", "Native runs Claude Code as it is: its own session, memory, skills and / commands") {
                            val value = (pending["nativeDefault"] as? Boolean) ?: settings.nativeDefault
                            Segmented(listOf("Wrapped", "Native"), if (value) 1 else 0, icons = listOf(R.drawable.ic_layers, R.drawable.ic_square_terminal)) { set("nativeDefault", it == 1) }
                        }
                    }
                    // Budget mode swaps a wrapped turn's model; a session runs the CLI as the user set it up.
                    if (!claudeMode && "limits" in snapshot?.caps.orEmpty()) {
                        Hairline(color = p.hairline)
                        Setting("Claude spending", "Budget mode runs every Claude turn as sonnet, thinking at most at xhigh") {
                            val budget = (pending["budget"] as? Boolean) ?: settings.budget
                            Segmented(listOf("Full", "Budget"), if (budget) 1 else 0, icons = listOf(R.drawable.ic_sparkles, R.drawable.ic_square)) { set("budget", it == 1) }
                        }
                    }
                    if (!claudeMode) {
                        Hairline(color = p.hairline)
                        Setting("Bubble discussions") {
                            val rounds = (pending["discussionRounds"] as? Int) ?: settings.discussionRounds
                            Segmented(listOf("Direct", "1 round", "2 rounds"), rounds.coerceIn(0, 2)) { set("discussionRounds", it) }
                        }
                    }
                    // Claude mode: how much of Pointbridge is drawn around a session's terminal, here and on
                    // the PC — it is one setting, so switching it on the phone switches it on both.
                    if (claudeMode && settings.sessionView != null) {
                        Hairline(color = p.hairline)
                        Setting("New sessions open as", "A chat here, or Claude Code's own screen in a terminal") {
                            val view = (pending["sessionView"] as? String) ?: settings.sessionView
                            Segmented(listOf("Chat", "Terminal"), if (view == "terminal") 1 else 0) {
                                set("sessionView", if (it == 1) "terminal" else "chat")
                            }
                        }
                    }
                    if (claudeMode && settings.sessionChrome != null) {
                        Hairline(color = p.hairline)
                        Setting("Session terminal", "The wrapper's toolbar and menus, or the bare screen") {
                            val wrapped = (pending["sessionChrome"] as? Boolean) ?: settings.sessionChrome
                            Segmented(listOf("Wrapped", "Plain"), if (wrapped) 0 else 1) { set("sessionChrome", it == 0) }
                        }
                    }
                    if (settings.processView != null) {
                        Hairline(color = p.hairline)
                        Setting(if (claudeMode) "Session work in chats" else "Agent work in chats", "What ran during a turn, under the messages") {
                            val value = (pending["processView"] as? String) ?: settings.processView
                            Segmented(PROCESS_VIEWS.map { it.second }, PROCESS_VIEWS.indexOfFirst { it.first == value }.coerceAtLeast(0)) { set("processView", PROCESS_VIEWS[it].first) }
                        }
                    }
                }
            }

            Section("Learn") {
                LearnRow(nav)
            }

            Section("About") {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Txt("Pointbridge for Android", Size.body, p.text2, modifier = Modifier.weight(1f))
                    Txt(BuildConfig.VERSION_NAME, Size.small, p.text3, family = Mono)
                }
                snapshot?.project?.let {
                    Hairline(color = p.hairline)
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        Txt("Project", Size.body, p.text2)
                        Spacer(Modifier.height(4.dp))
                        Txt(it.path, Size.small, p.text3, family = Mono, maxLines = 3)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable ColumnScope.() -> Unit) {
    val p = pal
    Txt(title, Size.small, p.text3, FontWeight.Medium, Modifier.padding(start = 4.dp, top = 18.dp, bottom = 8.dp))
    val shape = RoundedCornerShape(14.dp)
    Column(Modifier.fillMaxWidth().clip(shape).background(p.panel), content = content)
}

@Composable
private fun Setting(title: String, subtitle: String? = null, control: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp)) {
        Txt(title, Size.body, pal.text)
        if (subtitle != null) {
            Spacer(Modifier.height(2.dp))
            Txt(subtitle, Size.small, pal.text3, maxLines = 2)
        }
        Spacer(Modifier.height(12.dp))
        control()
    }
}

/** A theme's swatches: canvas, text and three accents drawn in the theme's own colours. */
@Composable
fun ThemeSwatches(theme: Theme) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf(theme.canvas, theme.text, theme.syntax[0], theme.syntax[3], theme.blue).forEach {
            Box(Modifier.size(12.dp).clip(CircleShape).background(Color(0xff000000.toInt() or it)))
        }
    }
}

/** The active theme; tapping opens the theme list. [follow] is the PC's theme when this row can follow it (value null). */
@Composable
private fun ThemeRow(title: String, selected: String?, follow: Theme?, onOpen: () -> Unit) {
    val p = pal
    val shown = if (selected == null) follow ?: THEMES[0] else themeById(selected)
    Row(Modifier.fillMaxWidth().rowPress(onClick = onOpen).padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Txt(title, Size.body, p.text)
            Spacer(Modifier.height(2.dp))
            Txt(if (selected == null && follow != null) "Same as PC (${shown.name})" else shown.name, Size.small, p.text3)
        }
        ThemeSwatches(shown)
        Spacer(Modifier.width(12.dp))
        Icon(R.drawable.ic_chevron_right, p.text3, 18.dp)
    }
}

@Composable
fun ThemeOption(label: String, theme: Theme, on: Boolean, onClick: () -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().height(46.dp).clip(RoundedCornerShape(8.dp)).rowPress(onClick = onClick).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(26.dp)) { if (on) Icon(R.drawable.ic_check, p.text, 16.dp) }
        Txt(label, Size.body, if (on) p.text else p.text2, modifier = Modifier.weight(1f))
        ThemeSwatches(theme)
    }
}

/** The way into Learn Java, with where the user is in the course. */
@Composable
private fun LearnRow(nav: Nav) {
    val p = pal
    val learn = nav.learn
    LaunchedEffect(Unit) { learn.refresh() }
    val summary = dev.pointbridge.remote.net.LearnPlan.summary(learn.course, learn.progress)
    Row(Modifier.fillMaxWidth().rowPress { nav.learnOpen = true; learn.refresh() }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(R.drawable.ic_graduation_cap, p.text2, 22.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Txt("Learn Java", Size.body, p.text)
            Spacer(Modifier.height(2.dp))
            Txt(summary ?: "Lessons and exercises, checked on your PC", Size.small, p.text3)
        }
        Icon(R.drawable.ic_chevron_right, p.text3, 18.dp)
    }
}
