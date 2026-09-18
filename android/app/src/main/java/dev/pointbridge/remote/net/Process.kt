package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

// What an agent did during a turn (REMOTE.md, Agent process).

/** A turn's summary, carried by messages, the snapshot and `process` events. */
data class ProcessSummary(
    val id: String, val agent: String, val key: String, val purpose: String, val label: String,
    val startedAt: Long, val endedAt: Long, val status: String, val steps: Int, val dropped: Int, val kept: Boolean,
    val counts: Map<String, Int> = emptyMap(),
) {
    val running: Boolean get() = status == "running"

    /** Seconds the turn took, or has taken so far at [now]. */
    fun seconds(now: Long): Long = (((if (running || endedAt <= 0) now else endedAt) - startedAt) / 1000).coerceAtLeast(0)

    /** Every step it had, the dropped ones included. */
    val total: Int get() = steps + dropped
}

/** One step. [i] is its index in the turn: a step sent again (its result arrived) replaces the one with that index. */
data class ProcessStep(
    val i: Int, val kind: String, val at: Long, val title: String, val text: String?, val path: String?,
    val output: String?, val exit: Int?, val failed: Boolean,
    /** The step this one ran under — a subagent's work under its Task step — as the PC names it; null at the top. */
    val parent: String? = null,
    /** This step's own name, when the PC sends one, so its children can point at it. */
    val call: String? = null,
    /** The question this step is about (REMOTE.md, asks), or 0. */
    val ask: Int = 0,
) {
    /** How it's drawn: web searches and page fetches get their own look. */
    val look: String get() = if (kind == "search" && (title.startsWith("Web search:") || title.startsWith("Fetched "))) "web" else kind

    /** The full text behind the title (thinking, a message, a command, a brief, an error). */
    val body: String get() = text ?: title
}

/** A turn with the steps the phone has of it, in index order. [complete] once every kept step is here. */
data class ProcessData(val summary: ProcessSummary?, val steps: List<ProcessStep> = emptyList(), val loading: Boolean = false, val error: String? = null) {
    val complete: Boolean get() = summary != null && (!summary.kept || steps.size >= summary.steps)
}

private fun JSONObject.str(name: String): String? = if (isNull(name) || !has(name)) null else optString(name)

object ProcessParse {
    fun summary(o: JSONObject): ProcessSummary {
        val counts = o.optJSONObject("counts")
        return ProcessSummary(
            o.optString("id"), o.optString("agent"), o.optString("key"), o.optString("purpose"), o.optString("label"),
            o.optLong("startedAt"), o.optLong("endedAt"), o.optString("status", "done"), o.optInt("steps"), o.optInt("dropped"),
            o.optBoolean("kept", true),
            counts?.keys()?.asSequence()?.associateWith { counts.optInt(it) }.orEmpty(),
        )
    }

    /**
     * Where a step's own name can arrive; a child's `p` is matched against it, then against the parent's index. Only
     * these two: a looser guess would hang a subagent's steps under the wrong parent, and being wrong is worse than
     * the flat list an unmatched parent falls back to.
     */
    private val ID_FIELDS = listOf("c", "call")

    fun step(o: JSONObject) = ProcessStep(
        o.optInt("i"), o.optString("kind"), o.optLong("at"), o.optString("title"), o.str("text"), o.str("path"), o.str("output"),
        if (o.has("exit") && !o.isNull("exit")) o.optInt("exit") else null, o.optBoolean("failed"),
        o.str("p")?.takeIf { it.isNotEmpty() },
        ID_FIELDS.firstNotNullOfOrNull { name -> o.str(name)?.takeIf { it.isNotEmpty() } },
        o.optInt("ask"),
    )

    fun summaries(a: JSONArray?): List<ProcessSummary> = if (a == null) emptyList() else List(a.length()) { summary(a.getJSONObject(it)) }

    fun steps(a: JSONArray?): List<ProcessStep> = if (a == null) emptyList() else List(a.length()) { step(a.getJSONObject(it)) }

    /** The snapshot's running turns: `{id, key, agent, purpose, label, startedAt}` as running summaries. */
    fun running(a: JSONArray?): List<ProcessSummary> = if (a == null) emptyList() else List(a.length()) { i ->
        val o = a.getJSONObject(i)
        ProcessSummary(o.optString("id"), o.optString("agent"), o.optString("key"), o.optString("purpose"), o.optString("label"),
            o.optLong("startedAt"), 0, "running", 0, 0, true)
    }
}

/** A step with the steps that ran under it. [more] children the PC sent were dropped to keep the list readable. */
data class StepTree(val step: ProcessStep, val children: List<ProcessStep> = emptyList(), val more: Int = 0)

/** One line of a `todo` step; [state] is `done`, `doing` or `todo`. */
data class Todo(val state: String, val text: String)

object Processes {
    /** How many steps of one subagent are drawn; the rest are counted in the parent's “+N more”. */
    const val MAX_CHILDREN = 60

    /**
     * [steps] as a one-deep tree: a step whose parent names an earlier step's own name (or its index) hangs under it.
     * Anything else stays where it is — which is also what a desktop that sends no parents gives, so an unresolvable
     * parent degrades to today's flat list instead of an invented tree.
     */
    fun tree(steps: List<ProcessStep>, maxChildren: Int = MAX_CHILDREN): List<StepTree> {
        if (steps.none { it.parent != null }) return steps.map { StepTree(it) }
        val at = HashMap<String, Int>()
        val tops = ArrayList<ProcessStep>(steps.size)
        val children = HashMap<Int, ArrayList<ProcessStep>>()
        val dropped = HashMap<Int, Int>()
        for (s in steps) {
            val parent = s.parent?.let { at[it] }
            if (parent == null) {
                val index = tops.size
                tops += s
                s.call?.let { at.putIfAbsent(it, index) }
                at.putIfAbsent(s.i.toString(), index)
            } else {
                val list = children.getOrPut(parent) { ArrayList() }
                if (list.size < maxChildren) list += s else dropped[parent] = (dropped[parent] ?: 0) + 1
            }
        }
        return tops.mapIndexed { index, s -> StepTree(s, children[index].orEmpty(), dropped[index] ?: 0) }
    }

    /** A `todo` step's checklist: lines of "- [x] done", "- [>] in progress", "- [ ] pending". */
    fun todos(text: String?): List<Todo> {
        if (text.isNullOrBlank()) return emptyList()
        val out = ArrayList<Todo>()
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.length < 6 || line[1] != ' ' || line[2] != '[' || line[4] != ']') continue
            if (line[0] != '-' && line[0] != '*') continue
            val body = line.substring(5).trim()
            if (body.isEmpty()) continue
            out += Todo(when (line[3].lowercaseChar()) { 'x' -> "done"; '>' -> "doing"; else -> "todo" }, body)
        }
        return out
    }

    /** "3 of 7 done", under a todo step whose title the PC didn't set. */
    fun todoLabel(todos: List<Todo>): String = todos.count { it.state == "done" }.toString() + " of " + todos.size + " done"

    /** [old] with [new] steps added, a step with an index already there replacing it; in index order. */
    fun merge(old: List<ProcessStep>, new: List<ProcessStep>): List<ProcessStep> {
        if (new.isEmpty()) return old
        if (old.isEmpty()) return new.sortedBy { it.i }.distinctBy { it.i }
        val byIndex = LinkedHashMap<Int, ProcessStep>(old.size + new.size)
        for (s in old) byIndex[s.i] = s
        for (s in new) byIndex[s.i] = s
        return byIndex.values.sortedBy { it.i }
    }

    /** "58s", "1m 12s", "2h 5m" (the desktop's wording). */
    fun duration(seconds: Long): String = when {
        seconds < 60 -> "${seconds}s"
        seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s"
        else -> "${seconds / 3600}h ${seconds / 60 % 60}m"
    }

    /** A running turn's clock: "0:07", "12:40". */
    fun clock(seconds: Long): String = "${seconds / 60}:" + (seconds % 60).toString().padStart(2, '0')

    /** "Worked for 1m 12s", or "Planner failed after 40s" when the turn isn't the message author's. */
    fun label(s: ProcessSummary, author: String?, agentName: String, now: Long): String {
        val verb = when (s.status) {
            "failed" -> "failed after "
            "stopped" -> "stopped after "
            "handedOff" -> "handed off after "
            "interrupted" -> "interrupted after "
            else -> "worked for "
        }
        val time = duration(s.seconds(now))
        val own = author != null && (author == s.agent || author == "agent:" + s.agent)
        return if (own) verb.replaceFirstChar { it.uppercaseChar() } + time else "$agentName $verb$time"
    }

    fun stepsLabel(s: ProcessSummary): String = when (val n = s.total) {
        0 -> "no steps"
        1 -> "1 step"
        else -> "$n steps"
    }

    /** Whether a last message step says what [message] (the reply the turn ended with) says, so it can be left out. */
    fun echoes(step: ProcessStep, message: String?): Boolean {
        if (message == null || step.kind != "message") return false
        val a = normal(step.body)
        val b = normal(message)
        val n = minOf(60, minOf(a.length, b.length)) - 1
        return n >= 12 && a.regionMatches(0, b, 0, n)
    }

    private fun normal(text: String) = text.replace("**", "").replace(Regex("\\s+"), " ").trim()

    /** The turns running for [key] that no loaded message holds yet, oldest first. */
    fun live(running: Collection<ProcessSummary>, key: String, held: Set<String>): List<ProcessSummary> =
        running.filter { it.running && it.key == key && it.id !in held }.sortedBy { it.startedAt }

    /** A path as the phone's explorer opens it: relative to the project, or null when it's outside. */
    fun projectPath(path: String?, projectRoot: String): String? {
        if (path.isNullOrBlank()) return null
        val root = projectRoot.trimEnd('/')
        val relative = when {
            root.isNotEmpty() && path.startsWith("$root/") -> path.removePrefix("$root/")
            path.startsWith("/") -> return null
            else -> path.removePrefix("./")
        }
        return relative.takeIf { it.isNotBlank() && relative.split('/').none { seg -> seg == ".." || seg.startsWith(".") } }
    }

    /**
     * A workflow step's totals: the last line of its output (“Workflow review-auth: Review the auth module — running ·
     * 23.1k tokens · 16 tool calls · 1m 12s”), or null before any arrived.
     */
    fun workflowTotals(step: ProcessStep): String? =
        step.output?.trimEnd()?.substringAfterLast('\n')?.trim()?.takeIf { step.kind == "workflow" && it.isNotEmpty() }

    /** The last [n] lines of a long output, with a leading ellipsis line when cut. */
    fun lastLines(text: String, n: Int): String {
        val lines = text.trimEnd().split("\n")
        return if (lines.size <= n) text.trimEnd() else "…\n" + lines.takeLast(n).joinToString("\n")
    }
}
