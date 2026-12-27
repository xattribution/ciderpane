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

/** What the phone's keyboard types into. It shows nothing itself, and passes every key on. */
@SuppressLint("ViewConstructor")
class KeyCatcher(context: Context) : View(context) {
    var typist: Typist? = null

    /** Takes a TV remote's keys first. */
    var remote: ((KeyEvent) -> Boolean)? = null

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
        if (remote?.invoke(event) == true) return true
        val typist = typist ?: return super.dispatchKeyEvent(event)
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.isSystem) return super.dispatchKeyEvent(event)
        if (event.action == KeyEvent.ACTION_UP) {
            held.remove(event.keyCode)?.let { typist.hold(it, false) }
            return true
        }
        if (event.repeatCount > 0) {
            // Windows leaves repeating to the keyboard. The others do it themselves.
            if (typist.keys.repeats) held[event.keyCode]?.let { typist.hold(it, true) }
            return true
        }
        // Ctrl and Alt must not change which character it is, only Shift and Caps Lock.
        val character = event.getUnicodeChar(event.metaState and (KeyEvent.META_SHIFT_MASK or KeyEvent.META_CAPS_LOCK_ON))
        val key = typist.keys.ofHardware(event.keyCode) ?: typist.keys.ofCharacter(character and 0x7fffffff) ?: return super.dispatchKeyEvent(event)
        if (typist.armed.isNotEmpty()) {
            typist.press(key)
        } else {
            held[event.keyCode] = key
            typist.hold(key, true)
        }
        return true
    }

    /**
     * The text the phone's keyboard believes it is editing. Keyboards change it in many ways, so
     * only the difference after each change counts, and that goes to the other device.
     */
    private inner class Connection : BaseInputConnection(this, true) {
        private val content = SpannableStringBuilder().also { Selection.setSelection(it, 0) }
        private var sent = ""

        override fun getEditable(): Editable = content

        override fun commitText(text: CharSequence?, position: Int) = super.commitText(text, position).also { sync() }

        override fun setComposingText(text: CharSequence?, position: Int) = super.setComposingText(text, position).also { sync() }

        override fun deleteSurroundingText(before: Int, after: Int): Boolean {
            // Before anything was typed here, there may still be something to delete over there.
            if (content.isEmpty()) repeat(before) { typist?.run { press(keys.backspace) } } else super.deleteSurroundingText(before, after)
            sync()
            return true
        }

        override fun deleteSurroundingTextInCodePoints(before: Int, after: Int): Boolean = deleteSurroundingText(before, after)

        private fun sync() {
            val now = content.toString()
            var same = now.commonPrefixWith(sent).length
            if (same > 0 && now[same - 1].isHighSurrogate()) same--
            repeat(sent.codePointCount(same, sent.length)) { typist?.run { press(keys.backspace) } }
            typist?.type(now.substring(same))
            sent = now
            if (now.length > 500 && getComposingSpanStart(content) < 0) {
                content.clear()
                sent = ""
            }
        }
    }
}
