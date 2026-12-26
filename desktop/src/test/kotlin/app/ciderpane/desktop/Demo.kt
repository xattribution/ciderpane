package app.ciderpane.desktop

import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Mac
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.WindowsSecrets
import java.awt.datatransfer.Clipboard
import java.io.File
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** The real window against a pretend Mac, for a few seconds. */
fun main() {
    val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    val demo = DemoMac()
    val model = AppModel(folder, WindowsSecrets, demo.connector, { ClipboardBridge(Clipboard("demo"), { 0 }, it) }, takesKeyboard = false)
    val mac = Mac(name = "Mac mini", host = "demo", username = DemoMac.USER)
    model.book.save(mac, DemoMac.PASSWORD)
    model.open(mac, DemoMac.PASSWORD, DisplayRequest(1280, 789, 2))
    thread(isDaemon = true) {
        Thread.sleep(5000)
        val session = model.session!!
        val before = session.pictureCount
        Thread.sleep(3000)
        println("state ${session.state.value}, picture ${session.surface.size}, ${(session.pictureCount - before) / 3} pictures a second")
        val window = java.awt.Window.getWindows().first { it.isShowing } as java.awt.Frame
        println("window \"${window.title}\" ${window.bounds}, content ${(window as javax.swing.JFrame).contentPane.size}")
        println("active ${window.isActive}, live ${session.state.value is LinkState.Live}")
        println(File(folder, "session.log").readLines().takeLast(6).joinToString("\n"))
        model.leave()
        demo.close()
        folder.deleteRecursively()
        exitProcess(0)
    }
    runApp(model, isDark = true)
}
