package dev.pointbridge.remote.ui.screen

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.style
import org.json.JSONArray
import org.json.JSONObject

/** One key: what it shows (and shows with shift), the Linux key it sends, how wide it is. */
private class Key(val label: String, val code: String, val shifted: String? = null, val weight: Float = 1f, val mod: String? = null, val icon: Int = 0)

private fun letters(chars: String) = chars.map { Key(it.toString(), "KEY_" + it.uppercaseChar(), it.uppercase()) }

private val MAIN: List<List<Key>> = listOf(
    listOf(Key("`", "KEY_GRAVE", "~")) + "1234567890".mapIndexed { i, c -> Key(c.toString(), "KEY_$c", "!@#$%^&*()"[i].toString()) } +
        listOf(Key("-", "KEY_MINUS", "_"), Key("=", "KEY_EQUAL", "+"), Key("", "KEY_BACKSPACE", weight = 1.5f, icon = R.drawable.ic_delete)),
    listOf(Key("Tab", "KEY_TAB", weight = 1.5f)) + letters("qwertyuiop") +
        listOf(Key("[", "KEY_LEFTBRACE", "{"), Key("]", "KEY_RIGHTBRACE", "}"), Key("\\", "KEY_BACKSLASH", "|")),
    listOf(Key("Esc", "KEY_ESC", weight = 1.5f)) + letters("asdfghjkl") +
        listOf(Key(";", "KEY_SEMICOLON", ":"), Key("'", "KEY_APOSTROPHE", "\""), Key("Enter", "KEY_ENTER", weight = 2f)),
    listOf(Key("", "KEY_LEFTSHIFT", weight = 2f, mod = "shift", icon = R.drawable.ic_arrow_big_up)) + letters("zxcvbnm") +
        listOf(Key(",", "KEY_COMMA", "<"), Key(".", "KEY_DOT", ">"), Key("/", "KEY_SLASH", "?"), Key("", "KEY_UP", icon = R.drawable.ic_arrow_up)),
    listOf(Key("Ctrl", "KEY_LEFTCTRL", weight = 1.4f, mod = "ctrl"), Key("Super", "KEY_LEFTMETA", weight = 1.4f, mod = "super"), Key("Alt", "KEY_LEFTALT", weight = 1.3f, mod = "alt"),
        Key("Space", "KEY_SPACE", weight = 5f), Key("", "KEY_LEFT", icon = R.drawable.ic_arrow_left), Key("", "KEY_DOWN", icon = R.drawable.ic_arrow_down), Key("", "KEY_RIGHT", icon = R.drawable.ic_arrow_right)),
)

private val FN: List<List<Key>> = listOf(
    listOf(Key("Esc", "KEY_ESC")) + (1..6).map { Key("F$it", "KEY_F$it") },
    (7..12).map { Key("F$it", "KEY_F$it") } + listOf(Key("PrtSc", "KEY_SYSRQ")),
    listOf(Key("Home", "KEY_HOME"), Key("End", "KEY_END"), Key("PgUp", "KEY_PAGEUP"), Key("PgDn", "KEY_PAGEDOWN"), Key("Ins", "KEY_INSERT"), Key("Del", "KEY_DELETE")),
    listOf(Key("Ctrl", "KEY_LEFTCTRL", weight = 1.4f, mod = "ctrl"), Key("Super", "KEY_LEFTMETA", weight = 1.4f, mod = "super"), Key("Alt", "KEY_LEFTALT", weight = 1.3f, mod = "alt"),
        Key("", "KEY_LEFTSHIFT", weight = 1.4f, mod = "shift", icon = R.drawable.ic_arrow_big_up), Key("Tab", "KEY_TAB"), Key("Enter", "KEY_ENTER", weight = 1.5f), Key("", "KEY_BACKSPACE", icon = R.drawable.ic_delete)),
)

private const val OFF = 0
private const val LATCHED = 1
private const val LOCKED = 2

/**
 * A see-through keyboard over the lower screen that stays open, so keys chain: Super, then a name, then Enter.
 * Modifiers latch for the next key when tapped and lock when held; a text row types whole strings.
 */
@Composable
fun KeyboardPanel(send: (JSONObject) -> Unit, haptic: () -> Unit, onClose: () -> Unit) {
    val mods = remember { mutableStateMapOf<String, Int>() }
    var fn by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }
    val shift = (mods["shift"] ?: OFF) != OFF

    fun press(key: Key) {
        haptic()
        val mod = key.mod
        if (mod != null) {
            mods[mod] = if ((mods[mod] ?: OFF) == OFF) LATCHED else OFF
            return
        }
        val held = mods.filterValues { it != OFF }.keys.toList()
        send(JSONObject().put("t", "key").put("key", key.code).put("mods", JSONArray(held)))
        mods.keys.toList().forEach { if (mods[it] == LATCHED) mods[it] = OFF }
    }

    fun typeText() {
        if (text.isEmpty()) return
        haptic()
        send(JSONObject().put("t", "text").put("text", text.take(1000)))
        text = ""
    }

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(Color.Black.copy(alpha = .62f))
            .clickable(remember { MutableInteractionSource() }, null) {}
            .navigationBarsPadding().imePadding().padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 2.dp)) {
            Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(11.dp)).background(Color.White.copy(alpha = .12f)).padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) Txt("Type text on the PC…", Size.secondary, Color.White.copy(alpha = .45f))
                BasicTextField(
                    text, { text = it }, singleLine = true, textStyle = style(Size.secondary).copy(color = Color.White), cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { typeText() }),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.width(6.dp))
            Chip(if (text.isEmpty()) "Fn" else "Type", on = fn && text.isEmpty()) { if (text.isEmpty()) fn = !fn else typeText() }
            IconButton(R.drawable.ic_x, tint = Color.White, iconSize = 20.dp, size = 42.dp, onClick = onClose)
        }
        for (row in if (fn) FN else MAIN) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (key in row) KeyCap(key, shift, key.mod?.let { mods[it] } ?: OFF, onTap = { press(key) },
                    onHold = { key.mod?.let { haptic(); mods[it] = LOCKED } })
            }
        }
    }
}

@Composable
private fun Chip(label: String, on: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(42.dp).clip(RoundedCornerShape(11.dp)).background(Color.White.copy(alpha = if (on) .5f else .12f)).clickable(onClick = onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center) {
        Txt(label, Size.secondary, if (on) Color.Black else Color.White, FontWeight.Medium)
    }
}

@Composable
private fun RowScope.KeyCap(key: Key, shift: Boolean, state: Int, onTap: () -> Unit, onHold: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val base = when (state) { LOCKED -> .85f; LATCHED -> .42f; else -> .13f }
    val fill by animateFloatAsState(if (pressed) maxOf(base, .36f) + .1f else base, tween(if (pressed) 30 else 180), label = "key")
    val ink = if (state == LOCKED) Color.Black else Color.White
    Box(
        Modifier.weight(key.weight).height(44.dp).clip(RoundedCornerShape(8.dp)).background(Color.White.copy(alpha = fill))
            .pointerInput(key.code) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { onTap() },
                    onLongPress = { onHold() },
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        if (key.icon != 0) Icon(key.icon, ink, 17.dp)
        else Txt(if (shift && key.shifted != null) key.shifted else key.label, if (key.label.length > 1) Size.small else Size.body, ink, FontWeight.Medium)
    }
}
