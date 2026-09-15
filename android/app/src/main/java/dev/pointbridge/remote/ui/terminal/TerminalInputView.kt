package dev.pointbridge.remote.ui.terminal

import android.content.Context
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager

/**
 * An invisible view the soft keyboard types into. It keeps no text of its own: whatever the keyboard commits goes
 * straight to [onText], and keys it can't express as text (backspace on an empty field, Enter, arrows from a
 * hardware keyboard) go to [onKey] with REMOTE.md's key names. Suggestions and autocorrect are off.
 */
class TerminalInputView(context: Context) : View(context) {
    var onText: (String) -> Unit = {}
    var onKey: (key: String, mods: List<String>) -> Unit = { _, _ -> }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun showKeyboard() {
        requestFocus()
        context.getSystemService(InputMethodManager::class.java)?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideKeyboard() {
        context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        // A visible-password field is the one kind every keyboard types into without suggestions or corrections.
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        return Connection()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = key(event) || super.onKeyDown(keyCode, event)

    private fun emit(text: String) {
        if (text.isEmpty()) return
        // A keyboard's Enter can arrive as a newline in the text.
        val parts = text.split('\n')
        parts.forEachIndexed { i, part ->
            if (part.isNotEmpty()) onText(part)
            if (i < parts.lastIndex) onKey("enter", emptyList())
        }
    }

    /** Handles a key press; false for keys it leaves alone (Back, volume). */
    private fun key(event: KeyEvent): Boolean {
        val mods = buildList {
            if (event.isCtrlPressed) add("ctrl")
            if (event.isAltPressed) add("alt")
            if (event.isShiftPressed) add("shift")
        }
        val name = when (event.keyCode) {
            KeyEvent.KEYCODE_DEL -> "backspace"
            KeyEvent.KEYCODE_FORWARD_DEL -> "delete"
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> "enter"
            KeyEvent.KEYCODE_TAB -> "tab"
            KeyEvent.KEYCODE_ESCAPE -> "escape"
            KeyEvent.KEYCODE_DPAD_UP -> "up"
            KeyEvent.KEYCODE_DPAD_DOWN -> "down"
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_MOVE_HOME -> "home"
            KeyEvent.KEYCODE_MOVE_END -> "end"
            KeyEvent.KEYCODE_PAGE_UP -> "pageup"
            KeyEvent.KEYCODE_PAGE_DOWN -> "pagedown"
            KeyEvent.KEYCODE_INSERT -> "insert"
            in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> "f" + (event.keyCode - KeyEvent.KEYCODE_F1 + 1)
            else -> null
        }
        if (name != null) {
            onKey(name, mods)
            return true
        }
        val unicode = event.getUnicodeChar(event.metaState and (KeyEvent.META_CTRL_MASK or KeyEvent.META_ALT_MASK).inv())
        if (unicode == 0 || unicode and KeyCharacterMapCombining != 0) return false
        val char = String(Character.toChars(unicode))
        if (event.isCtrlPressed || event.isAltPressed) onKey(char.lowercase(), mods.filter { it != "shift" }) else onText(char)
        return true
    }

    private inner class Connection : BaseInputConnection(this, false) {
        /** What the keyboard is still composing, already sent to the shell, so a change only sends the difference. */
        private var composing = ""

        private fun replaceComposing(next: String) {
            val common = composing.commonPrefixWith(next).length
            repeat(composing.length - common) { onKey("backspace", emptyList()) }
            emit(next.substring(common))
            composing = next
        }

        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceComposing(text.toString())
            composing = ""
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            replaceComposing(text.toString())
            return true
        }

        override fun finishComposingText(): Boolean {
            composing = ""
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val fromComposing = minOf(beforeLength, composing.length)
            composing = composing.dropLast(fromComposing)
            repeat(beforeLength.coerceAtMost(64)) { onKey("backspace", emptyList()) }
            repeat(afterLength.coerceAtMost(64)) { onKey("delete", emptyList()) }
            return true
        }

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) key(event)
            return true
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            onKey("enter", emptyList())
            return true
        }

        override fun getTextBeforeCursor(n: Int, flags: Int): CharSequence = composing.takeLast(n)
        override fun getTextAfterCursor(n: Int, flags: Int): CharSequence = ""
    }

    private companion object {
        const val KeyCharacterMapCombining = android.view.KeyCharacterMap.COMBINING_ACCENT
    }
}
