package app.ciderpane.desktop.windows

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.LPARAM
import com.sun.jna.platform.win32.WinDef.LRESULT
import com.sun.jna.platform.win32.WinDef.WPARAM
import com.sun.jna.platform.win32.WinUser
import com.sun.jna.platform.win32.WinUser.HHOOK
import com.sun.jna.platform.win32.WinUser.LowLevelKeyboardProc
import com.sun.jna.platform.win32.WinUser.MSG
import java.util.concurrent.Executors

private interface KeyState : Library {
    fun GetKeyState(vk: Int): Short
    fun keybd_event(vk: Byte, scan: Byte, flags: Int, extra: Pointer?)
}

private val keyState by lazy { Native.load("user32", KeyState::class.java) }

/**
 * Takes the whole keyboard while the Mac's picture has the focus, so that keys Windows would keep for
 * itself, such as the Windows key, reach the Mac too. Alt+Tab, Alt+F4 and the media keys stay with
 * Windows, so nobody is ever trapped in the window.
 */
class KeyboardCapture(
    private val send: (keysym: Int, down: Boolean) -> Unit,
    private val releaseAll: () -> Unit,
    /** Ctrl+Alt+Enter, the one shortcut of our own. */
    private val onFullScreen: () -> Unit,
    private val log: (String) -> Unit = {},
    /** Off in tests, which must not take the keyboard of whoever runs them. */
    installsHook: Boolean = true,
) : AutoCloseable {
    @Volatile
    var ctrlIsCommand = true

    /** Whether keys go to the Mac. Turning it off lets go of every held key there. */
    @Volatile
    var isCapturing = false
        set(value) {
            if (field == value) return
            field = value
            // A key let go while the keyboard was elsewhere, as at the lock screen, was not seen.
            alt = false
            ctrl = false
            worker.execute {
                pressed.clear()
                releaseAll()
            }
        }

    // Windows drops a hook that answers slowly, so the work happens on another thread, in order.
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "keyboard").apply { isDaemon = true } }

    /** The Mac key each held Windows key was pressed as, on [worker]. It is let go as the same one. */
    private val pressed = HashMap<Int, Int>()

    // On the hook's thread.
    @Volatile
    private var alt = false

    @Volatile
    private var ctrl = false

    @Volatile
    private var hookThread = 0
    private var hook: HHOOK? = null

    /** Kept in a field, or the garbage collector would take it from under Windows. */
    private val procedure = LowLevelKeyboardProc { code, message, info ->
        val isOurs = code >= 0 && handle(info.vkCode, info.scanCode, info.flags and 1 != 0, message.toInt() == WinUser.WM_KEYDOWN || message.toInt() == WinUser.WM_SYSKEYDOWN)
        if (isOurs) LRESULT(1) else User32.INSTANCE.CallNextHookEx(hook, code, message, LPARAM(Pointer.nativeValue(info.pointer)))
    }

    private val thread = Thread({
        hookThread = Kernel32.INSTANCE.GetCurrentThreadId()
        hook = User32.INSTANCE.SetWindowsHookEx(WinUser.WH_KEYBOARD_LL, procedure, Kernel32.INSTANCE.GetModuleHandle(null), 0)
        if (hook == null) log("the keyboard could not be captured: ${Kernel32.INSTANCE.GetLastError()}")
        val message = MSG()
        while (User32.INSTANCE.GetMessage(message, null, 0, 0) > 0) Unit
        hook?.let(User32.INSTANCE::UnhookWindowsHookEx)
    }, "keyboard-hook").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        if (installsHook) start()
    }

    /** One key going down or up. True keeps it from Windows. */
    internal fun handle(vk: Int, scan: Int, isExtended: Boolean, down: Boolean): Boolean {
        if (vk == 0x12 || vk == 0xA4 || vk == 0xA5) alt = down
        // AltGr makes Windows invent a left Ctrl with this scan code.
        val isInventedCtrl = vk == 0xA2 && scan == 0x21D
        if ((vk == 0xA2 || vk == 0xA3) && !isInventedCtrl) ctrl = down
        if (!isCapturing || isInventedCtrl || vk == UNASSIGNED || MacKeys.staysWithWindows(vk)) return false
        if (alt && (vk == VK_TAB || vk == VK_F4)) {
            worker.execute {
                pressed.clear()
                releaseAll()
            }
            return false
        }
        if (alt && ctrl && vk == VK_RETURN) {
            if (down) onFullScreen()
            return true
        }
        val caps = keyState.GetKeyState(0x14).toInt() and 1 != 0
        worker.execute { deliver(vk, scan, isExtended, caps, down) }
        // Windows has to see Alt itself, or Alt+Tab would no longer work.
        val isAlt = vk == 0x12 || vk == 0xA4 || vk == 0xA5
        // Alt pressed alone would open the window's own menu, unless another key came between.
        if (isAlt && down && hook != null) worker.execute { keyState.keybd_event(UNASSIGNED.toByte(), 0, 0, null); keyState.keybd_event(UNASSIGNED.toByte(), 0, 2, null) }
        return !isAlt
    }

    private fun deliver(vk: Int, scan: Int, isExtended: Boolean, caps: Boolean, down: Boolean) {
        if (!down) {
            pressed.remove(vk)?.let { send(it, false) }
            return
        }
        // Windows repeats a held key. The session repeats it on the Mac by itself.
        if (vk in pressed) return
        val keysym = MacKeys.keysym(vk, isExtended, ctrlIsCommand) ?: character(vk, scan, caps)?.let(MacKeys::ofCharacter) ?: return
        pressed[vk] = keysym
        send(keysym, true)
    }

    /** What the key types with the current keyboard layout, Shift and Caps Lock. */
    private fun character(vk: Int, scan: Int, caps: Boolean): Char? {
        val state = ByteArray(256)
        if (pressed.values.any { it == MacKeys.SHIFT || it == 0xffe2 }) state[0x10] = 0x80.toByte()
        // Caps Lock would turn Command+C into Command+Shift+C.
        if (caps && pressed.values.none(MacKeys::isShortcutModifier)) state[0x14] = 1
        val layout = User32.INSTANCE.GetKeyboardLayout(User32.INSTANCE.GetWindowThreadProcessId(User32.INSTANCE.GetForegroundWindow(), null))
        val text = CharArray(8)
        // The flag keeps this from disturbing accents typed in other programs.
        val count = User32.INSTANCE.ToUnicodeEx(vk, scan, state, text, text.size, 4, layout)
        return if (count == 0) null else text[0]
    }

    override fun close() {
        isCapturing = false
        if (hookThread != 0) User32.INSTANCE.PostThreadMessage(hookThread, WinUser.WM_QUIT, WPARAM(0), LPARAM(0))
        worker.shutdown()
    }

    private companion object {
        const val VK_TAB = 0x09
        const val VK_RETURN = 0x0D
        const val VK_F4 = 0x73
        const val UNASSIGNED = 0xE8
    }
}
