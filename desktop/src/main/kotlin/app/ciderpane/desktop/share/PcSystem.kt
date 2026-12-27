package app.ciderpane.desktop.share

import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import com.sun.jna.win32.StdCallLibrary

/** What Windows has to be asked for while this PC is on another screen. */
@Suppress("FunctionName")
internal interface PcUser : StdCallLibrary {
    fun SendInput(count: Int, inputs: Pointer, size: Int): Int
    fun GetSystemMetrics(which: Int): Int
    fun SetThreadDpiAwarenessContext(context: Pointer): Pointer?
    fun GetCursorInfo(info: Pointer): Boolean
    fun GetIconInfo(cursor: Pointer, info: Pointer): Boolean
    fun CopyImage(image: Pointer, type: Int, width: Int, height: Int, flags: Int): Pointer?
    fun DestroyCursor(cursor: Pointer): Boolean
    fun InitializeTouchInjection(most: Int, mode: Int): Boolean
    fun InjectTouchInput(count: Int, contacts: Pointer): Boolean
    fun OpenInputDesktop(flags: Int, inherit: Boolean, access: Int): Pointer?
    fun CloseDesktop(desktop: Pointer): Boolean
    fun GetForegroundWindow(): Pointer?
    fun GetWindowThreadProcessId(window: Pointer, process: Pointer): Int
}

@Suppress("FunctionName")
internal interface PcKernel : StdCallLibrary {
    fun SetThreadExecutionState(flags: Int): Int
    fun SetProcessInformation(process: Pointer, kind: Int, value: Pointer, size: Int): Boolean
    fun GetCurrentProcess(): Pointer
    fun OpenProcess(access: Int, inherit: Boolean, id: Int): Pointer?
    fun CloseHandle(handle: Pointer): Boolean
}

@Suppress("FunctionName")
internal interface PcTimer : StdCallLibrary {
    fun timeBeginPeriod(milliseconds: Int): Int
    fun timeEndPeriod(milliseconds: Int): Int
}

@Suppress("FunctionName")
internal interface PcRights : StdCallLibrary {
    fun OpenProcessToken(process: Pointer, access: Int, token: PointerByReference): Boolean
    fun GetTokenInformation(token: Pointer, kind: Int, value: Pointer, size: Int, needed: Pointer): Boolean
}

@Suppress("FunctionName")
internal interface PcSession : StdCallLibrary {
    fun WTSQuerySessionInformationW(server: Pointer?, session: Int, kind: Int, value: PointerByReference, size: Pointer): Boolean
    fun WTSFreeMemory(memory: Pointer)
}

internal val user by lazy { Native.load("user32", PcUser::class.java) }
internal val kernel by lazy { Native.load("kernel32", PcKernel::class.java) }
private val timer by lazy { Native.load("winmm", PcTimer::class.java) }
private val rights by lazy { Native.load("advapi32", PcRights::class.java) }
private val sessions by lazy { Native.load("wtsapi32", PcSession::class.java) }

/** Runs [block] without Windows translating positions for screens with large text. */
internal fun <T> inRealPixels(block: () -> T): T {
    val before = user.SetThreadDpiAwarenessContext(Pointer.createConstant(-4))
    try {
        return block()
    } finally {
        before?.let(user::SetThreadDpiAwarenessContext)
    }
}

/** While [block] runs, the PC stays awake, and waits of a few milliseconds are that short also when this app has no window in sight. */
internal fun <T> awake(block: () -> T): T {
    // The struct's version, then which two kinds of slowing down are decided here, and that both are off.
    val state = Memory(12).apply { setInt(0, 1); setInt(4, 5); setInt(8, 0) }
    kernel.SetProcessInformation(kernel.GetCurrentProcess(), 4, state, 12)
    timer.timeBeginPeriod(1)
    kernel.SetThreadExecutionState(CONTINUOUS or SYSTEM or DISPLAY)
    try {
        return block()
    } finally {
        kernel.SetThreadExecutionState(CONTINUOUS)
        timer.timeEndPeriod(1)
    }
}

private const val CONTINUOUS = 0x80000000.toInt()
private const val SYSTEM = 1
private const val DISPLAY = 2

/** Whether the screen shows something only Windows itself may touch: its lock screen, or a question for an administrator. */
internal fun isSecureDesktop(): Boolean = user.OpenInputDesktop(0, false, 0x0001)?.let { user.CloseDesktop(it); false } ?: true

internal fun isLocked(): Boolean {
    val value = PointerByReference()
    // WTSSessionInfoEx of the session this runs in: a level, then its number, its state and whether it is locked.
    if (!sessions.WTSQuerySessionInformationW(null, -1, 25, value, Memory(4))) return false
    return (value.value.getInt(12) == 0).also { sessions.WTSFreeMemory(value.value) }
}

/** Whether the window in front runs as administrator while this app doesn't. Windows then ignores keys and clicks from here. */
internal fun isAdministratorInFront(): Boolean {
    val window = user.GetForegroundWindow() ?: return false
    val id = Memory(4)
    user.GetWindowThreadProcessId(window, id)
    val process = kernel.OpenProcess(0x1000, false, id.getInt(0)) ?: return false
    try {
        return (level(process) ?: return true) > ownLevel
    } finally {
        kernel.CloseHandle(process)
    }
}

private val ownLevel by lazy { level(kernel.GetCurrentProcess()) ?: 0 }

/** How far Windows trusts a program: the last number of its integrity level. */
private fun level(process: Pointer): Int? {
    val token = PointerByReference()
    if (!rights.OpenProcessToken(process, 0x0008, token)) return null
    try {
        val value = Memory(128)
        if (!rights.GetTokenInformation(token.value, 25, value, 128, Memory(4))) return null
        val sid = value.getPointer(0)
        return sid.getInt(8L + 4 * (sid.getByte(1) - 1))
    } finally {
        kernel.CloseHandle(token.value)
    }
}
