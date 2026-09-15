package dev.pointbridge.remote.ui.learn

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Link
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

@Composable
fun LearnOverlay(nav: Nav) {
    AnimatedVisibility(nav.learnOpen, enter = fadeIn(tween(200)), exit = fadeOut(tween(150))) {
        Box(slideFrom(y = 36.dp)) { LearnRoot(nav) }
    }
}

/** Whether motion is reduced: the PC's setting, or animations removed on the phone. */
@Composable
fun learnReducedMotion(nav: Nav): Boolean {
    val snapshot by nav.remote.snapshot.collectAsState()
    val scale = remember { if (android.os.Build.VERSION.SDK_INT >= 33) android.animation.ValueAnimator.getDurationScale() else 1f }
    return snapshot?.settings?.reducedMotion == true || scale == 0f
}

@Composable
private fun LearnRoot(nav: Nav) {
    val p = pal
    val learn = nav.learn
    val reduced = learnReducedMotion(nav)
    LaunchedEffect(Unit) { learn.refresh() }
    // Inner pages first; at Home, back closes the overlay (Nav.back does that).
    BackHandler(enabled = learn.pages.size > 1) { learn.back() }
    // Going deeper slides in from the right, going back from the left; a replaced page (Next) moves on like deeper.
    val depth = learn.pages.size
    val lastDepth = remember { intArrayOf(depth) }
    val forward = depth >= lastDepth[0]
    SideEffect { lastDepth[0] = depth }
    Box(Modifier.fillMaxSize().background(p.bg).clickable(remember { MutableInteractionSource() }, null) {}) {
        AnimatedContent(
            learn.page, label = "learn-page",
            transitionSpec = {
                if (reduced) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                else {
                    val sign = if (forward) 1 else -1
                    (slideInHorizontally(tween(240)) { sign * it / 6 } + fadeIn(tween(200))) togetherWith (slideOutHorizontally(tween(200)) { -sign * it / 10 } + fadeOut(tween(140)))
                }
            },
        ) { page ->
            when (page) {
                LearnPage.Home -> LearnHome(nav)
                is LearnPage.Lesson -> LessonScreen(nav, page.id)
                is LearnPage.Exercise -> ExerciseScreen(nav, page.id)
                is LearnPage.Solution -> SolutionScreen(nav, page.exercise)
                LearnPage.Placement -> PlacementScreen(nav)
                LearnPage.Playground -> PlaygroundScreen(nav)
            }
        }
    }
}

/** A Learn page's top bar: back, a title with a quiet second line, and actions on the right. */
@Composable
fun LearnHeader(title: String, subtitle: String?, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    val p = pal
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(58.dp).padding(start = 4.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(R.drawable.ic_chevron_left, tint = p.text2, iconSize = 22.dp, onClick = onBack)
        Column(Modifier.weight(1f)) {
            Txt(title, Size.name, p.text, FontWeight.Medium)
            if (!subtitle.isNullOrEmpty()) Txt(subtitle, Size.small, p.text3)
        }
        actions()
    }
}

/** A calm line for when the PC can't be reached. */
@Composable
fun offlineHint(nav: Nav): String? {
    val link by nav.remote.link.collectAsState()
    return if (link is Link.Online) null else "Connect to your PC to run code"
}

class MenuEntry(val icon: Int, val label: String, val danger: Boolean = false, val onClick: () -> Unit)

/** A small flat menu card under the top bar's right edge; tapping outside closes it. */
@Composable
fun LearnMenu(open: Boolean, entries: List<MenuEntry>, onDismiss: () -> Unit) {
    val p = pal
    AnimatedVisibility(open, enter = fadeIn(tween(120)), exit = fadeOut(tween(100))) {
        Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss)) {
            Column(
                Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 52.dp, end = 10.dp).widthIn(min = 210.dp)
                    .clip(RoundedCornerShape(12.dp)).background(p.c(0xff1c1c1c)).padding(vertical = 6.dp),
            ) {
                entries.forEach { e ->
                    Row(Modifier.fillMaxWidth().height(46.dp).rowPress { onDismiss(); e.onClick() }.padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(e.icon, if (e.danger) p.red else p.text2, 17.dp)
                        Spacer(Modifier.width(12.dp))
                        Txt(e.label, Size.body, if (e.danger) p.red else p.text)
                    }
                }
            }
        }
    }
}

/** A thin flat progress bar. */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, color: Color = pal.green) {
    val p = pal
    Box(modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)).background(p.c(0xff222222))) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).height(4.dp).clip(RoundedCornerShape(2.dp)).background(color))
    }
}
