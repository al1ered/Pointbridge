package dev.pointbridge.remote.net

import org.json.JSONArray

// Requests being worked on (REMOTE.md, Jobs).

/** One request: a team job or a direct chat's turn. [working] runs its turns now; [queued] are busy elsewhere and hold it up. */
data class Job(
    val id: String, val key: String, val title: String, val team: Boolean, val startedAt: Long,
    val working: List<String>, val queued: List<String>,
) {
    /** Nothing of it runs yet: every agent it needs is busy with another job. */
    val waiting: Boolean get() = working.isEmpty() && queued.isNotEmpty()
}

/** A send the PC answered with `queued`: the user's messages after [afterSeq] wait until the agent's turn picks them up. [at] is the phone's clock. */
data class QueuedSend(val afterSeq: Long, val at: Long)

object JobParse {
    fun jobs(a: JSONArray?): List<Job> = if (a == null) emptyList() else List(a.length()) { i ->
        val o = a.getJSONObject(i)
        fun ids(name: String): List<String> = o.optJSONArray(name)?.let { arr -> List(arr.length()) { arr.optString(it) } }.orEmpty().filter { it.isNotEmpty() }
        Job(o.optString("id"), o.optString("key"), o.optString("title"), o.optBoolean("team"), o.optLong("startedAt"), ids("working"), ids("queued"))
    }
}

object Jobs {
    /** How long a `queued` answer counts on its own, before the snapshot has caught up with it. */
    const val SEND_GRACE_MS = 5000L

    /** Whether something works in [key]: one of its jobs, or a turn running there. */
    fun inChat(jobs: List<Job>, running: Collection<ProcessSummary>, key: String): Boolean =
        jobs.any { it.key == key } || running.any { it.running && it.key == key }

    /** Whether [agent] is running a turn for some job (the canvas menu's "Stop <name>'s turn"). */
    fun working(jobs: List<Job>, agent: String): Boolean = jobs.any { agent in it.working }

    /** Whether [agent] has work waiting for it. */
    fun queued(jobs: List<Job>, agent: String): Boolean = jobs.any { agent in it.queued }

    /**
     * The seqs of the user's messages in [key] still waiting for a busy agent. A message waits while one of the chat's jobs
     * waits (counted from that job's start), or for a moment after the PC answered its send with `queued` ([send]); either
     * way it stops waiting once a turn in the chat starts after it or anyone but the user writes after it.
     */
    fun queuedMessages(messages: List<Message>, jobs: List<Job>, running: Collection<ProcessSummary>, key: String, send: QueuedSend?, now: Long): Set<Long> {
        val waitingSince = jobs.filter { it.key == key && it.waiting }.minOfOrNull { it.startedAt }
        val fresh = send != null && now - send.at in 0..SEND_GRACE_MS
        if (waitingSince == null && !fresh) return emptySet()
        val out = HashSet<Long>()
        for ((index, m) in messages.withIndex()) {
            if (m.author != "user") continue
            val byJob = waitingSince != null && m.at >= waitingSince - 2000
            val bySend = fresh && m.seq > send!!.afterSeq
            if (!byJob && !bySend) continue
            val started = running.any { it.running && it.key == key && it.startedAt >= m.at }
            val answered = (index + 1 until messages.size).any { val later = messages[it]; later.author != "user" && !later.service }
            if (!started && !answered) out += m.seq
        }
        return out
    }

    /** "BackendDev1 working", "Waiting for Planner", or both names when several. */
    fun who(job: Job, name: (String) -> String): String = when {
        job.working.isNotEmpty() -> job.working.joinToString(", ", transform = name) + " working" +
            if (job.queued.isNotEmpty()) "  then " + job.queued.joinToString(", ", transform = name) else ""
        job.queued.isNotEmpty() -> "Waiting for " + job.queued.joinToString(", ", transform = name)
        else -> "Starting"
    }
}
