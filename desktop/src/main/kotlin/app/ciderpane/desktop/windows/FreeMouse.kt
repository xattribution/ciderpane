package app.ciderpane.desktop.windows

import app.ciderpane.desktop.share.awake
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinDef.RECT
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** The mouse without the edges of the screen: it is put back in the middle of the window each time that it has moved. */
internal object FreeMouse {
    private val user get() = User32.INSTANCE

    /** Tells how many pixels the mouse went, until this is canceled. */
    suspend fun follow(moved: (dx: Float, dy: Float) -> Unit) = runInterruptible(Dispatchers.IO) {
        awake {
            val bounds = RECT()
            user.GetWindowRect(user.GetForegroundWindow() ?: return@awake, bounds)
            val x = (bounds.left + bounds.right) / 2
            val y = (bounds.top + bounds.bottom) / 2
            val at = POINT()
            user.SetCursorPos(x.toLong(), y.toLong())
            while (!Thread.interrupted()) {
                if (user.GetCursorPos(at) && (at.x != x || at.y != y)) {
                    moved((at.x - x).toFloat(), (at.y - y).toFloat())
                    user.SetCursorPos(x.toLong(), y.toLong())
                }
                Thread.sleep(4)
            }
        }
    }

    /** Puts the pointer at this place of a window that fills its screen. */
    fun put(x: Float, y: Float) {
        val bounds = RECT()
        if (user.GetWindowRect(user.GetForegroundWindow() ?: return, bounds)) user.SetCursorPos((bounds.left + x).toLong(), (bounds.top + y).toLong())
    }
}
