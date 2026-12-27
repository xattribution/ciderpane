package app.ciderpane.desktop.share

import app.ciderpane.core.Device
import app.ciderpane.core.DevicePairing
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.desktop.AppModel
import app.ciderpane.desktop.LinkSession
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.link.Address
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef.POINT
import com.sun.jna.platform.win32.WinUser.LASTINPUTINFO
import com.sun.jna.platform.win32.Kernel32
import java.awt.Color
import java.awt.EventQueue
import java.awt.Graphics
import java.awt.Toolkit
import java.awt.Window
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.net.InetAddress
import javax.swing.JPanel
import javax.swing.JWindow
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue

/** This PC on itself: shared by one app and viewed by another, over this PC's own loopback only. */
class PcSharingTest {
    private val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    private val closing = ArrayList<() -> Unit>()

    private class Side(folder: File, shareAt: InetAddress?) {
        val board = Clipboard("test")

        @Volatile
        var copies = 1
        val downloads = File(folder, "Downloads")
        val model = AppModel(folder, WindowsSecrets, clipboard = { ClipboardBridge(board, { copies }, it) }, takesKeyboard = false, findPhone = { emptyList() }, shareAt = shareAt, downloads = downloads)

        fun copy(text: String) {
            board.setContents(StringSelection(text), null)
            copies++
        }

        fun text() = runCatching { board.getData(DataFlavor.stringFlavor) as String }.getOrNull()
    }

    @AfterTest
    fun cleanUp() {
        closing.asReversed().forEach { it() }
        folder.deleteRecursively()
    }

    private fun until(what: String, millis: Long = 4000, isSo: () -> Boolean) {
        val end = System.nanoTime() + millis * 1_000_000
        while (!isSo()) {
            assertTrue(System.nanoTime() < end, "$what didn't happen\n${File(folder, "host/session.log").takeIf { it.exists() }?.readText()}\n${File(folder, "viewer/session.log").takeIf { it.exists() }?.readText()}")
            Thread.sleep(3)
        }
    }

    /** The corner of what the viewer shows that has the bars in it, in the size it came. */
    private fun shown(session: LinkSession): Bitmap {
        val (width, height) = session.surface.size!!
        return Surface.makeRasterN32Premul(500, 400).use { surface ->
            session.surface.draw(surface.canvas, Rect.makeWH(width.toFloat(), height.toFloat()))
            surface.makeImageSnapshot().use(Bitmap::makeFromImage)
        }
    }

    private class Bars : JPanel() {
        @Volatile
        var colors = COLORS
        override fun paintComponent(g: Graphics) = colors.forEachIndexed { at, color ->
            g.color = color
            g.fillRect(at % 3 * width / 3, at / 3 * height / 2, width / 3 + 1, height / 2 + 1)
        }
    }

    private fun window(bars: Bars): Window {
        lateinit var window: JWindow
        EventQueue.invokeAndWait {
            window = JWindow().apply {
                // It must not take the keyboard from whoever is at this PC.
                focusableWindowState = false
                isAlwaysOnTop = true
                contentPane.add(bars)
                setBounds(60, 60, 180, 120)
                isVisible = true
            }
        }
        closing += { EventQueue.invokeAndWait(window::dispose) }
        return window
    }

    private fun pair(host: Side, viewer: Side): Device {
        host.model.sharePc(true)
        closing += { runBlocking { host.model.quit() } }
        until("sharing") { host.model.sharing.host.value != null }
        host.model.pin.set("4821")
        val pairing = viewer.model.pair(listOf(Address("127.0.0.1", host.model.sharing.host.value!!.boundPort)))
        closing += pairing::close
        return runBlocking {
            withTimeout(8000) {
                val asked = pairing.state.first { it is DevicePairing.State.NeedsPin } as DevicePairing.State.NeedsPin
                assertEquals(Kind.Pc, asked.kind)
                pairing.enter("4821")
                viewer.model.book.addPaired((pairing.state.first { it is DevicePairing.State.Paired || it is DevicePairing.State.Failed } as DevicePairing.State.Paired).device)
            }
        }
    }

    private fun difference(a: Int, b: Color) = maxOf(abs((a shr 16 and 0xFF) - b.red), abs((a shr 8 and 0xFF) - b.green), abs((a and 0xFF) - b.blue))

    @Test
    fun `this PC is seen, copied from and sent files`() {
        val host = Side(File(folder, "host"), InetAddress.getLoopbackAddress())
        val viewer = Side(File(folder, "viewer"), null)
        val device = pair(host, viewer)
        assertEquals(Kind.Pc, device.kind)
        assertEquals(1, host.model.sharing.guests.guests.value.size)
        val bars = Bars()
        val window = window(bars)
        val scale = window.graphicsConfiguration.defaultTransform.scaleX

        val start = System.nanoTime()
        viewer.model.open(device)
        closing += { runBlocking { viewer.model.quit() } }
        val session = viewer.model.session as LinkSession
        until("the first picture", 15_000) { session.state.value is LinkState.Live }
        println("live after ${(System.nanoTime() - start) / 1_000_000} ms at ${session.surface.size}")

        // Colors and places, each in the middle of its field.
        val area = PcDisplay.all().first { it.area.x == 0 && it.area.y == 0 }.area
        fun worst(colors: List<Color>): Int = shown(session).use { picture ->
            val factor = session.surface.size!!.first.toDouble() / area.width
            colors.withIndex().maxOf { (at, color) ->
                val x = (60 + 30 + at % 3 * 60) * scale * factor
                val y = (60 + 30 + at / 3 * 60) * scale * factor
                difference(picture.getColor(x.toInt(), y.toInt()), color)
            }
        }
        until("the right colors") { worst(COLORS) <= 12 }
        println("colors are at most ${worst(COLORS)} of 255 off")

        // How long a change takes to get from the screen here to the picture there. Looking blocks the decoder, so not too often.
        val times = (1..8).map { round ->
            val colors = if (round % 2 == 1) COLORS.reversed() else COLORS
            Thread.sleep(150)
            EventQueue.invokeAndWait { bars.colors = colors; bars.paintImmediately(0, 0, bars.width, bars.height); Toolkit.getDefaultToolkit().sync() }
            val changed = System.nanoTime()
            until("the change", 3000) { worst(listOf(colors.first())) <= 40 }
            (System.nanoTime() - changed) / 1_000_000
        }
        println("a change arrives after $times ms")
        assertTrue(times.sorted()[times.size / 2] < 100, "a change arrives after $times ms")

        // The pointer comes apart from the picture.
        until("the pointer") { session.pointer.value?.shape != null || session.pointer.value?.isVisible == false }

        assertEquals(PcDisplay.all().map { it.id }, session.displays.value.map { it.id })
        if (session.displays.value.size > 1) {
            val before = session.stream.value
            val picture = session.pictureCount
            session.nextDisplay()
            until("the other screen") { session.stream.value != before && session.pictureCount > picture + 1 && session.state.value is LinkState.Live }
            val second = PcDisplay.all().first { it.id == session.display.value }.area
            val shape = session.stream.value!!
            assertEquals(second.width.toDouble() / second.height, shape.width.toDouble() / shape.height, 0.01)
            session.nextDisplay()
            until("the first screen again") { session.stream.value?.width == before?.width && worst(listOf(bars.colors.first())) <= 40 }
        }

        host.copy("from the PC")
        until("copying from the PC") { viewer.text() == "from the PC" }
        viewer.copy("to the PC")
        until("copying to the PC") { host.text() == "to the PC" }

        val file = File(folder, "a file.bin").apply { writeBytes(ByteArray(3_000_000) { (it * 7).toByte() }) }
        session.drop(listOf(file))
        until("the file") { File(host.downloads, "a file.bin").let { it.exists() && it.length() == file.length() } }
        assertTrue(File(host.downloads, "a file.bin").readBytes().contentEquals(file.readBytes()))

        // Taken away here, it is over there.
        host.model.sharing.remove(host.model.sharing.guests.guests.value.single().key)
        until("the end") { session.state.value is LinkState.Ended }
    }

    /** Moves the real pointer and clicks, so it runs only while nobody uses this PC, and only in its own window. */
    @Test
    fun `the mouse there is the mouse here`() {
        val last = LASTINPUTINFO().also { User32.INSTANCE.GetLastInputInfo(it) }
        assumeTrue("someone is using this PC", Kernel32.INSTANCE.GetTickCount() - last.dwTime > 60_000)
        val host = Side(File(folder, "host"), InetAddress.getLoopbackAddress())
        val viewer = Side(File(folder, "viewer"), null)
        val device = pair(host, viewer)
        val bars = Bars()
        val clicks = java.util.concurrent.CopyOnWriteArrayList<String>()
        bars.addMouseListener(object : MouseAdapter() {
            override fun mousePressed(event: MouseEvent) { clicks += "press ${event.button} ${event.x},${event.y}" }
            override fun mouseReleased(event: MouseEvent) { clicks += "release ${event.button}" }
        })
        bars.addMouseWheelListener { clicks += "wheel ${it.preciseWheelRotation}" }
        val window = window(bars)
        val scale = window.graphicsConfiguration.defaultTransform.scaleX
        viewer.model.open(device)
        closing += { runBlocking { viewer.model.quit() } }
        val session = viewer.model.session as LinkSession
        until("the first picture", 15_000) { session.state.value is LinkState.Live }
        val area = PcDisplay.all().first { it.area.x == 0 && it.area.y == 0 }.area
        val before = POINT().also { User32.INSTANCE.GetCursorPos(it) }
        try {
            fun at(x: Int, y: Int) = ((60 + x) * scale / area.width).toFloat() to ((60 + y) * scale / area.height).toFloat()
            val (x, y) = at(90, 60)
            session.movePointer(x, y, 0)
            val now = POINT()
            inRealPixels { until("the move") { User32.INSTANCE.GetCursorPos(now) && abs(now.x - (150 * scale).toInt()) <= 2 && abs(now.y - (120 * scale).toInt()) <= 2 } }
            session.movePointer(x, y, app.ciderpane.link.Message.Pointer.LEFT)
            session.movePointer(x, y, 0)
            session.movePointer(x, y, app.ciderpane.link.Message.Pointer.RIGHT)
            session.movePointer(x, y, 0)
            until("the clicks") { clicks.size >= 4 }
            assertEquals(listOf("press 1", "release 1", "press 3", "release 3"), clicks.map { it.substringBefore(' ') + " " + it.split(' ')[1] })
            session.scroll(x, y, 0f, 1f)
            until("the wheel") { clicks.size >= 5 }
            assertEquals("wheel 1.0", clicks.last())
            session.movePointerBy(10f, -6f, 0)
            inRealPixels { until("the relative move") { User32.INSTANCE.GetCursorPos(now) && now.x != (150 * scale).toInt() } }
            assertNotNull(session.pointer.value)
        } finally {
            User32.INSTANCE.SetCursorPos(before.x.toLong(), before.y.toLong())
        }
    }

    private companion object {
        val COLORS = listOf(Color(220, 30, 30), Color(30, 200, 40), Color(30, 40, 220), Color.WHITE, Color(20, 20, 20), Color(230, 200, 30))
    }
}
