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
        val session = MacSession(mac, password, DisplayRequest(1000, 700, 1), Settings(folder.resolve("s"), folder.resolve("Downloads")), LastPictures(folder, WindowsSecrets), connector, ClipboardBridge(clipboard, { clipboardChanges }), takesKeyboard = false, { notes += it }) { notes += "proved" }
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

    private fun file(name: String, size: Int) = folder.resolve("from/$name").apply { parentFile.mkdirs() }.also { it.writeBytes(ByteArray(size) { at -> (at * 7).toByte() }) }

    private fun copyInExplorer(vararg files: java.io.File) {
        clipboard.setContents(object : java.awt.datatransfer.Transferable {
            override fun getTransferDataFlavors() = arrayOf(DataFlavor.javaFileListFlavor)
            override fun isDataFlavorSupported(flavor: DataFlavor) = flavor == DataFlavor.javaFileListFlavor
            override fun getTransferData(flavor: DataFlavor) = files.toList()
        }, null)
        clipboardChanges++
    }

    @Test
    fun `files dropped on the picture go to the folder below`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size != null && session.live.value != null }
        val photo = file("photo é.jpg", 200_000)
        val inside = file("project/src/main.c", 10)
        session.dragOver(listOf(photo.name, "project"), 0.5f, 0.5f)
        session.dragOver(listOf(photo.name, "project"), 0.6f, 0.5f)
        session.drop(listOf(photo, folder.resolve("from/project")))
        until("the files") { demo.disk.size == 2 }
        assertTrue(photo.readBytes().contentEquals(demo.disk["/Users/tester/Desktop/photo é.jpg"]))
        assertTrue(inside.readBytes().contentEquals(demo.disk["/Users/tester/Desktop/project/src/main.c"]))
        assertEquals(listOf(photo.name, "project"), demo.received.filterIsInstance<Received.Drag>().first().names)
        until("the word of it") { session.transfers.items.value.singleOrNull()?.text == "2 files are in Desktop on Studio" }

        // Taken away again, nothing is dropped. The Mac says so by saying nothing.
        session.dragOver(listOf("a"), 0.5f, 0.5f)
        session.dragAway()
        until("its end") { demo.received.filterIsInstance<Received.Drag>().last().names.isEmpty() }
        until("the button up") { demo.received.filterIsInstance<Received.Pointer>().last().mask == 0 }
    }

    @Test
    fun `files copied in Explorer are pasted into the Mac, and text still is as before`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size != null && session.live.value != null }
        fun paste() {
            session.key(0xffeb, true)
            session.key('v'.code, true)
            session.key('v'.code, false)
            session.key(0xffeb, false)
        }
        copyInExplorer(file("a.txt", 5))
        session.movePointer(300, 300)
        paste()
        until("the file") { demo.disk.keys.singleOrNull() == "/Users/tester/Desktop/a.txt" }
        assertTrue(demo.received.none { it is Received.Key && it.keysym == 'v'.code.toUInt() }, "the Mac has nothing to paste")
        assertEquals(300 to 300, demo.received.filterIsInstance<Received.Pointer>().last().let { it.x to it.y })
        demo.copy("newer")
        until("the text on Windows") { clipboard.getData(DataFlavor.stringFlavor) == "newer" }
        clipboardChanges++
        paste()
        until("the V") { demo.received.any { it is Received.Key && it.keysym == 'v'.code.toUInt() } }
        assertEquals(1, demo.disk.size)
    }

    @Test
    fun `a folder that can't be written to is said to the user`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size != null && session.live.value != null }
        demo.lock("/Users/tester/Desktop")
        session.dragOver(listOf("a.txt"), 0.5f, 0.5f)
        session.drop(listOf(file("a.txt", 5)))
        until("why") { session.transfers.items.value.singleOrNull()?.let { !it.isMoving && "couldn't save" in it.text } == true }
    }

    @Test
    fun `what is dragged on the Mac can be let go on this PC`() {
        val demo = DemoMac()
        val session = connect(demo)
        until("the picture") { session.surface.size != null && session.live.value != null }
        demo.disk["/Users/tester/Desktop/notes: 1.txt"] = "hello".encodeToByteArray()
        demo.disk["/Users/tester/Desktop/trip/day 1/a.jpg"] = ByteArray(100_000) { 3 }
        session.button(PointerButton.Primary, true, 100, 100)
        until("the drag") { demo.drag("/Users/tester/Desktop/notes: 1.txt", "/Users/tester/Desktop/trip") }
        until("word of it") { session.live.value!!.fileDrags.remote.value?.paths?.size == 2 }
        session.takeDrag(110, 100)
        val downloads = folder.resolve("Downloads")
        until("the files") { session.transfers.items.value.singleOrNull()?.text == "2 files are in Downloads" }
        assertEquals("hello", downloads.resolve("notes_ 1.txt").readText())
        assertEquals(100_000L, downloads.resolve("trip/day 1/a.jpg").length())
        assertEquals(setOf("notes_ 1.txt", "trip"), downloads.list()!!.toSet())
        assertEquals(2, (clipboard.getData(DataFlavor.javaFileListFlavor) as List<*>).size)
        assertTrue(session.live.value!!.fileDrags.remote.value == null)
        until("the button up") { demo.received.filterIsInstance<Received.Pointer>().last().mask == 0 }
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
