package app.ciderpane.desktop

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.desktop.ui.DevicesScreen
import app.ciderpane.desktop.ui.CiderpaneTheme
import app.ciderpane.desktop.ui.SessionScreen
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.FoundDevice
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.link.Address
import java.awt.datatransfer.Clipboard
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat

/** Draws each screen without a window, into build/screens, to be looked at. */
class ScreensTest {
    private val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    private val output = File(System.getProperty("screens")).apply { mkdirs() }
    private val closing = ArrayList<() -> Unit>()
    private val found = listOf(FoundDevice("Mac mini", listOf("Mac-mini.local", "100.64.0.12")), FoundDevice("Studio", "Studio.local"))

    @AfterTest
    fun cleanUp() {
        closing.asReversed().forEach { it() }
        folder.deleteRecursively()
    }

    private fun model(demo: DemoMac? = null): AppModel {
        demo?.let { closing += it::close }
        val clipboard = { log: (String) -> Unit -> ClipboardBridge(Clipboard("test"), { 0 }, log) }
        val model = if (demo == null) AppModel(folder, WindowsSecrets, clipboard = clipboard, takesKeyboard = false) else AppModel(folder, WindowsSecrets, demo.connector, clipboard, false)
        closing += model::leave
        return model
    }

    private inner class Stage(width: Int, height: Int, density: Float = 1f, content: @androidx.compose.runtime.Composable () -> Unit) {
        val scene = ImageComposeScene(width, height, Density(density), content = content)

        init {
            closing += scene::close
        }

        fun run(millis: Long = 600, isDone: () -> Boolean = { false }) {
            val end = System.nanoTime() + millis * 1_000_000
            while (System.nanoTime() < end && !isDone()) {
                Snapshot.sendApplyNotifications()
                scene.render(System.nanoTime()).close()
                Thread.sleep(10)
            }
        }

        /** From where to where [color] is found on the line [y]. */
        fun span(y: Int, color: Int): IntRange? {
            Snapshot.sendApplyNotifications()
            val line = scene.render(System.nanoTime()).use { image -> Bitmap.makeFromImage(image).use { b -> (0 until b.width).filter { b.getColor(it, y) == color } } }
            return if (line.size < 40) null else line.first()..line.last()
        }

        fun shoot(name: String) {
            Snapshot.sendApplyNotifications()
            scene.render(System.nanoTime()).use { image -> File(output, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        }
    }

    @Test
    fun `the first start asks for a Mac`() {
        for (dark in listOf(false, true)) {
            Stage(1280, 860) { CiderpaneTheme(dark) { DevicesScreen(model(), { found }) { _, _ -> } } }.apply { run() }.shoot("add-${if (dark) "dark" else "light"}")
        }
        Stage(480, 640) { CiderpaneTheme(false) { DevicesScreen(model(), { found }) { _, _ -> } } }.apply { run() }.shoot("add-small")
        Stage(1280, 860) { CiderpaneTheme(true) { DevicesScreen(model(), { found.take(1) }) { _, _ -> } } }.apply { run() }.shoot("add-one")
    }

    @Test
    fun `a session, and the list after it`() {
        val demo = DemoMac()
        val model = model(demo)
        val mac = Device(name = "Mac mini", addresses = listOf(Address("100.64.0.12", 5900)), username = DemoMac.USER)
        model.book.save(mac, DemoMac.PASSWORD)
        model.open(mac, DemoMac.PASSWORD, DisplayRequest(1280, 820, 1))
        val stage = Stage(1280, 860) { CiderpaneTheme(true) { SessionScreen(model.session!!, model.settings, false, {}, {}, {}, {}) } }
        stage.run(500)
        stage.shoot("connecting")
        val session = model.session!!
        stage.run(10_000) { session.state.value is LinkState.Live && session.pictureCount > 5 }
        assertTrue(session.state.value is LinkState.Live, "live, not ${session.state.value}")
        stage.scene.sendPointerEvent(PointerEventType.Move, Offset(640f, 400f))
        stage.scene.sendPointerEvent(PointerEventType.Press, Offset(640f, 400f), button = PointerButton.Primary)
        stage.scene.sendPointerEvent(PointerEventType.Release, Offset(640f, 400f), button = PointerButton.Primary)
        // The bar is 40 high, and the picture below it is twice as sharp as the screen.
        fun isClicked() = demo.received.toList().any { "x=1280, y=720" in it.toString() }
        stage.run(5000, ::isClicked)
        stage.run(300)
        stage.shoot("live")
        assertTrue(isClicked(), demo.received.takeLast(5).toString())

        fullScreen(session, model)

        Thread { demo.drop(4000) }.start()
        stage.run(8_000) { session.state.value is LinkState.Reconnecting }
        stage.run(600)
        stage.shoot("reconnecting")

        model.leave()
        model.book.save(Device(name = "Studio with a rather long name in the office", addresses = listOf(Address("b", 5900)), username = "x"), null)
        Stage(1280, 860) { CiderpaneTheme(false) { DevicesScreen(model, { found }) { _, _ -> } } }.apply { run(200) }.shoot("list-two")
        model.book.devices.value.drop(1).forEach { model.book.remove(it.id) }
        Stage(1280, 860) { CiderpaneTheme(true) { DevicesScreen(model, { found }) { _, _ -> } } }.apply { run(200) }.shoot("list-one")
    }

    /** The bar in full screen: shown at first, then hidden, called back where it was, pinned, and moved. */
    private fun fullScreen(session: Session, model: AppModel) {
        val full = Stage(1280, 820) { CiderpaneTheme(true) { SessionScreen(session, model.settings, true, {}, {}, {}, {}) } }
        fun bar() = full.span(20, 0xFF272221.toInt())
        fun move(x: Int, y: Int) = full.scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), y.toFloat()))
        fun press(type: PointerEventType) = { x: Int, y: Int -> full.scene.sendPointerEvent(type, Offset(x.toFloat(), y.toFloat()), button = PointerButton.Primary, buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press)) }
        fun click(x: Int, y: Int) { press(PointerEventType.Press)(x, y); press(PointerEventType.Release)(x, y) }

        move(640, 400)
        full.run(600)
        val first = assertNotNull(bar(), "shown at first")
        assertTrue(kotlin.math.abs(first.first + first.last - 1280) < 4, "in the middle, not $first")
        full.shoot("full-screen-bar")
        full.run(3200)
        assertNull(bar(), "hidden after a while")

        move(20, 0)
        full.run(600)
        assertNull(bar(), "not called from elsewhere on the edge")
        move(640, 0)
        full.run(100)
        move(640, 60)
        full.run(500)
        assertNull(bar(), "not called by a pointer passing by")
        move(640, 0)
        full.run(1500)
        assertEquals(first, bar(), "called back, and stays under a pointer that rests")
        move(640, 400)
        full.run(1200)
        assertNull(bar(), "hidden when the pointer has left")

        move(640, 0)
        full.run(600)
        move(first.first + 22, 20)
        click(first.first + 22, 20)
        move(640, 400)
        full.run(1500)
        assertTrue(model.settings.isBarPinned)
        assertNotNull(bar(), "stays when pinned")
        full.shoot("full-screen-pinned")

        val name = first.first + 60
        move(name, 20)
        press(PointerEventType.Press)(name, 20)
        for (x in name downTo name - 300 step 10) full.scene.sendPointerEvent(PointerEventType.Move, Offset(x.toFloat(), 20f), buttons = PointerButtons(isPrimaryPressed = true))
        press(PointerEventType.Release)(name - 300, 20)
        full.run(200)
        val moved = assertNotNull(bar())
        assertTrue(first.first - moved.first in 280..300, "moved from $first to $moved")
        assertEquals(first.last - first.first, moved.last - moved.first)

        click(moved.first + 22, 20)
        move(640, 400)
        full.run(1200)
        assertNull(bar(), "hides again when unpinned")
        move(moved.last - 20, 0)
        full.run(600)
        assertEquals(moved, bar(), "comes back where it was left")
        assertEquals(model.settings.barPlace, Settings(File(folder, "settings.properties")).barPlace, "remembered")
    }

    @Test
    fun `a wrong password`() {
        val model = model(DemoMac())
        model.open(Device(name = "Mac mini", addresses = listOf(Address("x", 5900)), username = DemoMac.USER), "wrong", DisplayRequest(1280, 820, 1))
        val stage = Stage(1280, 860) { CiderpaneTheme(false) { SessionScreen(model.session!!, model.settings, false, {}, {}, {}, {}) } }
        stage.run(8_000) { model.session!!.state.value is LinkState.Ended }
        stage.run(300)
        stage.shoot("wrong-password")
    }
}
