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

    private val marks = MutableStateFlow(loadMarks())
    val readMarks: StateFlow<Map<String, Long>> = marks.asStateFlow()

    fun setTheme(id: String?) { _theme.value = id; sp.edit().putString("theme", id).apply() }
    fun setNotifications(on: Boolean) { _notifications.value = on; sp.edit().putBoolean("notifications", on).apply() }
    fun setBackground(on: Boolean) { _background.value = on; sp.edit().putBoolean("background", on).apply() }
    fun setCodeSize(size: Float) { _codeSize.value = size; sp.edit().putFloat("codeSize", size).apply() }
    fun setWrapCode(on: Boolean) { _wrapCode.value = on; sp.edit().putBoolean("wrapCode", on).apply() }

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
