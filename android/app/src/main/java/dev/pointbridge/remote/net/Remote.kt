package dev.pointbridge.remote.net

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** Whether the phone can reach the paired PC right now. */
sealed interface Link {
    data object Unpaired : Link
    data class Connecting(val attempt: Int, val error: String?) : Link
    data class Online(val host: String) : Link
    /** The PC rejected the token (pairing reset); the user has to scan again. */
    data class Refused(val reason: String) : Link
}

/** Something worth a notification while the app is in the background. */
sealed interface RemoteEvent {
    data class Messages(val key: String, val messages: List<Message>) : RemoteEvent
    data class RunChanged(val busy: Boolean, val status: String) : RemoteEvent
    data class BuildDone(val result: BuildResult) : RemoteEvent
    /** An agent is waiting for the user to answer something; [key] is the chat holding the question. */
    data class Question(val ask: Ask, val key: String) : RemoteEvent
    /** That question closed (answered here, answered on the PC, or it timed out). */
    data class QuestionEnded(val id: Int) : RemoteEvent
}

/** One chat's loaded messages, oldest first. */
data class ChatHistory(val messages: List<Message> = emptyList(), val loaded: Boolean = false, val hasMore: Boolean = false, val error: String? = null, val epoch: Long = 0)

/**
 * The connection to Pointbridge: one event stream kept open while anything holds the connection (the visible
 * app or the background service), snapshots and live rows from it, and REST calls for everything else.
 */
class Remote(private val context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _pairing = MutableStateFlow(Pairing.load(context))
    val pairing: StateFlow<Pairing?> = _pairing.asStateFlow()

    private val _link = MutableStateFlow<Link>(if (_pairing.value == null) Link.Unpaired else Link.Connecting(0, null))
    val link: StateFlow<Link> = _link.asStateFlow()

    private val _snapshot = MutableStateFlow<Snapshot?>(null)
    val snapshot: StateFlow<Snapshot?> = _snapshot.asStateFlow()

    private val _activity = MutableStateFlow<List<ActivityRow>>(emptyList())
    val activity: StateFlow<List<ActivityRow>> = _activity.asStateFlow()

    private val _output = MutableStateFlow<List<OutputLine>>(emptyList())
    val output: StateFlow<List<OutputLine>> = _output.asStateFlow()

    private val _buildLines = MutableStateFlow<List<BuildLine>>(emptyList())
    /** The current or latest build's output, once the build sheet has asked for it. */
    val buildLines: StateFlow<List<BuildLine>> = _buildLines.asStateFlow()
    private val _buildProblems = MutableStateFlow<List<BuildProblem>>(emptyList())
    val buildProblems: StateFlow<List<BuildProblem>> = _buildProblems.asStateFlow()
    @Volatile private var buildLoaded = false

    private val _events = MutableSharedFlow<RemoteEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<RemoteEvent> = _events

    private val _askEnded = MutableSharedFlow<AskEnded>(extraBufferCapacity = 16)
    /** Questions between agents as they end (the `ask` event), for the answer's return pulse on the canvas. */
    val askEnded: SharedFlow<AskEnded> = _askEnded

    private val chats = ConcurrentHashMap<String, MutableStateFlow<ChatHistory>>()

    // Agent turns (REMOTE.md, Agent process): the steps the phone has of each, and the ones running now.
    private val processes = ConcurrentHashMap<String, MutableStateFlow<ProcessData>>()
    private val _running = MutableStateFlow<Map<String, ProcessSummary>>(emptyMap())
    /** Turns running now, by id: the snapshot's list, kept current by `process` events. */
    val running: StateFlow<Map<String, ProcessSummary>> = _running.asStateFlow()
    /** Turns whose end arrived, so a snapshot that lags a little doesn't bring them back. */
    private val ended = ConcurrentHashMap.newKeySet<String>()
    private val lastProcessEvent = ConcurrentHashMap<String, Long>()
    @Volatile private var liveLoaded = false
    @Volatile private var host: String? = null
    private var instance: String? = null
    private var lastBusy: Boolean? = null

    private val holders = mutableSetOf<String>()
    private var loop: Job? = null
    private var releaseJob: Job? = null

    // ── Lifecycle ─────────────────────────────────────────────────────────

    /** Keeps the event stream open while at least one holder (the activity, the service) wants it. */
    @Synchronized
    fun hold(holder: String) {
        holders += holder
        releaseJob?.cancel()
        releaseJob = null
        startLoop()
    }

    @Synchronized
    fun release(holder: String) {
        holders -= holder
        if (holders.isNotEmpty()) return
        // A short grace period so rotating the phone or switching apps briefly doesn't reconnect.
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(4000)
            synchronized(this@Remote) { if (holders.isEmpty()) stopLoop() }
        }
    }

    @Synchronized
    private fun startLoop() {
        if (loop?.isActive == true || _pairing.value == null) return
        loop = scope.launch { run() }
    }

    @Synchronized
    private fun stopLoop() {
        loop?.cancel()
        loop = null
        if (_pairing.value != null && _link.value is Link.Online) _link.value = Link.Connecting(0, null)
    }

    fun pair(pairing: Pairing) {
        Pairing.save(context, pairing)
        synchronized(this) {
            loop?.cancel()
            loop = null
            _pairing.value = pairing
            reset()
            _link.value = Link.Connecting(0, null)
            if (holders.isNotEmpty()) startLoop()
        }
    }

    fun unpair() {
        Pairing.save(context, null)
        synchronized(this) {
            loop?.cancel()
            loop = null
            _pairing.value = null
            reset()
            _link.value = Link.Unpaired
        }
    }

    /** Reconnects now instead of waiting out the backoff. */
    fun retry() {
        synchronized(this) {
            if (_link.value is Link.Online) return
            loop?.cancel()
            loop = null
            if (_link.value is Link.Refused) _link.value = Link.Connecting(0, null)
            startLoop()
        }
    }

    private fun reset() {
        _snapshot.value = null
        _activity.value = emptyList()
        _output.value = emptyList()
        chats.clear()
        clearProcesses()
        liveLoaded = false
        instance = null
        host = null
        lastBusy = null
    }

    // ── Event stream ──────────────────────────────────────────────────────

    private suspend fun run() {
        var attempt = 0
        var error: String? = null
        while (currentCoroutineContext().isActive) {
            val pairing = _pairing.value ?: return
            val hosts = pairing.hosts.sortedBy { if (it == host) 0 else 1 }
            var streamed = false
            for (candidate in hosts) {
                try {
                    stream(pairing, candidate)
                    streamed = true
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Unauthorized) {
                    _link.value = Link.Refused(e.message ?: "Unauthorized")
                    return
                } catch (e: Exception) {
                    error = describe(e)
                    if (_link.value is Link.Online) streamed = true // it was up, then dropped
                }
                if (streamed) break
            }
            attempt = if (streamed) 1 else attempt + 1
            _link.value = Link.Connecting(attempt, error)
            delay(listOf(500L, 1000L, 2000L, 4000L, 8000L, 15000L)[minOf(attempt, 5)])
        }
    }

    private suspend fun stream(pairing: Pairing, candidate: String) {
        val http = Http(pairing.base(candidate), pairing.token)
        val conn = http.open("/v1/events", connectTimeout = 5000, readTimeout = 45000)
        conn.setRequestProperty("Accept", "text/event-stream")
        val closer = currentCoroutineContext().job.invokeOnCompletion { runCatching { conn.disconnect() } }
        try {
            withContext(Dispatchers.IO) {
                http.check(conn)
                host = candidate
                val reader = conn.inputStream.bufferedReader()
                var event = "message"
                val data = StringBuilder()
                while (isActive) {
                    val line = reader.readLine() ?: break
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) dispatch(event, data.toString(), candidate)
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
            }
            throw java.io.IOException("The PC closed the connection")
        } finally {
            closer.dispose()
            runCatching { conn.disconnect() }
        }
    }

    private fun dispatch(event: String, data: String, candidate: String) {
        val json = runCatching { JSONObject(data) }.getOrNull() ?: return
        when (event) {
            "state" -> {
                val snap = Parse.snapshot(json)
                val projectChanged = _snapshot.value?.project?.id != null && snap.project.id != _snapshot.value?.project?.id
                if ((instance != null && snap.instance != instance) || projectChanged) {
                    // Pointbridge restarted: sequence numbers start over. A chat on screen reads its thread again at once
                    // (it asked for its flow before the restart, so nothing else would load it).
                    chats.forEach { (key, flow) ->
                        flow.value = ChatHistory()
                        if (flow.subscriptionCount.value > 0) scope.launch { loadChat(key) }
                    }
                    clearProcesses()
                    _activity.value = emptyList()
                    _output.value = emptyList()
                    _buildLines.value = emptyList()
                    _buildProblems.value = emptyList()
                    liveLoaded = false
                }
                val first = _link.value !is Link.Online || instance != snap.instance
                instance = snap.instance
                // A thread the desktop rebuilt (its numbering restarted): drop what's cached and read it again.
                val before = _snapshot.value?.chats?.associate { it.key to it.epoch }.orEmpty()
                for (chat in snap.chats) {
                    val old = before[chat.key] ?: continue
                    if (old != chat.epoch) chats[chat.key]?.let { flow ->
                        flow.value = ChatHistory(epoch = chat.epoch)
                        scope.launch { loadChat(chat.key) }
                    }
                }
                val hadAsks = _snapshot.value?.asks.orEmpty()
                _snapshot.value = snap
                syncRunning(snap.processes, reload = first)
                questions(hadAsks, snap.asks)
                if (lastBusy != null && lastBusy != snap.run.busy) _events.tryEmit(RemoteEvent.RunChanged(snap.run.busy, snap.run.status))
                lastBusy = snap.run.busy
                if (first) {
                    _link.value = Link.Online(candidate)
                    // Fill anything missed while offline.
                    chats.keys.forEach { key -> if (chats[key]?.value?.loaded == true) scope.launch { loadChat(key) } }
                    if (liveLoaded) scope.launch { loadLive() }
                    if (buildLoaded) followBuild()
                }
            }
            "positions" -> {
                val agents = json.optJSONObject("agents")
                val bubbles = json.optJSONObject("bubbles")
                _snapshot.update { snap ->
                    snap ?: return@update null
                    fun at(o: JSONObject?, id: String): Pair<Float, Float>? = o?.optJSONArray(id)?.let { it.optDouble(0).toFloat() to it.optDouble(1).toFloat() }
                    snap.copy(team = snap.team.copy(
                        agents = snap.team.agents.map { a -> at(agents, a.id)?.let { (x, y) -> a.copy(x = x, y = y) } ?: a },
                        bubbles = snap.team.bubbles.map { b -> at(bubbles, b.id)?.let { (x, y) -> b.copy(x = x, y = y) } ?: b },
                    ))
                }
            }
            "messages" -> {
                val key = json.optString("key")
                val messages = Parse.messages(json)
                if (messages.isEmpty()) return
                chats[key]?.update { h -> if (h.loaded) h.copy(messages = merge(h.messages, messages)) else h }
                _events.tryEmit(RemoteEvent.Messages(key, messages))
            }
            "process" -> onProcess(json)
            "ask" -> {
                val ended = Parse.askEnded(json)
                if (ended.agentAsk) _askEnded.tryEmit(ended) else _events.tryEmit(RemoteEvent.QuestionEnded(ended.id))
            }
            "activity" -> if (liveLoaded) {
                val rows = Parse.activityRows(json)
                _activity.update { old -> (old + rows.filter { r -> old.isEmpty() || r.seq > old.last().seq }).takeLast(1500) }
            }
            "build" -> {
                val done = json.optJSONObject("done")
                if (done != null) {
                    _events.tryEmit(RemoteEvent.BuildDone(Parse.buildResult(done)))
                    if (buildLoaded) scope.launch { loadBuildProblems() }
                }
                if (buildLoaded && json.has("lines")) {
                    val lines = Parse.buildLines(json)
                    _buildLines.update { old ->
                        // A new build numbers its lines from 0 again.
                        val fresh = if (old.isNotEmpty() && lines.isNotEmpty() && lines.first().seq <= old.last().seq && lines.first().seq == 0L) lines
                        else old + lines.filter { l -> old.isEmpty() || l.seq > old.last().seq }
                        fresh.takeLast(4000)
                    }
                }
            }
            "output" -> if (liveLoaded) {
                val lines = Parse.outputLines(json)
                _output.update { old -> (old + lines.filter { l -> old.isEmpty() || l.seq > old.last().seq }).takeLast(3000) }
            }
        }
    }

    /** Questions for the user that opened or closed between two snapshots, so the phone can notify about them. */
    private fun questions(before: List<Ask>, now: List<Ask>) {
        for (ask in now) if (ask.open && before.none { it.id == ask.id }) _events.tryEmit(RemoteEvent.Question(ask, Asks.chatKey(ask, _running.value)))
        for (old in before) if (old.open && now.none { it.id == old.id }) _events.tryEmit(RemoteEvent.QuestionEnded(old.id))
    }

    // ── Agent process ─────────────────────────────────────────────────────

    private fun clearProcesses() {
        processes.clear()
        _running.value = emptyMap()
        ended.clear()
        lastProcessEvent.clear()
    }

    /**
     * The snapshot lists the turns running now. A turn it doesn't list stays live only while its own events are fresh
     * (a start can arrive before the snapshot that lists it); one that ended stays gone. After a reconnect the turns
     * the phone was showing are read again, since events went by.
     */
    private fun syncRunning(listed: List<ProcessSummary>, reload: Boolean) {
        val now = System.currentTimeMillis()
        val listedIds = listed.mapTo(HashSet()) { it.id }
        _running.update { old ->
            val next = LinkedHashMap<String, ProcessSummary>()
            for (s in listed) if (s.id !in ended) next[s.id] = old[s.id] ?: s
            for ((id, s) in old) if (id !in listedIds && id !in ended && now - (lastProcessEvent[id] ?: 0L) < 3000) next[id] = s
            next
        }
        if (ended.size > 2000) ended.clear()
        if (reload) for (s in listed) if (processes.containsKey(s.id)) scope.launch { loadProcess(s.key, s.id) }
    }

    private fun onProcess(json: JSONObject) {
        val summary = ProcessParse.summary(json.optJSONObject("process") ?: return)
        if (summary.id.isEmpty()) return
        val steps = ProcessParse.steps(json.optJSONArray("steps"))
        lastProcessEvent[summary.id] = System.currentTimeMillis()
        val flow = processes.getOrPut(summary.id) { MutableStateFlow(ProcessData(null)) }
        // A turn first seen part-way (its earlier steps went by) has fewer steps than its summary counts, so it stays
        // incomplete and is read in full when shown.
        flow.update { d -> d.copy(summary = summary, steps = Processes.merge(d.steps, steps)) }
        if (summary.running) {
            if (summary.id !in ended) _running.update { it + (summary.id to summary) }
        } else {
            ended += summary.id
            _running.update { it - summary.id }
        }
        // Messages that hold the turn show its summary: keep it current (a report row or its end can come later).
        for (history in chats.values) history.update { h ->
            if (h.messages.none { m -> m.processes.any { it.id == summary.id } }) h
            else h.copy(messages = h.messages.map { m -> if (m.processes.none { it.id == summary.id }) m else m.copy(processes = m.processes.map { if (it.id == summary.id) summary else it }) })
        }
        if (processes.size > 400) processes.entries.removeIf { (id, f) -> id !in _running.value && f.subscriptionCount.value == 0 }
    }

    /** One turn's steps; the first call for a turn the phone doesn't have in full reads it from the PC. */
    fun process(key: String, id: String): StateFlow<ProcessData> {
        val flow = processes.getOrPut(id) { MutableStateFlow(ProcessData(null)) }
        val d = flow.value
        if (!d.complete && !d.loading && d.error == null) scope.launch { loadProcess(key, id) }
        return flow
    }

    private suspend fun loadProcess(key: String, id: String) {
        val flow = processes.getOrPut(id) { MutableStateFlow(ProcessData(null)) }
        flow.update { it.copy(loading = true, error = null) }
        try {
            val json = http()?.get("/v1/chat/process?key=" + Http.q(key) + "&id=" + Http.q(id)) ?: return
            val summary = ProcessParse.summary(json.optJSONObject("process") ?: JSONObject())
            val steps = ProcessParse.steps(json.optJSONArray("steps"))
            flow.update { d ->
                // Steps that arrived by event while this was read are newer than what the read returned.
                val later = d.steps.filter { s -> steps.none { it.i >= s.i } }
                val newer = d.summary?.takeIf { it.steps > summary.steps || (!it.running && summary.running) }
                ProcessData(newer ?: summary, Processes.merge(steps, later), loading = false)
            }
        } catch (e: CancellationException) {
            flow.update { it.copy(loading = false) }
            throw e
        } catch (e: HttpError) {
            flow.update { it.copy(loading = false, error = if (e.code == 404) "This turn isn't on the PC any more." else describe(e)) }
        } catch (e: Exception) {
            flow.update { it.copy(loading = false, error = describe(e)) }
        }
    }

    /** Reads a turn again after an error (the timeline's retry). */
    fun reloadProcess(key: String, id: String) {
        processes[id]?.update { it.copy(error = null) }
        scope.launch { loadProcess(key, id) }
    }

    private fun merge(old: List<Message>, new: List<Message>): List<Message> {
        if (old.isEmpty()) return new
        val lastOld = old.last().seq
        val fresh = new.filter { it.seq > lastOld }
        if (fresh.isEmpty()) return old
        // A gap means messages went by while offline; the newer page wins.
        if (fresh.first().seq > lastOld + 1 && new.first().seq > lastOld + 1) return new
        return old + fresh
    }

    // ── Reads ─────────────────────────────────────────────────────────────

    private fun http(): Http? {
        val p = _pairing.value ?: return null
        return Http(p.base(host ?: p.hosts.first()), p.token)
    }

    /** A chat's messages; the first call loads the latest page. */
    fun chat(key: String): StateFlow<ChatHistory> {
        val flow = chats.getOrPut(key) { MutableStateFlow(ChatHistory()) }
        if (!flow.value.loaded) scope.launch { loadChat(key) }
        return flow
    }

    private suspend fun loadChat(key: String) {
        val flow = chats.getOrPut(key) { MutableStateFlow(ChatHistory()) }
        try {
            val json = http()?.get("/v1/chat?key=" + Http.q(key) + "&limit=200") ?: return
            val page = Parse.messages(json)
            val epoch = json.optLong("epoch")
            flow.update { h ->
                val messages = if (h.messages.isEmpty() || h.epoch != epoch) page else merge(h.messages, page)
                ChatHistory(messages, true, json.optBoolean("hasMore"), null, epoch)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            flow.update { it.copy(error = describe(e)) }
        }
    }

    suspend fun loadOlder(key: String) {
        val flow = chats[key] ?: return
        val h = flow.value
        if (!h.loaded || !h.hasMore || h.messages.isEmpty()) return
        try {
            val json = withContext(Dispatchers.IO) { http()?.get("/v1/chat?key=" + Http.q(key) + "&before=" + h.messages.first().seq + "&limit=200") } ?: return
            val page = Parse.messages(json)
            flow.update { cur -> cur.copy(messages = page.filter { m -> cur.messages.isEmpty() || m.seq < cur.messages.first().seq } + cur.messages, hasMore = json.optBoolean("hasMore")) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Starts following activity and output (the Live sheet). */
    fun followLive() {
        if (liveLoaded) return
        liveLoaded = true
        scope.launch { loadLive() }
    }

    private suspend fun loadLive() {
        try {
            val h = http() ?: return
            val rows = Parse.activityRows(h.get("/v1/activity?limit=400"))
            val lines = Parse.outputLines(h.get("/v1/output?limit=800"))
            _activity.value = rows
            _output.value = lines
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    /** Starts following build output (the build sheet). */
    fun followBuild() {
        buildLoaded = true
        scope.launch {
            try {
                val h = http() ?: return@launch
                _buildLines.value = Parse.buildLines(h.get("/v1/build/output?limit=2000"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
            loadBuildProblems()
        }
    }

    /** A build started: its output replaces the last one's. */
    fun clearBuildOutput() {
        _buildLines.value = emptyList()
        _buildProblems.value = emptyList()
    }

    private suspend fun loadBuildProblems() {
        try {
            val h = http() ?: return
            _buildProblems.value = Parse.buildProblems(h.get("/v1/build/problems"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
    }

    suspend fun hello(pairing: Pairing): Pair<String, Hello> = withContext(Dispatchers.IO) {
        var last: Exception? = null
        for (candidate in pairing.hosts) {
            try {
                return@withContext candidate to Parse.hello(Http(pairing.base(candidate), pairing.token).get("/v1/hello", readTimeout = 6000))
            } catch (e: Unauthorized) {
                throw e
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: java.io.IOException("No address to try")
    }

    suspend fun files(path: String): List<FileEntry> = withContext(Dispatchers.IO) {
        Parse.entries(requireHttp().get("/v1/files?path=" + Http.q(path)))
    }

    /** One level of the PC's folder tree (REMOTE.md, `GET /v1/folders`); a blank path means the home folder. */
    /** The conversations Claude Code has for a session's folder, newest first. Read-only on the PC. */
    suspend fun conversations(session: String): List<Conversation> = withContext(Dispatchers.IO) {
        Parse.conversations(requireHttp().get("/v1/session/conversations?id=" + Http.q(session), readTimeout = 30000))
    }

    suspend fun folders(path: String): FolderList = withContext(Dispatchers.IO) {
        Parse.folders(requireHttp().get("/v1/folders" + if (path.isBlank()) "" else "?path=" + Http.q(path)))
    }

    suspend fun file(path: String): FileView = withContext(Dispatchers.IO) {
        Parse.file(requireHttp().get("/v1/file?path=" + Http.q(path), readTimeout = 30000))
    }

    suspend fun raw(path: String): ByteArray = withContext(Dispatchers.IO) { requireHttp().bytes("/v1/raw?path=" + Http.q(path)) }

    suspend fun diff(path: String): String = withContext(Dispatchers.IO) {
        requireHttp().get("/v1/diff?path=" + Http.q(path), readTimeout = 30000).optString("text")
    }

    /** The full changes list (the snapshot carries the first 100). */
    suspend fun changes(): Changes? = withContext(Dispatchers.IO) {
        val h = requireHttp()
        val conn = h.open("/v1/changes", readTimeout = 30000)
        try {
            h.check(conn)
            val text = conn.inputStream.use { it.readBytes().decodeToString() }.trim()
            if (text == "null" || text.isEmpty()) null else Parse.changes(JSONObject(text))
        } finally {
            conn.disconnect()
        }
    }

    private fun requireHttp(): Http = http() ?: throw java.io.IOException("Not paired")

    /** Saves an edited file if it still has [hash] on the PC (or regardless, with [force]). */
    suspend fun saveFile(path: String, text: String, hash: String, force: Boolean): CommandResult =
        command("/v1/file/save", JSONObject().put("path", path).put("text", text).put("hash", hash).put("force", force))

    /**
     * Completion at [line]/[col] of the unsaved [text], from the PC's project index. Blocking, with short timeouts:
     * it runs on the editor's completion thread and an answer that comes late is useless.
     */
    fun completeBlocking(path: String, text: String, line: Int, col: Int): Pair<String, List<Completion>>? =
        completeBlocking(CodePlace.Project(path), text, line, col, null)

    /** Completion at a cursor for a project file or a learn exercise (REMOTE.md, Editing); [started] gets the connection so it can be aborted. */
    fun completeBlocking(place: CodePlace, text: String, line: Int, col: Int, started: ((java.net.HttpURLConnection) -> Unit)?): Pair<String, List<Completion>>? {
        val h = http() ?: return null
        val conn = h.open("/v1/complete", "POST", connectTimeout = 1200, readTimeout = 2500)
        started?.invoke(conn)
        return try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(place.body(text, line, col).toString().toByteArray()) }
            if (conn.responseCode != 200) return null
            val result = Parse.result(JSONObject(conn.inputStream.use { it.readBytes().decodeToString() }))
            val data = result.data?.takeIf { result.ok } ?: return null
            val items = data.optJSONArray("items") ?: return null
            data.optString("prefix") to List(items.length()) { i ->
                val o = items.getJSONObject(i)
                Completion(o.optString("label"), o.optString("insert", o.optString("label")), o.optString("kind", "word"),
                    o.optString("detail").takeIf { it.isNotBlank() && !o.isNull("detail") }, o.optString("import").takeIf { it.isNotBlank() && !o.isNull("import") },
                    if (o.has("caret") && !o.isNull("caret")) o.optInt("caret") else null,
                    if (o.has("replace") && !o.isNull("replace")) o.optInt("replace") else null)
            }
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /**
     * The PC's AI ghost text at a cursor (REMOTE.md, `/v1/complete/inline`): the text to insert, "" for none, or null
     * when it isn't available (off on the PC, Ollama not running, offline). Blocks; [started] gets the connection, and
     * disconnecting it cancels the request here and stops the model on the PC.
     */
    fun inlineBlocking(place: CodePlace, text: String, line: Int, col: Int, maxLines: Int?, started: (java.net.HttpURLConnection) -> Unit): String? {
        val h = http() ?: return null
        val conn = h.open("/v1/complete/inline", "POST", connectTimeout = 1500, readTimeout = 17_000)
        started(conn)
        return try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            val body = place.body(text, line, col)
            if (maxLines != null) body.put("maxLines", maxLines)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode != 200) return null
            // The PC sends spaces while the model works; the JSON follows them.
            val result = Parse.result(JSONObject(conn.inputStream.use { it.readBytes().decodeToString() }.trim()))
            if (!result.ok) null else result.data?.optString("text") ?: ""
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    /** A client for the host that answered last, for long-lived streams (the screen). */
    fun connection(): Http? = http()

    // ── Attachments ───────────────────────────────────────────────────────

    /** Uploads a file picked on the phone; [progress] gets bytes sent and the total (-1 when unknown). */
    suspend fun upload(uri: android.net.Uri, progress: (Long, Long) -> Unit): Attachment = withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        var name = "file"
        var size = -1L
        resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME, android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                if (!c.isNull(0)) name = c.getString(0)
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        val type = resolver.getType(uri) ?: "application/octet-stream"
        name = friendlyName(name, type)
        if (size > MAX_UPLOAD) throw java.io.IOException("$name is over the PC's 64 MB limit.")
        val input = resolver.openInputStream(uri) ?: throw java.io.IOException("Couldn't read $name")
        val json = input.use { requireHttp().upload("/v1/attachments", it, size, type, name) { sent -> progress(sent, size) } }
        val result = Parse.result(json)
        if (!result.ok) throw java.io.IOException(result.error ?: "The PC didn't take $name")
        Parse.attachment(result.data ?: throw java.io.IOException("The PC didn't answer with the file"))
    }

    /** Uploads a pasted chunk of text as a file beside the message. */
    suspend fun uploadText(text: String, name: String, progress: (Long, Long) -> Unit): Attachment = withContext(Dispatchers.IO) {
        val bytes = text.toByteArray()
        if (bytes.size > MAX_UPLOAD) throw java.io.IOException("That paste is over the PC's 64 MB limit.")
        val json = java.io.ByteArrayInputStream(bytes).use {
            requireHttp().upload("/v1/attachments", it, bytes.size.toLong(), "text/plain; charset=utf-8", name) { sent -> progress(sent, bytes.size.toLong()) }
        }
        val result = Parse.result(json)
        if (!result.ok) throw java.io.IOException(result.error ?: "The PC didn't take the paste")
        Parse.attachment(result.data ?: throw java.io.IOException("The PC didn't answer with the file"))
    }

    /** An attachment's JPEG thumbnail, its longer side at most [size] pixels. */
    suspend fun thumbnail(id: String, size: Int): ByteArray = withContext(Dispatchers.IO) {
        requireHttp().bytes("/v1/attachment/thumb?id=" + Http.q(id) + "&size=" + size)
    }

    /** The attachment in the app's cache, downloaded on first use. */
    suspend fun attachmentFile(a: Attachment): java.io.File = withContext(Dispatchers.IO) {
        val dir = java.io.File(context.cacheDir, "attachments/" + a.id.filter { it.isLetterOrDigit() || it == '-' || it == '_' }).apply { mkdirs() }
        val file = java.io.File(dir, a.name.map { if (it == '/' || it < ' ') '_' else it }.joinToString("").ifBlank { "file" })
        if (!file.isFile || (a.size > 0 && file.length() != a.size)) requireHttp().download("/v1/attachment?id=" + Http.q(a.id), file)
        file
    }

    /** Where to stream an attachment from, with the auth header (video playback). */
    fun attachmentStream(id: String): Pair<String, Map<String, String>>? {
        val p = _pairing.value ?: return null
        return p.base(host ?: p.hosts.first()) + "/v1/attachment?id=" + Http.q(id) to mapOf("Authorization" to "Bearer " + p.token)
    }

    // ── Commands ──────────────────────────────────────────────────────────

    suspend fun command(path: String, body: JSONObject = JSONObject()): CommandResult = withContext(Dispatchers.IO) {
        try {
            val h = http() ?: return@withContext CommandResult.failed("Not paired with a PC.")
            Parse.result(h.post(path, body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Unauthorized) {
            _link.value = Link.Refused(e.message ?: "Unauthorized")
            CommandResult.failed(e.message ?: "Unauthorized")
        } catch (e: Exception) {
            CommandResult.failed(if (_link.value is Link.Online) describe(e) else "Not connected to the PC.")
        }
    }

    companion object {
        const val MAX_UPLOAD = 64L * 1024 * 1024

        /** The photo picker names files by media id ("19.png"); give those a name an agent can make sense of. */
        fun friendlyName(name: String, type: String): String {
            if (!Regex("^\\d+(\\.[A-Za-z0-9]+)?$").matches(name)) return name
            val stamp = java.text.SimpleDateFormat("yyyy-MM-dd-HHmmss", java.util.Locale.US).format(java.util.Date())
            val ext = name.substringAfter('.', "").ifEmpty { android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(type).orEmpty() }
            return (if (type.startsWith("video/")) "video-" else "photo-") + stamp + (if (ext.isEmpty()) "" else ".$ext")
        }

        fun describe(e: Exception): String = when (e) {
            is java.net.SocketTimeoutException -> "The PC didn't answer in time."
            is java.net.ConnectException -> "Couldn't reach the PC. Is Pointbridge open with phone access on?"
            is java.net.UnknownHostException -> "Couldn't find the PC. Is Tailscale on?"
            is java.net.NoRouteToHostException -> "No route to the PC. Is Tailscale on?"
            is HttpError -> e.message ?: "The PC answered ${e.code}"
            else -> e.message ?: e.javaClass.simpleName
        }
    }
}
