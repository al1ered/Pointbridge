package dev.pointbridge.remote.net

// Native Claude mode (REMOTE.md, Native Claude mode): a chat that is a Claude Code session of its own.

object Native {
    /** How many commands the `/` list shows at once; the rest need a longer search. */
    const val MENU_LIMIT = 8

    /**
     * The commands to offer for what the user typed after `/`: names that start with it first, then ones that merely
     * contain it or match their description, each group alphabetical. A blank search offers everything.
     */
    fun matches(commands: List<SlashCommand>, typed: String, limit: Int = MENU_LIMIT): List<SlashCommand> {
        val search = typed.trim().removePrefix("/").lowercase()
        if (search.isEmpty()) return commands.sortedBy { it.name.lowercase() }.take(limit)
        val starts = commands.filter { it.name.lowercase().startsWith(search) }
        val rest = commands.filter { it !in starts && (search in it.name.lowercase() || search in it.description.orEmpty().lowercase()) }
        return (starts.sortedBy { it.name.lowercase() } + rest.sortedBy { it.name.lowercase() }).take(limit)
    }

    /** What the draft is searching for, or null when it isn't a command at all (a space or newline ends it). */
    fun typing(draft: String): String? =
        draft.takeIf { it.startsWith("/") && ' ' !in it && '\n' !in it }?.drop(1)

    /** The text a picked command leaves in the composer: ready for its arguments, or ready to send. */
    fun insert(command: SlashCommand): String = "/" + command.name + if (command.argumentHint.isNullOrBlank()) "" else " "

    /** "Opus 5" style line under the card's title: the model the session resolved to, or nothing worth showing. */
    fun model(session: AgentSession): String = session.model.trim().ifBlank { "Claude Code" }

    /** Whether the CLI asks before it acts in this session (a terminal's default), or runs unattended. */
    fun asks(session: AgentSession): Boolean = session.permissionMode.isBlank() || session.permissionMode == "default" || session.permissionMode == "plan"

    /** The one-line summary on the collapsed card: what this session brought with it. */
    fun summary(session: AgentSession): String {
        val parts = mutableListOf(model(session))
        parts += if (asks(session)) "asks before acting" else "runs unattended"
        if (session.memory) parts += "memory"
        if (session.skills.isNotEmpty()) parts += count(session.skills.size, "skill")
        if (session.mcp.isNotEmpty()) parts += count(session.mcp.size, "MCP server")
        if (session.commands.isNotEmpty()) parts += count(session.commands.size, "command")
        return parts.joinToString("   ")
    }

    private fun count(n: Int, noun: String) = "$n $noun" + if (n == 1) "" else "s"

    /** What a plan's card is headed, and the choices a permission offers (the PC's own wording). */
    const val PLAN_HEADER = "Plan ready"
    private val PERMISSION_OPTIONS = setOf("allow", "always in this chat", "deny")

    /**
     * A plan waiting to be approved. The PC sends these as ordinary questions, so they are told apart by what they
     * offer, not by a kind of their own.
     */
    fun plan(ask: Ask): Boolean =
        ask.header == PLAN_HEADER || ask.options.map { it.label.lowercase() }.containsAll(listOf("start building", "keep planning"))

    /** A tool the CLI wants to run before it goes ahead: Allow / Always in this chat / Deny. */
    fun permission(ask: Ask): Boolean =
        !plan(ask) && ask.options.isNotEmpty() && ask.options.map { it.label.lowercase() }.toSet() == PERMISSION_OPTIONS

    /** A permission the CLI wants, or a plan to approve: the cards a native chat adds to ordinary questions. */
    fun harnessAsk(ask: Ask): Boolean = permission(ask) || plan(ask)

    /** The card's first line: what the tool would do ("Run ./gradlew build"), or that the plan is ready. */
    fun headline(ask: Ask): String = ask.question.substringBefore("\n\n").trim()

    /** What sits under it: the command, the file's text, or the plan itself. Empty when the question is one line. */
    fun body(ask: Ask): String = ask.question.substringAfter("\n\n", "").trim()
}
