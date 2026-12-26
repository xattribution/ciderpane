package app.ciderpane.android.ui

import android.annotation.SuppressLint
import android.content.Context
import android.text.Editable
import android.text.InputType
import android.text.Selection
import android.text.SpannableStringBuilder
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import androidx.compose.runtime.mutableStateListOf

/** The Mac's keys, as X11 numbers them. */
object Keys {
    const val BACKSPACE = 0xff08
    const val TAB = 0xff09
    const val RETURN = 0xff0d
    const val ESCAPE = 0xff1b
    const val LEFT = 0xff51
    const val UP = 0xff52
    const val RIGHT = 0xff53
    const val DOWN = 0xff54
    const val SHIFT = 0xffe1
    const val CONTROL = 0xffe3
    const val OPTION = 0xffe7
    const val COMMAND = 0xffeb

    fun ofCodePoint(code: Int): Int? = when (code) {
        '\n'.code -> RETURN
        '\t'.code -> TAB
        in 0x20..0x7e, in 0xa0..0xff -> code
        in 0..0x9f -> null
        else -> 0x0100_0000 or code
    }

    /** A hardware keyboard's key that types nothing. Such a keyboard has the Mac's keys in their Windows places. */
    fun ofHardware(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> BACKSPACE
        KeyEvent.KEYCODE_FORWARD_DEL -> 0xffff
        KeyEvent.KEYCODE_TAB -> TAB
        KeyEvent.KEYCODE_ENTER -> RETURN
        KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xff8d
        KeyEvent.KEYCODE_ESCAPE -> ESCAPE
        KeyEvent.KEYCODE_DPAD_LEFT -> LEFT
        KeyEvent.KEYCODE_DPAD_UP -> UP
        KeyEvent.KEYCODE_DPAD_RIGHT -> RIGHT
        KeyEvent.KEYCODE_DPAD_DOWN -> DOWN
        KeyEvent.KEYCODE_MOVE_HOME -> 0xff50
        KeyEvent.KEYCODE_MOVE_END -> 0xff57
        KeyEvent.KEYCODE_PAGE_UP -> 0xff55
        KeyEvent.KEYCODE_PAGE_DOWN -> 0xff56
        KeyEvent.KEYCODE_SHIFT_LEFT -> SHIFT
        KeyEvent.KEYCODE_SHIFT_RIGHT -> 0xffe2
        KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_CTRL_RIGHT -> COMMAND
        KeyEvent.KEYCODE_META_LEFT, KeyEvent.KEYCODE_META_RIGHT -> CONTROL
        KeyEvent.KEYCODE_ALT_LEFT, KeyEvent.KEYCODE_ALT_RIGHT -> OPTION
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0xffbe + keyCode - KeyEvent.KEYCODE_F1
        else -> null
    }
}

/** Sends typing to the Mac. A modifier tapped on screen is held for the next key only. */
class Typist(private val send: (keysym: Int, down: Boolean) -> Unit) {
    val armed = mutableStateListOf<Int>()

    fun toggle(modifier: Int) {
        if (!armed.remove(modifier)) armed += modifier
    }

    fun press(keysym: Int) {
        armed.forEach { send(it, true) }
        send(keysym, true)
        send(keysym, false)
        armed.asReversed().forEach { send(it, false) }
        armed.clear()
    }

    fun type(text: String) = text.codePoints().forEach { code -> Keys.ofCodePoint(code)?.let(::press) }

    fun hold(keysym: Int, down: Boolean) = send(keysym, down)
}

/** What the phone's keyboard types into. It shows nothing itself, and passes every key on. */
@SuppressLint("ViewConstructor")
class KeyCatcher(context: Context) : View(context) {
    var typist: Typist? = null

    /** What each held hardware key was pressed as. It is let go as the same one. */
    private val held = HashMap<Int, Int>()
    private val keyboard get() = context.getSystemService(InputMethodManager::class.java)

    init {
        isFocusable = true
        isFocusableInTouchMode = true
    }

    fun open() {
        requestFocus()
        keyboard.showSoftInput(this, 0)
    }

    fun close() {
        keyboard.hideSoftInputFromWindow(windowToken, 0)
    }

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(info: EditorInfo): InputConnection {
        // This type makes every keyboard send keys as they are typed, with nothing corrected or learned.
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        info.imeOptions = EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_ACTION_NONE
        info.initialSelStart = 0
        info.initialSelEnd = 0
        return Connection()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val typist = typist ?: return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) {
            held.remove(event.keyCode)?.let { typist.hold(it, false) }
            return true
        }
        if (event.repeatCount > 0) return true
        // Ctrl and Alt must not change which character it is, only Shift and Caps Lock.
        val character = event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
        val keysym = Keys.ofHardware(event.keyCode) ?: Keys.ofCodePoint(character and 0x7fffffff) ?: return super.dispatchKeyEvent(event)
        if (typist.armed.isNotEmpty()) {
            typist.press(keysym)
        } else {
            held[event.keyCode] = keysym
            typist.hold(keysym, true)
        }
        return true
    }

    /**
     * The text the phone's keyboard believes it is editing. Keyboards change it in many ways, so
     * only the difference after each change counts, and that goes to the Mac.
     */
    private inner class Connection : BaseInputConnection(this, true) {
        private val content = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
        private var sent = ""

        override fun getEditable(): Editable = content

        override fun commitText(text: CharSequence?, position: Int) = super.commitText(text, position).also { sync() }

        override fun setComposingText(text: CharSequence?, position: Int) = super.setComposingText(text, position).also { sync() }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            // Before anything was typed here, there may still be something to delete on the Mac.
            if (content.isEmpty()) repeat(before) { typist?.press(Keys.BACKSPACE) } else super.deleteSurroundingText(before, after)
            sync()
            return true
        }

        override fun deleteSurroundingTextInCodePoints(before: Int, after: Int): Boolean = deleteSurroundingText(before, after)

        private fun sync() {
            val now = content.toString()
            var same = now.commonPrefixWith(sent).length
            if (same > 0 && now[same - 1].isHighSurrogate()) same--
            repeat(sent.codePointCount(same, sent.length)) { typist?.press(Keys.BACKSPACE) }
            typist?.type(now.substring(same))
            sent = now
            if (now.length > 500 && getComposingSpanStart(content) < 0) {
                content.clear()
                sent = ""
            }
        }
    }
}
