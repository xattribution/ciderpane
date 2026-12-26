package app.ciderpane.desktop

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Mac
import app.ciderpane.desktop.ui.MacsScreen
import app.ciderpane.desktop.ui.CiderpaneTheme
import app.ciderpane.desktop.ui.SessionScreen
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.FoundMac
import app.ciderpane.desktop.windows.WindowsSecrets
import java.awt.datatransfer.Clipboard
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat

/** Draws each screen without a window, into build/screens, to be looked at. */
class ScreensTest {
    private val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
    private val output = File(System.getProperty("screens")).apply { mkdirs() }
    private val closing = ArrayList<() -> Unit>()
    private val found = listOf(FoundMac("Mac mini", "100.64.0.12"), FoundMac("Studio", "Studio.local"))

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

        fun shoot(name: String) {
            Snapshot.sendApplyNotifications()
            scene.render(System.nanoTime()).use { image -> File(output, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes) }
        }
    }

    @Test
    fun `the first start asks for a Mac`() {
        for (dark in listOf(false, true)) {
            Stage(1280, 860) { CiderpaneTheme(dark) { MacsScreen(model(), { found }) { _, _ -> } } }.apply { run() }.shoot("add-${if (dark) "dark" else "light"}")
        }
        Stage(480, 640) { CiderpaneTheme(false) { MacsScreen(model(), { found }) { _, _ -> } } }.apply { run() }.shoot("add-small")
    }

    @Test
    fun `a session, and the list after it`() {
        val demo = DemoMac()
        val model = model(demo)
        val mac = Mac(name = "Mac mini", host = "100.64.0.12", username = DemoMac.USER)
        model.book.save(mac, DemoMac.PASSWORD)
        model.open(mac, DemoMac.PASSWORD, DisplayRequest(1280, 820, 1))
        var isFullScreen = false
        val stage = Stage(1280, 860) { CiderpaneTheme(true) { SessionScreen(model.session!!, model.settings, isFullScreen, {}, {}, {}) } }
        stage.run(500)
        stage.shoot("connecting")
        val session = model.session!!
        stage.run(10_000) { session.state.value is LinkState.Live && session.pictureCount > 5 }
        assertTrue(session.state.value is LinkState.Live, "live, not ${session.state.value}")
        stage.scene.sendPointerEvent(PointerEventType.Move, Offset(640f, 400f))
        stage.scene.sendPointerEvent(PointerEventType.Press, Offset(640f, 400f), button = androidx.compose.ui.input.pointer.PointerButton.Primary)
        stage.scene.sendPointerEvent(PointerEventType.Release, Offset(640f, 400f), button = androidx.compose.ui.input.pointer.PointerButton.Primary)
        stage.run(800)
        stage.shoot("live")
        // The bar is 40 high, and the picture below it is twice as sharp as the screen.
        assertTrue(demo.received.any { "x=1280, y=720" in it.toString() }, demo.received.takeLast(5).toString())

        isFullScreen = true
        val full = Stage(1280, 820) { CiderpaneTheme(true) { SessionScreen(session, model.settings, true, {}, {}, {}) } }
        full.run(300)
        full.scene.sendPointerEvent(PointerEventType.Move, Offset(640f, 30f))
        full.scene.sendPointerEvent(PointerEventType.Move, Offset(640f, 1f))
        full.run(900)
        full.shoot("full-screen-bar")

        Thread { demo.drop(4000) }.start()
        stage.run(8_000) { session.state.value is LinkState.Reconnecting }
        stage.run(600)
        stage.shoot("reconnecting")

        model.leave()
        model.book.save(Mac(name = "Studio with a rather long name in the office", host = "b", username = "x"), null)
        Stage(1280, 860) { CiderpaneTheme(false) { MacsScreen(model, { found }) { _, _ -> } } }.apply { run(200) }.shoot("list-two")
        model.book.macs.value.drop(1).forEach { model.book.remove(it.id) }
        Stage(1280, 860) { CiderpaneTheme(true) { MacsScreen(model, { found }) { _, _ -> } } }.apply { run(200) }.shoot("list-one")
    }

    @Test
    fun `a wrong password`() {
        val model = model(DemoMac())
        model.open(Mac(name = "Mac mini", host = "x", username = DemoMac.USER), "wrong", DisplayRequest(1280, 820, 1))
        val stage = Stage(1280, 860) { CiderpaneTheme(false) { SessionScreen(model.session!!, model.settings, false, {}, {}, {}) } }
        stage.run(8_000) { model.session!!.state.value is LinkState.Ended }
        stage.run(300)
        stage.shoot("wrong-password")
    }
}
