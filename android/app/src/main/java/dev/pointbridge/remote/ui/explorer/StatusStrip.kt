package dev.pointbridge.remote.ui.explorer

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

/**
 * The IntelliJ-style status strip that sits right above the bottom bar: where you are as breadcrumbs on the left,
 * facts about the open file on the right. [folder] is the project-relative folder shown; [file] the open file's
 * name inside it, if any. Tapping a crumb calls [onFolder] with that folder ("" for the project root).
 */
@Composable
fun StatusStrip(
    project: String,
    folder: String,
    file: String?,
    onFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val p = pal
    val parts = if (folder.isEmpty()) emptyList() else folder.split('/')
    val scroll = rememberScrollState()
    // Pinned to the end: the deepest crumb is the one that matters.
    LaunchedEffect(folder, file, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(modifier.fillMaxWidth().height(32.dp).background(p.c(0xff0b0b0b)), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).fillMaxHeight().horizontalScroll(scroll).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Crumb(project.ifBlank { "Project" }, R.drawable.ic_folder_git_2, current = parts.isEmpty() && file == null) { onFolder("") }
            parts.forEachIndexed { i, part ->
                Chevron()
                Crumb(part, 0, current = i == parts.lastIndex && file == null) { onFolder(parts.take(i + 1).joinToString("/")) }
            }
            if (file != null) {
                Chevron()
                Crumb(file, fileIcon(file), current = true, onClick = null)
            }
        }
        Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically, content = trailing)
    }
}

@Composable
private fun Chevron() = Icon(R.drawable.ic_chevron_right, pal.text4, 12.dp)

@Composable
private fun Crumb(label: String, icon: Int, current: Boolean, onClick: (() -> Unit)?) {
    val p = pal
    val color = if (current) p.text2 else p.text3
    Row(
        Modifier.clip(RoundedCornerShape(6.dp)).pressable(onClick != null && !current, .95f) { onClick?.invoke() }.padding(horizontal = 5.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != 0) { Icon(icon, color, 13.dp); Spacer(Modifier.width(5.dp)) }
        Txt(label, Size.tiny, color, if (current) FontWeight.Medium else FontWeight.Normal)
    }
}

/** A fact on the strip's right ("12:5", "LF", "UTF-8"); tappable when [onClick] is given. */
@Composable
fun StatusText(text: String, color: Color = pal.text3, onClick: (() -> Unit)? = null) {
    Box(
        Modifier.clip(RoundedCornerShape(6.dp)).then(if (onClick != null) Modifier.pressable(pressedScale = .95f, onClick = onClick) else Modifier)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) { Txt(text, Size.tiny, color) }
}

@Composable
fun StatusIcon(icon: Int, tint: Color = pal.text3, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(6.dp)).pressable(pressedScale = .9f, onClick = onClick).padding(horizontal = 7.dp, vertical = 6.dp)) {
        Icon(icon, tint, 14.dp)
    }
}
