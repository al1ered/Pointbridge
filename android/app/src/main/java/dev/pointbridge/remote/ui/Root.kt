package dev.pointbridge.remote.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.SideEffect
import dev.pointbridge.remote.ui.media.MediaOverlay
import dev.pointbridge.remote.ui.screen.ScreenOverlay
import dev.pointbridge.remote.ui.build.BuildOverlay
import dev.pointbridge.remote.ui.terminal.TerminalOverlay
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import dev.pointbridge.remote.ui.common.slideFrom
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Link
import dev.pointbridge.remote.ui.chats.ChatsScreen
import dev.pointbridge.remote.ui.common.Button
import dev.pointbridge.remote.ui.common.ButtonKind
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.lerp
import dev.pointbridge.remote.ui.explorer.DiffScreen
import dev.pointbridge.remote.ui.explorer.ExplorerScreen
import dev.pointbridge.remote.ui.nodes.NodesScreen
import dev.pointbridge.remote.ui.pair.PairScreen
import dev.pointbridge.remote.ui.settings.SettingsScreen
import dev.pointbridge.remote.ui.theme.LocalPalette
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.themeById

@Composable
fun AppRoot(nav: Nav, onTheme: (Palette) -> Unit) {
    val app = nav.app
    val pairing by app.remote.pairing.collectAsState()
    val snapshot by app.remote.snapshot.collectAsState()
    val override by app.prefs.theme.collectAsState()
    val theme = themeById(override ?: snapshot?.settings?.theme)
    val palette = remember(theme) { Palette(theme) }
    LaunchedEffect(palette) { onTheme(palette) }
    LaunchedEffect(Unit) { app.takeCrashReport()?.let { nav.dialog = Dialog.CrashReport(it) } }
    var projectId by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    LaunchedEffect(snapshot?.project?.id) {
        val id = snapshot?.project?.id ?: return@LaunchedEffect
        if (projectId != null && projectId != id) nav.projectSwitched()
        projectId = id
    }

    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Nav.MAX_ATTACHMENTS)) { uris ->
        nav.pickFor?.let { if (uris.isNotEmpty()) nav.attach(it, uris) }
    }
    val files = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        nav.pickFor?.let { if (uris.isNotEmpty()) nav.attach(it, uris) }
    }
    SideEffect {
        nav.pickers = Pickers(
            media = { media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) },
            files = { files.launch(arrayOf("*/*")) },
        )
    }

    CompositionLocalProvider(LocalPalette provides palette) {
        BackHandler(enabled = nav.learnOpen || nav.terminalOpen || nav.buildOpen || nav.viewer != null || nav.markup != null || nav.dialog != null || nav.chat != null || nav.file != null || nav.diff != null || nav.folder.isNotEmpty() || nav.tab != Tab.NODES) { nav.back() }
        Box(Modifier.fillMaxSize().background(palette.bg)) {
            if (pairing == null) PairScreen(nav) else Main(nav)
            if (pairing != null) {
                MediaOverlay(nav)
                BuildOverlay(nav)
                ScreenOverlay(nav)
                TerminalOverlay(nav)
                dev.pointbridge.remote.ui.learn.LearnOverlay(nav)
            }
            DialogHost(nav)
            ToastHost(nav, Modifier.align(Alignment.TopCenter))
        }
    }
}

@Composable
private fun Main(nav: Nav) {
    val snapshot by nav.remote.snapshot.collectAsState()
    val density = LocalDensity.current
    var barHeight by remember { mutableIntStateOf(0) }
    val detail = (nav.tab == Tab.CHATS && nav.chat != null) || (nav.tab == Tab.EXPLORER && nav.file != null) || nav.diff != null
    val showBar = !detail || snapshot == null
    // The bar slides by fractional pixels as an overlay; only the content's padding switches, at the moment
    // the screen's own transition starts.
    val hidden by animateFloatAsState(if (showBar) 0f else 1f, tween(if (showBar) 240 else 190, easing = FastOutSlowInEasing), label = "bar")
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().padding(bottom = if (showBar) with(density) { barHeight.toDp() } else 0.dp)) {
            if (snapshot == null) {
                Waiting(nav)
            } else {
                AnimatedContent(
                    targetState = nav.tab,
                    transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
                    label = "tab",
                ) { tab ->
                    when (tab) {
                        // Claude mode's sessions are the bubbles, the same as on the PC — or a plain list
                        // when the workspace is more than a phone screen wants to hold (Sessions ▾).
                        Tab.NODES -> if (snapshot?.claudeMode == true && !nav.sessionBubbles)
                            dev.pointbridge.remote.ui.sessions.SessionsScreen(nav) else NodesScreen(nav)
                        Tab.EXPLORER -> ExplorerScreen(nav)
                        // …and, where a session is a terminal, no chats of ours: a tab left on Chats lands on the sessions.
                        Tab.CHATS -> if (snapshot?.claudeMode == true && snapshot?.caps?.contains("claudeTerminals") == true)
                            dev.pointbridge.remote.ui.sessions.SessionsScreen(nav) else ChatsScreen(nav)
                        Tab.SETTINGS -> SettingsScreen(nav)
                    }
                }
                DiffOverlay(nav)
            }
        }
        ConnectionStrip(nav, Modifier.align(Alignment.BottomCenter).graphicsLayer { translationY = -barHeight * (1 - hidden) })
        Box(
            Modifier.align(Alignment.BottomCenter).onSizeChanged { barHeight = it.height }
                .graphicsLayer { translationY = barHeight * hidden; alpha = 1f - hidden * .5f },
        ) { BottomBar(nav) }
    }
}

/** A changed file's diff over whichever tab opened it. */
@Composable
private fun DiffOverlay(nav: Nav) {
    var last by remember { androidx.compose.runtime.mutableStateOf<String?>(null) }
    if (nav.diff != null) last = nav.diff
    AnimatedVisibility(nav.diff != null, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
        Box(slideFrom(y = 36.dp)) { last?.let { DiffScreen(nav, it) } }
    }
}

/** Before the first snapshot: who we're connecting to, or why we can't. */
@Composable
private fun Waiting(nav: Nav) {
    val link by nav.remote.link.collectAsState()
    val pairing by nav.remote.pairing.collectAsState()
    if (nav.tab == Tab.SETTINGS) {
        SettingsScreen(nav)
        return
    }
    Column(Modifier.fillMaxSize().statusBarsPadding().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        when (val l = link) {
            is Link.Refused -> {
                Icon(R.drawable.ic_unplug, pal.text3, 30.dp)
                Spacer(Modifier.height(16.dp))
                Txt("Pairing was reset on the PC", Size.title, pal.text, FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                Txt("Scan the new code in Pointbridge's Connect phone dialog.", Size.secondary, pal.text3, maxLines = 3)
                Spacer(Modifier.height(20.dp))
                Button("Pair again", kind = ButtonKind.PRIMARY, icon = R.drawable.ic_qr_code) { nav.remote.unpair() }
            }
            else -> {
                Spinner(26.dp)
                Spacer(Modifier.height(18.dp))
                Txt("Connecting to " + (pairing?.name ?: "your PC"), Size.title, pal.text, FontWeight.Medium)
                val error = (l as? Link.Connecting)?.error
                Spacer(Modifier.height(6.dp))
                Txt(error ?: "Pointbridge needs to be open with phone access on.", Size.secondary, pal.text3, maxLines = 3,
                    style = dev.pointbridge.remote.ui.theme.style(Size.secondary).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
                if (error != null) {
                    Spacer(Modifier.height(20.dp))
                    Button("Try again", icon = R.drawable.ic_refresh_cw) { nav.remote.retry() }
                }
            }
        }
    }
}

/** A slim line above the bottom bar while the connection is down after having worked. */
@Composable
private fun ConnectionStrip(nav: Nav, modifier: Modifier) {
    val link by nav.remote.link.collectAsState()
    val snapshot by nav.remote.snapshot.collectAsState()
    val pairing by nav.remote.pairing.collectAsState()
    val down = snapshot != null && link !is Link.Online
    AnimatedVisibility(down, modifier, enter = fadeIn(tween(200)), exit = fadeOut(tween(160))) {
        Row(
            slideFrom(y = 14.dp).fillMaxWidth().background(pal.panel).clickable { nav.remote.retry() }.padding(horizontal = 16.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (link is Link.Refused) Icon(R.drawable.ic_unplug, pal.amber, 15.dp) else Spinner(14.dp, pal.amber)
            Spacer(Modifier.width(10.dp))
            Txt(
                if (link is Link.Refused) "Pairing was reset on the PC" else "Reconnecting to " + (pairing?.name ?: "your PC"),
                Size.small, pal.amber, FontWeight.Medium, Modifier.weight(1f),
            )
            Txt(if (link is Link.Refused) "Settings" else "Retry", Size.small, pal.text2, FontWeight.Medium)
        }
    }
}

private val TAB_ICONS = listOf(R.drawable.ic_network, R.drawable.ic_folder, R.drawable.ic_message_square, R.drawable.ic_settings)

@Composable
private fun BottomBar(nav: Nav) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val marks by nav.app.prefs.readMarks.collectAsState()
    val unread = snapshot?.chats?.sumOf { c -> (marks[c.markKey]?.let { (c.lastSeq - it).coerceAtLeast(0) } ?: 0L) }?.toInt() ?: 0
    // An agent waiting on an answer marks the tab even when nothing is unread.
    val asking = snapshot?.asks?.any { it.open } == true
    // Claude mode: the first tab is Sessions, not the team canvas.
    val claudeMode = snapshot?.claudeMode == true
    // …and on a desktop where a session is a terminal, the Chats tab is that terminal; an older one still has chats.
    val claudeTerminals = claudeMode && snapshot?.caps?.contains("claudeTerminals") == true
    val slide by animateFloatAsState(nav.tab.ordinal.toFloat(), spring(dampingRatio = .82f, stiffness = 520f), label = "tab")
    Column(Modifier.fillMaxWidth().background(p.panel)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(62.dp)) {
            val item = maxWidth / Tab.entries.size
            val plate = 58.dp
            Box(Modifier.graphicsLayer { translationX = (item * slide + (item - plate) / 2).toPx(); translationY = 7.dp.toPx() }.size(plate, 30.dp).clip(RoundedCornerShape(10.dp))
                .background(p.c(0xff262626)))
            Row(Modifier.fillMaxSize()) {
                Tab.entries.forEachIndexed { i, tab ->
                    val on = 1f - minOf(1f, kotlin.math.abs(slide - i))
                    val color = lerp(p.text3, p.text, on)
                    Column(
                        Modifier.width(item).height(62.dp).clickable(remember { MutableInteractionSource() }, null) {
                            // Claude mode has no chats of ours: that tab opens the terminal the sessions run in.
                            if (claudeTerminals && tab == Tab.CHATS) {
                                nav.terminalOpen = true
                                return@clickable
                            }
                            if (nav.tab == tab) {
                                // A second tap goes back to the tab's start.
                                when (tab) {
                                    Tab.CHATS -> nav.chat = null
                                    Tab.EXPLORER -> { nav.file = null; nav.folder = "" }
                                    else -> Unit
                                }
                            }
                            nav.tab = tab
                        },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.padding(top = 12.dp).size(22.dp)) {
                            val icon = when {
                                tab == Tab.NODES && claudeMode -> R.drawable.ic_layers
                                tab == Tab.CHATS && claudeTerminals -> R.drawable.ic_square_terminal
                                else -> TAB_ICONS[i]
                            }
                            Icon(icon, color, 21.dp, Modifier.align(Alignment.Center))
                            if (!claudeTerminals && tab == Tab.CHATS && unread == 0 && asking) {
                                Box(Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-3).dp).size(9.dp)
                                    .clip(RoundedCornerShape(5.dp)).background(p.amber))
                            }
                            if (!claudeTerminals && tab == Tab.CHATS && unread > 0) {
                                val count = if (unread > 99) "99+" else unread.toString()
                                Box(Modifier.align(Alignment.TopEnd).offset(x = 12.dp, y = (-5).dp).height(17.dp).widthIn(min = 17.dp)
                                    .clip(RoundedCornerShape(9.dp)).background(p.blue).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
                                    Txt(count, Size.tiny, if (p.light) Color.White else p.c(0xff0a0a0a), FontWeight.SemiBold)
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        val label = when {
                            tab == Tab.NODES && claudeMode -> "Sessions"
                            tab == Tab.CHATS && claudeTerminals -> "Terminal"
                            else -> tab.label
                        }
                        Txt(label, Size.tiny, color, FontWeight.Medium)
                    }
                }
            }
        }
        Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
    }
}

/** Toasts stack under the status bar; each glides to its slot and fades, moving by fractional pixels. */
@Composable
private fun ToastHost(nav: Nav, modifier: Modifier = Modifier) {
    val p = pal
    val density = LocalDensity.current
    val heights = remember { mutableStateMapOf<Long, Int>() }
    Box(modifier.statusBarsPadding().padding(top = 10.dp, start = 16.dp, end = 16.dp).fillMaxWidth()) {
        var y = 0f
        nav.toasts.forEach { toast ->
            androidx.compose.runtime.key(toast.id) {
                val leaving = toast.id in nav.leavingToasts
                val shown = remember { Animatable(0f) }
                LaunchedEffect(leaving) { shown.animateTo(if (leaving) 0f else 1f, tween(if (leaving) 180 else 240, easing = FastOutSlowInEasing)) }
                val slot by animateFloatAsState(y, tween(240, easing = FastOutSlowInEasing), label = "toast")
                Row(
                    Modifier.align(Alignment.TopCenter).onSizeChanged { heights[toast.id] = it.height }
                        .graphicsLayer {
                            translationY = slot - (1f - shown.value) * 14.dp.toPx()
                            alpha = shown.value
                        }
                        .clip(RoundedCornerShape(10.dp)).background(p.c(0xff1e1e1e))
                        .clickable { nav.dismissToast(toast) }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val (icon, tint) = when (toast.kind) {
                        ToastKind.OK -> R.drawable.ic_circle_check to p.green
                        ToastKind.INFO -> R.drawable.ic_info to p.blue
                        ToastKind.WARN -> R.drawable.ic_circle_alert to p.amber
                        ToastKind.ERROR -> R.drawable.ic_circle_alert to p.red
                    }
                    Icon(icon, tint, 17.dp)
                    Spacer(Modifier.width(10.dp))
                    Txt(toast.text, Size.secondary, p.text, maxLines = 3)
                }
                if (!leaving) y += (heights[toast.id] ?: 0) + with(density) { 8.dp.toPx() }
            }
        }
    }
}
