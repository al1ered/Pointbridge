package dev.pointbridge.remote.ui.explorer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.pointbridge.remote.R
import dev.pointbridge.remote.net.ChangeFile
import dev.pointbridge.remote.net.FileEntry
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.ui.Nav
import dev.pointbridge.remote.ui.common.Hairline
import dev.pointbridge.remote.ui.common.Icon
import dev.pointbridge.remote.ui.common.IconButton
import dev.pointbridge.remote.ui.common.Pill
import dev.pointbridge.remote.ui.common.Spinner
import dev.pointbridge.remote.ui.common.Txt
import dev.pointbridge.remote.ui.common.pressable
import dev.pointbridge.remote.ui.Dialog
import dev.pointbridge.remote.ui.common.rowPress
import dev.pointbridge.remote.ui.common.slideFrom
import dev.pointbridge.remote.ui.theme.Palette
import dev.pointbridge.remote.ui.theme.Size
import dev.pointbridge.remote.ui.theme.pal

@Composable
fun ExplorerScreen(nav: Nav) {
    AnimatedContent(
        targetState = nav.file,
        transitionSpec = { fadeIn(tween(200)) togetherWith fadeOut(tween(140)) },
        label = "file",
    ) { file ->
        Box(slideFrom(x = if (file == null) (-28).dp else 28.dp)) {
            if (file == null) Folders(nav) else CodeScreen(nav, file)
        }
    }
}

fun fileIcon(name: String): Int = when (name.substringAfterLast('.', "").lowercase()) {
    "java", "kt", "kts", "ts", "tsx", "js", "jsx", "mjs", "py", "rs", "go", "c", "cc", "cpp", "h", "hpp", "cs", "rb", "sh", "fish", "swift", "scala", "dart", "groovy", "gradle" -> R.drawable.ic_file_code
    "md", "txt", "rst", "adoc", "markdown" -> R.drawable.ic_file_text
    "png", "jpg", "jpeg", "gif", "svg", "webp", "ico" -> R.drawable.ic_image
    "json", "jsonc", "xml", "yml", "yaml", "toml", "properties", "iml", "ini", "cfg" -> R.drawable.ic_braces
    else -> R.drawable.ic_file
}

fun badgeColor(badge: String, p: Palette): Color = when (badge) {
    "A" -> p.gitAdded
    "D" -> p.gitDeleted
    "!" -> p.red
    else -> p.gitModified
}

private fun size(bytes: Long): String = when {
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0).replace(".0 ", " ")
    else -> "%.1f MB".format(bytes / (1024.0 * 1024))
}

@Composable
private fun Folders(nav: Nav) {
    val p = pal
    val snapshot by nav.remote.snapshot.collectAsState()
    val snap = snapshot ?: return
    val folder = nav.folder
    // Keyed on the project too: the root folder of another project is also "".
    val projectId = snap.project.id
    var entries by remember(folder, projectId) { mutableStateOf(nav.folders[folder]) }
    var error by remember(folder, projectId) { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(folder, reload, projectId) {
        error = null
        try {
            val fresh = nav.remote.files(folder)
            nav.folders[folder] = fresh
            entries = fresh
        } catch (e: Exception) {
            error = Remote.describe(e)
        }
    }
    // Changed paths from the Live panel's scan, to badge files and the folders that contain them.
    val changes = snap.changes?.takeIf { it.folder == null || it.folder == snap.project.path }?.files.orEmpty()
    val changed = remember(changes) { changes.associateBy { it.path } }
    val changedDirs = remember(changes) { changes.flatMap { c -> c.path.split('/').dropLast(1).runningReduce { a, b -> "$a/$b" } }.toSet() }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 18.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).pressable(enabled = snap.projects.isNotEmpty(), pressedScale = .98f) { nav.dialog = Dialog.Projects }
                .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Txt(snap.project.name.ifBlank { "Explorer" }, Size.title, p.text, FontWeight.Medium)
                if (snap.projects.isNotEmpty()) {
                    Spacer(Modifier.width(4.dp))
                    Icon(R.drawable.ic_chevron_down, p.text3, 16.dp)
                }
            }
            snap.project.branch?.let {
                Icon(R.drawable.ic_git_branch, p.text3, 14.dp)
                Spacer(Modifier.width(5.dp))
                Txt(it, Size.small, p.text3)
                Spacer(Modifier.width(4.dp))
            }
            IconButton(R.drawable.ic_refresh_cw, tint = p.text3, iconSize = 17.dp) { reload++ }
        }
        Crumbs(nav, snap.project.name, folder)
        Hairline(color = p.hairline)
        val list = entries
        when {
            list == null && error == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Spinner(22.dp) }
            list == null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) { Txt(error ?: "", Size.secondary, p.text3, maxLines = 4) }
            list.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Pill("Empty folder") }
            else -> LazyColumn(Modifier.fillMaxSize()) {
                items(list, key = { it.name }) { entry ->
                    val path = if (folder.isEmpty()) entry.name else "$folder/${entry.name}"
                    EntryRow(entry, changed[path], entry.dir && path in changedDirs) {
                        if (entry.dir) nav.folder = path else nav.file = path
                    }
                }
                item { Spacer(Modifier.height(16.dp)) }
            }
        }
    }
}

@Composable
private fun Crumbs(nav: Nav, project: String, folder: String) {
    val p = pal
    val parts = if (folder.isEmpty()) emptyList() else folder.split('/')
    val scroll = rememberScrollState()
    LaunchedEffect(folder) { scroll.animateScrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 12.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Crumb(project, parts.isEmpty()) { nav.folder = "" }
        parts.forEachIndexed { i, part ->
            Icon(R.drawable.ic_chevron_right, p.text4, 14.dp)
            Crumb(part, i == parts.lastIndex) { nav.folder = parts.take(i + 1).joinToString("/") }
        }
    }
}

@Composable
private fun Crumb(label: String, current: Boolean, onClick: () -> Unit) {
    Box(Modifier.clip(RoundedCornerShape(8.dp)).pressable(!current, onClick = onClick).padding(horizontal = 6.dp, vertical = 6.dp)) {
        Txt(label, Size.secondary, if (current) pal.text else pal.text3, if (current) FontWeight.Medium else FontWeight.Normal)
    }
}

@Composable
private fun EntryRow(entry: FileEntry, change: ChangeFile?, dirChanged: Boolean, onClick: () -> Unit) {
    val p = pal
    Row(Modifier.fillMaxWidth().height(50.dp).rowPress(onClick = onClick).padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        val iconTint = when {
            change != null -> badgeColor(change.badge, p)
            dirChanged -> p.gitModified
            entry.dir -> p.text2
            else -> p.text3
        }
        Icon(if (entry.dir) R.drawable.ic_folder else fileIcon(entry.name), iconTint, 19.dp)
        Spacer(Modifier.width(14.dp))
        Txt(entry.name, Size.body, if (change != null) badgeColor(change.badge, p) else p.text, modifier = Modifier.weight(1f))
        when {
            change != null -> {
                if (change.adds > 0 || change.dels > 0) {
                    if (change.adds > 0) Txt("+${change.adds}", Size.small, p.gitAdded)
                    if (change.dels > 0) Txt(" −${change.dels}", Size.small, p.gitDeleted)
                    Spacer(Modifier.width(10.dp))
                }
                Txt(change.badge, Size.small, badgeColor(change.badge, p), FontWeight.SemiBold)
            }
            entry.dir -> Icon(R.drawable.ic_chevron_right, p.text4, 16.dp)
            else -> Txt(size(entry.size), Size.small, p.text4)
        }
    }
}
