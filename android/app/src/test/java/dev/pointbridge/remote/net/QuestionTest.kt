package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Questions an agent puts to the user (REMOTE.md, `asks` and `/v1/ask/answer`), the `caps` a 0.9.10 desktop announces
 * and the usage meter's numbers. Everything here is optional in the JSON: a 0.9.9 desktop sends none of it and every
 * question reads as one agent asking another, exactly as before.
 */
class QuestionTest {
    private val questionJson = """{"id":12,"from":"ui1","fromBubble":"","to":"you","toBubble":"","by":"",
        "question":"Which should I do?","state":"waiting","startedAt":1000,"process":"9f2c","kind":"question",
        "header":"Overwrite?","options":[{"label":"Keep both","description":"Leaves the old file alone"},{"label":"Replace the old one"}],
        "multi":false,"detail":"Both files define the same mixin.","deadlineAt":1800000}"""

    private fun ask(json: String) = Parse.ask(JSONObject(json))

    private fun turn(id: String, key: String, agent: String) = ProcessSummary(id, agent, key, "chat", "", 0, 0, "running", 0, 0, true)

    @Test
    fun parsesAQuestionForTheUser() {
        val a = ask(questionJson)
        assertEquals("question", a.kind)
        assertFalse(a.agentAsk)
        assertTrue(a.open)
        assertEquals("Overwrite?", a.header)
        assertEquals("Overwrite?", a.headline)
        assertEquals(listOf("Keep both", "Replace the old one"), a.options.map { it.label })
        assertEquals("Leaves the old file alone", a.options[0].description)
        assertNull(a.options[1].description)
        assertFalse(a.multi)
        assertEquals(1800000L, a.deadlineAt)
        assertNull(a.answer)
        // Bare strings read too, and a permission carries its tool name as the header.
        val permission = ask("""{"id":13,"from":"ui1","to":"you","question":"Run `rm -rf build`?","kind":"permission","header":"Bash",
            "options":["Allow","Allow for this chat","Deny"],"state":"waiting"}""")
        assertEquals(listOf("Allow", "Allow for this chat", "Deny"), permission.options.map { it.label })
        assertEquals("permission", permission.kind)
    }

    @Test
    fun anOlderDesktopStillOnlyAsksAgents() {
        val a = ask("""{"id":12,"from":"ui1","fromBubble":"b2","to":"bd1","toBubble":"b4","by":"bd1",
            "question":"Which endpoint returns the chunk list?","state":"answering","startedAt":5,"process":"9f2c"}""")
        assertEquals("agent", a.kind)
        assertTrue(a.agentAsk)
        assertFalse(a.open)
        assertNull(a.header)
        assertEquals("Which endpoint returns the chunk list?", a.headline)
        assertTrue(a.options.isEmpty())
        assertEquals(0L, a.deadlineAt)
        // The `ask` event too: no kind means agents, so the canvas keeps its answer pulse.
        assertTrue(Parse.askEnded(JSONObject("""{"id":12,"state":"answered","from":"ui1","to":"bd1"}""")).agentAsk)
        assertFalse(Parse.askEnded(JSONObject("""{"id":12,"state":"answered","from":"ui1","to":"you","kind":"question","answer":"Keep both"}""")).agentAsk)
    }

    @Test
    fun answeredAndStoppedQuestionsAreClosed() {
        assertFalse(ask("""{"id":12,"to":"you","kind":"question","state":"waiting","answer":"Keep both"}""").open)
        assertFalse(ask("""{"id":12,"to":"you","kind":"question","state":"stopped"}""").open)
        assertEquals("You answered: Keep both", Asks.answered(ask("""{"id":12,"to":"you","kind":"question","answer":"Keep both"}"""), null))
        assertEquals("You answered: Ask me later", Asks.answered(ask(questionJson), "Ask me later"))
        assertNull(Asks.answered(ask(questionJson), null))
    }

    @Test
    fun aQuestionBelongsToTheChatItsTurnRunsIn() {
        val running = mapOf("9f2c" to turn("9f2c", "bubble:b2", "ui1"))
        val a = ask(questionJson)
        assertEquals("bubble:b2", Asks.chatKey(a, running))
        // The desktop sends no `process` on a question put to the user, so matching on it found nothing and every card
        // fell back to the asker's own chat. It is the asker that names the chat: match `from` against a running turn.
        val noProcess = ask("""{"id":14,"from":"ui1","to":"you","kind":"question","question":"Which?","state":"waiting"}""")
        assertNull(noProcess.process)
        assertEquals("bubble:b2", Asks.chatKey(noProcess, running))
        // The turn isn't known here (a routed copy has its own id): the asker's own chat is where it goes.
        assertEquals("agent:ui1", Asks.chatKey(a, emptyMap()))
        assertEquals("agent:ui1", Asks.chatKey(noProcess, emptyMap()))
        // A turn that has ended doesn't claim the question either.
        val done = mapOf("9f2c" to turn("9f2c", "bubble:b2", "ui1").copy(status = "done"))
        assertEquals("agent:ui1", Asks.chatKey(noProcess, done))
        val asks = listOf(a, ask("""{"id":13,"from":"x","to":"bd1","question":"?","state":"waiting"}"""))
        assertEquals(listOf(12), Asks.open(asks).map { it.id })
        assertEquals(listOf(12), Asks.inChat(asks, running, "bubble:b2").map { it.id })
        assertEquals(listOf(12), Asks.inChat(asks, emptyMap(), "agent:ui1").map { it.id })
        assertTrue(Asks.inChat(asks, running, "agent:bd1").isEmpty())
        assertEquals(setOf("bubble:b2"), Asks.chats(asks, running))
    }

    @Test
    fun answersTakeTheShapeTheQuestionAsksFor() {
        val one = Asks.answerBody(12, listOf("Keep both"))
        assertEquals(12, one.optInt("id"))
        assertEquals("Keep both", one.optString("option"))
        assertFalse(one.has("options"))
        assertFalse(one.has("text"))
        val several = Asks.answerBody(12, listOf("A", "B"))
        assertEquals(listOf("A", "B"), List(several.getJSONArray("options").length()) { several.getJSONArray("options").getString(it) })
        assertFalse(several.has("option"))
        val free = Asks.answerBody(12, text = "do the second one")
        assertEquals("do the second one", free.optString("text"))
        assertFalse(free.has("option"))
        // Blank labels never become an option: that would be answering something the agent didn't offer.
        assertEquals("", Asks.answerBody(12, listOf("", " ")).optString("text"))
    }

    @Test
    fun theCountdownReadsAsTimeLeft() {
        val now = 1_000_000L
        assertEquals("40s left", Asks.remaining(now + 40_000, now))
        assertEquals("18 min left", Asks.remaining(now + 18 * 60_000 + 500, now))
        assertEquals("1h 5m left", Asks.remaining(now + 65 * 60_000, now))
        assertNull(Asks.remaining(0, now))
        assertNull(Asks.remaining(now - 1, now))
        assertTrue(Asks.expired(ask("""{"id":12,"to":"you","kind":"question","deadlineAt":999}"""), now))
        assertFalse(Asks.expired(ask("""{"id":12,"to":"you","kind":"question"}"""), now))
    }

    @Test
    fun theSnapshotCarriesCapsLimitsAndCommands() {
        val snap = Parse.snapshot(JSONObject("""{"caps":["stopModes","questions","steps2","limits"],
            "limits":{"fiveHourPct":78,"sevenDayPct":18,"resetsAt":1789000},
            "asks":[$questionJson],
            "team":{"agents":[{"id":"ui1","name":"UiDesigner1","provider":"claude",
                "commands":[{"name":"review","description":"Review the diff","argumentHint":"[path]"},{"name":""}]}]}}"""))
        assertTrue(Stops.modes(snap.caps))
        assertTrue(Asks.answerable(snap.caps))
        val limits = snap.limits!!
        assertEquals(78, limits.pct)
        assertEquals(18, limits.sevenDayPct)
        assertEquals(1789000L, limits.resetsAt)
        assertEquals(1, snap.asks.size)
        assertEquals(listOf("review"), snap.team.agent("ui1")!!.commands.map { it.name })
        assertEquals("[path]", snap.team.agent("ui1")!!.commands[0].argumentHint)
        // A 0.9.9 desktop announces nothing: no meter, no answering from the phone, and Stop says what it really does.
        val old = Parse.snapshot(JSONObject("""{"run":{"busy":true}}"""))
        assertTrue(old.caps.isEmpty())
        assertNull(old.limits)
        assertFalse(Stops.modes(old.caps))
        assertFalse(Asks.answerable(old.caps))
    }
}
