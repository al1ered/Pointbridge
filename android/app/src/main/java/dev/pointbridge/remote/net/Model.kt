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
) {
    val busy: Boolean get() = status == "Working" || status == "Thinking" || status == "Discussing"
}

/** A team. [parents] are the bubbles that can hand it jobs, primary first; a shared team has several. */
data class Bubble(
    val id: String, val name: String, val parent: String, val lead: String?, val members: List<String>,
    val x: Float, val y: Float, val parents: List<String> = if (parent.isEmpty()) emptyList() else listOf(parent),
)

data class Team(val rootId: String, val unsaved: Boolean, val agents: List<Agent>, val bubbles: List<Bubble>) {
    private val agentsById = agents.associateBy { it.id }
    private val bubblesById = bubbles.associateBy { it.id }
    fun agent(id: String?): Agent? = id?.let { agentsById[it] }
    fun bubble(id: String?): Bubble? = id?.let { bubblesById[it] }
    fun groupOf(agentId: String): Bubble? = bubbles.firstOrNull { agentId in it.members }
    val root: Bubble? get() = bubble(rootId) ?: bubbles.firstOrNull { it.parents.isEmpty() }

    /** Whether [agentId] is the main bubble's first member: the one seat where Routes requests does anything. */
    fun routerSeat(agentId: String?): Boolean = agentId != null && root?.let { (it.members.firstOrNull() ?: it.lead) == agentId } == true

    /** Bubbles that [id] can hand jobs to, directly or through the teams under it. */
    fun below(id: String): Set<String> {
        val out = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(id))
        while (queue.isNotEmpty()) {
            val cur = queue.removeFirst()
            for (b in bubbles) if (cur in b.parents && out.add(b.id)) queue += b.id
        }
        return out
    }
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

data class Snapshot(
    val instance: String, val project: Project, val run: Run, val settings: Settings, val team: Team,
    val chats: List<ChatSummary>, val changes: Changes?, val providers: List<Provider> = emptyList(),
    val screen: ScreenState? = null, val build: BuildState? = null, val projects: List<ProjectEntry> = emptyList(),
    /** Shell sessions on the PC (REMOTE.md, Terminal). Null from desktops without them. */
    val terminals: TerminalsState? = null,
    /** Agent turns running now, as running summaries (REMOTE.md, Agent process). */
    val processes: List<ProcessSummary> = emptyList(),
)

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

data class CommandResult(val ok: Boolean, val message: String?, val error: String?, val data: JSONObject?) {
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
                settings.str("processView"),
            ),
            team = Team(
                team.s("rootId"), team.optBoolean("unsaved"),
                team.optJSONArray("agents").objects(::agent),
                team.optJSONArray("bubbles").objects(::bubble),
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
        )
    }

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
    )

    fun bubble(o: JSONObject): Bubble {
        val parent = o.s("parent")
        // Older desktops send only "parent".
        val parents = o.optJSONArray("parents")?.strings()?.filter { it.isNotEmpty() } ?: listOfNotNull(parent.ifEmpty { null })
        return Bubble(o.s("id"), o.s("name"), parents.firstOrNull() ?: parent, o.str("lead"), o.optJSONArray("members").strings(), o.f("x"), o.f("y"), parents)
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

    fun result(o: JSONObject) = CommandResult(o.optBoolean("ok"), o.str("message"), o.str("error"), o.optJSONObject("data"))
}
