package dev.pointbridge.remote

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Phone-only settings and per-chat read positions. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("phone", Context.MODE_PRIVATE)

    /** A theme id, or null to follow the PC's theme. */
    private val _theme = MutableStateFlow(sp.getString("theme", null))
    val theme: StateFlow<String?> = _theme.asStateFlow()

    private val _notifications = MutableStateFlow(sp.getBoolean("notifications", true))
    val notifications: StateFlow<Boolean> = _notifications.asStateFlow()

    /** Keep the connection (and notifications) alive while the app is in the background. */
    private val _background = MutableStateFlow(sp.getBoolean("background", true))
    val background: StateFlow<Boolean> = _background.asStateFlow()

    private val _codeSize = MutableStateFlow(sp.getFloat("codeSize", 11f))
    val codeSize: StateFlow<Float> = _codeSize.asStateFlow()

    private val _wrapCode = MutableStateFlow(sp.getBoolean("wrapCode", false))
    val wrapCode: StateFlow<Boolean> = _wrapCode.asStateFlow()

    /** The terminal's font size in sp (pinch to change). */
    private val _termSize = MutableStateFlow(sp.getFloat("termSize", 11f))
    val termSize: StateFlow<Float> = _termSize.asStateFlow()

    /**
     * Claude mode's first tab: the bubble workspace, or the plain list. The canvas is what the PC
     * shows and what a session actually is; the list is there for a small screen and a long list.
     */
    private val _sessionBubbles = MutableStateFlow(sp.getBoolean("sessionBubbles", true))
    val sessionBubbles: StateFlow<Boolean> = _sessionBubbles.asStateFlow()

    /** The screen stream's frame rate and quality preset (REMOTE.md, Screen). */
    private val _screenFps = MutableStateFlow(sp.getInt("screenFps", 30))
    val screenFps: StateFlow<Int> = _screenFps.asStateFlow()
    private val _screenQuality = MutableStateFlow(sp.getString("screenQuality", "medium") ?: "medium")
    val screenQuality: StateFlow<String> = _screenQuality.asStateFlow()

    /** Grey AI suggestions while typing code (the PC's own switch and Ollama still decide whether any come). */
    private val _inlineAi = MutableStateFlow(sp.getBoolean("inlineAi", true))
    val inlineAi: StateFlow<Boolean> = _inlineAi.asStateFlow()

    /** Folders recently picked for a Claude session, newest first, so the picker opens where work happens. */
    private val _folderRecents = MutableStateFlow(sp.getString("folderRecents", "").orEmpty().lines().filter { it.startsWith("/") })
    val folderRecents: StateFlow<List<String>> = _folderRecents.asStateFlow()

    private val marks = MutableStateFlow(loadMarks())
    val readMarks: StateFlow<Map<String, Long>> = marks.asStateFlow()

    fun setTheme(id: String?) { _theme.value = id; sp.edit().putString("theme", id).apply() }
    fun setNotifications(on: Boolean) { _notifications.value = on; sp.edit().putBoolean("notifications", on).apply() }
    fun setBackground(on: Boolean) { _background.value = on; sp.edit().putBoolean("background", on).apply() }
    fun setCodeSize(size: Float) { _codeSize.value = size; sp.edit().putFloat("codeSize", size).apply() }
    fun setWrapCode(on: Boolean) { _wrapCode.value = on; sp.edit().putBoolean("wrapCode", on).apply() }
    fun setTermSize(size: Float) { _termSize.value = size; sp.edit().putFloat("termSize", size).apply() }

    fun setSessionBubbles(on: Boolean) { _sessionBubbles.value = on; sp.edit().putBoolean("sessionBubbles", on).apply() }
    fun setScreenFps(fps: Int) { _screenFps.value = fps; sp.edit().putInt("screenFps", fps).apply() }
    fun setInlineAi(on: Boolean) { _inlineAi.value = on; sp.edit().putBoolean("inlineAi", on).apply() }
    fun setScreenQuality(id: String) { _screenQuality.value = id; sp.edit().putString("screenQuality", id).apply() }

    fun rememberFolder(path: String) {
        val next = dev.pointbridge.remote.net.Sessions.remember(_folderRecents.value, path)
        if (next == _folderRecents.value) return
        _folderRecents.value = next
        sp.edit().putString("folderRecents", next.joinToString("\n")).apply()
    }

    /** Marks a chat read up to [seq]. */
    fun markRead(key: String, seq: Long) {
        if ((marks.value[key] ?: Long.MIN_VALUE) >= seq) return
        marks.update { it + (key to seq) }
        sp.edit().putString("marks", marks.value.entries.joinToString("\n") { it.key + "\t" + it.value }).apply()
    }

    /** Chats first seen are treated as read so a fresh pairing doesn't show every old message as new. */
    fun seen(key: String, lastSeq: Long) {
        if (key !in marks.value) markRead(key, lastSeq)
    }

    fun clearMarks() { marks.value = emptyMap(); sp.edit().remove("marks").apply() }

    private fun loadMarks(): Map<String, Long> = sp.getString("marks", "").orEmpty().lines().mapNotNull { line ->
        val tab = line.indexOf('\t')
        if (tab <= 0) null else line.substring(tab + 1).toLongOrNull()?.let { line.substring(0, tab) to it }
    }.toMap()
}
