package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

// Questions the agents put to the user (REMOTE.md, asks and POST /v1/ask/answer).

object Asks {
    /** Every question waiting for the user, oldest first. Questions between agents are not the user's to answer. */
    fun open(asks: List<Ask>): List<Ask> = asks.filter { it.open }

    /**
     * The chat a question belongs in: the chat of the turn that asked it, or the asker's own chat when that turn
     * isn't known here (a routed job's copy runs under another process id).
     */
    fun chatKey(ask: Ask, running: Map<String, ProcessSummary>): String =
        running.values.firstOrNull { it.running && it.agent == ask.from }?.key?.takeIf { it.isNotEmpty() }
            ?: ask.process?.let { running[it]?.key }?.takeIf { it.isNotEmpty() }
            ?: ("agent:" + ask.from)

    /** The open questions to show in [key]: the ones whose turn runs there, and the ones this chat's agent asked. */
    fun inChat(asks: List<Ask>, running: Map<String, ProcessSummary>, key: String): List<Ask> =
        open(asks).filter { chatKey(it, running) == key || key == "agent:" + it.from }

    /** The chats with a question waiting, for the dot on a chat row. */
    fun chats(asks: List<Ask>, running: Map<String, ProcessSummary>): Set<String> =
        open(asks).mapTo(LinkedHashSet()) { chatKey(it, running) }

    /**
     * The body `POST /v1/ask/answer` takes: one of the offered labels, several of them (only when the question is
     * `multi`), or free text when it offered none.
     */
    fun answerBody(id: Int, labels: List<String> = emptyList(), text: String? = null): JSONObject {
        val body = JSONObject().put("id", id)
        val picked = labels.filter { it.isNotBlank() }
        return when {
            picked.size > 1 -> body.put("options", JSONArray(picked))
            picked.size == 1 -> body.put("option", picked[0])
            else -> body.put("text", text.orEmpty())
        }
    }

    /** "18 min left", "40s left", "1h 5m left", or null with no deadline or once it has passed. */
    fun remaining(deadlineAt: Long, now: Long): String? {
        if (deadlineAt <= 0) return null
        val secs = (deadlineAt - now) / 1000
        return when {
            secs <= 0 -> null
            secs < 60 -> "${secs}s left"
            secs < 3600 -> "${secs / 60} min left"
            else -> "${secs / 3600}h ${secs / 60 % 60}m left"
        }
    }

    /** Whether nobody answered in time: the agent used its own judgement and carried on. */
    fun expired(ask: Ask, now: Long): Boolean = ask.deadlineAt in 1 until now

    /** What the card says once it has been answered here or on the PC. */
    fun answered(ask: Ask, local: String?): String? = (ask.answer ?: local)?.let { "You answered: $it" }

    /** The banner and notification line: “UiDesigner1 is asking you”. */
    fun asking(ask: Ask, name: (String) -> String): String = name(ask.from) + " is asking you"

    /** Whether this PC takes answers from the phone at all (older ones only show the question). */
    fun answerable(caps: Set<String>): Boolean = "questions" in caps
}
