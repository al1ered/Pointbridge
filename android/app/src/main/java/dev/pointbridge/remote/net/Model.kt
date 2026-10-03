package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

// The shapes REMOTE.md documents, parsed with org.json.

data class Agent(
    val id: String, val name: String, val provider: String, val model: String, val role: String,
    val parent: String, val icon: String, val x: Float, val y: Float, val status: String?, val doing: String?,
    val effort: String = "", val args: String = "",
    /** The Routes requests switch; it only takes effect for the main bubble's first member. */
    val routes: Boolean = false,
    /** A sentence the agent editor shows under Effort (such as ultracode with Workflow denied), or null. */
    val warning: String? = null,
    /** The slash commands this agent's CLI offers, when the PC knows them (Claude Code's initialize handshake). */
    val commands: List<SlashCommand> = emptyList(),
    /** Native Claude mode: this agent's chat is a Claude Code session of its own, unwrapped (REMOTE.md, Native Claude mode). */
    val native: Boolean = false,
    /** What that session loaded, once it has run a turn: null for a wrapped agent, or one that hasn't run yet. */
    val session: AgentSession? = null,
) {
    val busy: Boolean get() = status == "Working" || status == "Thinking" || status == "Discussing"

    /** The commands to offer in this chat: a native session's own, else whatever the PC reported for the agent. */
    val slashCommands: List<SlashCommand> get() = session?.commands?.takeIf { it.isNotEmpty() } ?: commands
}

/**
 * A native agent's live Claude Code session (REMOTE.md, Native Claude mode): the model it resolved to, how it asks
 * before acting, whether it loaded the project's memory, and the commands, skills and MCP servers it has.
 */
data class AgentSession(
    val id: String, val model: String, val permissionMode: String, val outputStyle: String, val memory: Boolean,
    val commands: List<SlashCommand> = emptyList(), val skills: List<String> = emptyList(), val mcp: List<String> = emptyList(),
)

/** A slash command an agent's CLI offers (REMOTE.md, /v1/state `team.agents[].commands`). */
data class SlashCommand(val name: String, val description: String? = null, val argumentHint: String? = null)

/**
 * A team. [parents] are the bubbles that can hand it jobs, primary first; a shared team has several. [talk] lists the
 * controllers whose connection also lets the two bubbles' agents ask each other for help (always within [parents]).
 */
data class Bubble(
    val id: String, val name: String, val parent: String, val lead: String?, val members: List<String>,
    val x: Float, val y: Float, val parents: List<String> = if (parent.isEmpty()) emptyList() else listOf(parent),
    val talk: List<String> = emptyList(),
)

/**
 * The team. [peers] are *Communication* connections: unordered pairs of bubble ids (smaller id first) that hand no jobs
 * and aren't part of the hierarchy. Each pair of bubbles has at most one connection (REMOTE.md, snapshot).
 */
data class Team(
    val rootId: String, val unsaved: Boolean, val agents: List<Agent>, val bubbles: List<Bubble>,
    val peers: List<Pair<String, String>> = emptyList(),
) {
    private val agentsById = agents.associateBy { it.id }
    private val bubblesById = bubbles.associateBy { it.id }
    private val peerSet = peers.mapTo(HashSet()) { pair(it.first, it.second) }
    fun agent(id: String?): Agent? = id?.let { agentsById[it] }
    fun bubble(id: String?): Bubble? = id?.let { bubblesById[it] }
    fun groupOf(agentId: String): Bubble? = bubbles.firstOrNull { agentId in it.members }
    val root: Bubble? get() = bubble(rootId) ?: bubbles.firstOrNull { it.parents.isEmpty() }

    /** Whether [agentId] is the main bubble's first member: the one seat where Routes requests does anything. */
    fun routerSeat(agentId: String?): Boolean = agentId != null && root?.let { (it.members.firstOrNull() ?: it.lead) == agentId } == true

    /** Bubbles that [id] can hand jobs to, directly or through the teams under it (hierarchy only: communication never counts). */
    fun below(id: String): Set<String> {
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (b in bubbles) if (cur in b.parents && out.add(b.id)) queue += b.id
        }
        return out
    }

    /** How a connection works: *Hierarchy* hands jobs down, *Communication* lets both sides ask each other, *Both* does both. */
    enum class LinkMode(val wire: String, val label: String) {
        HIERARCHY("hierarchy", "Hierarchy"), BOTH("both", "Hierarchy + communication"), TALK("talk", "Communication");

        val controls: Boolean get() = this != TALK
        val talks: Boolean get() = this != HIERARCHY
    }

    /** One connection. For HIERARCHY and BOTH [a] controls [b] ([controller] is [a]); a TALK connection has no controller. */
    data class Connection(val a: String, val b: String, val mode: LinkMode, val controller: String?) {
        fun joins(x: String, y: String): Boolean = (a == x && b == y) || (a == y && b == x)
        fun other(id: String): String = if (id == a) b else a
    }

    /** One of a bubble's desired connections (the Connections dialog's rows): [otherControls] says who has power, ignored for TALK. */
    data class Edge(val other: String, val mode: LinkMode, val otherControls: Boolean)

    private fun hierarchy(controller: Bubble, child: Bubble) =
        Connection(controller.id, child.id, if (controller.id in child.talk) LinkMode.BOTH else LinkMode.HIERARCHY, controller.id)

    /** Whether [x] and [y] have a *Communication* connection. */
    fun peered(x: String, y: String): Boolean = x != y && pair(x, y) in peerSet

    /** The connection between two bubbles, or null. */
    fun connection(x: String?, y: String?): Connection? {
        val bx = bubble(x) ?: return null
        val by = bubble(y) ?: return null
        if (bx === by) return null
        if (bx.id in by.parents) return hierarchy(bx, by)
        if (by.id in bx.parents) return hierarchy(by, bx)
        if (!peered(bx.id, by.id)) return null
        return if (bubbles.indexOf(bx) <= bubbles.indexOf(by)) Connection(bx.id, by.id, LinkMode.TALK, null) else Connection(by.id, bx.id, LinkMode.TALK, null)
    }

    /** [id]'s connections: its controllers (in [Bubble.parents] order), then the bubbles it controls, then its peers (bubble order). */
    fun connectionsOf(id: String): List<Connection> {
        val self = bubble(id) ?: return emptyList()
        val out = ArrayList<Connection>()
        for (p in self.parents) bubble(p)?.takeIf { it !== self }?.let { out += hierarchy(it, self) }
        for (b in bubbles) if (b !== self && id in b.parents) out += hierarchy(self, b)
        for (b in bubbles) if (b !== self && peered(id, b.id) && id !in b.parents && b.id !in self.parents) connection(id, b.id)?.let { out += it }
        return out
    }

    /** Every connection once: each controller link, then each *Communication* pair. */
    val connections: List<Connection> by lazy {
        val out = ArrayList<Connection>()
        for (b in bubbles) for (p in b.parents) bubble(p)?.takeIf { it !== b }?.let { out += hierarchy(it, b) }
        val seen = HashSet<String>()
        for ((x, y) in peers) {
            val bx = bubble(x) ?: continue
            val by = bubble(y) ?: continue
            if (bx === by || !seen.add(pair(x, y)) || x in by.parents || y in bx.parents) continue
            connection(x, y)?.let { out += it }
        }
        out
    }

    /** The bubbles whose agents [bubbleId]'s agents may ask for help: those joined to it by *Both* or *Communication*. */
    fun talkPartners(bubbleId: String): List<Bubble> = connectionsOf(bubbleId).filter { it.mode.talks }.mapNotNull { bubble(it.other(bubbleId)) }

    /** Why [candidate] can't control [child], in the desktop's words (BubbleLayout.whyNotParent), or null when it can. */
    fun whyNotParent(child: String?, candidate: String?): String? {
        val c = bubble(child)
        val p = bubble(candidate)
        if (c == null || p == null) return "That bubble no longer exists."
        if (c === p) return "A bubble cannot report to itself."
        if (root?.id == c.id) return "The main bubble takes requests from you. Make another bubble main first."
        if (p.id in below(c.id)) return "That would create a loop: “${p.name}” already reports to “${c.name}”."
        return null
    }

    /** This team with whatever connects [x] and [y] taken away, in either direction. */
    fun without(x: String, y: String): Team = copy(
        bubbles = bubbles.map { b ->
            when (b.id) {
                x -> b.unlinked(y)
                y -> b.unlinked(x)
                else -> b
            }
        },
        peers = peers.filter { pair(it.first, it.second) != pair(x, y) },
    )

    /** This team with [id]'s connections replaced by [edges], as the Connections dialog's Save would leave it. */
    fun withConnections(id: String, edges: List<Edge>): Team {
        val parents = HashMap<String, MutableList<String>>()
        val talk = HashMap<String, MutableSet<String>>()
        for (b in bubbles) {
            parents[b.id] = if (b.id == id) ArrayList() else b.parents.filterTo(ArrayList()) { it != id }
            talk[b.id] = if (b.id == id) LinkedHashSet() else b.talk.filterTo(LinkedHashSet()) { it != id }
        }
        val nextPeers = peers.filterTo(ArrayList()) { it.first != id && it.second != id }
        for (e in edges) {
            if (e.other == id || bubble(e.other) == null) continue
            when {
                e.mode == LinkMode.TALK -> pair(id, e.other).split('|').let { nextPeers += it[0] to it[1] }
                e.otherControls -> {
                    parents.getValue(id) += e.other
                    if (e.mode == LinkMode.BOTH) talk.getValue(id) += e.other
                }
                else -> {
                    parents.getValue(e.other) += id
                    if (e.mode == LinkMode.BOTH) talk.getValue(e.other) += id
                }
            }
        }
        return copy(
            bubbles = bubbles.map { b ->
                val ps = parents.getValue(b.id)
                b.copy(parent = ps.firstOrNull() ?: "", parents = ps, talk = talk.getValue(b.id).filter { it in ps })
            },
            peers = nextPeers,
        )
    }

    companion object {
        /** An unordered pair of bubble ids as one key: the smaller id first. */
        fun pair(x: String, y: String): String = if (x <= y) "$x|$y" else "$y|$x"
    }
}

private fun Bubble.unlinked(other: String): Bubble {
    if (other !in parents && other !in talk) return this
    val ps = parents.filter { it != other }
    return copy(parent = ps.firstOrNull() ?: "", parents = ps, talk = talk.filter { it != other })
}

/** One answer an agent offers the user; [description] is the longer line under the label, usually null. */
data class AskOption(val label: String, val description: String? = null)

/**
 * An open question (REMOTE.md, Asking for help): [from] asked [to]; [by] answers (another member of [to]'s bubble
 * after a usage-limit hand-off). [state] is `waiting` or `answering`; [process] is the consult turn's id.
 *
 * [kind] is `agent` for a question between agents. Anything else is a question for the user ([to] is `you`): a plain
 * `question`, a `permission` the CLI wants, or a `plan` to approve. Those carry a short [header], the [options] offered
 * (none for free text), whether several can be picked ([multi]), the longer [detail] behind “Why?”, [deadlineAt] when
 * the agent gives up waiting, and [answer] once it has one. Older desktops send none of them, so they read as `agent`.
 */
data class Ask(
    val id: Int, val from: String, val fromBubble: String, val to: String, val toBubble: String, val by: String,
    val question: String, val state: String, val startedAt: Long, val process: String?,
    val kind: String = "agent", val header: String? = null, val options: List<AskOption> = emptyList(),
    val multi: Boolean = false, val detail: String? = null, val deadlineAt: Long = 0, val answer: String? = null,
) {
    /** A question one agent asked another: it rides a connection on the canvas and the user never answers it. */
    val agentAsk: Boolean get() = kind == "agent"

    /** A question for the user that nothing has answered yet. */
    val open: Boolean get() = !agentAsk && answer == null && (state == "waiting" || state == "answering")

    /** The short line to put in a banner or a notification. */
    val headline: String get() = header?.takeIf { it.isNotBlank() } ?: question
}

/** The `ask` event: a question ended as `answered`, `failed` or `stopped`. */
data class AskEnded(
    val id: Int, val state: String, val from: String, val fromBubble: String, val to: String, val toBubble: String,
    val by: String, val endedAt: Long, val kind: String = "agent", val answer: String? = null,
) {
    val agentAsk: Boolean get() = kind == "agent"
}

data class Message(
    val seq: Long, val author: String, val authorName: String, val kind: String, val at: Long, val text: String,
    val attachments: List<Attachment> = emptyList(),
    /** The agent turns this message holds (REMOTE.md, Agent process), usually none or one. */
    val processes: List<ProcessSummary> = emptyList(),
) {
    val service: Boolean get() = kind == "SYSTEM" || (author == "system" && kind == "TEXT")
}

/** A file in a chat (see REMOTE.md, Attachments). [w]/[h] are pixels, 0 when unknown. */
data class Attachment(val id: String, val name: String, val type: String, val kind: String, val size: Long, val w: Int, val h: Int) {
    val image: Boolean get() = kind == "image"
    val video: Boolean get() = kind == "video"
    /** Whether there is a picture to show for it (a video's first frame comes from the PC). */
    val visual: Boolean get() = image || video
}

data class ChatSummary(
    val key: String, val title: String, val group: Boolean, val bubble: String?, val agent: String?,
    val count: Int, val lastSeq: Long, val typing: List<String>, val working: Boolean, val last: Message?,
    /** Goes up when the desktop rebuilds the thread (its sequence numbers restart). */
    val epoch: Long = 0,
    /** For an agent alone in a bubble that controls others: that bubble, which messages here are requests to. */
    val team: String? = null,
) {
    /** The read-position key: a rebuilt thread starts a fresh one. */
    val markKey: String get() = if (epoch == 0L) key else "$key#$epoch"
}

data class Run(
    val busy: Boolean, val status: String, val startedAt: Long, val isolated: Boolean,
    /** Jobs running or waiting, oldest first (REMOTE.md, Jobs). Empty from desktops that run one thing at a time. */
    val jobs: List<Job> = emptyList(),
    /** Whether the PC reports jobs at all: it runs several at once, takes sends while busy and stops them one by one. */
    val concurrent: Boolean = false,
)

data class Settings(
    val theme: String, val backdrop: String, val sounds: String, val reducedMotion: Boolean,
    val isolateRuns: Boolean, val discussionRounds: Int,
    /** How turns show under messages: collapsed, expanded or hidden. Null from desktops without it. */
    val processView: String? = null,
    /** Budget mode: every Claude turn runs as sonnet, thinking at most at xhigh. The lever for a tight window. */
    val budget: Boolean = false,
    /** Whether new Claude agents start in native mode. Null from desktops without native mode at all. */
    val nativeDefault: Boolean? = null,
    /**
     * Whether a Claude session's terminal is drawn with Pointbridge's chrome around it — the resume
     * picker, the CLI's commands as a menu, interrupt and the permission-mode key — or as the bare
     * screen. Null from desktops without the wrapper at all.
     */
    val sessionChrome: Boolean? = null,
    /** How sessions are shown: "chat" or "terminal". One answer for the project. Null from older desktops. */
    val sessionView: String? = null,
)

data class ChangeFile(val code: String, val badge: String, val path: String, val from: String?, val adds: Int, val dels: Int, val binary: Boolean)

data class Changes(
    val state: String, val folder: String?, val branch: String?, val adds: Int, val dels: Int, val truncated: Boolean,
    val message: String?, val applyable: Boolean, val files: List<ChangeFile>, val count: Int,
)

data class Project(val name: String, val path: String, val branch: String?, val id: String? = null)

data class Choice(val label: String, val value: String)

/** A CLI an agent can run, with its model presets and effort levels (the first of each is Default, value ""). */
data class Provider(val id: String, val label: String, val icon: String, val modelHint: String, val models: List<Choice>, val efforts: List<Choice>)

/**
 * One Claude Code session in Claude mode (REMOTE.md, Claude mode). [id] is also the agent id, so its chat is
 * `agent:<id>`. [dir] is what the user chose (`""` follows the project) and [folder] the folder it actually runs in.
 * [model], [effort] and [args] are `""` when the session takes the CLI's own — never fill them in for the user.
 */
data class ClaudeSession(
    val id: String, val name: String, val dir: String, val folder: String,
    val model: String, val effort: String, val args: String, val createdAt: Long,
    val status: String?, val doing: String?,
    /** What the session runs, as written: `claude --dangerously-skip-permissions` unless the user changed it. */
    val command: String = "",
    /** The PC terminal it runs in, once it has been started, and whether that terminal is still alive. */
    val terminal: String? = null, val running: Boolean = false,
    /** The Claude Code conversation this session's chat is carrying on, or null when it starts a fresh one. */
    val cli: String? = null,
    /**
     * What it may do without asking — Claude Code's own Shift+Tab cycle: "" (ask first), "acceptEdits",
     * "plan" or "bypassPermissions". It goes on the command line the CLI is started with.
     */
    val permission: String = "",
) {
    val busy: Boolean get() = status == "Working" || status == "Thinking"
    val chatKey: String get() = "agent:$id"
    /** Whether this session follows the project's folder rather than one the user picked. */
    val followsProject: Boolean get() = dir.isBlank()
}

/**
 * One conversation Claude Code already has for a session's folder (REMOTE.md, `GET /v1/session/conversations`) —
 * started here or in a plain terminal. Picking one restarts the session with `--resume <id>`.
 */
data class Conversation(
    val id: String, val first: String, val whenMillis: Long, val messages: Int, val more: Boolean, val current: Boolean,
)

/** One level of the PC's folder tree (REMOTE.md, `GET /v1/folders`). */
data class FolderList(
    val path: String, val parent: String?, val project: String?, val home: String?, val entries: List<Folder>,
)

data class Folder(val name: String, val path: String)

data class Snapshot(
    val instance: String, val project: Project, val run: Run, val settings: Settings, val team: Team,
    val chats: List<ChatSummary>, val changes: Changes?, val providers: List<Provider> = emptyList(),
    val screen: ScreenState? = null, val build: BuildState? = null, val projects: List<ProjectEntry> = emptyList(),
    /** Shell sessions on the PC (REMOTE.md, Terminal). Null from desktops without them. */
    val terminals: TerminalsState? = null,
    /** Agent turns running now, as running summaries (REMOTE.md, Agent process). */
    val processes: List<ProcessSummary> = emptyList(),
    /** Open questions between agents and for the user, oldest first. Empty from desktops without asking. */
    val asks: List<Ask> = emptyList(),
    /** What this PC can do beyond 0.9.9: `stopModes`, `questions`, `steps2`, `limits`. Empty from older desktops. */
    val caps: Set<String> = emptySet(),
    /** How much of Claude's usage windows is spent, when the PC reports it. */
    val limits: Limits? = null,
    /** The project's mode: `team` or `claude` (REMOTE.md, Claude mode). Older desktops send none and mean `team`. */
    val mode: String = "team",
    /** The project's Claude Code sessions, newest last. Sent in both modes; empty until Claude mode has been used. */
    val sessions: List<ClaudeSession> = emptyList(),
) {
    /** Whether this project is a list of Claude sessions rather than a team: hide every team surface. */
    val claudeMode: Boolean get() = mode == "claude"

    /** Whether the PC knows about modes at all. An older desktop stays a team and never offers the switch. */
    val modeCapable: Boolean get() = "claudeMode" in caps

    fun session(id: String?): ClaudeSession? = id?.let { s -> sessions.firstOrNull { it.id == s } }
}

/** Claude's usage windows as the PC last saw them (REMOTE.md, /v1/state `limits`). */
data class Limits(val fiveHourPct: Int?, val sevenDayPct: Int?, val resetsAt: Long) {
    /** What the meter draws: the five-hour window, which is the one that runs out mid-prompt; null when unreported. */
    val pct: Int? get() = fiveHourPct?.coerceIn(0, 100)
}

/** Watching and driving the PC's screen (REMOTE.md, Screen). Null from desktops without it. */
data class ScreenState(
    val enabled: Boolean, val ready: Boolean, val live: Boolean, val viewers: Int, val control: Boolean,
    val width: Int, val height: Int, val reason: String?,
    /** The desktop's Pointer speed: slow, normal or fast. */
    val pointerSpeed: String = "normal",
)

data class BuildConfig(val id: String, val name: String, val command: String, val custom: Boolean = false)
data class BuildRunning(val config: String, val name: String, val startedAt: Long)
data class BuildResult(val config: String, val name: String, val ok: Boolean, val exit: Int, val startedAt: Long, val endedAt: Long, val problems: Int, val stopped: Boolean = false)

/** Build configurations on the PC (REMOTE.md, Builds). */
data class BuildState(val tool: String?, val jdk: String?, val configs: List<BuildConfig>, val running: BuildRunning?, val last: BuildResult?, val prefix: String? = null)

/** How the PC reads a typed build command (REMOTE.md, Typed commands): what will run, or why it can't. */
object BuildCommand {
    private val PROGRAMS = setOf("gradle", "sh", "bash", "zsh", "env", "sudo", "time", "cd", "echo", "printf", "cat", "ls", "rm", "cp", "mv", "mkdir",
        "touch", "chmod", "find", "grep", "sed", "awk", "curl", "wget", "tar", "unzip", "sleep", "kill", "pkill", "java", "javac", "git", "make", "mvn",
        "npm", "npx", "pnpm", "yarn", "node", "python", "python3", "cargo", "go", "docker", "adb", "true", "false")
    private val SHELL = listOf("&&", "||", "|", ";", "<", ">", "`", "$(")

    /** The command that runs, or null with [error] set. */
    fun resolve(input: String, prefix: String?): Pair<String?, String?> {
        val t = input.trim()
        if (t.isEmpty()) return null to null
        if ('\n' in t) return null to "One line only"
        if (t.length > 2000) return null to "Too long"
        if (prefix == null) return t to null
        val first = t.substringBefore(' ')
        val rest = t.substring(first.length).trim()
        val shell = SHELL.any { it in t }
        if (first == "./gradlew" || first == "gradlew") return quoted(("./gradlew " + rest).trim(), shell)
        if (shell || '/' in first || first in PROGRAMS) return t to null
        return quoted("$prefix $t", false)
    }

    private fun quoted(command: String, shell: Boolean): Pair<String?, String?> {
        if (!shell && (command.count { it == '"' } % 2 == 1 || command.count { it == '\'' } % 2 == 1)) return null to "Unclosed quote"
        return command to null
    }
}

data class BuildLine(val seq: Long, val text: String, val err: Boolean)
data class BuildProblem(val severity: String, val path: String?, val line: Int, val col: Int, val message: String)

data class ActivityRow(val seq: Long, val agent: String, val kind: String, val detail: String, val path: String?, val at: Long)

data class OutputLine(val seq: Long, val agent: String, val text: String)

data class FileEntry(val name: String, val dir: Boolean, val size: Long)

data class FileView(
    val path: String, val lang: String, val langName: String, val size: Long, val binary: Boolean, val image: Boolean,
    val truncated: Boolean, val lines: List<String>, val spans: List<IntArray>, val markers: IntArray,
    /** For saving back: the content hash, its line ending, whether it ends with one, and whether the PC allows editing. */
    val hash: String? = null, val eol: String = "\n", val finalNewline: Boolean = true, val editable: Boolean = false,
) {
    /** The file's text as it is on the PC (a trailing newline shows up as an empty last line). */
    fun text(): String = lines.joinToString(eol)
}

/** A completion suggestion from the PC (REMOTE.md, Editing); [replace] is set for templates (a postfix one also replaces the expression before the dot). */
data class Completion(val label: String, val insert: String, val kind: String, val detail: String?, val import: String?, val caret: Int? = null, val replace: Int? = null)

/** Where code being completed lives: a project file, or a learn exercise whose world is its own files (REMOTE.md, Editing). */
sealed interface CodePlace {
    fun body(text: String, line: Int, col: Int): JSONObject

    /** This place with anything read from editors taken now, on the calling (UI) thread, so a request can use it anywhere. */
    fun snapshot(): CodePlace = this

    data class Project(val path: String) : CodePlace {
        override fun body(text: String, line: Int, col: Int): JSONObject = JSONObject().put("path", path).put("text", text).put("line", line).put("col", col)
    }

    /** [name] is the file's bare name; [files] gives every file of the exercise as it is now. */
    class Learn(val name: String, val files: () -> List<ExerciseFile>) : CodePlace {
        override fun snapshot(): CodePlace = files().let { taken -> Learn(name) { taken } }

        override fun body(text: String, line: Int, col: Int): JSONObject = JSONObject().put("context", "learn").put("path", name).put("text", text).put("line", line).put("col", col)
            .put("files", org.json.JSONArray().apply { files().forEach { put(JSONObject().put("name", it.name).put("code", it.code)) } })
    }
}

/** Where a project lives and how it builds (REMOTE.md, Projects). */
data class ProjectEntry(val id: String?, val path: String, val name: String, val current: Boolean, val opened: Long, val tool: String?)

data class Hello(val instance: String, val name: String, val project: String, val path: String)

data class CommandResult(
    val ok: Boolean, val message: String?, val error: String?, val data: JSONObject?,
    /** `data` when the PC answers with a plain string, such as the new session's id from `/v1/session/new`. */
    val text: String? = null,
) {
    companion object {
        fun failed(error: String) = CommandResult(false, null, error, null)
    }
}

// ── Parsing ───────────────────────────────────────────────────────────────

private fun JSONObject.str(name: String): String? = if (isNull(name) || !has(name)) null else optString(name)
private fun JSONObject.s(name: String, fallback: String = ""): String = str(name) ?: fallback
private fun JSONObject.f(name: String): Float = optDouble(name, 0.0).toFloat().let { if (it.isNaN()) 0f else it }
private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { getString(it) }
private inline fun <T> JSONArray?.objects(parse: (JSONObject) -> T): List<T> =
    if (this == null) emptyList() else List(length()) { parse(getJSONObject(it)) }

object Parse {
    fun snapshot(o: JSONObject): Snapshot {
        val project = o.optJSONObject("project") ?: JSONObject()
        val run = o.optJSONObject("run") ?: JSONObject()
        val settings = o.optJSONObject("settings") ?: JSONObject()
        val team = o.optJSONObject("team") ?: JSONObject()
        return Snapshot(
            instance = o.s("instance"),
            project = Project(project.s("name"), project.s("path"), project.str("branch"), project.str("id")),
            run = Run(run.optBoolean("busy"), run.s("status", "Ready"), run.optLong("startedAt"), run.optBoolean("isolated"), JobParse.jobs(run.optJSONArray("jobs")), run.has("jobs")),
            settings = Settings(
                settings.s("theme", "pointbridge-dark"), settings.s("backdrop", "gravity"), settings.s("sounds", "normal"),
                settings.optBoolean("reducedMotion"), settings.optBoolean("isolateRuns", true), settings.optInt("discussionRounds", 1),
                settings.str("processView"), settings.optBoolean("budget"),
                if (settings.has("nativeDefault")) settings.optBoolean("nativeDefault") else null,
                if (settings.has("sessionChrome")) settings.optBoolean("sessionChrome") else null,
                settings.str("sessionView"),
            ),
            team = Team(
                team.s("rootId"), team.optBoolean("unsaved"),
                team.optJSONArray("agents").objects(::agent),
                team.optJSONArray("bubbles").objects(::bubble),
                peers(team.optJSONArray("peers")),
            ),
            chats = o.optJSONArray("chats").objects(::chat),
            changes = o.optJSONObject("changes")?.let(::changes),
            providers = o.optJSONArray("providers").objects { p ->
                fun choices(name: String) = p.optJSONArray(name).objects { Choice(it.s("label"), it.s("value")) }
                Provider(p.s("id"), p.s("label", p.s("id")), p.s("icon", p.s("id")), p.s("modelHint", "Default model"), choices("models"), choices("efforts"))
            },
            screen = o.optJSONObject("screen")?.let {
                ScreenState(it.optBoolean("enabled"), it.optBoolean("ready"), it.optBoolean("live"), it.optInt("viewers"), it.optBoolean("control"),
                    it.optInt("width"), it.optInt("height"), it.str("reason"), it.s("pointerSpeed", "normal"))
            },
            build = o.optJSONObject("build")?.let(::build),
            projects = o.optJSONArray("projects").objects { ProjectEntry(it.str("id"), it.s("path"), it.s("name", it.s("path").substringAfterLast('/')), it.optBoolean("current"), it.optLong("opened"), it.str("tool")) },
            terminals = o.optJSONObject("terminals")?.let(TermParse::terminals),
            processes = ProcessParse.running(o.optJSONArray("processes")),
            asks = o.optJSONArray("asks").objects(::ask),
            caps = o.optJSONArray("caps")?.let { a -> (0 until a.length()).mapNotNullTo(LinkedHashSet()) { a.optString(it).takeIf { c -> c.isNotBlank() } } }.orEmpty(),
            // Either percentage may be absent on its own: the PC leaves out a window no CLI has reported.
            limits = o.optJSONObject("limits")?.let {
                Limits(
                    if (it.has("fiveHourPct")) it.optInt("fiveHourPct") else null,
                    if (it.has("sevenDayPct")) it.optInt("sevenDayPct") else null,
                    it.optLong("resetsAt"),
                )
            },
            mode = o.s("mode", "team").ifBlank { "team" },
            sessions = o.optJSONArray("sessions").objects(::session).filter { it.id.isNotBlank() },
        )
    }

    /** `team.peers`: pairs of two different ids, each pair once, smaller id first. Older desktops send none. */
    fun peers(a: JSONArray?): List<Pair<String, String>> {
        if (a == null) return emptyList()
        val out = LinkedHashMap<String, Pair<String, String>>()
        for (i in 0 until a.length()) {
            val p = a.optJSONArray(i) ?: continue
            if (p.length() != 2) continue
            val x = p.optString(0); val y = p.optString(1)
            if (x.isEmpty() || y.isEmpty() || x == y) continue
            val key = Team.pair(x, y)
            out.getOrPut(key) { key.substringBefore('|') to key.substringAfter('|') }
        }
        return out.values.toList()
    }

    fun ask(o: JSONObject) = Ask(
        o.optInt("id"), o.s("from"), o.s("fromBubble"), o.s("to"), o.s("toBubble"), o.s("by", o.s("to")),
        o.s("question"), o.s("state", "waiting"), o.optLong("startedAt"), o.str("process"),
        o.s("kind", "agent").ifBlank { "agent" }, o.str("header")?.takeIf { it.isNotBlank() }, askOptions(o.optJSONArray("options")),
        o.optBoolean("multi"), o.str("detail")?.takeIf { it.isNotBlank() }, o.optLong("deadlineAt"),
        o.str("answer")?.takeIf { it.isNotBlank() },
    )

    /** `options`: objects with a label and an optional description; a desktop that sends bare strings also reads. */
    fun askOptions(a: JSONArray?): List<AskOption> {
        if (a == null) return emptyList()
        val out = ArrayList<AskOption>(a.length())
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i)
            val label = (if (o != null) o.s("label") else a.optString(i)).trim()
            if (label.isEmpty()) continue
            out += AskOption(label, o?.str("description")?.takeIf { it.isNotBlank() })
        }
        return out
    }

    fun askEnded(o: JSONObject) = AskEnded(
        o.optInt("id"), o.s("state"), o.s("from"), o.s("fromBubble"), o.s("to"), o.s("toBubble"), o.s("by", o.s("to")), o.optLong("endedAt"),
        o.s("kind", "agent").ifBlank { "agent" }, o.str("answer")?.takeIf { it.isNotBlank() },
    )

    fun build(o: JSONObject) = BuildState(
        o.str("tool"), o.str("jdk"),
        o.optJSONArray("configs").objects { BuildConfig(it.s("id"), it.s("name", it.s("id")), it.s("command"), it.optBoolean("custom")) },
        o.optJSONObject("running")?.let { BuildRunning(it.s("config"), it.s("name"), it.optLong("startedAt")) },
        o.optJSONObject("last")?.let(::buildResult),
        o.str("prefix"),
    )

    fun buildResult(o: JSONObject) = BuildResult(o.s("config"), o.s("name"), o.optBoolean("ok"), o.optInt("exit"), o.optLong("startedAt"), o.optLong("endedAt"), o.optInt("problems"), o.optBoolean("stopped"))

    fun buildLines(o: JSONObject): List<BuildLine> = o.optJSONArray("lines").objects { BuildLine(it.optLong("seq"), it.s("text"), it.optBoolean("err")) }

    fun buildProblems(o: JSONObject): List<BuildProblem> = o.optJSONArray("problems").objects {
        BuildProblem(it.s("severity", "error"), it.str("path"), it.optInt("line"), it.optInt("col"), it.s("message"))
    }

    fun agent(o: JSONObject) = Agent(
        o.s("id"), o.s("name"), o.s("provider"), o.s("model"), o.s("role"), o.s("parent"), o.s("icon", o.s("provider")),
        o.f("x"), o.f("y"), o.str("status"), o.str("doing"), o.s("effort"), o.s("args"), o.optBoolean("routes"),
        o.str("warning")?.takeIf { it.isNotBlank() },
        commands(o.optJSONArray("commands")),
        o.optBoolean("native"),
        o.optJSONObject("session")?.let { h ->
            AgentSession(h.s("id"), h.s("model"), h.s("permissionMode"), h.s("outputStyle"), h.optBoolean("memory"),
                commands(h.optJSONArray("commands")), h.optJSONArray("skills").strings().filter { it.isNotBlank() },
                h.optJSONArray("mcp").strings().filter { it.isNotBlank() })
        },
    )

    private fun commands(a: org.json.JSONArray?) = a.objects {
        // The PC calls the argument hint `hint` under a session and `argumentHint` on the agent; take either.
        SlashCommand(it.s("name"), it.str("description")?.takeIf { d -> d.isNotBlank() },
            (it.str("hint") ?: it.str("argumentHint"))?.takeIf { h -> h.isNotBlank() })
    }.filter { it.name.isNotBlank() }

    fun bubble(o: JSONObject): Bubble {
        val parent = o.s("parent")
        // Older desktops send only "parent".
        val parents = o.optJSONArray("parents")?.strings()?.filter { it.isNotEmpty() } ?: listOfNotNull(parent.ifEmpty { null })
        // Communication only rides on a controller link; anything else in `talk` is ignored.
        val talk = o.optJSONArray("talk")?.strings()?.filter { it in parents }?.distinct().orEmpty()
        return Bubble(o.s("id"), o.s("name"), parents.firstOrNull() ?: parent, o.str("lead"), o.optJSONArray("members").strings(), o.f("x"), o.f("y"), parents, talk)
    }

    fun message(o: JSONObject) = Message(o.optLong("seq"), o.s("author"), o.s("authorName"), o.s("kind", "TEXT"), o.optLong("at"), o.s("text"),
        o.optJSONArray("attachments").objects(::attachment), ProcessParse.summaries(o.optJSONArray("processes")))

    fun attachment(o: JSONObject) = Attachment(o.s("id"), o.s("name", "file"), o.s("type", "application/octet-stream"), o.s("kind", "file"),
        o.optLong("size"), o.optInt("w"), o.optInt("h"))

    fun chat(o: JSONObject) = ChatSummary(
        o.s("key"), o.s("title"), o.optBoolean("group"), o.str("bubble"), o.str("agent"), o.optInt("count"),
        o.optLong("lastSeq", -1), o.optJSONArray("typing").strings(), o.optBoolean("working"), o.optJSONObject("last")?.let(::message),
        o.optLong("epoch"), o.str("team"),
    )

    fun changes(o: JSONObject) = Changes(
        o.s("state"), o.str("folder"), o.str("branch"), o.optInt("adds"), o.optInt("dels"), o.optBoolean("truncated"),
        o.str("message"), o.optBoolean("applyable"),
        o.optJSONArray("files").objects { ChangeFile(it.s("code"), it.s("badge", it.s("code")), it.s("path"), it.str("from"), it.optInt("adds", -1), it.optInt("dels", -1), it.optBoolean("binary")) },
        o.optInt("count", o.optJSONArray("files")?.length() ?: 0),
    )

    fun activity(o: JSONObject) = ActivityRow(o.optLong("seq"), o.s("agent"), o.s("kind"), o.s("detail"), o.str("path"), o.optLong("at"))

    fun output(o: JSONObject) = OutputLine(o.optLong("seq"), o.s("agent"), o.s("text"))

    fun messages(o: JSONObject): List<Message> = o.optJSONArray("messages").objects(::message)
    fun activityRows(o: JSONObject): List<ActivityRow> = o.optJSONArray("rows").objects(::activity)
    fun outputLines(o: JSONObject): List<OutputLine> = o.optJSONArray("lines").objects(::output)

    fun entries(o: JSONObject): List<FileEntry> = o.optJSONArray("entries").objects { FileEntry(it.s("name"), it.optBoolean("dir"), it.optLong("size")) }

    fun file(o: JSONObject): FileView {
        val lines = o.optJSONArray("lines").strings()
        val spansJson = o.optJSONArray("spans")
        val spans = List(lines.size) { i ->
            val a = spansJson?.optJSONArray(i)
            if (a == null) IntArray(0) else IntArray(a.length()) { a.optInt(it) }
        }
        val markersJson = o.optJSONArray("markers")
        val markers = IntArray(lines.size) { markersJson?.optInt(it) ?: 0 }
        return FileView(o.s("path"), o.s("lang", "PLAIN"), o.s("langName", "Plain text"), o.optLong("size"), o.optBoolean("binary"),
            o.optBoolean("image"), o.optBoolean("truncated"), lines, spans, markers,
            o.str("hash"), o.s("eol", "\n"), o.optBoolean("finalNewline", true), o.optBoolean("editable") && o.str("hash") != null)
    }

    fun hello(o: JSONObject) = Hello(o.s("instance"), o.s("name"), o.s("project"), o.s("path"))

    fun result(o: JSONObject) = CommandResult(
        o.optBoolean("ok"), o.str("message"), o.str("error"), o.optJSONObject("data"),
        // Some commands answer with a bare string: /v1/session/new hands back the new session's id.
        o.opt("data")?.takeIf { it !is JSONObject && it !is JSONArray && it != JSONObject.NULL }?.toString()?.takeIf { it.isNotBlank() },
    )

    fun session(o: JSONObject) = ClaudeSession(
        o.s("id"), o.s("name"), o.s("dir"), o.s("folder"), o.s("model"), o.s("effort"), o.s("args"),
        o.optLong("createdAt"), o.str("status"), o.str("doing"),
        o.s("command"), o.str("terminal")?.takeIf { it.isNotBlank() }, o.optBoolean("running"),
        o.str("cli")?.takeIf { it.isNotBlank() }, o.s("permission"),
    )

    fun conversations(o: JSONObject): List<Conversation> =
        o.optJSONArray("conversations").objects {
            Conversation(it.s("id"), it.s("first"), it.optLong("when"), it.optInt("messages"), it.optBoolean("more"), it.optBoolean("current"))
        }.filter { it.id.isNotBlank() }

    fun folders(o: JSONObject) = FolderList(
        o.s("path"), o.str("parent")?.takeIf { it.isNotBlank() }, o.str("project")?.takeIf { it.isNotBlank() },
        o.str("home")?.takeIf { it.isNotBlank() },
        o.optJSONArray("entries").objects { Folder(it.s("name"), it.s("path")) }.filter { it.path.isNotBlank() },
    )
}
