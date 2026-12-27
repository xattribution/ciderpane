package app.ciderpane.desktop

import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.Address
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import java.awt.datatransfer.Clipboard
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * The whole way, against a phone or foldable emulator with a debug build on it. Runs only with CIDERPANE_ADB set to the path
 * of adb and CIDERPANE_PHONE to the phone's serial number.
 */
class RealPhoneTest {
    private val adb = System.getenv("CIDERPANE_ADB")
    private val serial = System.getenv("CIDERPANE_PHONE")
    private val folder = createTempDirectory().toFile()
    private val output = File(System.getenv("CIDERPANE_SHOTS") ?: "build/shots").apply { mkdirs() }
    private val identity by lazy { Identity.create() }
    private val board = Clipboard("test")
    private var copies = 0
    private lateinit var session: PhoneSession
    private val log = java.util.Collections.synchronizedList(ArrayList<String>())

    private fun run(vararg command: String): String {
        val process = ProcessBuilder(adb, "-s", serial, *command).redirectErrorStream(true).start()
        process.outputStream.close()
        val text = process.inputStream.bufferedReader().readText()
        assertTrue(process.waitFor(20, TimeUnit.SECONDS), "adb is stuck at ${command.toList()}")
        return text.trim()
    }

    private fun shell(command: String) = run("shell", command)

    private fun until(what: String, millis: Long = 8000, isSo: () -> Boolean) {
        val end = System.nanoTime() + millis * 1_000_000
        while (!isSo()) {
            assertTrue(System.nanoTime() < end, "$what didn't happen. ${session.state.value}, ${session.stream.value}\n${log.joinToString("\n")}")
            Thread.sleep(50)
        }
    }

    private fun share(extras: String) = shell("am broadcast -n app.ciderpane/app.ciderpane.android.ShareForTest $extras")

    @Before
    fun setUp() {
        assumeTrue(adb != null && serial != null)
        run("forward", "tcp:$PORT", "tcp:47665")
        shell("input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse; am force-stop com.google.android.settings.intelligence; am start -S -a android.settings.SETTINGS >/dev/null")
        share("--ez clear true --es viewer ${identity.id}")
        open()
    }

    private fun open() {
        val phone = Device(kind = Kind.Phone, name = "Fold", addresses = listOf(Address("127.0.0.1", PORT)), key = phoneKey())
        session = PhoneSession(phone, identity, Settings(File(folder, "s")), LastPictures(folder, Plain), ClipboardBridge(board, { copies }, log::add), false, { emptyList() }, {}, { log += "${System.currentTimeMillis() % 100000} $it" })
        until("the picture", 20_000) { session.state.value is LinkState.Live }
    }

    private fun phoneKey(): String = kotlinx.coroutines.runBlocking {
        val found = app.ciderpane.link.Viewer.connect(listOf(Address("127.0.0.1", PORT)), identity, PhoneSession.thisPc(), null)
        found.hostKey.also { found.close() }
    }

    private object Plain : app.ciderpane.core.SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }

    @After
    fun tearDown() {
        if (::session.isInitialized) session.close()
        println(log.joinToString("\n"))
    }

    private fun picture(): Bitmap {
        val (width, height) = session.surface.size!!
        return Surface.makeRasterN32Premul(width, height).use { shot ->
            session.surface.draw(shot.canvas, Rect.makeWH(width.toFloat(), height.toFloat()))
            shot.makeImageSnapshot().use { Bitmap.makeFromImage(it) }
        }
    }

    private fun shoot(name: String) {
        picture().use { bitmap -> org.jetbrains.skia.Image.makeFromBitmap(bitmap).use { File(output, "phone-$name.png").writeBytes(it.encodeToData(EncodedImageFormat.PNG)!!.bytes) } }
    }

    /** The phone's own picture of its screen, to compare the colors with. */
    private fun screencap() {
        val file = File(output, "screencap.png").apply { delete() }
        shell("screencap -d ${shell("dumpsys SurfaceFlinger --display-id | grep -oE '^Display [0-9]+' | grep -oE '[0-9]+' | tail -1")} -p /sdcard/s.png")
        run("pull", "/sdcard/s.png", file.path)
    }

    /** Where on the screen, from 0 to 1, the thing with this text is. */
    private fun find(text: String): Pair<Float, Float> {
        shell("uiautomator dump /sdcard/u.xml")
        val xml = shell("cat /sdcard/u.xml")
        val bounds = Regex("""<node [^>]*(?:text|content-desc)="$text"[^>]*bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(xml)?.groupValues?.drop(1)?.map(String::toInt) ?: error("no $text in ${xml.take(3000)}")
        val (width, height) = Regex("""bounds="\[0,0]\[(\d+),(\d+)]"""").find(xml)!!.groupValues.drop(1).map(String::toInt)
        return (bounds[0] + bounds[2]) / 2f / width to (bounds[1] + bounds[3]) / 2f / height
    }

    private fun tap(at: Pair<Float, Float>) {
        session.press(at.first, at.second)
        Thread.sleep(60)
        session.release(at.first, at.second)
    }

    private fun press(vararg usages: Int) {
        usages.forEach { session.key(it, true) }
        Thread.sleep(40)
        usages.reversed().forEach { session.key(it, false) }
        Thread.sleep(40)
    }

    private fun focus() = shell("dumpsys window | grep mCurrentFocus | tail -1")

    @Test
    fun `sees and controls it, open and closed`() {
        val first = session.surface.size
        Thread.sleep(1000)
        shoot("open")
        tap(find("Search Settings"))
        until("a tap") { "earch" in focus() || "SettingsIntelligence" in focus() || "settings.intelligence" in focus() }
        Thread.sleep(1500)
        press(0xE1, 0x05); press(0x0F); press(0x18); press(0x08) // Shift+B, l, u, e
        until("typing") { "Blue" in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml") }
        shoot("typed")

        board.setContents(java.awt.datatransfer.StringSelection("from the PC é"), null)
        copies++
        Thread.sleep(900)
        press(0xE0, 0x04) // Ctrl+A
        press(0xE0, 0x19) // Ctrl+V
        until("pasting") { "from the PC" in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml") }
        press(0xE0, 0x04)
        press(0x0B); press(0x0C) // h, i
        press(0xE0, 0x04)
        press(0xE0, 0x06) // Ctrl+C
        until("copying on the phone") { runCatching { board.getData(java.awt.datatransfer.DataFlavor.stringFlavor) }.getOrNull() == "hi" }

        session.action(Message.Action.HOME)
        until("going home") { "auncher" in focus() }

        val stream = session.stream.value!!.number
        shell("cmd device_state state 0")
        until("the closed shape", 15_000) { session.stream.value!!.number > stream && session.surface.size != first && session.state.value is LinkState.Live }
        Thread.sleep(1500)
        val closed = session.surface.size!!
        println("open $first, closed $closed")
        assertTrue(closed.first < closed.second / 2, "$closed")
        shoot("closed")
        screencap()
        shell("am force-stop com.google.android.settings.intelligence; am start -S -a android.settings.SETTINGS")
        Thread.sleep(1500)
        tap(find("Search Settings"))
        until("a tap on the cover") { "ntelligence" in focus() }
        session.action(Message.Action.BACK)
        until("going back") { "ntelligence" !in focus() }
        shell("cmd device_state state 2")
        until("the open shape", 15_000) { session.surface.size == first }
        shell("cmd device_state state reset")
        assertEquals(first, session.surface.size)
    }

    /** The person says yes on both sides, and each knows the other from then on. */
    @Test
    fun `is paired by the digits on both screens`() {
        session.close()
        share("--ez clear true")
        shell("cmd device_state state 0; am start -n app.ciderpane/app.ciderpane.android.MainActivity")
        Thread.sleep(1500)
        if ("Can see and control it" !in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml")) press("Share this phone")
        Thread.sleep(1000)
        val pairing = app.ciderpane.core.PhonePairing(listOf(Address("127.0.0.1", PORT)), identity, PhoneSession.thisPc(), log::add)
        waitFor("the digits here") { pairing.state.value is app.ciderpane.core.PhonePairing.State.Compare }
        Thread.sleep(1000)
        shell("screencap -d ${shell("dumpsys SurfaceFlinger --display-id | grep -oE '^Display [0-9]+' | grep -oE '[0-9]+' | tail -1")} -p /sdcard/s.png")
        run("pull", "/sdcard/s.png", File(output, "pairing.png").path)
        val digits = (pairing.state.value as app.ciderpane.core.PhonePairing.State.Compare).digits
        assertTrue(digits.take(3) + " " + digits.drop(3) in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml"), "$digits is on the phone")
        press("Allow")
        pairing.confirm()
        waitFor("both agreeing") { pairing.state.value is app.ciderpane.core.PhonePairing.State.Paired }
        val phone = (pairing.state.value as app.ciderpane.core.PhonePairing.State.Paired).phone
        assertEquals(phoneKey(), phone.key)
        open()
        Thread.sleep(500)
        assertTrue("Viewing now" in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml"))
        shoot("viewing")
        press("Remove ${PhoneSession.thisPc().name}")
        waitFor("being removed") { session.state.value is LinkState.Ended }
        shell("cmd device_state state reset")
    }

    private fun waitFor(what: String, isSo: () -> Boolean) {
        val end = System.nanoTime() + 10_000_000_000
        while (!isSo()) {
            assertTrue(System.nanoTime() < end, "$what didn't happen\n${log.joinToString("\n")}")
            Thread.sleep(50)
        }
    }

    /** Taps what has this text, on the phone itself. */
    private fun press(text: String) {
        shell("uiautomator dump /sdcard/u.xml")
        val (left, top, right, bottom) = Regex("""<node [^>]*(?:text|content-desc)="$text"[^>]*bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(shell("cat /sdcard/u.xml"))?.groupValues?.drop(1)?.map(String::toInt) ?: error("no $text")
        shell("input tap ${(left + right) / 2} ${(top + bottom) / 2}")
        Thread.sleep(300)
    }

    private companion object {
        const val PORT = 47699
    }
}
