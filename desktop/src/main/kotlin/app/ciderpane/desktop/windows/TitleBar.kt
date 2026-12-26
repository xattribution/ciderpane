package app.ciderpane.desktop.windows

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference

private interface Dwm : Library {
    fun DwmSetWindowAttribute(window: Pointer, attribute: Int, value: IntByReference, size: Int): Int
}

private val dwm: Dwm? by lazy { runCatching { Native.load("dwmapi", Dwm::class.java) }.getOrNull() }

/** Paints Windows' own title bar in the app's color, so that the two read as one. Windows 11 only; harmless before. */
fun paintTitleBar(windowHandle: Long, rgb: Int, isDark: Boolean) {
    val window = Pointer(windowHandle)
    val blueFirst = (rgb and 0xff shl 16) or (rgb and 0xff00) or (rgb shr 16 and 0xff)
    dwm?.DwmSetWindowAttribute(window, 20, IntByReference(if (isDark) 1 else 0), 4)
    dwm?.DwmSetWindowAttribute(window, 35, IntByReference(blueFirst), 4)
}
