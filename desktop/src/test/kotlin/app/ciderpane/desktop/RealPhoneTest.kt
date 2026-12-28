package app.ciderpane.desktop

import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.Address
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.PinBook
import java.awt.datatransfer.Clipboard
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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

    /** A release build has nothing for tests in it, so it can only be paired and used as a person would. */
    private val isRelease = System.getenv("CIDERPANE_RELEASE") != null
    private val folder = createTempDirectory().toFile()
    private val output = File(System.getenv("CIDERPANE_SHOTS") ?: "build/shots").apply { mkdirs() }
    private val identity by lazy { Identity.create() }
    private val board = Clipboard("test")
    private var copies = 0
    private lateinit var session: LinkSession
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
        shell("cmd device_state state reset; input keyevent WAKEUP; wm dismiss-keyguard; cmd statusbar collapse; am force-stop com.google.android.settings.intelligence; am start -S -a android.settings.SETTINGS >/dev/null")
        if (isRelease) return
        share("--ez clear true --es viewer ${identity.id}")
        open()
    }

    private fun open(port: Int = PORT) {
        val phone = Device(kind = Kind.Phone, name = "Fold", addresses = listOf(Address("127.0.0.1", port)), key = phoneKey())
        session = LinkSession(phone, identity, Settings(File(folder, "s"), File(folder, "Downloads")), LastPictures(folder, Plain), ClipboardBridge(board, { copies }, log::add), false, { emptyList() }, {}, { log += "${System.currentTimeMillis() % 100000} $it" })
        until("the picture", 20_000) { session.state.value is LinkState.Live }
    }

    private fun phoneKey(): String = runBlocking {
        val found = app.ciderpane.link.Viewer.connect(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), null)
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

    @Test
    fun `files and pictures go both ways`() {
        shell("rm -rf /sdcard/Download/cider*; content delete --uri content://media/external/downloads --where _display_name\\ like\\ \\'cider%\\' ")
        fun file(name: String, size: Int) = File(folder, "from/$name").apply { parentFile.mkdirs() }.also { it.writeBytes(ByteArray(size) { at -> (at * 7).toByte() }) }
        fun sum(path: String) = shell("md5sum '$path'").substringBefore(' ')
        fun sum(file: File) = java.security.MessageDigest.getInstance("MD5").digest(file.readBytes()).joinToString("") { "%02x".format(it) }
        fun said() = session.transfers.items.value.lastOrNull { !it.isMoving }?.text.orEmpty()

        val large = file("cider é.bin", 30_000_000)
        val inside = file("ciderbox/a/b.txt", 12)
        val before = System.nanoTime()
        session.drop(listOf(large, File(folder, "from/ciderbox")))
        until("the drop", 30_000) { "are in Downloads on Fold" in said() }
        println("30 MB in ${(System.nanoTime() - before) / 1_000_000} ms")
        assertEquals(sum(large), sum("/sdcard/Download/cider é.bin"))
        assertEquals(sum(inside), sum("/sdcard/Download/ciderbox/a/b.txt"))

        tap(find("Search Settings"))
        Thread.sleep(1500)
        val picture = file("cider.png", 5000)
        board.setContents(object : java.awt.datatransfer.Transferable {
            override fun getTransferDataFlavors() = arrayOf(java.awt.datatransfer.DataFlavor.javaFileListFlavor)
            override fun isDataFlavorSupported(flavor: java.awt.datatransfer.DataFlavor) = flavor in transferDataFlavors
            override fun getTransferData(flavor: java.awt.datatransfer.DataFlavor) = listOf(picture)
        }, null)
        copies++
        shell("logcat -c")
        press(0xE0, 0x19) // Ctrl+V
        until("the paste") { "cider.png" in said() }
        assertEquals(sum(picture), sum("/sdcard/Download/cider.png"))

        val row = shell("content query --uri content://media/external/downloads --projection _id --where _display_name=\\'cider.png\\' ")
        val id = Regex("_id=(\\d+)").find(row)!!.groupValues[1]
        shell("am start -a android.intent.action.SEND -t image/png --eu android.intent.extra.STREAM content://media/external/downloads/$id --grant-read-uri-permission -n app.ciderpane/app.ciderpane.android.share.SendActivity")
        val here = File(folder, "Downloads/cider.png")
        until("what the phone sent") { said() == "“cider.png” is in Downloads" }
        assertEquals(sum(picture), sum(here))
        assertEquals(listOf(here), board.getData(java.awt.datatransfer.DataFlavor.javaFileListFlavor))

        shell("am start -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT https://example.com/x -n app.ciderpane/app.ciderpane.android.share.SendActivity")
        until("the link") { runCatching { board.getData(java.awt.datatransfer.DataFlavor.stringFlavor) }.getOrNull() == "https://example.com/x" }
    }

    @Test
    fun `its sound comes at its own pitch in each ear`() {
        session.close()
        val pcm = java.io.ByteArrayOutputStream()
        val sizes = java.util.TreeMap<Int, Int>()
        kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val viewer = app.ciderpane.link.Viewer.connect(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), phoneKey())
            viewer.send(Message.Open(fps = 60, mbps = 10, keyboard = true))
            var isAsked = false
            app.ciderpane.desktop.media.SoundDecoder(app.ciderpane.desktop.media.SoundFormat.Opus).use { decoder ->
                kotlinx.coroutines.withTimeoutOrNull(9_000) {
                    viewer.receiveEach { message ->
                        if (message is Message.Picture && !isAsked) {
                            isAsked = true
                            kotlin.concurrent.thread { share("--ez beep true") }
                        }
                        if (message is Message.Sound) sizes.merge(message.data.size / 50 * 50, 1, Int::plus)
                        if (message is Message.Sound) decoder.decode(message.data)?.let(pcm::writeBytes)
                    }
                }
            }
            viewer.close()
        }
        val samples = java.nio.ByteBuffer.wrap(pcm.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val all = samples.remaining() / 2
        println("loudest ${(0 until all * 2).maxOfOrNull { kotlin.math.abs(samples[it].toInt()) }} in $sizes")
        val start = (0 until all).firstOrNull { kotlin.math.abs(samples[it * 2].toInt()) > 2000 } ?: error("no sound in $all samples")
        val from = start + 24_000
        assertTrue(from + 96_000 < all, "only ${all - start} samples of sound")
        fun pitch(channel: Int) = (from + 1 until from + 96_000).count { samples[(it - 1) * 2 + channel] < 0 && samples[it * 2 + channel] >= 0 } / 2.0
        println("left ${pitch(0)} Hz, right ${pitch(1)} Hz")
        assertTrue(kotlin.math.abs(pitch(0) - 440) < 4 && kotlin.math.abs(pitch(1) - 880) < 4)
    }

    @Test
    fun `is seen without its sound`() {
        session.close()
        var hasSound = false
        val pictures = kotlinx.coroutines.runBlocking(kotlinx.coroutines.Dispatchers.IO) {
            val viewer = app.ciderpane.link.Viewer.connect(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), phoneKey())
            var count = 0
            viewer.send(Message.Open(fps = 60, mbps = 10, sound = false, keyboard = true))
            kotlinx.coroutines.withTimeoutOrNull(6_000) {
                viewer.receiveEach { message ->
                    if (message is Message.Picture) count++
                    if (message is Message.Sound) hasSound = true
                }
            }
            viewer.close()
            count
        }
        assertTrue(pictures > 0, "no picture")
        assertTrue(!hasSound)
    }

    /** A connection to the phone that the test can cut, or let go silent as when Wi-Fi is lost. */
    private class Line(private val to: Int) : AutoCloseable {
        private val door = java.net.ServerSocket(0, 50, java.net.InetAddress.getLoopbackAddress())
        private val ends = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val port get() = door.localPort

        @Volatile var isSilent = false

        init {
            kotlin.concurrent.thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val near = door.accept()
                        val far = java.net.Socket("127.0.0.1", to)
                        ends += listOf(near, far)
                        for ((a, b) in listOf(near to far, far to near)) kotlin.concurrent.thread(isDaemon = true) {
                            runCatching {
                                val bytes = ByteArray(64 shl 10)
                                while (true) {
                                    val count = a.getInputStream().read(bytes)
                                    if (count < 0) break
                                    while (isSilent) Thread.sleep(20)
                                    b.getOutputStream().write(bytes, 0, count)
                                }
                            }
                            runCatching { a.close() }
                            runCatching { b.close() }
                        }
                    }
                }
            }
        }

        fun cut() = ends.onEach { it.close() }.clear()

        override fun close() {
            door.close()
            cut()
        }
    }

    @Test
    fun `comes back by itself after the line, the helper and the app die`() {
        session.close()
        Line(PORT).use { line ->
            open(line.port)
            fun comesBack(what: String, millis: Long, act: () -> Unit) {
                val before = System.nanoTime()
                act()
                until("noticing: $what", millis) { session.state.value !is LinkState.Live }
                val noticed = (System.nanoTime() - before) / 1_000_000
                until("coming back: $what", 25_000) { session.state.value is LinkState.Live }
                println("$what: noticed after $noticed ms, back after ${(System.nanoTime() - before) / 1_000_000} ms")
            }
            comesBack("cut", 3_000) { line.cut() }
            comesBack("silent", 20_000) {
                line.isSilent = true
                kotlin.concurrent.thread {
                    Thread.sleep(12_000)
                    // Those connections are dead, and the network is back.
                    line.cut()
                    line.isSilent = false
                }
            }
            // The next one counts from scratch only after half a minute of pictures.
            Thread.sleep(500)
            session.close()
            open(line.port)
            // The picture goes on without the helper, and nothing is left of it afterwards.
            fun captures() = shell("ps -A -o ARGS | grep scrcpy.Server | grep -v grep").lines().count { it.isNotBlank() }
            shell("kill -9 $(pidof ciderpane_helper)")
            Thread.sleep(3_000)
            assertEquals(LinkState.Live::class, session.state.value::class)
            assertEquals(1, captures())
            session.close()
            until("the capture's end") { captures() == 0 }
            open(line.port)
            comesBack("app killed", 8_000) { shell("run-as app.ciderpane kill -9 $(pidof app.ciderpane)") }
        }
    }

    /** The person says yes on both sides, and each knows the other from then on. */
    @Test
    fun `is paired by the digits on both screens`() {
        session.close()
        share("--ez clear true")
        shell("cmd device_state state 0; sleep 1; input keyevent WAKEUP; wm dismiss-keyguard; am start -n app.ciderpane/app.ciderpane.android.MainActivity")
        Thread.sleep(1500)
        if ("Can see and control it" !in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml")) press("Share this phone")
        Thread.sleep(1000)
        val pairing = app.ciderpane.core.DevicePairing(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), log::add)
        waitFor("the digits here") { pairing.state.value is app.ciderpane.core.DevicePairing.State.Compare }
        Thread.sleep(1000)
        shell("screencap -d ${shell("dumpsys SurfaceFlinger --display-id | grep -oE '^Display [0-9]+' | grep -oE '[0-9]+' | tail -1")} -p /sdcard/s.png")
        run("pull", "/sdcard/s.png", File(output, "pairing.png").path)
        val digits = (pairing.state.value as app.ciderpane.core.DevicePairing.State.Compare).digits
        assertTrue(digits.take(3) + " " + digits.drop(3) in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml"), "$digits is on the phone")
        press("Allow")
        pairing.confirm()
        waitFor("both agreeing") { pairing.state.value is app.ciderpane.core.DevicePairing.State.Paired }
        val phone = (pairing.state.value as app.ciderpane.core.DevicePairing.State.Paired).device
        assertEquals(phoneKey(), phone.key)
        open()
        Thread.sleep(500)
        assertTrue("Viewing now" in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml"))
        shoot("viewing")
        press("Remove ${LinkSession.thisPc().name}")
        waitFor("being removed") { session.state.value is LinkState.Ended }
        shell("cmd device_state state reset")
    }

    private fun shareOnPhone() {
        if (!isRelease) {
            session.close()
            share("--ez clear true")
        }
        shell("cmd device_state state 0; sleep 1; input keyevent WAKEUP; wm dismiss-keyguard; am start -n app.ciderpane/app.ciderpane.android.MainActivity")
        Thread.sleep(1500)
        if ("Can see and control it" !in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml")) press("Share this phone")
        Thread.sleep(700)
    }

    private fun shootPhone(name: String) {
        shell("screencap -d ${shell("dumpsys SurfaceFlinger --display-id | grep -oE '^Display [0-9]+' | grep -oE '[0-9]+' | tail -1")} -p /sdcard/s.png")
        run("pull", "/sdcard/s.png", File(output, "$name.png").path)
    }

    /** Waits at the phone as the PC does, until [act] on the phone has paired them. */
    private fun waitingAtPhone(pin: PinBook, code: String?, act: () -> Unit): Device {
        var paired: Device? = null
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val waiting = app.ciderpane.core.DeviceWaiting(identity, { LinkSession.thisPc().copy(pin = pin.state.value == PinBook.State.On) }, pin, { false }, log::add)
        val job = scope.launch { waiting.run({ listOf(app.ciderpane.core.DevicePlace(listOf(Address("127.0.0.1", PORT)), null)) }, { code }) { paired = it } }
        try {
            act()
            waitFor("the pairing") { paired != null }
        } finally {
            job.cancel()
        }
        return paired!!
    }

    /** The phone's camera has to see [CODE], as the emulator's does with -camera-back imagefile. */
    @Test
    fun `is paired by the code that its camera sees`() {
        assumeTrue(System.getenv("CIDERPANE_SCANS") != null)
        shareOnPhone()
        val nobody = PinBook(File(folder, "none"), { it }, { it })
        var opened = 0L
        val phone = waitingAtPhone(nobody, CODE) {
            press("Add a device")
            opened = System.nanoTime()
        }
        println("scanned and paired ${(System.nanoTime() - opened) / 1_000_000} ms after the camera was opened")
        assertEquals(phoneKey(), phone.key)
        Thread.sleep(500)
        shootPhone("scanned")
        assertTrue("Remove ${LinkSession.thisPc().name}" in shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml"))
        open()
    }

    @Test
    fun `is paired by a PIN from either side`() {
        shareOnPhone()
        press("PIN of this phone")
        Thread.sleep(700)
        press("4 to 12 digits")
        shell("input text 4821")
        shootPhone("pin")
        press("Save")
        val pairing = app.ciderpane.core.DevicePairing(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), log::add)
        waitFor("being asked for the PIN") { pairing.state.value is app.ciderpane.core.DevicePairing.State.NeedsPin }
        pairing.enter("4822")
        waitFor("a refusal") { (pairing.state.value as? app.ciderpane.core.DevicePairing.State.NeedsPin)?.problem != null }
        pairing.enter("4821")
        waitFor("the phone's PIN") { pairing.state.value is app.ciderpane.core.DevicePairing.State.Paired }
        Thread.sleep(700)
        shootPhone("let-in")
        press("Remove ${LinkSession.thisPc().name}")

        val mine = PinBook(File(folder, "pin"), { it }, { it }).apply { set("9076") }
        val phone = waitingAtPhone(mine, null) {
            press("Add a device")
            Thread.sleep(1500)
            shootPhone("waiting")
            press(LinkSession.thisPc().name)
            Thread.sleep(700)
            press("PIN of this PC")
            shell("input text 9076")
            press("Pair")
        }
        assertEquals(phoneKey(), phone.key)
        press("PIN of this phone")
        Thread.sleep(700)
        press("Remove")
        open()
    }

    /** Not a real TV, but its shape, its kind and the actions of its remote. */
    @Test
    fun `is used as a TV with the buttons of its remote`() {
        session.close()
        shell("settings put global ciderpane_tv 1; wm size 1920x1080; wm density 320; am force-stop app.ciderpane; am start -n app.ciderpane/app.ciderpane.android.MainActivity; sleep 2")
        try {
            share("--ez clear true --es viewer ${identity.id}")
            until("the TV", 20_000) { runCatching { runBlocking { app.ciderpane.link.Viewer.connect(listOf(Address("127.0.0.1", PORT)), identity, LinkSession.thisPc(), null) }.use { it.host.kind } }.getOrNull() == Kind.Tv.word }
            shell("am start -n app.ciderpane/app.ciderpane.android.MainActivity")
            open()
            val (width, height) = session.surface.size!!
            assertTrue(width > height, "$width × $height")
            fun page() = shell("uiautomator dump /sdcard/u.xml >/dev/null; cat /sdcard/u.xml")
            // Past the devices, or the ways to add the first one, to the last row. Any more change nothing.
            repeat(8) { session.action(Message.Action.DOWN); Thread.sleep(250) }
            shoot("tv")
            session.action(Message.Action.SELECT)
            until("opening what the arrows chose") { "Can see and control it" in page() }
            session.action(Message.Action.BACK)
            until("going back") { "Share this TV" in page() && "Can see and control it" !in page() }
        } finally {
            shell("settings delete global ciderpane_tv; wm size reset; wm density reset; am force-stop app.ciderpane; am start -n app.ciderpane/app.ciderpane.android.MainActivity")
        }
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
        fun look(): List<Int>? {
            shell("uiautomator dump /sdcard/u.xml")
            return Regex("""<node [^>]*(?:text|content-desc)="$text"[^>]*bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(shell("cat /sdcard/u.xml"))?.groupValues?.drop(1)?.map(String::toInt)
        }
        val (left, top, right, bottom) = look() ?: run {
            // Below what was saved before.
            shell("input swipe 500 1600 500 400 200; sleep 1")
            look()
        } ?: error("no $text")
        shell("input tap ${(left + right) / 2} ${(top + bottom) / 2}")
        Thread.sleep(300)
    }

    private companion object {
        const val PORT = 47699
        const val CODE = "ABCDEFGHIJKLMN"
    }
}
