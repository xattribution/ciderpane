package app.ciderpane.desktop

import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.link.Address
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.transport.DatagramOptions
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TcpByteStream
import dev.sebastiano.geppetto.session.transport.TransportProvider
import dev.sebastiano.geppetto.session.transport.UDPDatagramChannel
import java.awt.datatransfer.Clipboard
import java.io.File
import java.net.InetAddress
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/**
 * The real window against a pretend Mac, for a few seconds or as many more as the first argument says. A second
 * one is the port of a pretend Mac in another process (PhoneMac), so that what is measured is this app alone.
 */
fun main(args: Array<String>) {
    val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    val port = args.getOrNull(1)?.toInt()
    val demo = if (port == null) DemoMac() else null
    val model = AppModel(folder, WindowsSecrets, demo?.connector ?: nextDoor(port!!), { ClipboardBridge(Clipboard("demo"), { 0 }, it) }, takesKeyboard = false)
    val mac = Device(name = "Mac mini", addresses = listOf(Address("127.0.0.1", port ?: 5900)), username = DemoMac.USER)
    model.book.save(mac, DemoMac.PASSWORD)
    model.open(mac, DemoMac.PASSWORD, DisplayRequest(1280, 789, 2))
    val memory = java.lang.management.ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    thread(isDaemon = true) {
        Thread.sleep(5000)
        val session = model.session!!
        repeat(args.firstOrNull()?.toInt() ?: 0) {
            Thread.sleep(1000)
            if (it % 5 == 0) println("${it + 5} s: ${memory.committedVirtualMemorySize / 1_000_000} MB")
        }
        val before = session.pictureCount
        Thread.sleep(3000)
        println("state ${session.state.value}, picture ${session.surface.size}, ${(session.pictureCount - before) / 3} pictures a second")
        val window = java.awt.Window.getWindows().first { it.isShowing } as java.awt.Frame
        println("window \"${window.title}\" ${window.bounds}, content ${(window as javax.swing.JFrame).contentPane.size}")
        println("active ${window.isActive}, live ${session.state.value is LinkState.Live}")
        println(File(folder, "session.log").readLines().takeLast(6).joinToString("\n"))
        model.leave()
        demo?.close()
        folder.deleteRecursively()
        exitProcess(0)
    }
    runApp(model, isDark = true)
}

/** To a pretend Mac in another process. On one PC the two can't both have the ports the Mac names, so this end takes free ones. */
private fun nextDoor(port: Int) = HighPerformanceSession.Connector { _ ->
    val media = object : TransportProvider {
        override val isTunnelled = false
        override val supportsDatagrams = true
        override fun openDatagramChannel(options: DatagramOptions) = UDPDatagramChannel.open(InetAddress.getLoopbackAddress(), options.copy(localPort = null))
    }
    HighPerformanceSession.Connected(TcpByteStream.connect(Endpoint("127.0.0.1", port.toUShort())), media)
}
