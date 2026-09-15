package dev.pointbridge.remote.net

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** An answer from the PC, or why there isn't one. */
sealed interface LearnAnswer<out T> {
    data class Ok<T>(val value: T) : LearnAnswer<T>
    data class Failed(val error: String, val offline: Boolean = false) : LearnAnswer<Nothing>
}

/**
 * The Learn endpoints (REMOTE.md, Learn) with a cache on the phone: the course, lessons and exercises are kept per
 * course `version`, so reading works without the PC; progress is kept as last seen. Running code and hints need the PC.
 */
class LearnRepo(context: Context, private val remote: Remote) {
    private val root = File(context.cacheDir, "learn")

    private fun online() = remote.link.value is Link.Online

    private suspend fun <T> call(block: (Http) -> T): LearnAnswer<T> = withContext(Dispatchers.IO) {
        val http = remote.connection() ?: return@withContext LearnAnswer.Failed("Not paired with a PC.", offline = true)
        try {
            LearnAnswer.Ok(block(http))
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpError) {
            LearnAnswer.Failed(if (e.code == 404) "Update Pointbridge on your PC to use Learn." else Remote.describe(e))
        } catch (e: Exception) {
            LearnAnswer.Failed(if (online()) Remote.describe(e) else "Connect to your PC to run code.", offline = !online())
        }
    }

    private fun read(name: String): JSONObject? = runCatching { JSONObject(File(root, name).readText()) }.getOrNull()

    private fun write(name: String, json: JSONObject) {
        runCatching {
            val file = File(root, name)
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, file.name + ".tmp")
            temp.writeText(json.toString())
            temp.renameTo(file)
        }
    }

    /** The cached course, instantly (null before the first load). */
    fun cachedCourse(): LearnCourse? = read("course.json")?.let(LearnParse::course)

    fun cachedProgress(): LearnProgress? = read("progress.json")?.let(LearnParse::progress)

    /** The course from the PC; when the version changed, older cached lessons go. Falls back to the cache. */
    suspend fun course(): LearnAnswer<LearnCourse> {
        return when (val a = call { it.get("/v1/learn/course") }) {
            is LearnAnswer.Ok -> {
                val course = LearnParse.course(a.value)
                write("course.json", a.value)
                withContext(Dispatchers.IO) { root.listFiles()?.filter { it.isDirectory && it.name != dir(course.version) }?.forEach { it.deleteRecursively() } }
                LearnAnswer.Ok(course)
            }
            is LearnAnswer.Failed -> cachedCourse()?.let { LearnAnswer.Ok(it) } ?: a
        }
    }

    private fun dir(version: String) = "v-" + version.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "0" }

    private suspend fun <T> cachedGet(version: String, name: String, path: String, parse: (JSONObject) -> T): LearnAnswer<T> {
        val cacheName = dir(version) + "/" + name
        read(cacheName)?.let { return LearnAnswer.Ok(parse(it)) }
        return when (val a = call { it.get(path) }) {
            is LearnAnswer.Ok -> { write(cacheName, a.value); LearnAnswer.Ok(parse(a.value)) }
            is LearnAnswer.Failed -> a
        }
    }

    suspend fun lesson(version: String, id: String) = cachedGet(version, "lesson-$id.json", "/v1/learn/lesson?id=" + Http.q(id), LearnParse::lesson)

    suspend fun exercise(version: String, id: String) = cachedGet(version, "exercise-$id.json", "/v1/learn/exercise?id=" + Http.q(id), LearnParse::exercise)

    suspend fun solution(version: String, id: String) = cachedGet(version, "solution-$id.json", "/v1/learn/solution?id=" + Http.q(id), LearnParse::solution)

    suspend fun placement(): LearnAnswer<List<PlacementQuestion>> = when (val a = call { it.get("/v1/learn/placement") }) {
        is LearnAnswer.Ok -> LearnAnswer.Ok(LearnParse.placement(a.value))
        is LearnAnswer.Failed -> a
    }

    suspend fun progress(): LearnAnswer<LearnProgress> = when (val a = call { it.get("/v1/learn/progress") }) {
        is LearnAnswer.Ok -> { write("progress.json", a.value); LearnAnswer.Ok(LearnParse.progress(a.value)) }
        is LearnAnswer.Failed -> cachedProgress()?.let { LearnAnswer.Ok(it) } ?: a
    }

    /** Merges [update] into the PC's progress (REMOTE.md, Learn) and answers the result. */
    suspend fun updateProgress(update: JSONObject): LearnAnswer<LearnProgress> = command("/v1/learn/progress", update, 15000) { data ->
        write("progress.json", data)
        LearnParse.progress(data)
    }

    /** Keeps the locally merged progress for the next offline start. */
    fun remember(progress: JSONObject) = write("progress.json", progress)

    suspend fun run(exercise: String, files: List<ExerciseFile>) =
        command("/v1/learn/run", JSONObject().put("exercise", exercise).put("files", LearnParse.filesJson(files)), 45000, LearnParse::run)

    suspend fun playground(files: List<ExerciseFile>, stdin: String) =
        command("/v1/learn/playground", JSONObject().put("files", LearnParse.filesJson(files)).put("stdin", stdin), 45000, LearnParse::run)

    suspend fun hint(exercise: String, files: List<ExerciseFile>, result: RunResult?): LearnAnswer<String> {
        val body = JSONObject().put("exercise", exercise).put("files", LearnParse.filesJson(files))
        if (result != null) body.put("result", LearnParse.runJson(result))
        return command("/v1/learn/hint", body, 70000) { it.optString("hint") }
    }

    /** The PC re-runs the checks itself, so no run result goes along (REMOTE.md, Learn, AI review). */
    suspend fun verify(exercise: String, files: List<ExerciseFile>, thorough: Boolean): LearnAnswer<VerifyResult> {
        val body = JSONObject().put("exercise", exercise).put("files", LearnParse.filesJson(files))
        if (thorough) body.put("thorough", true)
        return command("/v1/learn/verify", body, if (thorough) 200000 else 100000, LearnParse::verify)
    }

    private suspend fun <T> command(path: String, body: JSONObject, readTimeout: Int, parse: (JSONObject) -> T): LearnAnswer<T> =
        when (val a = call { it.post(path, body, readTimeout) }) {
            is LearnAnswer.Failed -> a
            is LearnAnswer.Ok -> {
                val result = Parse.result(a.value)
                if (!result.ok) LearnAnswer.Failed(result.error ?: "That didn't work.")
                else LearnAnswer.Ok(parse(result.data ?: JSONObject()))
            }
        }
}
