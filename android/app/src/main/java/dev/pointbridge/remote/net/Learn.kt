package dev.pointbridge.remote.net

import org.json.JSONArray
import org.json.JSONObject

// ── The Java course (REMOTE.md, Learn) ────────────────────────────────────

data class LearnCourse(val id: String, val title: String, val version: String, val units: List<LearnUnit>, val placement: PlacementInfo?) {
    val lessonCount get() = units.sumOf { it.lessons.size }

    fun unitOf(lessonId: String): LearnUnit? = units.firstOrNull { u -> u.lessons.any { it.id == lessonId } }
    fun lesson(id: String): LessonRef? = units.firstNotNullOfOrNull { u -> u.lessons.firstOrNull { it.id == id } }
    fun lessonOfExercise(exerciseId: String): LessonRef? = units.firstNotNullOfOrNull { u -> u.lessons.firstOrNull { exerciseId in it.exercises } }
}

data class LearnUnit(val id: String, val title: String, val summary: String, val level: String, val lessons: List<LessonRef>)

data class LessonRef(val id: String, val title: String, val minutes: Int, val exercises: List<String>)

data class PlacementInfo(val id: String, val title: String, val questions: Int)

sealed interface LessonBlock {
    data class Text(val md: String) : LessonBlock
    data class Code(val lang: String, val code: String, val caption: String?) : LessonBlock
    data class Note(val tone: String, val md: String) : LessonBlock
    data class Quiz(val id: String, val question: String, val options: List<String>, val answer: Int, val why: String) : LessonBlock
}

data class Lesson(val id: String, val title: String, val minutes: Int, val blocks: List<LessonBlock>, val exercises: List<String>)

data class ExerciseFile(val name: String, val code: String, val editable: Boolean = true)

/** [category]: `behavior` (results), `format` (layout, wording) or `structure` (a shape the task asks for). */
data class ExerciseCheck(val name: String, val description: String, val category: String = "behavior")

data class Exercise(
    val id: String, val title: String, val lesson: String, val minutes: Int, val prompt: String,
    val files: List<ExerciseFile>, val checks: List<ExerciseCheck>, val hints: List<String>, val hasSolution: Boolean,
)

data class Solution(val files: List<ExerciseFile>, val explanation: String)

data class PlacementQuestion(val id: String, val unit: String, val question: String, val options: List<String>, val answer: Int, val why: String)

data class LearnDiagnostic(val file: String, val line: Int, val col: Int, val severity: String, val message: String) {
    val error get() = severity != "warning"
}

/** [error]: the code threw, couldn't be used, or the program stopped during this check. */
data class CheckResult(val name: String, val passed: Boolean, val message: String?, val error: Boolean = false, val category: String = "behavior") {
    /** A failure an AI review may judge: a format or structure check that failed without an error. */
    val overridable get() = !passed && !error && (category == "format" || category == "structure")
}

/** A run: exercises fill [checks] and [passed]; the playground fills [exitCode]. */
data class RunResult(
    val compiled: Boolean, val diagnostics: List<LearnDiagnostic>, val checks: List<CheckResult>, val stdout: String, val stderr: String,
    val timedOut: Boolean, val passed: Boolean, val ms: Long, val exitCode: Int?, val crashed: Boolean = false,
) {
    /** It compiled and finished by itself, with no check erroring. */
    val ranCleanly get() = compiled && !timedOut && !crashed && (exitCode == null || exitCode == 0) && checks.none { it.error }

    val failedBehavior get() = checks.filter { !it.passed && !it.overridable }
    val failedOverridable get() = checks.filter { it.overridable }

    /**
     * Whether an AI review could accept this run (REMOTE.md, Learn, AI review): it ran cleanly and every failed check is a
     * format or structure check. A passed run can still ask for feedback.
     */
    val reviewable get() = !passed && ranCleanly && checks.any { !it.passed } && failedBehavior.isEmpty()
}

/** An AI review: [overridable] names the failed checks the model judged; [run] is the PC's fresh run of the same code. */
data class VerifyResult(val verdict: String, val summary: String, val feedback: String, val accepted: Boolean, val via: String?, val overridable: List<String>, val run: RunResult?)

data class LessonProgress(val read: Boolean, val at: Long)

data class ExerciseProgress(
    val passed: Boolean, val attempts: Int, val at: Long, val files: List<ExerciseFile>, val via: String?, val feedback: String?, val verdict: String? = null,
    /** Written hints revealed so far, and the AI hints received (REMOTE.md, Learn, Progress). */
    val hintsShown: Int = 0, val aiHints: List<String> = emptyList(),
)

data class LearnProgress(
    val started: Long,
    val lessons: Map<String, LessonProgress>,
    val quizzes: Map<String, Boolean>,
    val exercises: Map<String, ExerciseProgress>,
    val units: Map<String, String>,
    val streakDays: Int,
    val streakLast: String?,
    val placementDone: Boolean,
) {
    fun read(lessonId: String) = lessons[lessonId]?.read == true
    fun passed(exerciseId: String) = exercises[exerciseId]?.passed == true
    fun skipped(unitId: String) = units[unitId] == "skipped"

    companion object {
        val EMPTY = LearnProgress(0, emptyMap(), emptyMap(), emptyMap(), emptyMap(), 0, null, false)
    }
}

// ── Parsing ───────────────────────────────────────────────────────────────

object LearnParse {
    private fun JSONObject.str(name: String): String? = if (!has(name) || isNull(name)) null else optString(name)
    private fun JSONArray?.strings(): List<String> = if (this == null) emptyList() else List(length()) { optString(it) }
    private inline fun <T> JSONArray?.objects(parse: (JSONObject) -> T): List<T> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it)?.let(parse) }

    fun course(o: JSONObject) = LearnCourse(
        o.optString("id", "java"), o.optString("title", "Java"), o.optString("version"),
        o.optJSONArray("units").objects { u ->
            LearnUnit(u.optString("id"), u.optString("title"), u.optString("summary"), u.optString("level", "core"),
                u.optJSONArray("lessons").objects { l -> LessonRef(l.optString("id"), l.optString("title"), l.optInt("minutes", 5), l.optJSONArray("exercises").strings()) })
        },
        o.optJSONObject("placement")?.let { PlacementInfo(it.optString("id"), it.optString("title", "Placement"), it.optInt("questions")) },
    )

    fun block(b: JSONObject): LessonBlock? = when (b.optString("type")) {
        "text" -> LessonBlock.Text(b.optString("md"))
        "code" -> LessonBlock.Code(b.optString("lang", "java"), b.optString("code"), b.str("caption"))
        "note" -> LessonBlock.Note(b.optString("tone", "tip"), b.optString("md"))
        "quiz" -> {
            val options = b.optJSONArray("options").strings()
            if (options.isEmpty()) null
            else LessonBlock.Quiz(b.optString("id"), b.optString("question"), options, b.optInt("answer").coerceIn(0, options.lastIndex), b.optString("why"))
        }
        else -> null // a block kind this phone doesn't know yet
    }

    fun lesson(o: JSONObject) = Lesson(o.optString("id"), o.optString("title"), o.optInt("minutes", 5),
        o.optJSONArray("blocks").objects(::block).filterNotNull(), o.optJSONArray("exercises").strings())

    private fun files(a: JSONArray?) = a.objects { ExerciseFile(it.optString("name", "Main.java"), it.optString("code"), it.optBoolean("editable", true)) }

    fun exercise(o: JSONObject) = Exercise(
        o.optString("id"), o.optString("title"), o.optString("lesson"), o.optInt("minutes", 5), o.optString("prompt"),
        files(o.optJSONArray("files")), o.optJSONArray("checks").objects { ExerciseCheck(it.optString("name"), it.optString("description"), it.optString("category", "behavior")) },
        o.optJSONArray("hints").strings(), o.optBoolean("hasSolution", true),
    )

    fun solution(o: JSONObject) = Solution(files(o.optJSONArray("files")), o.optString("explanation"))

    fun placement(o: JSONObject) = o.optJSONArray("questions").objects { q ->
        val options = q.optJSONArray("options").strings()
        PlacementQuestion(q.optString("id"), q.optString("unit"), q.optString("question"), options, q.optInt("answer").coerceIn(0, (options.size - 1).coerceAtLeast(0)), q.optString("why"))
    }

    fun run(o: JSONObject) = RunResult(
        o.optBoolean("compiled"),
        o.optJSONArray("diagnostics").objects { LearnDiagnostic(it.optString("file"), it.optInt("line"), it.optInt("col"), it.optString("severity", "error"), it.optString("message")) },
        o.optJSONArray("checks").objects { CheckResult(it.optString("name"), it.optBoolean("passed"), it.str("message"), it.optBoolean("error"), it.optString("category", "behavior")) },
        o.optString("stdout"), o.optString("stderr"), o.optBoolean("timedOut"), o.optBoolean("passed"), o.optLong("ms"),
        if (o.has("exitCode") && !o.isNull("exitCode")) o.optInt("exitCode") else null,
        o.optBoolean("crashed"),
    )

    fun verify(o: JSONObject) = VerifyResult(
        o.optString("verdict", "unsure"), o.optString("summary"), o.optString("feedback"), o.optBoolean("accepted"), o.str("via"),
        o.optJSONArray("overridable").strings(), o.optJSONObject("run")?.let(::run),
    )

    fun progress(o: JSONObject): LearnProgress {
        fun <T> map(name: String, parse: (JSONObject) -> T): Map<String, T> {
            val m = o.optJSONObject(name) ?: return emptyMap()
            return m.keys().asSequence().mapNotNull { k -> m.optJSONObject(k)?.let { k to parse(it) } }.toMap()
        }
        val units = o.optJSONObject("units")?.let { u -> u.keys().asSequence().associateWith { u.optString(it) } } ?: emptyMap()
        val streak = o.optJSONObject("streak")
        return LearnProgress(
            o.optLong("started"),
            map("lessons") { LessonProgress(it.optBoolean("read"), it.optLong("at")) },
            map("quizzes") { it.optBoolean("correct") },
            map("exercises") {
                val hints = it.optJSONObject("hints")
                val ai = hints?.optJSONArray("ai")
                ExerciseProgress(it.optBoolean("passed"), it.optInt("attempts"), it.optLong("at"), files(it.optJSONArray("files")), it.str("via"), it.str("feedback"), it.str("verdict"),
                    hints?.optInt("shown") ?: 0, if (ai == null) emptyList() else (0 until ai.length()).mapNotNull { i -> ai.optString(i).takeIf { s -> s.isNotBlank() } })
            },
            units,
            streak?.optInt("days") ?: 0,
            streak?.str("last"),
            o.optBoolean("placementDone"),
        )
    }

    fun filesJson(files: List<ExerciseFile>): JSONArray = JSONArray().apply { files.forEach { put(JSONObject().put("name", it.name).put("code", it.code)) } }

    fun runJson(r: RunResult): JSONObject = JSONObject().put("compiled", r.compiled).put("passed", r.passed).put("timedOut", r.timedOut)
        .put("crashed", r.crashed).put("stdout", r.stdout).put("stderr", r.stderr).put("ms", r.ms)
        .put("diagnostics", JSONArray().apply { r.diagnostics.forEach { put(JSONObject().put("file", it.file).put("line", it.line).put("col", it.col).put("severity", it.severity).put("message", it.message)) } })
        .put("checks", JSONArray().apply { r.checks.forEach { put(JSONObject().put("name", it.name).put("passed", it.passed).put("message", it.message ?: JSONObject.NULL).put("error", it.error).put("category", it.category)) } })
}

// ── The plan: what's done, what's next ────────────────────────────────────

sealed interface LearnTarget {
    data class ReadLesson(val unit: LearnUnit, val lesson: LessonRef) : LearnTarget
    data class DoExercise(val unit: LearnUnit, val lesson: LessonRef, val exercise: String, val number: Int) : LearnTarget
    data object Placement : LearnTarget
    data object Finished : LearnTarget
}

object LearnPlan {
    /** A lesson is done once it's read and every exercise in it passed (by checks or accepted by AI review). */
    fun lessonDone(progress: LearnProgress, lesson: LessonRef) = progress.read(lesson.id) && lesson.exercises.all { progress.passed(it) }

    fun unitDone(progress: LearnProgress, unit: LearnUnit) = unit.lessons.isNotEmpty() && unit.lessons.all { lessonDone(progress, it) }

    /** Lessons done in [unit], and how many it has. */
    fun unitCount(progress: LearnProgress, unit: LearnUnit) = unit.lessons.count { lessonDone(progress, it) } to unit.lessons.size

    /**
     * The next thing to do: the placement first (until done or waved off), then the first unfinished lesson of the first
     * unit that isn't skipped or done: read it, then its first exercise that hasn't passed. Skipped units come last.
     */
    fun next(course: LearnCourse, progress: LearnProgress, placementWaived: Boolean = false): LearnTarget {
        if (!progress.placementDone && !placementWaived && course.placement != null && progress.lessons.isEmpty() && progress.exercises.isEmpty()) return LearnTarget.Placement
        val ordered = course.units.filterNot { progress.skipped(it.id) } + course.units.filter { progress.skipped(it.id) }
        for (unit in ordered) {
            for (lesson in unit.lessons) {
                if (!progress.read(lesson.id)) return LearnTarget.ReadLesson(unit, lesson)
                lesson.exercises.forEachIndexed { i, ex -> if (!progress.passed(ex)) return LearnTarget.DoExercise(unit, lesson, ex, i + 1) }
            }
        }
        return LearnTarget.Finished
    }

    /** "Unit 3, 12 of 58 lessons" for the Settings row, or null before anything is known. */
    /** Exercises passed and lessons done out of the course's totals, for the plan's progress bar. */
    fun totals(course: LearnCourse, progress: LearnProgress): IntArray {
        val exercises = course.units.flatMap { u -> u.lessons.flatMap { it.exercises } }.distinct()
        val lessons = course.units.flatMap { it.lessons }
        return intArrayOf(exercises.count { progress.passed(it) }, exercises.size, lessons.count { lessonDone(progress, it) }, lessons.size)
    }

    fun summary(course: LearnCourse?, progress: LearnProgress?): String? {
        if (course == null || progress == null) return null
        val done = course.units.sumOf { u -> u.lessons.count { lessonDone(progress, it) } }
        val total = course.lessonCount
        return when (val t = next(course, progress, placementWaived = true)) {
            is LearnTarget.ReadLesson -> "Unit ${course.units.indexOf(t.unit) + 1}, $done of $total lessons"
            is LearnTarget.DoExercise -> "Unit ${course.units.indexOf(t.unit) + 1}, $done of $total lessons"
            else -> "All $total lessons done"
        }
    }

    /** The lesson after [lessonId] in course order, or null at the end. */
    fun lessonAfter(course: LearnCourse, lessonId: String): Pair<LearnUnit, LessonRef>? {
        val all = course.units.flatMap { u -> u.lessons.map { u to it } }
        val i = all.indexOfFirst { it.second.id == lessonId }
        return if (i >= 0) all.getOrNull(i + 1) else null
    }

    /**
     * What to open after passing [exerciseId]: the lesson's next exercise that hasn't passed, else the next lesson.
     * Returns an exercise id or a lesson id tagged by the pair's first value ("exercise" / "lesson"), or null at the end.
     */
    fun afterExercise(course: LearnCourse, progress: LearnProgress, exerciseId: String): Pair<String, String>? {
        val lesson = course.lessonOfExercise(exerciseId) ?: return null
        val at = lesson.exercises.indexOf(exerciseId)
        lesson.exercises.drop(at + 1).firstOrNull { !progress.passed(it) }?.let { return "exercise" to it }
        return lessonAfter(course, lesson.id)?.let { "lesson" to it.second.id }
    }

    /**
     * The server's merge of a progress update (REMOTE.md, Learn), applied locally so the screen updates at once and
     * works while the PC is out of reach. The PC's answer replaces it when it comes.
     */
    fun merge(progress: LearnProgress, update: JSONObject, now: Long = System.currentTimeMillis()): LearnProgress {
        if (update.optBoolean("reset")) return LearnProgress.EMPTY
        var p = progress
        if (p.started == 0L) p = p.copy(started = now)
        update.optJSONObject("lesson")?.let { l ->
            val id = l.optString("id")
            if (id.isNotEmpty()) p = p.copy(lessons = p.lessons + (id to LessonProgress(l.optBoolean("read", true), now)))
        }
        update.optJSONObject("quiz")?.let { q ->
            val id = q.optString("id")
            if (id.isNotEmpty()) p = p.copy(quizzes = p.quizzes + (id to q.optBoolean("correct")))
        }
        update.optJSONObject("draft")?.let { d ->
            val id = d.optString("exercise")
            if (id.isNotEmpty()) {
                val old = p.exercises[id]
                val files = d.optJSONArray("files").let { a -> if (a == null) emptyList() else (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { ExerciseFile(it.optString("name"), it.optString("code")) } }
                p = p.copy(exercises = p.exercises + (id to (old?.copy(files = files, at = now) ?: ExerciseProgress(false, 0, now, files, null, null))))
            }
        }
        update.optJSONObject("hints")?.let { h ->
            val id = h.optString("exercise")
            if (id.isNotEmpty()) {
                val old = p.exercises[id] ?: ExerciseProgress(false, 0, 0, emptyList(), null, null)
                val shown = if (h.has("shown")) maxOf(old.hintsShown, h.optInt("shown")) else old.hintsShown
                val ai = h.optJSONArray("ai")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } }?.takeIf { it.size >= old.aiHints.size } ?: old.aiHints
                p = p.copy(exercises = p.exercises + (id to old.copy(hintsShown = shown, aiHints = ai)))
            }
        }
        return p
    }
}
