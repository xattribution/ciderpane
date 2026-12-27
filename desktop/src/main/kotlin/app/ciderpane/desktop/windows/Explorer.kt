package app.ciderpane.desktop.windows

import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.platform.win32.KnownFolders
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.platform.win32.Shell32Util
import com.sun.jna.win32.StdCallLibrary
import java.io.File
import kotlin.concurrent.thread

/** This user's folders, and a way to show what is in them. */
object Explorer {
    private interface Shell : StdCallLibrary {
        fun ILCreateFromPathW(path: WString): Pointer?
        fun ILFree(item: Pointer)
        fun SHOpenFolderAndSelectItems(folder: Pointer, count: Int, items: Pointer?, flags: Int): Int
    }

    private val shell by lazy { Native.load("shell32", Shell::class.java) }

    val downloads: File by lazy {
        runCatching { File(Shell32Util.getKnownFolderPath(KnownFolders.FOLDERID_Downloads)) }.getOrElse { File(System.getProperty("user.home"), "Downloads") }
    }

    /** Opens the folder that [file] is in, with the file selected. */
    fun show(file: File) {
        thread(name = "show file", isDaemon = true) {
            Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_APARTMENTTHREADED)
            try {
                val item = shell.ILCreateFromPathW(WString(file.absolutePath)) ?: return@thread
                shell.SHOpenFolderAndSelectItems(item, 0, null, 0)
                shell.ILFree(item)
            } finally {
                Ole32.INSTANCE.CoUninitialize()
            }
        }
    }
}
