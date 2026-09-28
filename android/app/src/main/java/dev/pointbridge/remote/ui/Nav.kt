package dev.pointbridge.remote.ui

import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.pointbridge.remote.PointbridgeApp
import dev.pointbridge.remote.net.Attachment
import dev.pointbridge.remote.net.CommandResult
import dev.pointbridge.remote.net.FileEntry
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

enum class Tab(val label: String) { NODES("Nodes"), EXPLORER("Explorer"), CHATS("Chats"), SETTINGS("Settings") }

/** Dialogs any screen can ask for; [DialogHost] draws them. */
sealed interface Dialog {
    data class EditAgent(val id: String) : Dialog
    data class AddAgent(val bubble: String?) : Dialog
    data class RenameBubble(val id: String) : Dialog
    /** Which bubbles [id] is connected to, and how: hierarchy, communication, or both (REMOTE.md, /v1/bubble/connections). */
    data class Connections(val id: String) : Dialog
    data class GroupAgents(val ids: List<String>) : Dialog
    data class Confirm(val title: String, val text: String, val action: String, val danger: Boolean = false, val onConfirm: () -> Unit) : Dialog
    data class PairLink(val uri: String) : Dialog
    /** Pick a chat to send [message] to (it lands in that chat's composer). */
    data class AskAgent(val message: String) : Dialog
    /** The theme list, for this phone ([phone]) or for Pointbridge on the PC. */
    data class ThemePicker(val phone: Boolean) : Dialog
    /** The previous run crashed; shows the report so it can be copied and sent. */
    data class CrashReport(val report: String) : Dialog
    /** What to attach to [key]'s next message: photos, files, or a capture made on the PC. */
    data class Attach(val key: String) : Dialog
    /** Screenshot a web page on the PC into [key]'s composer. */
    data class CaptureWeb(val key: String) : Dialog
    /** The PC's project index: switch the whole workspace to another project. */
    data object Projects : Dialog
    /** Name a build command and keep it as a one-tap shortcut for this project. */
    data class SaveBuildShortcut(val command: String) : Dialog
    /** A Claude session: [id] to change one, null to start one (REMOTE.md, Claude mode). */
    data class EditSession(val id: String?) : Dialog
    /** Carry on a conversation Claude Code already has for this session's folder. */
    data class Resume(val id: String) : Dialog
}

/** A file on its way into a message: uploading, uploaded ([attachment] set), or failed. */
class Pending(val local: Long, val name: String, val kind: String, val uri: Uri?) {
    var progress by mutableFloatStateOf(0f)
    var attachment by mutableStateOf<Attachment?>(null)
    var error by mutableStateOf<String?>(null)
    var job: Job? = null
}

/** Attachments open full screen: [items] with [index] showing. [key] is the chat they belong to, if any. */
data class Viewer(val key: String?, val items: List<Attachment>, val index: Int = 0, val pending: Long? = null)

/** An image being marked up for feedback to [key]; [pending] when it came from the composer. */
data class Markup(val key: String, val attachment: Attachment, val pending: Long? = null)

/** The system pickers, registered by the root composable. */
class Pickers(val media: () -> Unit, val files: () -> Unit)

enum class ToastKind { OK, INFO, WARN, ERROR }

data class Toast(val id: Long, val text: String, val kind: ToastKind)

/** Navigation and transient UI state shared by every screen. */
class Nav(val app: PointbridgeApp, private val scope: CoroutineScope) {
    val remote get() = app.remote

    var tab by mutableStateOf(Tab.NODES)
    /** The open conversation ("agent:id" / "bubble:id"), or null for the chat list. */
    var chat by mutableStateOf<String?>(null)
    /** The Explorer's current folder, "" for the project root. */
    var folder by mutableStateOf("")
    /** A file open in the read-only viewer. */
    var file by mutableStateOf<String?>(null)
    /** A changed file whose diff is open (from the Live sheet). */
    var diff by mutableStateOf<String?>(null)
    var dialog by mutableStateOf<Dialog?>(null)
    val toasts = mutableStateListOf<Toast>()
    /** Unsent composer text per chat. */
    val drafts = mutableStateMapOf<String, String>()
    /** Files waiting in each chat's composer. */
    val pending = mutableStateMapOf<String, SnapshotStateList<Pending>>()
    /** Long pastes folded to a placeholder in each chat's draft; the text goes back in when the message is sent. */
    private val pasteFolds = mutableMapOf<String, dev.pointbridge.remote.net.Pastes>()
    /** The last send per chat the PC said waits for a busy agent (REMOTE.md, Jobs). */
    val queuedSends = mutableStateMapOf<String, dev.pointbridge.remote.net.QueuedSend>()
    /** Questions answered from this phone, by ask id, so the card says so before the PC's next snapshot. */
    val answeredAsks = mutableStateMapOf<Int, String>()
    /** Chats whose next message runs in plan mode (the composer's Plan first chip). */
    val planFirst = mutableStateMapOf<String, Boolean>()
    var viewer by mutableStateOf<Viewer?>(null)
    var markup by mutableStateOf<Markup?>(null)
    /** The PC's screen is open full screen. */
    var screenOpen by mutableStateOf(false)
    /** The build sheet is open. */
    var buildOpen by mutableStateOf(false)
    /** Claude mode's first tab: the bubble workspace (the default), or the plain list. */
    var sessionBubbles by mutableStateOf(app.prefs.sessionBubbles.value)

    fun showSessionBubbles(on: Boolean) {
        sessionBubbles = on
        app.prefs.setSessionBubbles(on)
    }

    /**
     * Switches a session between its chat and its terminal — the same conversation, a different window —
     * and opens whichever it lands on.
     */
    fun showSessionAs(session: dev.pointbridge.remote.net.ClaudeSession, terminal: Boolean) {
        val body = JSONObject().put("id", session.id).put("view", if (terminal) "terminal" else "chat")
        run("/v1/session/view", body, quiet = true) { result ->
            if (!result.ok) return@run
            if (!terminal) { terminalOpen = false; openChat(session.chatKey); return@run }
            val id = result.text ?: result.data?.optString("id")?.takeIf { it.isNotBlank() } ?: session.terminal
            if (id != null) {
                terminalId = id
                terminalOpen = true
            }
        }
    }

    /** The terminal is open full screen, showing session [terminalId] (null: the first one). */
    var terminalOpen by mutableStateOf(false)
    var terminalId by mutableStateOf<String?>(null)
    /** The Learn Java overlay is open; [learn] keeps its pages and loaded course while closed. */
    var learnOpen by mutableStateOf(false)
    val learn by lazy { dev.pointbridge.remote.ui.learn.LearnState(app, scope) }
    var pickers: Pickers? = null
    /** The chat the open system picker attaches to. */
    var pickFor: String? = null
    private var pendingIds = 0L
    /** The last web page captured, so the next capture starts there. */
    var lastCaptureUrl = ""
    var lastCaptureSize = 2
    /** Folder listings already fetched, by path, so going back is instant. */
    val folders = HashMap<String, List<FileEntry>>()
    private var toastIds = 0L

    fun openChat(key: String) {
        tab = Tab.CHATS
        chat = key
    }

    /** The PC switched projects: what was open belongs to the old one. */
    fun projectSwitched() {
        chat = null
        file = null
        diff = null
        folder = ""
        folders.clear()
        drafts.clear()
        queuedSends.clear()
        answeredAsks.clear()
        planFirst.clear()
        pending.values.forEach { list -> list.forEach { it.job?.cancel() } }
        pending.clear()
        viewer = null
        markup = null
    }

    /** Opens a chat with text added to its composer, e.g. a file reference from the code viewer. */
    fun prefill(key: String, text: String) {
        val old = drafts[key].orEmpty()
        drafts[key] = if (old.isBlank()) text else old.trimEnd() + "\n" + text
        openChat(key)
    }

    fun openFile(path: String) {
        file = path
        val parent = path.substringBeforeLast('/', "")
        if (tab != Tab.EXPLORER) folder = parent
        tab = Tab.EXPLORER
    }

    /** Toasts fading out; they leave the list once their exit has played. */
    val leavingToasts = mutableStateListOf<Long>()

    fun toast(text: String, kind: ToastKind = ToastKind.INFO) {
        val t = Toast(++toastIds, text, kind)
        toasts += t
        toasts.filter { it.id !in leavingToasts }.dropLast(3).forEach(::dismissToast)
        scope.launch {
            delay(if (kind == ToastKind.ERROR) 4200 else 2600)
            dismissToast(t)
        }
    }

    fun dismissToast(t: Toast) {
        if (t.id in leavingToasts || t !in toasts) return
        leavingToasts += t.id
        scope.launch {
            delay(220)
            toasts.remove(t)
            leavingToasts.remove(t.id)
        }
    }

    /** Sends a command and shows the toast Pointbridge answered with. */
    /**
     * Opens a Claude session: the PC starts its terminal if it isn't running, and the phone shows that terminal. A
     * session is nothing but the command it runs, so this is the whole of "open" — there is no chat of ours in between.
     */
    fun openSession(session: dev.pointbridge.remote.net.ClaudeSession) {
        // A session opens in whichever of its two windows it is set to — and on a desktop older than
        // terminal-backed sessions there is only the chat.
        if (!session.terminalView || remote.snapshot.value?.caps?.contains("claudeTerminals") != true) {
            openChat(session.chatKey)
            return
        }
        val known = session.terminal
        if (known != null && session.running) {
            terminalId = known
            terminalOpen = true
            return
        }
        run("/v1/session/terminal", JSONObject().put("id", session.id), quiet = true) { result ->
            val id = result.text ?: result.data?.optString("id")?.takeIf { it.isNotBlank() } ?: known
            if (result.ok && id != null) {
                terminalId = id
                terminalOpen = true
            }
        }
    }

    fun run(path: String, body: JSONObject = JSONObject(), quiet: Boolean = false, then: (CommandResult) -> Unit = {}) {
        scope.launch {
            val result = remote.command(path, body)
            // A desktop older than the command answers a bare "Not found".
            if (!result.ok) toast(if (result.error == "Not found" && path in NEWER_COMMANDS) "Update Pointbridge on the PC to use this." else result.error ?: "That didn't work.", ToastKind.WARN)
            else if (!quiet && !result.message.isNullOrBlank()) toast(result.message, ToastKind.OK)
            then(result)
        }
    }

    /**
     * Stop: the turns running there end now, the agents keep their conversations and the next message continues.
     * An untargeted stop on a PC too old to promise that asks first.
     */
    fun stop(target: dev.pointbridge.remote.net.StopTarget, caps: Set<String>, concurrent: Boolean = false) {
        val warn = if (target == dev.pointbridge.remote.net.StopTarget.Everything) dev.pointbridge.remote.net.Stops.allConfirm(caps, concurrent) else null
        val go = { run("/v1/run/stop", dev.pointbridge.remote.net.Stops.body(target)) }
        if (warn == null) go()
        else dialog = Dialog.Confirm(dev.pointbridge.remote.net.Stops.STOP_ALL_TITLE, warn, dev.pointbridge.remote.net.Stops.STOP_ALL_ACTION, danger = true) { go() }
    }

    /** Force stop, after a confirm: the CLIs end outright and only the step they were mid-way through is lost. */
    fun forceStop(target: dev.pointbridge.remote.net.StopTarget) {
        dialog = Dialog.Confirm(dev.pointbridge.remote.net.Stops.FORCE_TITLE, dev.pointbridge.remote.net.Stops.FORCE_TEXT, dev.pointbridge.remote.net.Stops.FORCE_ACTION, danger = true) {
            run("/v1/run/stop", dev.pointbridge.remote.net.Stops.body(target, kill = true))
        }
    }

    /** Answers an open question the PC is waiting on (REMOTE.md, /v1/ask/answer). */
    fun answerAsk(id: Int, labels: List<String> = emptyList(), text: String? = null) {
        answeredAsks[id] = labels.joinToString(", ").ifBlank { text.orEmpty().trim() }
        run("/v1/ask/answer", dev.pointbridge.remote.net.Asks.answerBody(id, labels, text), quiet = true) { result ->
            if (!result.ok) answeredAsks.remove(id)
        }
    }

    fun pendingFor(key: String): SnapshotStateList<Pending> = pending.getOrPut(key) { mutableStateListOf() }

    fun pastes(key: String): dev.pointbridge.remote.net.Pastes = pasteFolds.getOrPut(key) { dev.pointbridge.remote.net.Pastes() }

    /** Uploads a paste too large to travel inside a message and puts the file in [key]'s composer. */
    fun attachPaste(key: String, chunk: dev.pointbridge.remote.net.Pastes.Chunk) {
        val name = chunk.file ?: return
        val list = pendingFor(key)
        val item = Pending(++pendingIds, name, "file", null)
        list += item
        pastes(key).uploaded(chunk.id, item.local)
        item.job = scope.launch {
            try {
                item.attachment = remote.uploadText(chunk.text, name) { sent, total -> if (total > 0) item.progress = (sent.toFloat() / total).coerceIn(0f, 1f) }
                item.progress = 1f
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                item.error = dev.pointbridge.remote.net.Remote.describe(e)
                toast(item.error!!, ToastKind.WARN)
            }
        }
    }

    /** Uploads files picked on the phone into [key]'s composer. */
    fun attach(key: String, uris: List<Uri>) {
        val list = pendingFor(key)
        val room = MAX_ATTACHMENTS - list.size
        if (uris.size > room) toast("A message can carry $MAX_ATTACHMENTS files.", ToastKind.WARN)
        for (uri in uris.take(room.coerceAtLeast(0))) {
            val resolver = app.contentResolver
            val type = resolver.getType(uri).orEmpty()
            val name = runCatching {
                resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()?.let { dev.pointbridge.remote.net.Remote.friendlyName(it, type) } ?: uri.lastPathSegment ?: "file"
            val kind = when {
                type in IMAGE_TYPES -> "image"
                type.startsWith("video/") -> "video"
                else -> "file"
            }
            val item = Pending(++pendingIds, name, kind, uri)
            list += item
            item.job = scope.launch {
                try {
                    item.attachment = remote.upload(uri) { sent, total -> if (total > 0) item.progress = (sent.toFloat() / total).coerceIn(0f, 1f) }
                    item.progress = 1f
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    item.error = dev.pointbridge.remote.net.Remote.describe(e)
                    toast(item.error!!, ToastKind.WARN)
                }
            }
        }
    }

    /** Adds a file the PC already holds (a capture) to [key]'s composer. */
    fun attachReady(key: String, attachment: Attachment) {
        val list = pendingFor(key)
        if (list.size >= MAX_ATTACHMENTS) { toast("A message can carry $MAX_ATTACHMENTS files.", ToastKind.WARN); return }
        list += Pending(++pendingIds, attachment.name, attachment.kind, null).also { it.attachment = attachment; it.progress = 1f }
    }

    fun removePending(key: String, local: Long) {
        val list = pending[key] ?: return
        list.firstOrNull { it.local == local }?.let { it.job?.cancel(); list.remove(it) }
    }

    /** Handles the system back gesture; false when there is nothing to go back from. */
    fun back(): Boolean {
        when {
            learnOpen -> if (!learn.back()) learnOpen = false
            terminalOpen -> terminalOpen = false
            buildOpen -> buildOpen = false
            markup != null -> markup = null
            viewer != null -> viewer = null
            dialog != null -> dialog = null
            tab == Tab.CHATS && chat != null -> chat = null
            diff != null -> diff = null
            tab == Tab.EXPLORER && file != null -> file = null
            tab == Tab.EXPLORER && folder.isNotEmpty() -> folder = folder.substringBeforeLast('/', "")
            tab != Tab.NODES -> tab = Tab.NODES
            else -> return false
        }
        return true
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) = scope.launch(block = block)

    companion object {
        const val MAX_ATTACHMENTS = 10
        /** Commands desktops up to Pointbridge 0.9.9 don't know (connection modes, asking for help, answering). */
        private val NEWER_COMMANDS = setOf(
            "/v1/bubble/link", "/v1/bubble/connections", "/v1/ask/stop", "/v1/ask/answer",
            // Claude mode (Pointbridge 0.11 and later).
            "/v1/mode", "/v1/session/new", "/v1/session/update", "/v1/session/close",
            // A session is a terminal (Pointbridge 0.12 and later), with two windows (0.14 and later).
            "/v1/session/terminal", "/v1/session/restart", "/v1/session/view",
        )
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp")
    }
}
