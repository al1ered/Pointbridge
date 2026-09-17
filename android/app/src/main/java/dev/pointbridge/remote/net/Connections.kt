package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

/** One row of the Connections dialog: ticked or not, how it connects, and who has power ([otherControls], kept but unused for TALK). */
data class Draft(val on: Boolean, val mode: Team.LinkMode, val otherControls: Boolean)

/**
 * The Connections dialog's pending state for bubble [id] (the desktop's Overlays.connections), free of UI so its rules
 * can be tested. [rows] are keyed by the other bubble; [order] lists the rows whose bubble controls [id], its main
 * controller first. Every direction is checked against a copy of the team with the other pending rows applied, so two
 * ticked rows can't make a loop together; the PC checks again when it saves.
 */
data class ConnectionDraft(val id: String, val rows: Map<String, Draft>, val order: List<String>) {

    /** What the dialog says under a row's name; [warn] when it is a refusal. */
    data class Detail(val text: String, val warn: Boolean)

    /** The row's connection as Save sends it: controllers in [order] first, then the others in bubble order. */
    fun edges(team: Team): List<Team.Edge> {
        val out = ArrayList<Team.Edge>()
        fun controlled(o: String) = rows[o]?.let { it.on && it.mode.controls && it.otherControls } == true
        for (o in order) if (controlled(o) && team.bubble(o) != null && out.none { it.other == o }) out += Team.Edge(o, rows.getValue(o).mode, true)
        for (b in team.bubbles) if (b.id != id && controlled(b.id) && out.none { it.other == b.id }) out += Team.Edge(b.id, rows.getValue(b.id).mode, true)
        for (b in team.bubbles) {
            if (b.id == id) continue
            val d = rows[b.id] ?: continue
            if (!d.on || controlled(b.id)) continue
            out += Team.Edge(b.id, d.mode, false)
        }
        return out
    }

    /** Whether Save would change anything. */
    fun changed(team: Team): Boolean = edges(team) != of(team, id).edges(team)

    /**
     * Why [other] can't control [id] (first) and why [id] can't control [other] (second), with every other pending row
     * applied; null where that direction is fine.
     */
    fun refusals(team: Team, other: String): Pair<String?, String?> {
        val scratch = team.withConnections(id, edges(team).filter { it.other != other })
        return scratch.whyNotParent(id, other) to scratch.whyNotParent(other, id)
    }

    private fun with(other: String, draft: Draft): ConnectionDraft {
        val controls = draft.on && draft.mode.controls && draft.otherControls
        val nextOrder = when {
            controls && other !in order -> order + other
            !controls -> order - other
            else -> order
        }
        return copy(rows = rows + (other to draft), order = nextOrder)
    }

    /** Ticks or unticks [other]. A new tick has [other] control [id] when it can, else [id] control it, else just talk. */
    fun tick(team: Team, other: String): ConnectionDraft {
        val d = rows[other]
        if (d?.on == true) return with(other, d.copy(on = false))
        if (other == id || team.bubble(other) == null) return this
        val (them, mine) = refusals(team, other)
        return with(other, when {
            them == null -> Draft(true, Team.LinkMode.HIERARCHY, true)
            mine == null -> Draft(true, Team.LinkMode.HIERARCHY, false)
            else -> Draft(true, Team.LinkMode.TALK, false)
        })
    }

    /** Why [mode] can't be chosen for [other]'s row: hierarchy modes when neither side may control the other. */
    fun reason(team: Team, other: String, mode: Team.LinkMode): String? {
        if (!mode.controls) return null
        val d = rows[other] ?: return null
        val (them, mine) = refusals(team, other)
        return if (them != null && mine != null) (if (d.otherControls) them else mine) else null
    }

    /** Sets [other]'s mode, keeping its direction when allowed and flipping to the allowed one otherwise. */
    fun choose(team: Team, other: String, mode: Team.LinkMode): ConnectionDraft {
        val d = rows[other]?.takeIf { it.on } ?: return this
        if (!mode.controls) return with(other, d.copy(mode = mode))
        val (them, mine) = refusals(team, other)
        val otherControls = when {
            d.otherControls && them == null -> true
            !d.otherControls && mine == null -> false
            them == null -> true
            mine == null -> false
            else -> return this
        }
        return with(other, d.copy(mode = mode, otherControls = otherControls))
    }

    /** Why [other]'s row can't swap who controls whom, or null. */
    fun swapReason(team: Team, other: String): String? {
        val d = rows[other]?.takeIf { it.on && it.mode.controls } ?: return null
        val (them, mine) = refusals(team, other)
        return if (d.otherControls) mine else them
    }

    fun swap(team: Team, other: String): ConnectionDraft {
        val d = rows[other]?.takeIf { it.on && it.mode.controls } ?: return this
        if (swapReason(team, other) != null) return this
        return with(other, d.copy(otherControls = !d.otherControls))
    }

    /** Why a ticked row's current direction is refused (the team changed while the dialog was open), or null. */
    fun refusal(team: Team, other: String): String? {
        val d = rows[other]?.takeIf { it.on && it.mode.controls } ?: return null
        val (them, mine) = refusals(team, other)
        return if (d.otherControls) them else mine
    }

    fun detail(team: Team, other: String): Detail? {
        val d = rows[other]?.takeIf { it.on } ?: return null
        refusal(team, other)?.let { return Detail(it, true) }
        if (d.mode == Team.LinkMode.TALK) return Detail("Can ask each other for help", false)
        val name = team.bubble(id)?.name.orEmpty()
        var text = if (d.otherControls) "Controls “$name”" else "Takes jobs from “$name”"
        if (d.otherControls) {
            val controllers = edges(team).filter { it.otherControls }
            if (controllers.size >= 2 && controllers.first().other == other) text += " · main controller"
        }
        if (d.mode == Team.LinkMode.BOTH) text += " · can ask each other"
        return Detail(text, false)
    }

    /** The body of `/v1/bubble/connections`. */
    fun body(team: Team): JSONObject = JSONObject().put("id", id).put("connections", JSONArray().apply {
        for (e in edges(team)) put(JSONObject().put("id", e.other).put("mode", e.mode.wire).put("controls", if (e.mode.controls && e.otherControls) "them" else "this"))
    })

    companion object {
        /** The dialog as it opens: every current connection of [id] ticked, controllers in their order. */
        fun of(team: Team, id: String): ConnectionDraft {
            val rows = LinkedHashMap<String, Draft>()
            val order = ArrayList<String>()
            for (c in team.connectionsOf(id)) {
                val other = c.other(id)
                val otherControls = c.mode.controls && c.controller == other
                rows[other] = Draft(true, c.mode, otherControls)
                if (otherControls) order += other
            }
            return ConnectionDraft(id, rows, order)
        }
    }
}
