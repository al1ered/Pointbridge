package dev.pointbridge.remote.net

import org.json.JSONObject

// Stopping work (REMOTE.md, /v1/run/stop). A Stop interrupts: the turns running end now, the agents keep their
// sessions and the next message carries on. Only a force stop ends the CLIs outright.

/** What a Stop acts on. */
sealed interface StopTarget {
    /** Every job on the PC (the Live sheet's Stop all, the canvas chip). */
    data object Everything : StopTarget

    /** The jobs working in one chat: its turns end and the job starts nothing further. */
    data class Chat(val key: String) : StopTarget

    /** One agent's turn; the rest of its job goes on. */
    data class Agent(val id: String) : StopTarget

    /** One job from the Live sheet. */
    data class Job(val id: String) : StopTarget
}

object Stops {
    /** Desktops that take `mode` on every shape and answer with a message (0.9.10 and later say so in `caps`). */
    fun modes(caps: Set<String>): Boolean = "stopModes" in caps

    /**
     * The body to send. `mode` rides along on every shape: a stop is an interrupt unless the user forced it, and a
     * desktop too old to read the field only ever killed anyway.
     */
    fun body(target: StopTarget, kill: Boolean = false): JSONObject {
        val body = JSONObject()
        when (target) {
            is StopTarget.Chat -> body.put("key", target.key)
            is StopTarget.Agent -> body.put("agent", target.id)
            is StopTarget.Job -> body.put("job", target.id)
            StopTarget.Everything -> Unit
        }
        return body.put("mode", if (kill) "kill" else "interrupt")
    }

    /**
     * Whether an untargeted Stop really interrupts. 0.9.10 says so in `caps`; 0.9.9 already read `mode:"interrupt"` on
     * an untargeted stop, and it is the first build to report `run.jobs` — so a PC that reports jobs interrupts too.
     * Only older ones, which ignore `mode`, actually end the CLIs.
     */
    fun interrupts(caps: Set<String>, concurrent: Boolean): Boolean = modes(caps) || concurrent

    /** What an untargeted Stop is called: a PC that can't promise an interrupt says so on the button. */
    fun allLabel(caps: Set<String>, jobs: Int, concurrent: Boolean = false): String = when {
        !interrupts(caps, concurrent) -> "Stop all (ends them)"
        jobs > 1 -> "Stop all"
        else -> "Stop"
    }

    /** The confirm an untargeted Stop needs on an older PC, or null when the PC interrupts. */
    fun allConfirm(caps: Set<String>, concurrent: Boolean = false): String? =
        if (interrupts(caps, concurrent)) null
        else "This PC is older than Pointbridge 0.9.9: an untargeted stop ends the CLIs instead of interrupting them. The agents keep their conversations either way."

    const val FORCE_TITLE = "Force stop?"
    const val FORCE_TEXT = "Ends the CLIs outright. The agents keep their conversations, but whatever they were mid-way through is lost."
    const val FORCE_ACTION = "Force stop"
    const val STOP_ALL_TITLE = "Stop everything?"
    const val STOP_ALL_ACTION = "Stop all"
}
