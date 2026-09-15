package dev.pointbridge.remote.net

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LearnTest {
    private val courseJson = """
        {"id":"java","title":"Java","version":"7",
         "units":[
           {"id":"u1","title":"Basics","summary":"Types","level":"basics","lessons":[
             {"id":"l1","title":"Variables","minutes":6,"exercises":["e1","e2"]},
             {"id":"l2","title":"Loops","minutes":8,"exercises":[]}]},
           {"id":"u2","title":"Generics","summary":"","level":"core","lessons":[
             {"id":"l3","title":"Bounds","minutes":9,"exercises":["e3"]}]}],
         "placement":{"id":"p","title":"Placement","questions":12}}
    """.trimIndent()

    private val course = LearnParse.course(JSONObject(courseJson))

    private fun progress(json: String) = LearnParse.progress(JSONObject(json))

    @Test
    fun parsesCourse() {
        assertEquals("7", course.version)
        assertEquals(2, course.units.size)
        assertEquals("basics", course.units[0].level)
        assertEquals(listOf("e1", "e2"), course.units[0].lessons[0].exercises)
        assertEquals(3, course.lessonCount)
        assertEquals(12, course.placement?.questions)
        assertEquals("u2", course.unitOf("l3")?.id)
        assertEquals("l1", course.lessonOfExercise("e2")?.id)
    }

    @Test
    fun parsesLessonBlocksAndSkipsUnknownOnes() {
        val lesson = LearnParse.lesson(JSONObject("""
            {"id":"l1","title":"Variables","minutes":6,"exercises":["e1"],"blocks":[
              {"type":"text","md":"**Hi**"},
              {"type":"code","lang":"java","code":"int x = 1;","caption":"A local"},
              {"type":"note","tone":"modding","md":"Mixins"},
              {"type":"quiz","id":"q1","question":"Which?","options":["a","b"],"answer":1,"why":"b"},
              {"type":"video","url":"x"},
              {"type":"quiz","id":"q2","question":"Empty","options":[],"answer":0}
            ]}
        """.trimIndent()))
        assertEquals(4, lesson.blocks.size)
        assertEquals(LessonBlock.Code("java", "int x = 1;", "A local"), lesson.blocks[1])
        assertEquals("modding", (lesson.blocks[2] as LessonBlock.Note).tone)
        assertEquals(1, (lesson.blocks[3] as LessonBlock.Quiz).answer)
    }

    @Test
    fun parsesExerciseSolutionPlacement() {
        val ex = LearnParse.exercise(JSONObject("""
            {"id":"e1","title":"Sum","lesson":"l1","minutes":5,"prompt":"Add","files":[{"name":"Main.java","code":"class Main{}","editable":true},{"name":"Helper.java","code":"x","editable":false}],
             "checks":[{"name":"sum","description":"Adds two ints"}],"hints":["one","two"],"hasSolution":true}
        """.trimIndent()))
        assertEquals(2, ex.files.size)
        assertFalse(ex.files[1].editable)
        assertEquals("Adds two ints", ex.checks[0].description)
        assertEquals(listOf("one", "two"), ex.hints)
        val sol = LearnParse.solution(JSONObject("""{"files":[{"name":"Main.java","code":"done"}],"explanation":"because"}"""))
        assertEquals("done", sol.files[0].code)
        val qs = LearnParse.placement(JSONObject("""{"questions":[{"id":"p1","unit":"u1","question":"?","options":["a","b","c"],"answer":2,"why":"c"}]}"""))
        assertEquals(2, qs[0].answer)
        assertEquals("u1", qs[0].unit)
    }

    @Test
    fun parsesRunsAndVerify() {
        val run = LearnParse.run(JSONObject("""
            {"compiled":false,"diagnostics":[{"file":"Main.java","line":3,"col":9,"severity":"error","message":"';' expected"}],
             "checks":[],"stdout":"","stderr":"","timedOut":false,"crashed":false,"passed":false,"ms":312}
        """.trimIndent()))
        assertFalse(run.compiled)
        assertEquals(3, run.diagnostics[0].line)
        assertTrue(run.diagnostics[0].error)
        assertFalse(run.ranCleanly)
        assertFalse(run.reviewable)
        val ok = LearnParse.run(JSONObject("""{"compiled":true,"checks":[{"name":"a","passed":false,"message":"expected 3","error":false,"category":"behavior"}],"stdout":"2","stderr":"","timedOut":false,"crashed":false,"passed":false,"ms":40}"""))
        assertTrue(ok.ranCleanly)
        assertEquals("expected 3", ok.checks[0].message)
        assertEquals("behavior", ok.checks[0].category)
        // An older PC without categories: every check counts as behavior.
        assertEquals("behavior", LearnParse.run(JSONObject("""{"compiled":true,"checks":[{"name":"x","passed":false}]}""")).checks[0].category)
        val playground = LearnParse.run(JSONObject("""{"compiled":true,"diagnostics":[],"stdout":"hi","stderr":"","timedOut":false,"exitCode":1,"ms":20}"""))
        assertEquals(1, playground.exitCode)
        assertFalse(playground.ranCleanly)
        // The run sent back for hints keeps what matters.
        assertEquals(ok, LearnParse.run(LearnParse.runJson(ok)))
    }

    private fun check(name: String, passed: Boolean, category: String, error: Boolean = false) = CheckResult(name, passed, null, error, category)

    private fun runWith(vararg checks: CheckResult, crashed: Boolean = false, timedOut: Boolean = false, compiled: Boolean = true) =
        RunResult(compiled, emptyList(), checks.toList(), "", "", timedOut, checks.all { it.passed }, 10, null, crashed)

    @Test
    fun whenAnAiReviewMayAccept() {
        // Only format or structure checks failed, cleanly: reviewable.
        val style = runWith(check("sum", true, "behavior"), check("layout", false, "format"), check("no alloc", false, "structure"))
        assertTrue(style.reviewable)
        assertEquals(listOf("layout", "no alloc"), style.failedOverridable.map { it.name })
        assertTrue(style.failedBehavior.isEmpty())
        // A behavior check failed: never, whatever else.
        val wrong = runWith(check("sum", false, "behavior"), check("layout", false, "format"))
        assertFalse(wrong.reviewable)
        assertEquals(listOf("sum"), wrong.failedBehavior.map { it.name })
        // An errored format check can't be overridden, and neither can a crash or a timeout.
        assertFalse(runWith(check("layout", false, "format", error = true)).reviewable)
        assertFalse(runWith(check("layout", false, "format"), crashed = true).reviewable)
        assertFalse(runWith(check("layout", false, "format"), timedOut = true).reviewable)
        assertFalse(runWith(check("layout", false, "format"), compiled = false).reviewable)
        // A pass isn't "reviewable" for acceptance (the phone offers feedback instead).
        assertFalse(runWith(check("sum", true, "behavior")).reviewable)

        val v = LearnParse.verify(JSONObject("""
            {"verdict":"correct","summary":"Works","feedback":"Nice use of streams","accepted":true,"via":"ai","overridable":["layout"],
             "run":{"compiled":true,"checks":[{"name":"layout","passed":false,"category":"format"}],"stdout":"","stderr":"","timedOut":false,"crashed":false,"passed":false,"ms":9}}
        """.trimIndent()))
        assertTrue(v.accepted)
        assertEquals("ai", v.via)
        assertEquals(listOf("layout"), v.overridable)
        assertEquals("format", v.run?.checks?.first()?.category)
        val none = LearnParse.verify(JSONObject("""{"verdict":"incorrect","summary":"s","feedback":"f","accepted":false,"via":null,"overridable":[]}"""))
        assertNull(none.via)
        assertNull(none.run)
    }

    @Test
    fun parsesProgress() {
        val p = progress("""
            {"started":5,"lessons":{"l1":{"read":true,"at":9}},"quizzes":{"q1":{"correct":true}},
             "exercises":{"e1":{"passed":true,"attempts":3,"at":10,"files":[{"name":"Main.java","code":"x"}],"via":"ai","feedback":"fine","verdict":"correct"}},
             "units":{"u1":"skipped"},"streak":{"days":4,"last":"2026-09-15"},"placementDone":true}
        """.trimIndent())
        assertTrue(p.read("l1"))
        assertTrue(p.passed("e1"))
        assertEquals("ai", p.exercises["e1"]?.via)
        assertEquals("correct", p.exercises["e1"]?.verdict)
        assertTrue(p.skipped("u1"))
        assertEquals(4, p.streakDays)
        assertTrue(p.placementDone)
        assertEquals(true, p.quizzes["q1"])
        assertEquals(LearnProgress.EMPTY, progress("{}").copy(started = 0))
    }

    @Test
    fun continueTarget() {
        // Nothing yet: the placement comes first, unless waved off.
        assertEquals(LearnTarget.Placement, LearnPlan.next(course, LearnProgress.EMPTY))
        val first = LearnPlan.next(course, LearnProgress.EMPTY, placementWaived = true)
        assertEquals("l1", (first as LearnTarget.ReadLesson).lesson.id)
        // Read the lesson: its first exercise.
        val read = progress("""{"lessons":{"l1":{"read":true}},"placementDone":true}""")
        val ex = LearnPlan.next(course, read) as LearnTarget.DoExercise
        assertEquals("e1", ex.exercise)
        assertEquals(1, ex.number)
        // An AI-accepted exercise counts as done.
        val one = progress("""{"lessons":{"l1":{"read":true}},"exercises":{"e1":{"passed":true,"via":"ai"}},"placementDone":true}""")
        assertEquals("e2", (LearnPlan.next(course, one) as LearnTarget.DoExercise).exercise)
        // Skipped units come last.
        val skipped = progress("""{"units":{"u1":"skipped"},"placementDone":true}""")
        assertEquals("l3", (LearnPlan.next(course, skipped) as LearnTarget.ReadLesson).lesson.id)
        val allDone = progress("""{"lessons":{"l1":{"read":true},"l2":{"read":true},"l3":{"read":true}},"exercises":{"e1":{"passed":true},"e2":{"passed":true},"e3":{"passed":true}},"placementDone":true}""")
        assertEquals(LearnTarget.Finished, LearnPlan.next(course, allDone))
        assertEquals("All 3 lessons done", LearnPlan.summary(course, allDone))
        assertEquals("Unit 1, 0 of 3 lessons", LearnPlan.summary(course, LearnProgress.EMPTY))
        assertNull(LearnPlan.summary(null, LearnProgress.EMPTY))
    }

    @Test
    fun afterAnExercise() {
        val p = progress("""{"exercises":{"e1":{"passed":true}}}""")
        assertEquals("exercise" to "e2", LearnPlan.afterExercise(course, p, "e1"))
        assertEquals("lesson" to "l2", LearnPlan.afterExercise(course, p, "e2"))
        assertNull(LearnPlan.afterExercise(course, p, "e3"))
        assertEquals("l3", LearnPlan.lessonAfter(course, "l2")?.second?.id)
        assertEquals(1 to 2, LearnPlan.unitCount(progress("""{"lessons":{"l1":{"read":true},"l2":{"read":true}},"exercises":{"e1":{"passed":true}}}"""), course.units[0]))
    }

    @Test
    fun mergesUpdatesLikeThePc() {
        var p = LearnPlan.merge(LearnProgress.EMPTY, JSONObject("""{"lesson":{"id":"l1","read":true}}"""), now = 42)
        assertTrue(p.read("l1"))
        assertEquals(42, p.started)
        p = LearnPlan.merge(p, JSONObject("""{"quiz":{"id":"q1","correct":false}}"""))
        assertEquals(false, p.quizzes["q1"])
        p = LearnPlan.merge(p, JSONObject("""{"draft":{"exercise":"e1","files":[{"name":"Main.java","code":"draft"}]}}"""), now = 50)
        assertEquals("draft", p.exercises["e1"]?.files?.first()?.code)
        assertEquals(50L, p.exercises["e1"]?.at)
        assertFalse(p.passed("e1"))
        // A draft never turns a passed exercise back.
        val passed = p.copy(exercises = mapOf("e1" to ExerciseProgress(true, 2, 10, emptyList(), "checks", null)))
        assertTrue(LearnPlan.merge(passed, JSONObject("""{"draft":{"exercise":"e1","files":[]}}""")).passed("e1"))
        assertEquals(LearnProgress.EMPTY, LearnPlan.merge(p, JSONObject("""{"reset":true}""")))
    }

    @Test
    fun hintsAreParsedAndOnlyEverGrow() {
        val parsed = progress("""{"exercises":{"e1":{"passed":false,"attempts":1,"at":5,"files":[],"hints":{"shown":2,"ai":["Look at the loop bound.",""]}}}}""")
        assertEquals(2, parsed.exercises["e1"]?.hintsShown)
        assertEquals(listOf("Look at the loop bound."), parsed.exercises["e1"]?.aiHints)
        assertEquals(0, progress("""{"exercises":{"e2":{"passed":true}}}""").exercises["e2"]?.hintsShown)

        var p = LearnPlan.merge(parsed, JSONObject("""{"hints":{"exercise":"e1","shown":1}}"""))
        assertEquals("a smaller count never hides hints already read", 2, p.exercises["e1"]?.hintsShown)
        p = LearnPlan.merge(p, JSONObject("""{"hints":{"exercise":"e1","shown":3,"ai":["Look at the loop bound.","Try <= instead of <."]}}"""))
        assertEquals(3, p.exercises["e1"]?.hintsShown)
        assertEquals(2, p.exercises["e1"]?.aiHints?.size)
        p = LearnPlan.merge(p, JSONObject("""{"hints":{"exercise":"e3","shown":1}}"""))
        assertEquals("an exercise not seen before gets an entry", 1, p.exercises["e3"]?.hintsShown)
        assertFalse(p.passed("e3"))
    }
}
