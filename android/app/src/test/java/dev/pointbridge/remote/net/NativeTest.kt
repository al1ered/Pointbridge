package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeTest {
    private fun ask(question: String, header: String? = null, options: List<String> = emptyList()) = Ask(
        1, "ui", "b1", "you", "", "you", question, "waiting", 0, null,
        kind = "question", header = header, options = options.map { AskOption(it) },
    )

    @Test
    fun parsesNativeAndItsSession() {
        val snap = Parse.snapshot(JSONObject("""{"settings":{"nativeDefault":true},"team":{"agents":[
            {"id":"ui","name":"UI","provider":"claude","native":true,"session":{"id":"9f3abcdef","model":"claude-opus-5",
              "permissionMode":"default","outputStyle":"default","memory":true,
              "commands":[{"name":"context","description":"Show context usage","hint":""},{"name":"cost","description":"","hint":"[days]"}],
              "skills":["pointbridge-screenshot"],"mcp":["github"]}},
            {"id":"be","name":"BE","provider":"claude"}]}}"""))
        val ui = snap.team.agent("ui")!!
        assertTrue(ui.native)
        val session = ui.session!!
        assertEquals("claude-opus-5", session.model)
        assertTrue(session.memory)
        assertEquals(listOf("context", "cost"), session.commands.map { it.name })
        // `hint` under a session is the same field the agent calls `argumentHint`.
        assertNull(session.commands[0].argumentHint)
        assertEquals("[days]", session.commands[1].argumentHint)
        assertEquals("Show context usage", session.commands[0].description)
        assertNull(session.commands[1].description)
        assertEquals(listOf("pointbridge-screenshot"), session.skills)
        assertEquals(listOf("github"), session.mcp)
        assertEquals(session.commands, ui.slashCommands)
        // A wrapped agent has neither, and an older desktop says nothing about the default at all.
        assertFalse(snap.team.agent("be")!!.native)
        assertNull(snap.team.agent("be")!!.session)
        assertEquals(true, snap.settings.nativeDefault)
        assertNull(Parse.snapshot(JSONObject("""{"settings":{}}""")).settings.nativeDefault)
    }

    @Test
    fun slashMenuSearchesNamesThenDescriptions() {
        val commands = listOf(
            SlashCommand("usage", "Show usage limits"),
            SlashCommand("context", "Show context usage"),
            SlashCommand("compact", "Compact the conversation"),
            SlashCommand("cost", "Show the session cost"),
        )
        // A name that starts with what was typed wins over one that merely mentions it.
        assertEquals(listOf("usage", "context"), Native.matches(commands, "usa").map { it.name })
        assertEquals(listOf("compact", "context", "cost"), Native.matches(commands, "co").map { it.name })
        assertEquals(listOf("compact", "context", "cost", "usage"), Native.matches(commands, "").map { it.name })
        assertEquals(listOf("compact", "context", "cost"), Native.matches(commands, "/co").map { it.name })
        assertEquals(2, Native.matches(commands, "", limit = 2).size)
        assertTrue(Native.matches(commands, "zzz").isEmpty())
        // What the composer is searching for, and what a pick leaves behind.
        assertEquals("co", Native.typing("/co"))
        assertNull(Native.typing("/co ntext"))
        assertNull(Native.typing("hello"))
        assertEquals("", Native.typing("/"))
        assertEquals("/usage", Native.insert(SlashCommand("usage", "Show usage limits")))
        assertEquals("/cost ", Native.insert(SlashCommand("cost", null, "[days]")))
    }

    @Test
    fun summarisesWhatTheSessionBrought() {
        val session = AgentSession("9f3", "claude-opus-5", "default", "default", true,
            listOf(SlashCommand("context"), SlashCommand("cost")), listOf("skill-a"), emptyList())
        assertTrue(Native.asks(session))
        val summary = Native.summary(session)
        assertTrue(summary, summary.startsWith("claude-opus-5"))
        assertTrue(summary, "asks before acting" in summary)
        assertTrue(summary, "memory" in summary)
        assertTrue(summary, "1 skill" in summary && "2 commands" in summary)
        assertFalse(summary, "MCP" in summary)
        val unattended = session.copy(permissionMode = "bypassPermissions", memory = false, skills = emptyList(), commands = emptyList())
        assertFalse(Native.asks(unattended))
        assertEquals("claude-opus-5   runs unattended", Native.summary(unattended))
        assertEquals("Claude Code", Native.model(session.copy(model = "  ")))
    }

    @Test
    fun tellsPermissionAndPlanCardsApart() {
        val permission = ask("Run ./gradlew build?\n\ncd /home/x && ./gradlew build", header = "Bash", options = listOf("Allow", "Always in this chat", "Deny"))
        assertTrue(Native.permission(permission))
        assertFalse(Native.plan(permission))
        assertTrue(Native.harnessAsk(permission))
        assertEquals("Run ./gradlew build?", Native.headline(permission))
        assertEquals("cd /home/x && ./gradlew build", Native.body(permission))

        val plan = ask("The plan is ready.\n\n1. Do the thing\n2. Check it", header = "Plan ready", options = listOf("Start building", "Keep planning"))
        assertTrue(Native.plan(plan))
        assertFalse(Native.permission(plan))
        assertEquals("The plan is ready.", Native.headline(plan))
        assertTrue(Native.body(plan).startsWith("1. Do the thing"))

        // An ordinary question is neither, whatever it offers, and a one-line question has no body.
        val question = ask("Overwrite the old file?", header = "Overwrite?", options = listOf("Keep both", "Replace"))
        assertFalse(Native.harnessAsk(question))
        assertEquals("Overwrite the old file?", Native.headline(question))
        assertEquals("", Native.body(question))
        assertFalse(Native.harnessAsk(ask("What now?")))
    }

    @Test
    fun permissionCardsAreAnsweredLikeAnyQuestion() {
        val permission = ask("Write src/Main.java?", header = "Write", options = listOf("Allow", "Always in this chat", "Deny"))
        assertEquals("""{"id":1,"option":"Always in this chat"}""", Asks.answerBody(permission.id, listOf("Always in this chat")).toString())
        assertTrue(permission.open)
        assertFalse(permission.agentAsk)
    }
}
