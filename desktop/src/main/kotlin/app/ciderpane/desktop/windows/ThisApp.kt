package app.ciderpane.desktop.windows

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinError
import com.sun.jna.platform.win32.WinNT.HANDLE
import com.sun.jna.platform.win32.WinReg.HKEY_CURRENT_USER
import kotlin.concurrent.thread

/** One Ciderpane at a time: a second one only calls the first to the front. */
object OnlyOne {
    private const val SHOW = "Local\\CiderpaneShow"

    /** The installer sets this one. See setup.nsi. */
    private const val QUIT = "Local\\CiderpaneQuit"
    private val kernel get() = Kernel32.INSTANCE

    /** False when one runs already, which was called unless this one [isQuiet]. */
    fun claim(isQuiet: Boolean, onShow: () -> Unit, onQuit: () -> Unit): Boolean {
        val show: HANDLE = kernel.CreateEvent(null, false, false, SHOW) ?: return true
        if (kernel.GetLastError() == WinError.ERROR_ALREADY_EXISTS) {
            if (!isQuiet) kernel.SetEvent(show)
            kernel.CloseHandle(show)
            return false
        }
        val quit = kernel.CreateEvent(null, false, false, QUIT)
        thread(name = "only one", isDaemon = true) {
            val both = arrayOf(show, quit)
            while (true) {
                when (kernel.WaitForMultipleObjects(2, both, false, WinBase.INFINITE)) {
                    WinBase.WAIT_OBJECT_0 -> onShow()
                    WinBase.WAIT_OBJECT_0 + 1 -> onQuit()
                    else -> return@thread
                }
            }
        }
        return true
    }
}

/** Whether Ciderpane starts, without its window, when the person signs in to Windows. */
object StartsWithWindows {
    const val QUIETLY = "--background"
    private const val RUN = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
    private const val NAME = "Ciderpane"

    /** The installed program, or null when this runs from somewhere else, as in development. */
    private val program = ProcessHandle.current().info().command().orElse(null)?.takeIf { it.endsWith("\\Ciderpane.exe", ignoreCase = true) }
    val isPossible = program != null

    var isOn: Boolean
        get() = program != null && runCatching { Advapi32Util.registryValueExists(HKEY_CURRENT_USER, RUN, NAME) }.getOrDefault(false)
        set(value) {
            if (program == null) return
            if (value) Advapi32Util.registrySetStringValue(HKEY_CURRENT_USER, RUN, NAME, "\"$program\" $QUIETLY")
            else if (isOn) Advapi32Util.registryDeleteValue(HKEY_CURRENT_USER, RUN, NAME)
        }
}
