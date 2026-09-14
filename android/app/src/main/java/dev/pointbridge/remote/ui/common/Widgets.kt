package dev.pointbridge.remote.ui.common

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.Agent
import dev.pointbridge.remote.net.Bubble
import dev.pointbridge.remote.net.Team
import dev.pointbridge.remote.ui.theme.Inter
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal
import dev.pointbridge.remote.ui.theme.style

// ── Motion ────────────────────────────────────────────────────────────────

/**
 * Enter and exit movement by fractional pixels. Compose's slide, expand and offset transitions move in whole
 * pixels, which steps visibly; a graphics-layer translation doesn't. The content sits [x]/[y] away before it
 * enters and after it leaves.
 */
@Composable
fun AnimatedVisibilityScope.slideFrom(x: Dp = 0.dp, y: Dp = 0.dp, enterMillis: Int = 220, exitMillis: Int = 170): Modifier {
    val away by transition.animateFloat(
        transitionSpec = { tween(if (targetState == EnterExitState.Visible) enterMillis else exitMillis, easing = FastOutSlowInEasing) },
        label = "slide",
    ) { if (it == EnterExitState.Visible) 0f else 1f }
    return Modifier.graphicsLayer {
        translationX = x.toPx() * away
        translationY = y.toPx() * away
    }
}

// ── Text and icons ────────────────────────────────────────────────────────

@Composable
fun Txt(
    text: String,
    size: TextUnit = Size.body,
    color: Color = pal.text,
    weight: FontWeight = FontWeight.Normal,
    modifier: Modifier = Modifier,
    maxLines: Int = 1,
    family: FontFamily = Inter,
    lineHeight: TextUnit = TextUnit.Unspecified,
    style: TextStyle? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = (style ?: style(size, weight, family)).copy(color = color, lineHeight = lineHeight),
        maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
    )
}

/** A lucide icon from res/drawable, tinted. */
@Composable
fun Icon(res: Int, tint: Color = pal.text2, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    Image(painterResource(res), null, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}

private val MONOCHROME = setOf("anthropic", "grok", "openai", "opencode")

fun providerRes(icon: String): Int = when (icon) {
    "claude" -> R.drawable.provider_claude
    "openai", "codex" -> R.drawable.provider_openai
    "anthropic" -> R.drawable.provider_anthropic
    "gemini" -> R.drawable.provider_gemini
    "qwen" -> R.drawable.provider_qwen
    "mistral" -> R.drawable.provider_mistral
    "grok" -> R.drawable.provider_grok
    "deepseek" -> R.drawable.provider_deepseek
    "opencode" -> R.drawable.provider_opencode
    else -> 0
}

fun providerLabel(provider: String): String = when (provider) {
    "claude" -> "Claude Code"
    "codex" -> "Codex"
    else -> provider.replaceFirstChar { it.uppercase() }
}

/** A provider logo; the single-colour ones follow the theme's text colour like the desktop draws them. */
@Composable
fun ProviderLogo(icon: String, size: Dp, modifier: Modifier = Modifier) {
    val res = providerRes(icon)
    if (res == 0) {
        Icon(R.drawable.ic_bot, pal.text3, size, modifier)
        return
    }
    Image(
        painterResource(res), null, modifier.size(size), contentScale = ContentScale.Fit,
        colorFilter = if (icon in MONOCHROME || icon == "codex") ColorFilter.tint(pal.c(0xfffefefe)) else null,
    )
}

// ── Avatars ───────────────────────────────────────────────────────────────

/** The avatar's plate: a flat disc a step above the background. */
@Composable
private fun Modifier.plate(): Modifier = clip(CircleShape).background(pal.c(0xff1c1c1c))

@Composable
fun AgentAvatar(agent: Agent?, size: Dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).plate(), contentAlignment = Alignment.Center) {
        if (agent != null) ProviderLogo(agent.icon, size * .5f)
        else Icon(R.drawable.ic_bot, pal.text3, size * .5f)
    }
}

/** A group chat's picture: up to three member logos in one outlined circle. */
@Composable
fun BubbleAvatar(bubble: Bubble?, team: Team?, size: Dp, modifier: Modifier = Modifier) {
    val members = bubble?.members?.mapNotNull { team?.agent(it) }?.take(3).orEmpty()
    Box(modifier.size(size).plate()) {
        when (members.size) {
            0 -> Icon(R.drawable.ic_users, pal.text3, size * .44f, Modifier.align(Alignment.Center))
            1 -> ProviderLogo(members[0].icon, size * .5f, Modifier.align(Alignment.Center))
            2 -> {
                ProviderLogo(members[0].icon, size * .34f, Modifier.align(Alignment.Center).offset(x = -size * .19f))
                ProviderLogo(members[1].icon, size * .34f, Modifier.align(Alignment.Center).offset(x = size * .19f))
            }
            else -> {
                ProviderLogo(members[0].icon, size * .3f, Modifier.align(Alignment.Center).offset(y = -size * .17f))
                ProviderLogo(members[1].icon, size * .3f, Modifier.align(Alignment.Center).offset(x = -size * .18f, y = size * .14f))
                ProviderLogo(members[2].icon, size * .3f, Modifier.align(Alignment.Center).offset(x = size * .18f, y = size * .14f))
            }
        }
    }
}

/** Avatar for a chat key ("agent:id", "bubble:id") or a message author (an agent id or "bubble:id"). */
@Composable
fun AvatarFor(who: String, team: Team?, size: Dp, modifier: Modifier = Modifier) {
    when {
        who.startsWith("bubble:") -> BubbleAvatar(team?.bubble(who.removePrefix("bubble:")), team, size, modifier)
        else -> AgentAvatar(team?.agent(who.removePrefix("agent:")), size, modifier)
    }
}

// ── Surfaces and controls ─────────────────────────────────────────────────

/** Tap handling without Material ripples: a light scale on press, as the desktop's buttons do. */
@Composable
fun Modifier.pressable(enabled: Boolean = true, pressedScale: Float = .96f, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed && enabled) pressedScale else 1f, spring(stiffness = 900f), label = "press")
    return this.scale(scale).clickable(source, indication = null, enabled = enabled, onClick = onClick)
}

/** A full-width row that lights up while pressed (the desktop's row hover). */
@Composable
fun Modifier.rowPress(onLongClick: (() -> Unit)? = null, onClick: () -> Unit): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val fill by animateColorAsState(if (pressed) pal.c(0xff171717) else Color.Transparent, tween(if (pressed) 60 else 220), label = "row")
    return this.background(fill).then(
        if (onLongClick == null) Modifier.clickable(source, indication = null, onClick = onClick)
        else Modifier.pointerInput(onClick, onLongClick) {
            detectTapGestures(
                onPress = {
                    val press = androidx.compose.foundation.interaction.PressInteraction.Press(it)
                    source.emit(press)
                    val released = tryAwaitRelease()
                    source.emit(if (released) androidx.compose.foundation.interaction.PressInteraction.Release(press) else androidx.compose.foundation.interaction.PressInteraction.Cancel(press))
                },
                onTap = { onClick() },
                onLongPress = { onLongClick() },
            )
        }
    )
}

@Composable
fun Hairline(modifier: Modifier = Modifier, color: Color = pal.hairline) {
    Box(modifier.fillMaxWidth().height(1.dp / 2.5f).background(color))
}

enum class ButtonKind { PRIMARY, SECONDARY, DANGER, GHOST }

@Composable
fun Button(
    label: String,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.SECONDARY,
    icon: Int = 0,
    enabled: Boolean = true,
    height: Dp = 44.dp,
    onClick: () -> Unit,
) {
    val p = pal
    val shape = RoundedCornerShape(10.dp)
    val (fill, stroke, text) = when (kind) {
        ButtonKind.PRIMARY -> Triple(if (enabled) p.c(0xffe6e6e6) else p.c(0xff222222), Color.Transparent, if (enabled) p.c(0xff0a0a0a) else p.text4)
        ButtonKind.SECONDARY -> Triple(p.c(0xff262626), Color.Transparent, if (enabled) p.text else p.text4)
        ButtonKind.DANGER -> Triple(p.dangerPlate, Color.Transparent, p.dangerText)
        ButtonKind.GHOST -> Triple(Color.Transparent, Color.Transparent, if (enabled) p.text2 else p.text4)
    }
    Row(
        modifier.height(height).clip(shape).background(fill).pressable(enabled, onClick = onClick).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != 0) {
            Icon(icon, text, 17.dp)
            Spacer(Modifier.width(8.dp))
        }
        Txt(label, Size.secondary, text, FontWeight.Medium)
    }
}

@Composable
fun IconButton(res: Int, modifier: Modifier = Modifier, tint: Color = pal.text2, size: Dp = 40.dp, iconSize: Dp = 20.dp, enabled: Boolean = true, onClick: () -> Unit) {
    Box(modifier.size(size).clip(RoundedCornerShape(10.dp)).pressable(enabled, .9f, onClick), contentAlignment = Alignment.Center) {
        Icon(res, if (enabled) tint else pal.text4, iconSize)
    }
}

/** The desktop's segmented control: a sliding plate behind the chosen option. */
@Composable
fun Segmented(
    options: List<String>, selected: Int, modifier: Modifier = Modifier, icons: List<Int>? = null, height: Dp = 42.dp,
    leading: (@Composable (index: Int, on: Float) -> Unit)? = null, onSelect: (Int) -> Unit,
) {
    val p = pal
    val slide by animateFloatAsState(selected.toFloat(), spring(dampingRatio = .85f, stiffness = 500f), label = "segment")
    // Light themes stretch the dark greys apart: there the track steps down and the chosen plate takes the page colour.
    val light = p.theme.light
    BoxWithConstraints(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(10.dp)).background(p.c(if (light) 0xff262626 else 0xff0b0b0b))) {
        val seg = (maxWidth - 4.dp) / options.size.coerceAtLeast(1)
        Box(Modifier.graphicsLayer { translationX = (2.dp + seg * slide).toPx(); translationY = 2.dp.toPx() }.width(seg).fillMaxHeight().padding(bottom = 4.dp)
            .clip(RoundedCornerShape(8.dp)).background(p.c(if (light) 0xff0e0e0e else 0xff2a2a2a)))
        Row(Modifier.padding(horizontal = 2.dp).fillMaxHeight()) {
            options.forEachIndexed { i, label ->
                val on = 1f - minOf(1f, kotlin.math.abs(slide - i))
                val color = lerp(p.text3, p.text, on)
                Row(
                    Modifier.width(seg).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null) { onSelect(i) },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
                ) {
                    val icon = icons?.getOrNull(i) ?: 0
                    if (icon != 0) { Icon(icon, color, 16.dp); Spacer(Modifier.width(7.dp)) }
                    if (leading != null) { leading(i, on); Spacer(Modifier.width(7.dp)) }
                    Txt(label, Size.small, color, FontWeight.Medium)
                }
            }
        }
    }
}

fun lerp(a: Color, b: Color, t: Float): Color = androidx.compose.ui.graphics.lerp(a, b, t.coerceIn(0f, 1f))

/** A centred pill (dates, empty states, service notes). */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, maxLines: Int = 1) {
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(pal.pill).padding(horizontal = 11.dp, vertical = 4.dp)) {
        Txt(text, Size.small, pal.text2, FontWeight.Medium, maxLines = maxLines, style = style(Size.small, FontWeight.Medium).copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center))
    }
}

/** A text field in the desktop's plate-and-outline style. */
@Composable
fun Field(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    singleLine: Boolean = true,
    minHeight: Dp = 44.dp,
    mono: Boolean = false,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
) {
    val p = pal
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    // Flat, like the desktop: the plate sinks while focused instead of drawing an outline.
    val plate by animateColorAsState(if (focused) p.c(0xff000000) else p.c(0xff0b0b0b), label = "field")
    val textStyle = style(Size.body, family = if (mono) dev.pointbridge.remote.ui.theme.Mono else Inter).copy(color = p.text)
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = singleLine, textStyle = textStyle, interactionSource = source,
        cursorBrush = SolidColor(p.text), keyboardOptions = keyboard,
        modifier = modifier.fillMaxWidth().heightIn(min = minHeight).clip(RoundedCornerShape(10.dp)).background(plate)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Txt(placeholder, Size.body, p.text4, maxLines = if (singleLine) 1 else 3)
                inner()
            }
        },
    )
}

/** A small label above a setting or field, like the desktop dialogs' 11.5 px labels. */
@Composable
fun Label(text: String, modifier: Modifier = Modifier) {
    Txt(text, Size.small, pal.text2, FontWeight.Medium, modifier.padding(bottom = 8.dp))
}

/** A thin circular spinner drawn with the theme's muted text colour. */
@Composable
fun Spinner(size: Dp = 18.dp, color: Color = pal.text3) {
    val transition = androidx.compose.animation.core.rememberInfiniteTransition(label = "spin")
    val angle by transition.animateFloat(0f, 360f, androidx.compose.animation.core.infiniteRepeatable(tween(900, easing = androidx.compose.animation.core.LinearEasing)), label = "angle")
    Canvas(Modifier.size(size)) {
        drawArc(color, angle, 270f, false, style = Stroke(size.toPx() / 9f, cap = androidx.compose.ui.graphics.StrokeCap.Round))
    }
}

/** A dot for agent status: green working, amber waiting, red failed. */
fun statusColor(status: String?, p: dev.pointbridge.remote.ui.theme.Palette): Color = when (status) {
    "Working", "Thinking", "Discussing", "Delegated" -> p.green
    "Waiting" -> p.amber
    "Failed" -> p.red
    "Done" -> p.blue
    else -> p.text4
}

val Shape8: Shape = RoundedCornerShape(8.dp)
val Shape12: Shape = RoundedCornerShape(12.dp)
