package app.ciderpane.desktop

import kotlinx.coroutines.flow.first
import app.ciderpane.link.Screen
import app.ciderpane.link.PinBook
import app.ciderpane.link.PairingCode
import app.ciderpane.link.Outlet
import app.ciderpane.link.Message
import app.ciderpane.link.Identity
import app.ciderpane.link.Host
import app.ciderpane.link.GuestBook
import app.ciderpane.core.DevicePairing
import app.ciderpane.core.CodePicture
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.unit.Density
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.Kind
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

    private fun List<FoundDevice>.of(kind: Kind) = if (kind == Kind.Mac) this else emptyList()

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
            Stage(1280, 860) { CiderpaneTheme(dark) { DevicesScreen(model(), { found.of(it) }) { _, _ -> } } }.apply { run() }.shoot("add-${if (dark) "dark" else "light"}")
        }
        Stage(480, 640) { CiderpaneTheme(false) { DevicesScreen(model(), { found.of(it) }) { _, _ -> } } }.apply { run() }.shoot("add-small")
        Stage(1280, 860) { CiderpaneTheme(true) { DevicesScreen(model(), { found.take(1).of(it) }) { _, _ -> } } }.apply { run() }.shoot("add-one")
    }

    @Test
    fun `files on their way, and where to let go of them`() {
        val items = listOf(
            Transfers.Item(1, "Copying “Quarterly report with a rather long name, final.pdf” to Fold", bytes = 128_000_000, total = 340_000_000),
            Transfers.Item(2, "“photo.jpg” is in Downloads", isMoving = false, shows = File("photo.jpg")),
            Transfers.Item(3, "The phone isn't connected.", isMoving = false),
        )
        for (dark in listOf(false, true)) Stage(760, 420) {
            CiderpaneTheme(dark) {
                androidx.compose.foundation.layout.Row {
                    app.ciderpane.desktop.ui.TransferPanel(items, {})
                    androidx.compose.foundation.layout.Column {
                        app.ciderpane.desktop.ui.DropStrip("Copy to this PC", false)
                        app.ciderpane.desktop.ui.DropStrip("Copy to this PC", true)
                    }
                }
            }
        }.apply { run(200) }.shoot("files-${if (dark) "dark" else "light"}")
        assertEquals(listOf("128 of 340 MB", "3.4 GB", "0 of 2 KB"), listOf(app.ciderpane.desktop.ui.amount(128_000_000, 340_000_000), app.ciderpane.desktop.ui.amount(3_400_000_000, null), app.ciderpane.desktop.ui.amount(0, 2_000)))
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
        // The first pictures can come before the Mac has the size that was asked for.
        stage.run(5000) { session.surface.size?.first == 2560 }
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
        Stage(1280, 860) { CiderpaneTheme(false) { DevicesScreen(model, { found.of(it) }) { _, _ -> } } }.apply { run(200) }.shoot("list-two")
        model.book.devices.value.drop(1).forEach { model.book.remove(it.id) }
        Stage(1280, 860) { CiderpaneTheme(true) { DevicesScreen(model, { found.of(it) }) { _, _ -> } } }.apply { run(200) }.shoot("list-one")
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

    /** A phone that shares its screen, with a black picture. */
    private inner class PretendPhone(name: String) {
        val pin = PinBook(File(folder, "phone-pin"), { it }, { it })
        val guests = GuestBook(File(folder, "guests"))
        private val stage = object : app.ciderpane.link.Stage {
            override fun hello() = Message.Hello(name = name, kind = "phone")
            override fun displays() = emptyList<Message.Display>()
            override fun open(request: Message.Open, outlet: Outlet): Screen = throw java.io.IOException("only for pairing")
        }
        private val identity = Identity.create()
        val host = Host(identity, 0, guests, stage, pin) { }.also { it.start(); closing += it::close }
        val found = FoundDevice(name, "127.0.0.1:${host.boundPort}").copy(id = identity.id)
    }

    @Test
    fun `a phone is added by scanning the code, or by a PIN from either side`() {
        val phone = PretendPhone("Fold")
        val model = model()
        val opened = java.util.concurrent.CopyOnWriteArrayList<Device>()
        fun page(isDark: Boolean, adds: Kind = Kind.Phone) = Stage(1000, 900) {
            CiderpaneTheme(isDark) { DevicesScreen(model, { if (it == Kind.Phone) listOf(phone.found) else emptyList() }, adds, { opened += it }) { _, _ -> } }
        }
        fun waiting() = phone.host.waiting.value.singleOrNull()
        fun forget() {
            phone.guests.guests.value.forEach { phone.host.remove(it.key) }
            model.book.devices.value.forEach { model.book.remove(it.id) }
            opened.clear()
        }

        page(true).apply { run(3000) { waiting() != null }; run(100) }.shoot("phone-add-dark")
        val light = page(false).apply { run(3000) { waiting() != null }; run(300) }
        light.shoot("phone-add-light")
        // What the phone's camera would see.
        val image = light.scene.render(System.nanoTime()).use(Bitmap::makeFromImage)
        val gray = ByteArray(1000 * 900) { at -> image.getColor(at % 1000, at / 1000).let { (it shr 8 and 0xFF).toByte() } }
        val code = PairingCode.read(CodePicture.read(gray, 1000, 900)!!)!!
        closing.removeLast().invoke()
        closing.removeLast().invoke()

        // One page only, as in the app: two would show two codes.
        val shown = page(false).apply { run(3000) { waiting() != null } }
        val now = shown.scene.render(System.nanoTime()).use(Bitmap::makeFromImage)
        val scanned = PairingCode.read(CodePicture.read(ByteArray(1000 * 900) { at -> now.getColor(at % 1000, at / 1000).let { (it shr 8 and 0xFF).toByte() } }, 1000, 900)!!)!!
        assertTrue(scanned != code)
        phone.host.pair(waiting()!!.key, Message.Pair.Method.Code, scanned)
        shown.run(2000) { opened.isNotEmpty() }
        assertEquals("Fold", opened.single().name)
        assertEquals(1, phone.guests.guests.value.size)
        forget()
        closing.removeLast().invoke()

        // This PC's PIN, typed on the phone, while the list or another page is open here.
        model.pin.set("9076")
        val list = page(false, Kind.Mac).apply { run(3000) { waiting() != null } }
        assertEquals(true, waiting()!!.hasPin)
        phone.host.pair(waiting()!!.key, Message.Pair.Method.Pin, "9076")
        list.run(2000) { model.book.devices.value.isNotEmpty() }
        assertEquals("Fold", model.book.devices.value.single().name)
        forget()
        closing.removeLast().invoke()

        // The phone's PIN, typed here.
        phone.pin.set("4821")
        val pairing = model.pair(listOf(Address("127.0.0.1", phone.host.boundPort)))
        fun await(isDone: (DevicePairing.State) -> Boolean) = kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeout(5000) { pairing.state.first(isDone) } }
        await { it is DevicePairing.State.NeedsPin }
        pairing.enter("0000")
        val wrong = await { (it as? DevicePairing.State.NeedsPin)?.problem != null }
        assertEquals("That isn't the PIN of this phone. 4 more tries.", (wrong as DevicePairing.State.NeedsPin).problem)
        pairing.enter("4821")
        assertEquals("Fold", (await { it is DevicePairing.State.Paired } as DevicePairing.State.Paired).device.name)
        assertEquals(1, phone.guests.guests.value.size)

        // How typing it looks.
        val typing = page(false).apply { run(1500) }
        fun click(x: Int, y: Int) {
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                typing.scene.sendPointerEvent(type, Offset(x.toFloat(), y.toFloat()), button = PointerButton.Primary, buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press))
            }
        }
        click(500, 545)
        typing.run(1500)
        typing.shoot("phone-pin")
    }

    @Test
    fun `a phone, PC or TV shows as many pictures as it can, or as many as is picked`() {
        val model = model()
        val tv = model.book.addPaired(Device(kind = Kind.Tv, name = "Living Room TV", addresses = listOf(Address("192.168.1.20", 47665)), key = "tv"))
        val page = Stage(1000, 760) { CiderpaneTheme(false) { DevicesScreen(model, { emptyList() }) { _, _ -> } } }.apply { run() }
        fun named(name: String) = page.scene.semanticsOwners.flatMap { it.getAllSemanticsNodes(mergingEnabled = true) }.first { node ->
            node.config.any { (key, value) -> key.name in listOf("Text", "ContentDescription") && name in value.toString() }
        }
        fun click(name: String) {
            val at = named(name).boundsInRoot.center
            for (type in listOf(PointerEventType.Move, PointerEventType.Press, PointerEventType.Release)) {
                page.scene.sendPointerEvent(type, at, button = PointerButton.Primary.takeIf { type != PointerEventType.Move }, buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press))
            }
            page.run(300)
        }
        click("Options for")
        click("Edit")
        page.shoot("device-edit")
        click("60")
        page.shoot("device-edit-60")
        click("Save")
        assertEquals(60, model.book.devices.value.single().mostFps)
        assertEquals(tv.addresses, model.book.devices.value.single().addresses)
    }

    @Test
    fun `sharing this PC`() {
        val model = AppModel(folder, WindowsSecrets, clipboard = { ClipboardBridge(Clipboard("test"), { 0 }, it) }, takesKeyboard = false, shareAt = java.net.InetAddress.getLoopbackAddress())
        closing += { kotlinx.coroutines.runBlocking { model.quit() } }
        model.book.save(Device(name = "Mac mini", addresses = listOf(Address("a", 5900)), username = "x"), null)
        for ((kind, name) in listOf(Kind.Phone to "Fold", Kind.Pc to "WORKSHOP", Kind.Tv to "Living room")) {
            model.book.addPaired(Device(kind = kind, name = name, addresses = listOf(Address("b", 47665)), key = name.padEnd(64, '0')))
        }
        fun page(isDark: Boolean) = Stage(1000, 900) { CiderpaneTheme(isDark) { DevicesScreen(model, { emptyList() }) { _, _ -> } } }
        fun Stage.click(x: Int, y: Int) {
            for (type in listOf(PointerEventType.Press, PointerEventType.Release)) {
                scene.sendPointerEvent(type, Offset(x.toFloat(), y.toFloat()), button = PointerButton.Primary, buttons = PointerButtons(isPrimaryPressed = type == PointerEventType.Press))
            }
            run(400)
        }
        val list = page(true).apply { run(300) }
        list.shoot("devices")
        list.click(1000 - 8 - 32 - 4 - 16, 24)
        list.shoot("share-off")
        list.click(660, 425)
        assertTrue(model.settings.sharesPc)
        list.run(3000) { model.sharing.host.value != null }
        list.run(300)
        model.sharing.guests.add(app.ciderpane.link.Guest("1".repeat(64), "Fold"))
        model.sharing.guests.add(app.ciderpane.link.Guest("2".repeat(64), "Living room TV"))
        list.run(300)
        list.shoot("share-dark")
        // Whoever scans it can see this PC.
        fun code(): String? {
            val image = list.scene.render(System.nanoTime()).use(Bitmap::makeFromImage)
            return CodePicture.read(ByteArray(1000 * 900) { at -> image.getColor(at % 1000, at / 1000).let { (it shr 8 and 0xFF).toByte() } }, 1000, 900)
        }
        var seen = code()
        list.run(3000) { seen = seen ?: code(); seen != null }
        val code = PairingCode.read(seen!!)!!
        val scanned = kotlinx.coroutines.runBlocking {
            app.ciderpane.core.pairByCode(code, listOf(app.ciderpane.core.DevicePlace(listOf(Address("127.0.0.1", model.sharing.host.value!!.boundPort)), null)), Identity.create(), Message.Hello(name = "Pixel", kind = "phone"))
        }
        assertEquals(Kind.Pc, scanned?.kind)
        assertEquals("Pixel", model.sharing.guests.guests.value.last().name)
        closing.removeLast().invoke()
    }
}
