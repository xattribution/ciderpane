package app.ciderpane.desktop

import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.link.Address
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import dev.sebastiano.geppetto.session.testing.ScriptedMac.Received
import dev.sebastiano.geppetto.session.transport.Endpoint
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The whole app without its window, against a pretend Mac: real network, real video, the real decoder. */
class LiveLinkTest {
    private val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    private val notes = CopyOnWriteArrayList<String>()
    /** Not this PC's own, which tests have no business reading. */
    private val clipboard = Clipboard("test")

    @Volatile
    private var clipboardChanges = 0

    private var progress: () -> String = { "" }
    private val closing = ArrayList<() -> Unit>()

    private fun connect(demo: DemoMac, password: String = DemoMac.PASSWORD, addresses: List<Address> = listOf(Address("studio", 5900)), connector: Connector = demo.connector): MacSession {
        closing += demo::close
        val mac = Device(name = "Studio", addresses = addresses, username = DemoMac.USER)
        val session = MacSession(mac, password, DisplayRequest(1000, 700, 1), Settings(folder.resolve("s")), LastPictures(folder, WindowsSecrets), connector, ClipboardBridge(clipboard, { clipboardChanges }), takesKeyboard = false, { notes += it }) { notes += "proved" }
        progress = { "state ${session.state.value}, picture ${session.surface.size}, $demo" }
        closing.add(0) { session.close() }
        return session
    }

    @AfterTest
    fun cleanUp() {
        closing.forEach { it() }
        folder.deleteRecursively()
    }

    private fun until(what: String, seconds: Int = 15, isTrue: () -> Boolean) {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (!isTrue()) {
            if (System.nanoTime() > end) throw AssertionError("waited in vain for $what; ${progress()}; last notes:\n${notes.takeLast(15).joinToString("\n")}")
            Thread.sleep(20)
        }
    }

    @Test
    fun `it signs in, shows the picture, and follows the window`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size == 1000 to 700 }
        until("many pictures") { session.pictureCount > 30 }
        assertTrue("proved" in notes, "the Mac proved who it is")
        until("acknowledgements") { demo.acknowledged.size > 10 }
        session.resize(DisplayRequest(1200, 640, 2))
        until("the new size") { session.surface.size == 2400 to 1280 }
        assertEquals(LinkState.Live(2400, 1280), session.state.value)
        assertTrue(notes.none { "decoder failed" in it }, notes.joinToString("\n"))
    }

    @Test
    fun `keys and clicks reach the Mac`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size != null && session.live.value != null }
        session.live.value!!.key('a'.code, true)
        session.live.value!!.key('a'.code, false)
        session.button(PointerButton.Primary, true, 500, 300)
        session.button(PointerButton.Primary, false, 500, 300)
        until("the key") { demo.received.any { it is Received.Key && it.keysym == 'a'.code.toUInt() && !it.isDown } }
        until("the click") { demo.received.any { "ointer" in it.toString() && "500" in it.toString() } }
    }

    @Test
    fun `what is copied on one side can be pasted on the other`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.live.value != null }
        clipboard.setContents(StringSelection("from Windows\r\nline 2 €"), null)
        clipboardChanges++
        until("the text on the Mac") { demo.received.any { it is Received.Pasteboard && it.items.single().text == "from Windows\nline 2 €" } }
        demo.copy("from the Mac 🎉")
        until("the text on Windows") { clipboard.getData(DataFlavor.stringFlavor) == "from the Mac 🎉" }
        clipboardChanges++
        Thread.sleep(700)
        assertEquals(1, demo.received.count { it is Received.Pasteboard }, "it must not echo back")
    }

    @Test
    fun `it comes back by itself after the network drops`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.pictureCount > 5 }
        demo.drop(3000)
        until("the first try") { notes.any { "trying again" in it } }
        val before = session.pictureCount
        until("new pictures", 25) { session.state.value is LinkState.Live && session.pictureCount > before + 10 }
        val acknowledged = demo.acknowledged.size
        until("acknowledgements again") { demo.acknowledged.size > acknowledged + 10 }
    }

    @Test
    fun `a wrong password ends it and asks again`() {
        val session = connect(DemoMac(), password = "wrong")
        until("the end") { session.state.value is LinkState.Ended }
        assertTrue(assertIs<LinkState.Ended>(session.state.value).needsPassword)
    }

    @Test
    fun `another computer at the home address is passed over for the Mac at the next one`() {
        val stranger = java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress())
        closing += stranger::close
        kotlin.concurrent.thread(isDaemon = true) { runCatching { while (true) stranger.accept().use { it.getOutputStream().write("SSH-2.0-nas\r\n".encodeToByteArray()) } } }
        val demo = DemoMac()
        val session = connect(demo, addresses = listOf(Address("100.64.0.7", 5900), Address("192.168.1.9", 5900))) { endpoint ->
            if (endpoint.host == "100.64.0.7") demo.connector.connect(endpoint) else Connector.direct.connect(Endpoint("127.0.0.1", stranger.localPort.toUShort()))
        }
        until("the picture") { session.pictureCount > 5 }
        assertTrue(notes.any { "found at its Local address" in it } && notes.any { "found at its Tailscale address" in it }, notes.joinToString("\n"))
    }

    @Test
    fun `someone else at the Mac is asked about, not thrown out`() {
        val session = connect(DemoMac(consoleUser = "Ada"))
        until("the question") { session.state.value == LinkState.SomeoneElseSignedIn("Ada") }
        session.useOwnSession()
        until("the picture") { session.state.value is LinkState.Live }
    }
}
