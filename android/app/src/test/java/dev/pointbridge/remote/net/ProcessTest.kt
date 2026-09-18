package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProcessTest {
    private val summaryJson = """{"id":"9f2c","agent":"ui","key":"bubble:b2","purpose":"work","label":"Starting on the job",
        "startedAt":1000,"endedAt":73000,"status":"done","steps":14,"dropped":2,"kept":true,"counts":{"command":2,"edit":3,"read":6}}"""

    @Test
    fun parsesSummary() {
        val s = ProcessParse.summary(JSONObject(summaryJson))
        assertEquals("9f2c", s.id)
        assertEquals("bubble:b2", s.key)
        assertFalse(s.running)
        assertEquals(72, s.seconds(999_999))
        assertEquals(16, s.total)
        assertEquals(mapOf("command" to 2, "edit" to 3, "read" to 6), s.counts)
    }

    @Test
    fun parsesSteps() {
        val step = ProcessParse.step(JSONObject("""{"i":3,"kind":"command","at":5,"title":"./gradlew build","text":"./gradlew build\n  --info",
            "path":null,"output":"BUILD FAILED","exit":1,"failed":true}"""))
        assertEquals(3, step.i)
        assertEquals("command", step.look)
        assertNull(step.path)
        assertEquals(1, step.exit)
        assertTrue(step.failed)
        assertTrue(step.body.contains("--info"))
        val web = ProcessParse.step(JSONObject("""{"i":0,"kind":"search","title":"Web search: fabric mixin"}"""))
        assertEquals("web", web.look)
        assertNull(web.exit)
        assertNull(web.text)
        assertEquals("Web search: fabric mixin", web.body)
    }

    @Test
    fun messagesAndSnapshotCarryTurns() {
        val m = Parse.message(JSONObject("""{"seq":4,"author":"ui","authorName":"UI","kind":"TEXT","at":1,"text":"Done","processes":[$summaryJson]}"""))
        assertEquals(1, m.processes.size)
        assertEquals(Parse.message(JSONObject("""{"seq":4,"text":"x"}""")).processes, emptyList<ProcessSummary>())
        val snap = Parse.snapshot(JSONObject("""{"settings":{"processView":"expanded"},"processes":[{"id":"a","key":"agent:ui","agent":"ui","purpose":"chat","label":"Replying","startedAt":7}]}"""))
        assertEquals("expanded", snap.settings.processView)
        assertEquals(1, snap.processes.size)
        assertTrue(snap.processes[0].running)
        assertNull(Parse.snapshot(JSONObject("{}")).settings.processView)
    }

    @Test
    fun askAndWorkflowSteps() {
        val ask = ProcessParse.step(JSONObject("""{"i":4,"kind":"ask","at":5,"title":"Asked BackendDev1: Which endpoint returns the chunk list?",
            "text":"/tmp/pointbridge-ask-u-1a2b3c4d/ui1/ask BackendDev1 \"Which endpoint returns the chunk list?\"","output":"Answer from BackendDev1 (Backend) to #12, after 41s:\nGET /v1/chunks"}"""))
        assertEquals("ask", ask.kind)
        assertEquals("ask", ask.look)
        assertTrue(ask.output!!.startsWith("Answer from BackendDev1"))
        assertNull(Processes.workflowTotals(ask))
        val tree = "Phase 1 · Explore — 2 of 2 done\n  done     auth-reader · haiku · 12.1k tokens · 9 tools · 41s\n" +
            "Workflow review-auth: Review the auth module — running · 23.1k tokens · 16 tool calls · 1m 12s\n"
        val wf = ProcessParse.step(JSONObject().put("i", 2).put("kind", "workflow").put("title", "Workflow review-auth")
            .put("text", "/home/u/.claude/workflows/review-auth.js").put("output", tree))
        assertEquals("workflow", wf.look)
        assertEquals("Workflow review-auth: Review the auth module — running · 23.1k tokens · 16 tool calls · 1m 12s", Processes.workflowTotals(wf))
        assertNull(Processes.workflowTotals(wf.copy(output = null)))
        assertTrue(ProcessParse.step(JSONObject("""{"i":2,"kind":"workflow","title":"Workflow x","failed":true}""")).failed)
        val consult = ProcessParse.summary(JSONObject("""{"id":"c1","agent":"bd1","key":"agent:bd1","purpose":"consult","label":"Answering UiDesigner1's question"}"""))
        assertEquals("consult", consult.purpose)
    }

    /**
     * Subagents and workflows send their steps with the step that started them named in `p`. The phone hangs them under
     * it when it can place it — by the parent's own name, or by its index — and otherwise leaves them where they are,
     * which is what a desktop that sends no parents gives anyway.
     */
    @Test
    fun subagentStepsHangUnderTheirParent() {
        fun s(i: Int, kind: String, title: String, parent: String? = null, call: String? = null) = ProcessStep(i, kind, 0, title, null, null, null, null, false, parent, call)
        val byName = Processes.tree(listOf(
            s(0, "think", "Planning"),
            s(1, "task", "Agent: auth-reader", call = "toolu_1"),
            s(2, "read", "Read Auth.java", parent = "toolu_1"),
            s(3, "command", "./gradlew build", parent = "toolu_1"),
            s(4, "message", "Done"),
        ))
        assertEquals(listOf(0, 1, 4), byName.map { it.step.i })
        assertEquals(listOf(2, 3), byName[1].children.map { it.i })
        assertEquals(0, byName[1].more)
        assertTrue(byName[0].children.isEmpty())
        // A desktop that names the parent by its index reads the same.
        val byIndex = Processes.tree(listOf(s(0, "task", "Agent: x"), s(1, "read", "Read y", parent = "0")))
        assertEquals(listOf(0), byIndex.map { it.step.i })
        assertEquals(listOf(1), byIndex[0].children.map { it.i })
        // A parent this phone can't place: the step stays in the list instead of vanishing under an invented parent.
        val loose = Processes.tree(listOf(s(0, "task", "Agent: x", call = "toolu_1"), s(1, "read", "Read y", parent = "toolu_9")))
        assertEquals(listOf(0, 1), loose.map { it.step.i })
        assertTrue(loose.all { it.children.isEmpty() })
        // No parents at all is today's flat list.
        assertEquals(listOf(0, 1), Processes.tree(listOf(s(0, "read", "a"), s(1, "read", "b"))).map { it.step.i })
        // Past the cap the rest are counted, not drawn.
        val many = listOf(s(0, "task", "Agent: x", call = "t")) + (1..70).map { s(it, "read", "Read $it", parent = "t") }
        val capped = Processes.tree(many)
        assertEquals(60, capped[0].children.size)
        assertEquals(10, capped[0].more)
        val tight = Processes.tree(many, maxChildren = 2)[0]
        assertEquals(2, tight.children.size)
        assertEquals(68, tight.more)
    }

    @Test
    fun parsesParentsAndTodos() {
        val child = ProcessParse.step(JSONObject("""{"i":7,"kind":"read","title":"Read Auth.java","p":"toolu_1"}"""))
        assertEquals("toolu_1", child.parent)
        assertNull(child.call)
        assertNull(ProcessParse.step(JSONObject("""{"i":7,"kind":"read","title":"Read Auth.java"}""")).parent)
        assertEquals("toolu_1", ProcessParse.step(JSONObject("""{"i":6,"kind":"task","title":"Agent","c":"toolu_1"}""")).call)
        assertEquals(12, ProcessParse.step(JSONObject("""{"i":8,"kind":"question","title":"Which should I do?","ask":12}""")).ask)
        // The plan step: one step for the whole list, replaced in place as items are ticked off.
        val todos = Processes.todos("- [x] Read the mixin\n- [>] Fix the refmap\n- [ ] Run the tests\nnot a todo")
        assertEquals(listOf("done", "doing", "todo"), todos.map { it.state })
        assertEquals("Fix the refmap", todos[1].text)
        assertEquals("1 of 3 done", Processes.todoLabel(todos))
        assertTrue(Processes.todos(null).isEmpty())
        assertTrue(Processes.todos("nothing here").isEmpty())
    }

    @Test
    fun mergesStepsByIndex() {
        fun s(i: Int, title: String, output: String? = null) = ProcessStep(i, "command", 0, title, null, null, output, null, false)
        val merged = Processes.merge(listOf(s(0, "a"), s(1, "b")), listOf(s(1, "b", "ok"), s(2, "c")))
        assertEquals(listOf(0, 1, 2), merged.map { it.i })
        assertEquals("ok", merged[1].output)
        assertEquals(listOf(0, 1), Processes.merge(emptyList(), listOf(s(1, "b"), s(0, "a"))).map { it.i })
    }

    @Test
    fun completeOnlyWithEveryKeptStep() {
        val s = ProcessParse.summary(JSONObject(summaryJson))
        val step = ProcessStep(13, "read", 0, "Read x", null, null, null, null, false)
        assertFalse(ProcessData(s, listOf(step)).complete) // joined part-way
        assertFalse(ProcessData(null).complete)
        assertTrue(ProcessData(s.copy(kept = false)).complete)
        assertTrue(ProcessData(s.copy(steps = 1), listOf(step)).complete)
    }

    @Test
    fun wording() {
        val s = ProcessParse.summary(JSONObject(summaryJson))
        assertEquals("Worked for 1m 12s", Processes.label(s, "ui", "UI", 0))
        assertEquals("UI worked for 1m 12s", Processes.label(s, "system", "UI", 0))
        assertEquals("Planner failed after 1m 12s", Processes.label(s.copy(status = "failed"), "user", "Planner", 0))
        assertEquals("Handed off after 1m 12s", Processes.label(s.copy(status = "handedOff"), "agent:ui", "UI", 0))
        assertEquals("Interrupted after 1m 12s", Processes.label(s.copy(status = "interrupted"), "ui", "UI", 0))
        assertEquals("16 steps", Processes.stepsLabel(s))
        assertEquals("1 step", Processes.stepsLabel(s.copy(steps = 1, dropped = 0)))
        assertEquals("no steps", Processes.stepsLabel(s.copy(steps = 0, dropped = 0)))
        assertEquals("58s", Processes.duration(58))
        assertEquals("2h 5m", Processes.duration(7500))
        assertEquals("12:04", Processes.clock(724))
    }

    @Test
    fun echoAndLive() {
        val reply = "I added the **Freeze** mode to Velocity and moved the hold into MovementHold."
        val echo = ProcessStep(9, "message", 0, "I added…", "I added the Freeze mode to Velocity and moved the hold", null, null, null, false)
        assertTrue(Processes.echoes(echo, reply))
        assertFalse(Processes.echoes(echo.copy(kind = "think"), reply))
        assertFalse(Processes.echoes(echo.copy(text = "Short"), reply))
        val a = ProcessParse.running(org.json.JSONArray("""[{"id":"a","key":"k","startedAt":5},{"id":"b","key":"k","startedAt":2},{"id":"c","key":"other"}]"""))
        assertEquals(listOf("b"), Processes.live(a, "k", setOf("a")).map { it.id })
    }

    @Test
    fun projectPaths() {
        assertEquals("src/Foo.java", Processes.projectPath("/home/u/nilmod/src/Foo.java", "/home/u/nilmod"))
        assertEquals("src/Foo.java", Processes.projectPath("src/Foo.java", "/home/u/nilmod/"))
        assertNull(Processes.projectPath("/tmp/worktree/src/Foo.java", "/home/u/nilmod"))
        assertNull(Processes.projectPath(".git/config", "/home/u/nilmod"))
        assertNull(Processes.projectPath("../x", "/home/u/nilmod"))
        assertEquals("…\nc\nd", Processes.lastLines("a\nb\nc\nd\n", 2))
    }
}
