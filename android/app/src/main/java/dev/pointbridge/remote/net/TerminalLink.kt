package dev.pointbridge.remote.net

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Where a session's stream stands. */
sealed interface TermLink {
    data object Connecting : TermLink
    data object Live : TermLink
    /** The shell ended; the last screen stays. */
    data class Exited(val code: Int?) : TermLink
    /** Retrying after [error]. */
    data class Down(val error: String) : TermLink
    /** 403: the phone switch is off on the PC. */
    data object Disabled : TermLink
    /** 404: the session is gone. */
    data object Gone : TermLink
}

/**
 * Follows one terminal session's screen over its event stream (REMOTE.md, `GET /v1/terminal/stream`), reconnecting
 * with backoff until [stop]. Each `screen` event replaces the frame; `lines` events patch it.
 */
class TerminalStream(private val remote: Remote, val id: String, private val scope: CoroutineScope) {
    private val _frame = MutableStateFlow<TermFrame?>(null)
    val frame: StateFlow<TermFrame?> = _frame.asStateFlow()
    private val _link = MutableStateFlow<TermLink>(TermLink.Connecting)
    val link: StateFlow<TermLink> = _link.asStateFlow()
    private val _bells = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val bells: SharedFlow<Unit> = _bells
    private var job: Job? = null
    /** The open stream, so [stop] can close it: a thread blocked reading doesn't notice cancellation. */
    @Volatile private var open: java.net.HttpURLConnection? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch(Dispatchers.IO) { loop() }
    }

    fun stop() {
        job?.cancel()
        job = null
        open?.let { runCatching { it.disconnect() } }
        open = null
    }

    private suspend fun loop() {
        var attempt = 0
        while (currentCoroutineContext().isActive) {
            val http = remote.connection()
            if (http == null) { _link.value = TermLink.Down("Not paired"); delay(2000); continue }
            val conn = http.open("/v1/terminal/stream?id=" + Http.q(id), connectTimeout = 5000, readTimeout = 45000)
            conn.setRequestProperty("Accept", "text/event-stream")
            open = conn
            if (!currentCoroutineContext().isActive) { conn.disconnect(); return }
            try {
                when (conn.responseCode) {
                    403 -> { _link.value = TermLink.Disabled; return }
                    404 -> { _link.value = TermLink.Gone; return }
                    401 -> throw Unauthorized()
                }
                http.check(conn)
                val reader = conn.inputStream.bufferedReader()
                var event = "message"
                val data = StringBuilder()
                while (currentCoroutineContext().isActive) {
                    val line = reader.readLine() ?: break
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) {
                                if (dispatch(event, data.toString())) attempt = 0
                            }
                            event = "message"
                            data.setLength(0)
                        }
                        line.startsWith(":") -> Unit
                        line.startsWith("event:") -> event = line.substring(6).trim()
                        line.startsWith("data:") -> {
                            if (data.isNotEmpty()) data.append('\n')
                            data.append(line.substring(5).removePrefix(" "))
                        }
                    }
                }
                if (_link.value is TermLink.Exited) return
                throw java.io.IOException("The PC closed the terminal stream")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Unauthorized) {
                _link.value = TermLink.Down(e.message ?: "Unauthorized")
                return
            } catch (e: Exception) {
                // Stopped (the socket was closed under the reader), or the shell already ended: not a failure.
                if (_link.value is TermLink.Exited || !currentCoroutineContext().isActive) return
                _link.value = TermLink.Down(Remote.describe(e))
            } finally {
                if (open === conn) open = null
                runCatching { conn.disconnect() }
            }
            attempt++
            delay(listOf(400L, 1000L, 2000L, 4000L, 8000L)[minOf(attempt - 1, 4)])
        }
    }

    /** Applies one event; true when it was screen content (the stream is healthy). */
    private fun dispatch(event: String, data: String): Boolean {
        val json = runCatching { JSONObject(data) }.getOrNull() ?: return false
        when (event) {
            "screen" -> {
                _frame.value = TermParse.screen(json)
                if (_link.value !is TermLink.Exited) _link.value = TermLink.Live
                return true
            }
            "lines" -> {
                val f = _frame.value ?: return false
                _frame.value = f.apply(json)
                return true
            }
            "bell" -> _bells.tryEmit(Unit)
            "exit" -> _link.value = TermLink.Exited(if (json.has("code") && !json.isNull("code")) json.optInt("code") else null)
        }
        return false
    }
}

/**
 * Sends what's typed to a session in order, without making the keyboard wait on the network: events queue here and
 * one worker posts them. Plain text typed while a post is on its way goes out together as one event.
 */
class TerminalInput(private val remote: Remote, val id: String, scope: CoroutineScope, private val onError: (String) -> Unit) {
    private val queue = Channel<JSONObject>(Channel.UNLIMITED)
    private val worker = scope.launch(Dispatchers.IO) {
        for (first in queue) {
            var event = first
            while (isPlainText(event)) {
                val next = queue.tryReceive().getOrNull() ?: break
                if (isPlainText(next) && event.optString("text").length + next.optString("text").length < 32_000) {
                    event = JSONObject().put("id", id).put("text", event.optString("text") + next.optString("text"))
                } else {
                    post(event)
                    event = next
                }
            }
            post(event)
        }
    }

    private fun isPlainText(o: JSONObject) = o.has("text") && !o.has("key") && !o.optBoolean("paste") && !o.has("cols")

    private suspend fun post(event: JSONObject) {
        val path = if (event.has("cols")) "/v1/terminal/resize" else "/v1/terminal/input"
        val result = remote.command(path, event)
        if (!result.ok) onError(result.error ?: "The terminal didn't take that.")
    }

    fun text(text: String, paste: Boolean = false) {
        if (text.isEmpty()) return
        val o = JSONObject().put("id", id).put("text", text)
        if (paste) o.put("paste", true)
        queue.trySend(o)
    }

    fun key(key: String, mods: Collection<String> = emptyList()) {
        val o = JSONObject().put("id", id).put("key", key)
        if (mods.isNotEmpty()) o.put("mods", JSONArray(mods.toList()))
        queue.trySend(o)
    }

    /** Resizes in the same order as input, so keys typed after a resize land in the new size. */
    fun resize(cols: Int, rows: Int) {
        queue.trySend(JSONObject().put("id", id).put("cols", cols).put("rows", rows))
    }

    fun close() {
        queue.close()
        worker.cancel()
    }
}

/** Scrollback lines ending just before [before] (null for the newest), with the PC's total. */
suspend fun Remote.terminalScrollback(id: String, before: Int?, limit: Int): Pair<Int, List<TermLine>> = withContext(Dispatchers.IO) {
    val http = connection() ?: throw java.io.IOException("Not paired")
    val json = http.get("/v1/terminal/scrollback?id=" + Http.q(id) + (before?.let { "&before=$it" } ?: "") + "&limit=" + limit)
    val lines = json.optJSONArray("lines")
    json.optInt("total") to List(lines?.length() ?: 0) { TermParse.line(lines!!.optJSONArray(it)) }
}
