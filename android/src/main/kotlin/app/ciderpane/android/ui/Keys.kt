package app.ciderpane.android.ui

import android.view.KeyEvent
import androidx.compose.runtime.mutableStateListOf

/** A key that phones' own keyboards lack. */
class ExtraKey(val label: String, val name: String, val key: Int)

/** How the other device numbers its keys. */
interface KeyMap {
    /** Stay down for one key when they are tapped. */
    val modifiers: List<ExtraKey>
    val extras: List<ExtraKey>
    val backspace: Int
    val enter: Int
    val left: Int
    val up: Int
    val right: Int
    val down: Int

    /** Whether a held key has to be sent again and again. */
    val repeats: Boolean get() = false

    /** The key that types this character, or null when there is none. */
    fun ofCharacter(code: Int): Int?

    /** A hardware keyboard's key, or null when only its character counts. */
    fun ofHardware(keyCode: Int): Int?
}

/** The Mac's keys, as X11 numbers them. */
object MacKeys : KeyMap {
    const val TAB = 0xff09
    const val ESCAPE = 0xff1b
    const val SHIFT = 0xffe1
    const val CONTROL = 0xffe3
    const val OPTION = 0xffe7
    const val COMMAND = 0xffeb
    override val backspace = 0xff08
    override val enter = 0xff0d
    override val left = 0xff51
    override val up = 0xff52
    override val right = 0xff53
    override val down = 0xff54

    override val modifiers = listOf(ExtraKey("⌘", "Command", COMMAND), ExtraKey("⌥", "Option", OPTION), ExtraKey("⌃", "Control", CONTROL), ExtraKey("⇧", "Shift", SHIFT))
    override val extras = listOf(ExtraKey("esc", "Escape", ESCAPE), ExtraKey("tab", "Tab", TAB)) + arrows(this)

    override fun ofCharacter(code: Int): Int? = when (code) {
        '\n'.code -> enter
        '\t'.code -> TAB
        in 0x20..0x7e, in 0xa0..0xff -> code
        in 0..0x9f -> null
        else -> 0x0100_0000 or code
    }

    /** Only those that type nothing. Such a keyboard has the Mac's keys in their Windows places. */
    override fun ofHardware(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_DEL -> backspace
        KeyEvent.KEYCODE_FORWARD_DEL -> 0xffff
        KeyEvent.KEYCODE_TAB -> TAB
        KeyEvent.KEYCODE_ENTER -> enter
        KeyEvent.KEYCODE_NUMPAD_ENTER -> 0xff8d
        KeyEvent.KEYCODE_ESCAPE -> ESCAPE
        KeyEvent.KEYCODE_DPAD_LEFT -> left
        KeyEvent.KEYCODE_DPAD_UP -> up
        KeyEvent.KEYCODE_DPAD_RIGHT -> right
        KeyEvent.KEYCODE_DPAD_DOWN -> down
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

private fun arrows(keys: KeyMap) = listOf(ExtraKey("←", "Left", keys.left), ExtraKey("↑", "Up", keys.up), ExtraKey("↓", "Down", keys.down), ExtraKey("→", "Right", keys.right))

/** The keys of a USB keyboard, which phones, PCs and TVs with Ciderpane take. */
sealed class UsbKeys : KeyMap {
    override val backspace = 0x2A
    override val enter = 0x28
    override val left = 0x50
    override val up = 0x52
    override val right = 0x4F
    override val down = 0x51

    object Pc : UsbKeys() {
        override val repeats = true
        override val modifiers = listOf(ExtraKey("Ctrl", "Control", 0xE0), ExtraKey("Alt", "Alt", 0xE2), ExtraKey("Win", "Windows", 0xE3), ExtraKey("Shift", "Shift", 0xE1))
        override val extras = listOf(ExtraKey("Esc", "Escape", 0x29), ExtraKey("Tab", "Tab", 0x2B)) + arrows(this)
    }

    object Phone : UsbKeys() {
        override val modifiers = emptyList<ExtraKey>()
        override val extras = listOf(ExtraKey("Tab", "Tab", 0x2B)) + arrows(this)
    }

    override fun ofCharacter(code: Int): Int? = when (code) {
        in 'a'.code..'z'.code -> 0x04 + code - 'a'.code
        in 'A'.code..'Z'.code -> 0x04 + code - 'A'.code
        in '1'.code..'9'.code -> 0x1E + code - '1'.code
        '0'.code -> 0x27
        '\n'.code -> enter
        '\t'.code -> 0x2B
        else -> SIGNS.entries.find { (_, sign) -> sign.code == code }?.key
    }

    override fun ofHardware(keyCode: Int): Int? = when (keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 0x04 + keyCode - KeyEvent.KEYCODE_A
        KeyEvent.KEYCODE_0 -> 0x27
        in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> 0x1E + keyCode - KeyEvent.KEYCODE_1
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> 0x3A + keyCode - KeyEvent.KEYCODE_F1
        KeyEvent.KEYCODE_NUMPAD_0 -> 0x62
        in KeyEvent.KEYCODE_NUMPAD_1..KeyEvent.KEYCODE_NUMPAD_9 -> 0x59 + keyCode - KeyEvent.KEYCODE_NUMPAD_1
        else -> OTHERS[keyCode]
    }

    private companion object {
        val SIGNS = mapOf(
            0x2C to ' ', 0x2D to '-', 0x2E to '=', 0x2F to '[', 0x30 to ']', 0x31 to '\\', 0x33 to ';', 0x34 to '\'', 0x35 to '`', 0x36 to ',', 0x37 to '.', 0x38 to '/',
        )
        val OTHERS = mapOf(
            KeyEvent.KEYCODE_ENTER to 0x28, KeyEvent.KEYCODE_ESCAPE to 0x29, KeyEvent.KEYCODE_DEL to 0x2A, KeyEvent.KEYCODE_TAB to 0x2B, KeyEvent.KEYCODE_SPACE to 0x2C,
            KeyEvent.KEYCODE_MINUS to 0x2D, KeyEvent.KEYCODE_EQUALS to 0x2E, KeyEvent.KEYCODE_LEFT_BRACKET to 0x2F, KeyEvent.KEYCODE_RIGHT_BRACKET to 0x30,
            KeyEvent.KEYCODE_BACKSLASH to 0x31, KeyEvent.KEYCODE_SEMICOLON to 0x33, KeyEvent.KEYCODE_APOSTROPHE to 0x34, KeyEvent.KEYCODE_GRAVE to 0x35,
            KeyEvent.KEYCODE_COMMA to 0x36, KeyEvent.KEYCODE_PERIOD to 0x37, KeyEvent.KEYCODE_SLASH to 0x38, KeyEvent.KEYCODE_CAPS_LOCK to 0x39,
            KeyEvent.KEYCODE_SYSRQ to 0x46, KeyEvent.KEYCODE_SCROLL_LOCK to 0x47, KeyEvent.KEYCODE_BREAK to 0x48, KeyEvent.KEYCODE_INSERT to 0x49,
            KeyEvent.KEYCODE_MOVE_HOME to 0x4A, KeyEvent.KEYCODE_PAGE_UP to 0x4B, KeyEvent.KEYCODE_FORWARD_DEL to 0x4C, KeyEvent.KEYCODE_MOVE_END to 0x4D,
            KeyEvent.KEYCODE_PAGE_DOWN to 0x4E, KeyEvent.KEYCODE_DPAD_RIGHT to 0x4F, KeyEvent.KEYCODE_DPAD_LEFT to 0x50, KeyEvent.KEYCODE_DPAD_DOWN to 0x51,
            KeyEvent.KEYCODE_DPAD_UP to 0x52, KeyEvent.KEYCODE_NUM_LOCK to 0x53, KeyEvent.KEYCODE_NUMPAD_DIVIDE to 0x54, KeyEvent.KEYCODE_NUMPAD_MULTIPLY to 0x55,
            KeyEvent.KEYCODE_NUMPAD_SUBTRACT to 0x56, KeyEvent.KEYCODE_NUMPAD_ADD to 0x57, KeyEvent.KEYCODE_NUMPAD_ENTER to 0x58, KeyEvent.KEYCODE_NUMPAD_DOT to 0x63,
            KeyEvent.KEYCODE_CTRL_LEFT to 0xE0, KeyEvent.KEYCODE_SHIFT_LEFT to 0xE1, KeyEvent.KEYCODE_ALT_LEFT to 0xE2, KeyEvent.KEYCODE_META_LEFT to 0xE3,
            KeyEvent.KEYCODE_CTRL_RIGHT to 0xE4, KeyEvent.KEYCODE_SHIFT_RIGHT to 0xE5, KeyEvent.KEYCODE_ALT_RIGHT to 0xE6, KeyEvent.KEYCODE_META_RIGHT to 0xE7,
        )
    }
}

/** Sends typing to the other device. A modifier tapped on screen is held for the next key only. */
class Typist(
    val keys: KeyMap,
    private val send: (key: Int, down: Boolean) -> Unit,
    /** Types letters as they are, or says that it can't. */
    private val write: (String) -> Boolean = { false },
) {
    val armed = mutableStateListOf<Int>()

    fun toggle(modifier: Int) {
        if (!armed.remove(modifier)) armed += modifier
    }

    fun press(key: Int) {
        armed.forEach { send(it, true) }
        send(key, true)
        send(key, false)
        armed.asReversed().forEach { send(it, false) }
        armed.clear()
    }

    fun type(text: String) {
        val letters = StringBuilder()
        fun writeLetters() {
            if (letters.isNotEmpty() && !write(letters.toString())) letters.toString().codePoints().forEach { code -> keys.ofCharacter(code)?.let(::press) }
            letters.clear()
        }
        text.codePoints().forEach { code ->
            // With a modifier it is a shortcut, which takes a key.
            if (armed.isEmpty() && code >= 0x20) {
                letters.appendCodePoint(code)
            } else {
                writeLetters()
                keys.ofCharacter(code)?.let(::press)
            }
        }
        writeLetters()
    }

    fun hold(key: Int, down: Boolean) = send(key, down)
}
