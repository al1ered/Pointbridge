package dev.pointbridge.remote.net

// Claude mode (REMOTE.md, Claude mode): the session list, and walking the PC's folders to pick where one runs.

object Sessions {
    /** What a blank model, effort or argument line means: the CLI decides, and the phone never fills it in. */
    const val CLI_DEFAULT = "CLI default"

    /** How many folders the picker remembers between visits. */
    const val RECENTS = 5

    /** Sessions as the list shows them: the ones working first, then newest first. */
    fun ordered(sessions: List<ClaudeSession>): List<ClaudeSession> =
        sessions.sortedWith(compareByDescending<ClaudeSession> { it.running }.thenByDescending { it.createdAt })

    /** A folder as a phone writes it: the home folder becomes `~`, so long paths still end in the part that matters. */
    fun short(path: String, home: String? = null): String {
        val clean = normalize(path) ?: return path.trim()
        val h = home?.let(::normalize) ?: return clean
        return when {
            clean == h -> "~"
            clean.startsWith("$h/") -> "~/" + clean.removePrefix("$h/")
            else -> clean
        }
    }

    /** Past this many characters a folder is shown as its trail, since a row's end is where the answer is. */
    const val TRAIL_LIMIT = 30

    /**
     * A folder for one line of a phone: short enough as it is, or its first and last parts with the middle left out
     * (`~/…/pointbridge/android`). Cutting the end off instead would drop the part that says which folder this is.
     */
    fun trail(path: String, home: String? = null, keep: Int = 2): String {
        val text = short(path, home)
        if (text.length <= TRAIL_LIMIT) return text
        val head = if (text.startsWith("~")) "~" else ""
        val parts = text.removePrefix("~").split('/').filter { it.isNotEmpty() }
        if (parts.size <= keep) return text
        return head + "/…/" + parts.takeLast(keep).joinToString("/")
    }

    /** The last part of a path: the folder's own name, or `/` at the root. */
    fun leaf(path: String): String {
        val clean = normalize(path) ?: return path.trim()
        return clean.substringAfterLast('/').ifEmpty { "/" }
    }

    /** The folder above [path], or null when there is none (the root). */
    fun parentOf(path: String): String? {
        val clean = normalize(path) ?: return null
        if (clean == "/") return null
        val cut = clean.substringBeforeLast('/')
        return cut.ifEmpty { "/" }
    }

    /**
     * The trail across the top of the picker: every step of [path] down to the folder itself, with the home folder
     * folded into a single `~` so a phone doesn't spend the row on `/home/me`.
     */
    fun crumbs(path: String, home: String? = null): List<Folder> {
        val clean = normalize(path) ?: return emptyList()
        // The home folder, when this path is inside it: the trail then starts at "~" instead of "/".
        val h = home?.let(::normalize)?.takeIf { clean == it || clean.startsWith("$it/") }
        val out = ArrayList<Folder>()
        if (h != null) {
            out += Folder("~", h)
            if (clean == h) return out
        } else {
            out += Folder("/", "/")
            if (clean == "/") return out
        }
        val base = h ?: ""
        var walk = base
        for (part in clean.removePrefix(base).split('/')) {
            if (part.isEmpty()) continue
            walk = "$walk/$part"
            out += Folder(part, walk)
        }
        return out
    }

    /**
     * Type-ahead over one folder listing: names that start with what was typed come first, then ones that merely
     * contain it, each group as the PC sent them. Only the part after the last `/` searches, so typing a path works.
     */
    fun filter(entries: List<Folder>, typed: String): List<Folder> {
        val search = typed.trim().substringAfterLast('/').lowercase()
        if (search.isEmpty()) return entries
        val starts = entries.filter { it.name.lowercase().startsWith(search) }
        return starts + entries.filter { it !in starts && search in it.name.lowercase() }
    }

    /**
     * What the user typed, as an absolute folder: `~` is the home folder, a leading `/` is a path of its own, and
     * anything else walks down from [current]. Null when there is nothing usable in it.
     */
    fun resolve(typed: String, current: String, home: String? = null): String? {
        val text = typed.trim()
        if (text.isEmpty()) return null
        val h = home?.let(::normalize)
        val joined = when {
            text == "~" -> h ?: return null
            text.startsWith("~/") -> (h ?: return null) + "/" + text.removePrefix("~/")
            text.startsWith("/") -> text
            else -> (normalize(current) ?: return null) + "/" + text
        }
        return normalize(joined)
    }

    /** Recent folders after picking [path]: newest first, each folder once, at most [limit]. */
    fun remember(recents: List<String>, path: String, limit: Int = RECENTS): List<String> {
        val clean = normalize(path) ?: return recents.take(limit)
        return (listOf(clean) + recents.mapNotNull(::normalize).filter { it != clean }).take(limit)
    }

    /** A path with its `.` and `..` steps walked out and its extra slashes dropped, or null when it isn't one. */
    fun normalize(path: String?): String? {
        val text = path?.trim().orEmpty()
        if (text.isEmpty() || !text.startsWith("/")) return null
        val parts = ArrayList<String>()
        for (part in text.split('/')) when {
            part.isEmpty() || part == "." -> {}
            part == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
            else -> parts += part
        }
        return if (parts.isEmpty()) "/" else "/" + parts.joinToString("/")
    }

    /** The model a session runs, as a row shows it: its own, or that the CLI chooses. */
    fun modelLabel(model: String): String = model.trim().ifBlank { CLI_DEFAULT }

    /** Where a session runs, as a row shows it: short enough for one line, ending in the folder's own name. */
    fun folderLabel(session: ClaudeSession, home: String? = null): String =
        trail(session.folder.ifBlank { session.dir }, home)

    /** The quieter line under that: the model the CLI runs, and whether the folder is the project's own. */
    fun detail(session: ClaudeSession): String {
        val command = session.command.trim().ifEmpty { DEFAULT_COMMAND }
        return if (session.followsProject) "$command   follows the project" else command
    }

    /** What a session runs when nothing else was asked for — the same line the PC uses. */
    const val DEFAULT_COMMAND = "claude --dangerously-skip-permissions"

    /** Roughly how long ago, for a list nobody reads twice: "just now", "12 min ago", "3 h ago", "5 days ago". */
    fun ago(whenMillis: Long): String {
        if (whenMillis <= 0L) return "earlier"
        val seconds = ((System.currentTimeMillis() - whenMillis) / 1000).coerceAtLeast(0)
        return when {
            seconds < 90 -> "just now"
            seconds < 3600 -> "${seconds / 60} min ago"
            seconds < 36 * 3600 -> "${(seconds / 3600).coerceAtLeast(1)} " + if (seconds < 7200) "hour ago" else "hours ago"
            else -> (seconds / 86400).let { d -> "$d " + if (d == 1L) "day ago" else "days ago" }
        }
    }

    /** What a permission mode is called where a person reads it (ClaudeSessions.permissionLabel). */
    fun permissionLabel(mode: String): String = when (mode) {
        "acceptEdits" -> "Accept edits"
        "plan" -> "Plan"
        "bypassPermissions" -> "Bypass permissions"
        else -> "Ask first"
    }

    /** The next one round the cycle, in the CLI's own order. */
    fun nextPermission(mode: String): String = when (mode) {
        "" -> "acceptEdits"
        "acceptEdits" -> "plan"
        "plan" -> "bypassPermissions"
        else -> ""
    }

    /** Whether the session's terminal is up: the only state a session has, because nothing else is wrapped around it. */
    fun stateLine(session: ClaudeSession): String = if (session.running) "running" else "not running"

    /** Both lines as one, for anywhere with a single line to spend. */
    fun subtitle(session: ClaudeSession, home: String? = null): String = folderLabel(session, home) + "   " + detail(session)

    /** What a working session shows instead: what it is doing, or just that it is. */
    fun busyLine(session: ClaudeSession): String =
        session.doing?.trim()?.takeIf { it.isNotEmpty() } ?: session.status?.trim()?.takeIf { it.isNotEmpty() } ?: "Working"
}
