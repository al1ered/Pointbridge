package dev.pointbridge.remote.ui.learn

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pointbridge.remote.PointbridgeApp
import dev.pointbridge.remote.net.ExerciseFile
import dev.pointbridge.remote.net.LearnAnswer
import dev.pointbridge.remote.net.LearnCourse
import dev.pointbridge.remote.net.LearnParse
import dev.pointbridge.remote.net.LearnPlan
import dev.pointbridge.remote.net.LearnProgress
import dev.pointbridge.remote.net.LearnRepo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** Where the Learn overlay is; the last page is on screen. */
sealed interface LearnPage {
    data object Home : LearnPage
    data class Lesson(val id: String) : LearnPage
    data class Exercise(val id: String) : LearnPage
    data class Solution(val exercise: String) : LearnPage
    data object Placement : LearnPage
    data object Playground : LearnPage
}

/** The Learn section's state: kept while the overlay is closed, so reopening lands where the user left. */
class LearnState(app: PointbridgeApp, private val scope: CoroutineScope) {
    val repo = LearnRepo(app, app.remote)
    private val sp = app.getSharedPreferences("learn", Context.MODE_PRIVATE)
    private val updates = Mutex()

    var course by mutableStateOf(repo.cachedCourse())
        private set
    var progress by mutableStateOf(repo.cachedProgress())
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    val pages = mutableStateListOf<LearnPage>(LearnPage.Home)

    /** The user chose to start from the beginning instead of taking the placement check. */
    var placementWaived by mutableStateOf(sp.getBoolean("placementWaived", false))
        private set

    private var loadedAt = 0L

    /** Where each page was scrolled to (first item, offset), so going back lands in the same place. */
    val scroll = HashMap<String, Pair<Int, Int>>()

    val page get() = pages.last()

    fun open(page: LearnPage) { if (pages.last() != page) pages += page }

    /** Replaces the page on top (e.g. an exercise's Next opens the following one in its place). */
    fun replace(page: LearnPage) {
        if (pages.size > 1) pages[pages.lastIndex] = page else pages += page
    }

    /** Pops a page; false at Home (the overlay closes). */
    fun back(): Boolean {
        if (pages.size <= 1) return false
        pages.removeAt(pages.lastIndex)
        return true
    }

    fun home() { while (pages.size > 1) pages.removeAt(pages.lastIndex) }

    /** Loads the course and progress from the PC (at most every 20 s unless [force]). */
    fun refresh(force: Boolean = false) {
        if (loading) return
        if (!force && System.currentTimeMillis() - loadedAt < 20_000 && course != null) return
        loading = true
        scope.launch {
            when (val c = repo.course()) {
                is LearnAnswer.Ok -> { course = c.value; error = null }
                is LearnAnswer.Failed -> error = c.error
            }
            when (val p = repo.progress()) {
                is LearnAnswer.Ok -> progress = p.value
                is LearnAnswer.Failed -> if (progress == null && course != null) progress = LearnProgress.EMPTY
            }
            loadedAt = System.currentTimeMillis()
            loading = false
        }
    }

    /** Progress changes show at once and reach the PC in order; the PC's merged answer replaces the local guess. */
    fun update(change: JSONObject) {
        if (change.optBoolean("reset")) {
            val e = sp.edit()
            sp.all.keys.filter { it.startsWith("quiz-") || it.startsWith("draft-") || it.startsWith("hints-") }.forEach(e::remove)
            e.apply()
            scroll.clear()
        }
        progress = LearnPlan.merge(progress ?: LearnProgress.EMPTY, change)
        scope.launch {
            updates.withLock {
                (repo.updateProgress(change) as? LearnAnswer.Ok)?.let { progress = it.value }
            }
        }
    }

    /** Fetches progress again (after a run passed or the AI accepted an attempt). */
    fun reloadProgress() {
        scope.launch { (repo.progress() as? LearnAnswer.Ok)?.let { progress = it.value } }
    }

    fun waivePlacement(on: Boolean) {
        placementWaived = on
        sp.edit().putBoolean("placementWaived", on).apply()
    }

    // ── Drafts: kept on the phone too, so code survives the PC being out of reach ──

    fun localDraft(exercise: String): Pair<Long, List<ExerciseFile>>? {
        val raw = sp.getString("draft-$exercise", null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            val a = o.getJSONArray("files")
            o.getLong("at") to List(a.length()) { a.getJSONObject(it).let { f -> ExerciseFile(f.getString("name"), f.getString("code")) } }
        }.getOrNull()
    }

    fun saveDraft(exercise: String, files: List<ExerciseFile>, sendToPc: Boolean) {
        sp.edit().putString("draft-$exercise", JSONObject().put("at", System.currentTimeMillis()).put("files", LearnParse.filesJson(files)).toString()).apply()
        if (sendToPc) update(JSONObject().put("draft", JSONObject().put("exercise", exercise).put("files", LearnParse.filesJson(files))))
    }

    fun clearDraft(exercise: String) { sp.edit().remove("draft-$exercise").apply() }

    // ── Hints: how far the user got, so reopening shows them all at once ──

    /** Written hints revealed and AI hints received for [exercise]: the PC's record merged with this phone's. */
    fun hints(exercise: String): Pair<Int, List<String>> {
        val saved = progress?.exercises?.get(exercise)
        val local = sp.getString("hints-$exercise", null)?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val a = o.optJSONArray("ai")
                o.optInt("shown") to (if (a == null) emptyList() else (0 until a.length()).map { a.getString(it) })
            }.getOrNull()
        }
        val shown = maxOf(saved?.hintsShown ?: 0, local?.first ?: 0)
        val ai = listOfNotNull(saved?.aiHints, local?.second).maxByOrNull { it.size } ?: emptyList()
        return shown to ai
    }

    fun saveHints(exercise: String, shown: Int, ai: List<String>) {
        val json = JSONObject().put("shown", shown).put("ai", org.json.JSONArray(ai))
        sp.edit().putString("hints-$exercise", json.toString()).apply()
        update(JSONObject().put("hints", JSONObject().put("exercise", exercise).put("shown", shown).put("ai", org.json.JSONArray(ai))))
    }

    /** The option last chosen in a quiz on this phone (the PC only keeps right or wrong), or null. */
    fun quizChoice(id: String): Int? = sp.getInt("quiz-$id", -1).takeIf { it >= 0 }

    fun rememberQuiz(id: String, index: Int?) {
        if (index == null) sp.edit().remove("quiz-$id").apply() else sp.edit().putInt("quiz-$id", index).apply()
    }

    var playground: String
        get() = sp.getString("playground", null) ?: PLAYGROUND
        set(value) { sp.edit().putString("playground", value).apply() }

    var playgroundStdin: String
        get() = sp.getString("playgroundStdin", "") ?: ""
        set(value) { sp.edit().putString("playgroundStdin", value).apply() }

    companion object {
        const val PLAYGROUND = "public class Main {\n    public static void main(String[] args) {\n        System.out.println(\"Hello from the playground\");\n    }\n}\n"
    }
}
