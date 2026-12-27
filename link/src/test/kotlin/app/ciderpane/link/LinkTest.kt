package app.ciderpane.link

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class LinkTest {
    private class FakeStage : Stage {
        val got = LinkedBlockingQueue<Any>()

        @Volatile
        var outlet: Outlet? = null
        var problem: String? = null

        override fun hello() = Message.Hello(name = "Fold", kind = "phone", abilities = listOf("touch"), addresses = listOf(Address("100.64.0.9", 47665)))
        override fun displays() = listOf(Message.Display(0, "Inner", 2076, 2152))
        override fun open(request: Message.Open, outlet: Outlet): Screen {
            problem?.let { throw IllegalStateException(it) }
            got += request
            this.outlet = outlet
            outlet.stream("h265", 1080, 2364)
            outlet.picture(1, true, ByteArray(10))
            return object : Screen {
                override fun touch(touch: Message.Touch) { got += touch }
                override fun pointer(pointer: Message.Pointer) { got += pointer }
                override fun scroll(scroll: Message.Scroll) { got += scroll }
                override fun key(key: Message.Key) { got += key }
                override fun text(text: String) { got += text }
                override fun action(action: String) { got += action }
                override fun clipboard(text: String) { got += text }
                override fun keyframe() { got += "keyframe" }
                override fun fallingBehind() { got += "behind" }
                override fun close() { got += "closed" }
            }
        }

        val shelf = Shelf()
        override fun receive(files: Message.Files) = shelf.take(files)

        fun next(): Any? = got.poll(3, TimeUnit.SECONDS)
    }

    /** Keeps files that arrive in memory. */
    private class Shelf {
        val files = LinkedHashMap<String, java.io.ByteArrayOutputStream>()
        val ends = LinkedBlockingQueue<String>()

        @Volatile
        var limit = Long.MAX_VALUE

        fun take(files: Message.Files): FileSink {
            if (files.size > limit) throw FilesFailed("The disk is full.")
            return object : FileSink {
                override fun next(file: Message.Files.File) = java.io.ByteArrayOutputStream().also { this@Shelf.files[file.name] = it }
                override fun done() { ends += "done" }
                override fun undo(why: Message.FilesEnd) {
                    this@Shelf.files.clear()
                    ends += "${why.result}"
                }
            }
        }

        fun end(): String? = ends.poll(5, TimeUnit.SECONDS)
    }

    private fun file(name: String, data: ByteArray, size: Long = data.size.toLong()) = FileToSend(name, size) { data.inputStream() }

    private val folder: File = Files.createTempDirectory("link").toFile()
    private val stage = FakeStage()
    private val guests = GuestBook(File(folder, "guests.json"))
    private val phone = Identity.create()
    private fun pins(name: String) = PinBook(File(folder, name), { it.reversedArray() }, { it.reversedArray() })
    private val phonePin = pins("phone")
    private val pcPin = pins("pc")
    private val notes = CopyOnWriteArrayList<String>()
    private val host = Host(phone, 0, guests, stage, phonePin) { notes += it }.also { it.start() }
    private val pc = Identity.create()
    private val me = Message.Hello(name = "Desk PC", kind = "pc", abilities = listOf("files"))
    private val here get() = listOf(Address("127.0.0.1", host.boundPort))

    @AfterTest
    fun close() {
        host.close()
        folder.deleteRecursively()
    }

    private fun connect(who: Identity = pc, key: String? = phone.id, at: List<Address> = here, name: String = "Desk PC") =
        runBlocking { withTimeout(8000) { Viewer.connect(at, who, me.copy(name = name), key) } }

    private fun paired(who: Identity = pc, name: String = "Desk PC"): Viewer {
        guests.add(Guest(who.id, name))
        return connect(who, name = name)
    }

    private inline fun <reified T : Message> Viewer.next(): T {
        while (true) (receive() as? T)?.let { return it }
    }

    @Test
    fun `two devices pair with the same digits on both, and then know each other`() = runBlocking {
        host.takesRequests = true
        val stranger = connect(key = null)
        assertEquals(false, stranger.host.paired)
        assertEquals(emptyList(), stranger.host.addresses, "a stranger learns nothing about where the phone can be found")
        val shown = LinkedBlockingQueue<String>()
        val key = async { stranger.pair { shown += it } }
        kotlinx.coroutines.delay(1)
        val digits = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { shown.poll(3, TimeUnit.SECONDS) }
        val request = withTimeout(3000) { var r = host.request.value; while (r == null) { kotlinx.coroutines.delay(10); r = host.request.value }; r }
        assertEquals("Desk PC" to digits, request.name to request.digits)
        assertTrue(digits!!.matches(Regex("\\d{6}")))
        request.allow()
        assertEquals(phone.id, key.await())
        assertNull(host.request.value)
        assertEquals(true, connect().host.paired)
        assertEquals(listOf(Guest(pc.id, "Desk PC")), GuestBook(File(folder, "guests.json")).guests.value)
    }

    @Test
    fun `without the pairing page, or without a yes, nobody gets in`() = runBlocking {
        suspend fun why(): PairingFailed.Why = assertFailsWith<PairingFailed> { connect(key = null).pair {} }.why
        assertEquals(PairingFailed.Why.NotOpen, why())
        host.takesRequests = true
        val answer = async(kotlinx.coroutines.Dispatchers.Default) { while (host.request.value == null) kotlinx.coroutines.delay(5); host.request.value!!.decline() }
        assertEquals(PairingFailed.Why.Declined, why())
        answer.await()
        assertEquals(PairingFailed.Why.Busy, why())
        assertEquals(emptyList(), guests.guests.value)
    }

    private suspend fun waiting(): Host.Waiting = withTimeout(3000) {
        while (host.waiting.value.isEmpty()) kotlinx.coroutines.delay(5)
        host.waiting.value.single()
    }

    private fun why(block: () -> Unit): Pair<PairingFailed.Why, Int> = assertFailsWith<PairingFailed> { block() }.let { it.why to it.left }

    @Test
    fun `the phone's PIN typed on the computer pairs them`() = runBlocking {
        assertEquals(false, connect(key = null).host.pin)
        assertEquals(PairingFailed.Why.NotOpen to 0, why { runBlocking { connect(key = null).pair("4821") } })
        phonePin.set("4821")
        val stranger = connect(key = null)
        assertTrue(stranger.host.pin)
        // Wrong once, and then right on the same connection.
        assertEquals(PairingFailed.Why.Wrong to 4, why { runBlocking { stranger.pair("4822") } })
        assertEquals(emptyList(), guests.guests.value)
        val letIn = async { host.letIn.first() }
        kotlinx.coroutines.yield()
        stranger.pair("4821")
        assertEquals(Host.LetIn(Guest(pc.id, "Desk PC"), byCode = false), withTimeout(3000) { letIn.await() })
        assertEquals(true, connect().host.paired)
        assertEquals(5, phonePin.triesLeft)
    }

    @Test
    fun `the code on the host's screen lets in whoever scans it, once`() = runBlocking {
        val code = PairingCode.create()
        fun why(secret: String) = assertFailsWith<PairingFailed> { runBlocking { connect(key = null).use { it.pair(secret, Message.Pair.Method.Code) } } }.why
        assertEquals(PairingFailed.Why.NotOpen, why(code))
        host.code = code
        assertEquals(PairingFailed.Why.Wrong, why(PairingCode.create()))
        connect(key = null).use { it.pair(code, Message.Pair.Method.Code) }
        assertTrue(pc.id in guests)
        assertNull(host.code)
        assertEquals(PairingFailed.Why.NotOpen, why(code))
        assertEquals(true, connect().use { it.host.paired })
    }

    @Test
    fun `a mouse moves only the picture it was meant for`() {
        val viewer = paired()
        viewer.send(Message.Open())
        val stream = viewer.next<Message.Stream>()
        viewer.send(Message.Pointer(stream.number + 1, false, 0, 0.1f, 0.1f))
        val move = Message.Pointer(stream.number, true, Message.Pointer.LEFT, -3f, 2f)
        viewer.send(move)
        assertTrue(stage.got.poll(3, TimeUnit.SECONDS) is Message.Open)
        assertEquals<Any?>(move, stage.got.poll(3, TimeUnit.SECONDS))
    }

    @Test
    fun `after five wrong PINs none is right, also after a restart, until it is set again`() = runBlocking {
        phonePin.set("4821")
        for (left in 4 downTo 0) assertEquals(PairingFailed.Why.Wrong to left, why { runBlocking { connect(Identity.create(), key = null).pair("000$left") } })
        assertEquals(PairingFailed.Why.Locked to 0, why { runBlocking { connect(key = null).pair("4821") } })
        assertEquals(PinBook.State.Locked, pins("phone").state.value)
        assertEquals(false, connect(key = null).host.pin)
        phonePin.set("4821")
        connect(key = null).pair("4821")
    }

    @Test
    fun `going away in the middle of a guess costs a try`() {
        phonePin.set("4821")
        val stranger = connect(key = null)
        stranger.send(Message.Pair(Message.Pair.Step.Prove, Spake2(true, pc.id.fromHex(), phone.id.fromHex(), ByteArray(1)).message.toHex(), Message.Pair.Method.Pin))
        assertEquals(Message.Pair.Step.Answer, stranger.next<Message.Pair>().step)
        stranger.close()
        assertEquals(4, phonePin.triesLeft)
    }

    @Test
    fun `the computer's PIN typed on the phone pairs them`() = runBlocking {
        pcPin.set("9076")
        val viewer = runBlocking { Viewer.connect(here, pc, me.copy(pin = true), null) }
        val done = async { viewer.waitToBePaired(pcPin) { null } }
        assertEquals(Host.Waiting(pc.id, "Desk PC", "pc", hasPin = true), waiting())
        val wrong = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { why { host.pair(pc.id, Message.Pair.Method.Pin, "9077") } }
        assertEquals(PairingFailed.Why.Wrong to 4, wrong)
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { host.pair(pc.id, Message.Pair.Method.Pin, "9076") }
        withTimeout(3000) { done.await() }
        assertEquals(true, connect().host.paired)
        withTimeout(3000) { while (host.waiting.value.isNotEmpty()) kotlinx.coroutines.delay(5) }
    }

    @Test
    fun `a scanned code pairs with the device that shows it`() = runBlocking {
        val code = PairingCode.create()
        val done = async { connect(key = null).waitToBePaired(null) { code } }
        waiting()
        val scanned = PairingCode.read(PairingCode.text(code))!!
        val other = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { why { host.pair(pc.id, Message.Pair.Method.Code, PairingCode.create()) } }
        assertEquals(PairingFailed.Why.Wrong, other.first)
        // Another device waits too. Which of them shows the code comes out by asking both.
        val stranger = Identity.create()
        val also = async { runCatching { connect(stranger, key = null, name = "TV").waitToBePaired(null) { null } } }
        val before = System.nanoTime()
        assertEquals(pc.id, host.pairByCode(scanned)?.key)
        withTimeout(3000) { done.await() }
        assertEquals(null, host.pairByCode(PairingCode.create(), 300))
        also.cancel()
        println("paired by code in ${(System.nanoTime() - before) / 1_000_000} ms")
        assertEquals(true, connect().host.paired)
    }

    /** Someone in between waits at the phone as the computer, and lets the computer wait at itself as the phone. */
    @Test
    fun `a code can't be passed on by someone in between`() = runBlocking {
        val middle = Identity.create()
        val trap = Host(middle, 0, GuestBook(File(folder, "trap.json")), stage) { }.also { it.start() }
        try {
            val code = PairingCode.create()
            val computer = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { Viewer.connect(listOf(Address("127.0.0.1", trap.boundPort)), pc, me, null).waitToBePaired(null) { code } } }
            val toPhone = connect(middle, key = null)
            toPhone.send(Message.Pair(Message.Pair.Step.Wait))
            waiting()
            val scan = async(kotlinx.coroutines.Dispatchers.IO) { runCatching { host.pair(middle.id, Message.Pair.Method.Code, code) } }
            val prove = toPhone.next<Message.Pair>()
            // Its own guess is all that it can try at the computer: what the phone said is bound to the one in between.
            withTimeout(3000) { while (trap.waiting.value.isEmpty()) kotlinx.coroutines.delay(5) }
            val shared = SecretPairing(pc.id, middle.id, { toPhone.send(it) }) { toPhone.next() }
            assertEquals(Message.Pair.Step.Prove, prove.step)
            // The computer's own side, which knows the code, answers for the one in between.
            assertEquals(false, shared.hold(prove, null, code) { })
            assertEquals(PairingFailed.Why.Wrong, (scan.await().exceptionOrNull() as PairingFailed).why)
            assertEquals(emptyList(), guests.guests.value)
            trap.close()
            assertTrue(computer.await().isFailure)
        } finally {
            trap.close()
        }
    }

    @Test
    fun `a PIN has four to twelve digits, and the obvious ones are known`() {
        for (good in listOf("4821", "123456789012")) assertTrue(PinBook.isPin(good), good)
        for (bad in listOf("", "123", "12a4", "1234567890123", "١٢٣٤")) assertTrue(!PinBook.isPin(bad), bad)
        for (obvious in listOf("1234", "4321", "0000", "777777")) assertTrue(PinBook.isObvious(obvious), obvious)
        for (fine in listOf("4821", "1235", "1122")) assertTrue(!PinBook.isObvious(fine), fine)
        assertNull(PairingCode.read("https://example.com"))
        assertNull(PairingCode.read("CIDER:abc"))
    }

    @Test
    fun `a stranger who skips pairing gets no screen`() {
        val stranger = connect(key = null)
        stranger.send(Message.Open())
        assertFailsWith<IOException> { while (true) assertTrue(stranger.receive() !is Message.Stream) }
        assertTrue(stage.got.isEmpty())
    }

    @Test
    fun `a viewer that changes its number after seeing the host's is refused`() {
        host.takesRequests = true
        val connection = Connection.open(here.single(), pc, null)
        connection.send(me)
        connection.receive()
        connection.send(Message.Pair(Message.Pair.Step.Ask, Pairing.commitment(Pairing.number()).toHex()))
        assertEquals(Message.Pair.Step.Number, (connection.receive() as Message.Pair).step)
        connection.send(Message.Pair(Message.Pair.Step.Reveal, Pairing.number().toHex()))
        assertEquals(Message.Pair.Step.Declined, (connection.receive() as Message.Pair).step)
        assertNull(host.request.value)
    }

    @Test
    fun `another device at the phone's address is refused, and the phone found at the next`() {
        val other = Host(Identity.create(), 0, GuestBook(File(folder, "other.json")), FakeStage()) { }.also { it.start() }
        other.use {
            guests.add(Guest(pc.id, "Desk PC"))
            val wrong = Address("localhost", other.boundPort)
            assertFailsWith<WrongDevice> { connect(at = listOf(wrong)) }
            val found = connect(at = listOf(wrong) + here)
            assertEquals(phone.id, found.hostKey)
        }
    }

    @Test
    fun `touches reach the screen they were meant for, and no other`() {
        val viewer = paired()
        assertEquals("Inner", viewer.next<Message.Displays>().displays.single().name)
        viewer.send(Message.Open(size = 1920))
        assertEquals(1920, (stage.next() as Message.Open).size)
        val stream = viewer.next<Message.Stream>()
        assertEquals(1080 to 2364, stream.width to stream.height)
        val picture = viewer.next<Message.Picture>()
        assertEquals(stream.number to true, picture.stream to picture.isKeyframe)
        assertEquals("Desk PC", host.viewer.value?.name)

        val touch = Message.Touch(stream.number, 0, Message.Touch.Phase.Down, 0.5f, 0.5f)
        viewer.send(touch)
        assertEquals(touch, stage.next())
        stage.outlet!!.stream("h265", 2076, 2152)
        val unfolded = viewer.next<Message.Stream>()
        viewer.send(touch)
        viewer.send(touch.copy(stream = unfolded.number))
        assertEquals(unfolded.number, (stage.next() as Message.Touch).stream, "a touch meant for the folded screen is dropped")
        viewer.send(Message.Key(4, true))
        assertEquals(Message.Key(4, true), stage.next())
        viewer.close()
        assertEquals("closed", stage.next())
        assertNull(host.viewer.value)
    }

    @Test
    fun `a second viewer takes over, and the first is told by whom`() {
        val first = paired()
        first.send(Message.Open())
        first.next<Message.Stream>()
        stage.next()
        val second = paired(Identity.create(), "Pad")
        second.send(Message.Open())
        assertEquals(Message.Notice(Message.Notice.TAKEN_OVER, "Pad"), first.next<Message.Notice>())
        second.next<Message.Picture>()
        assertEquals(listOf("closed", Message.Open()), listOf(stage.next(), stage.next()))
        assertEquals("Pad", host.viewer.value?.name)
    }

    @Test
    fun `a removed viewer is off the screen and a stranger again`() {
        val viewer = paired()
        viewer.send(Message.Open())
        viewer.next<Message.Stream>()
        host.remove(pc.id)
        assertEquals(Message.Notice.REMOVED, viewer.next<Message.Notice>().notice)
        assertEquals(false, connect().host.paired)
    }

    @Test
    fun `a phone that can't share says why`() {
        stage.problem = "Wireless debugging is off."
        val viewer = paired()
        viewer.send(Message.Open())
        assertEquals("Wireless debugging is off.", viewer.next<Message.Notice>().detail)
    }

    @Test
    fun `a slow network loses pictures, not touches or time`() {
        guests.add(Guest(pc.id, "Desk PC"))
        // A network that carries 2 MB a second.
        val slow = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            val near = slow.accept().apply { receiveBufferSize = 32 shl 10 }
            val far = Socket("127.0.0.1", host.boundPort).apply { receiveBufferSize = 32 shl 10 }
            thread(isDaemon = true) { runCatching { near.getInputStream().copyTo(far.getOutputStream()) } }
            runCatching {
                val part = ByteArray(20_000)
                while (true) {
                    val size = far.getInputStream().read(part)
                    if (size < 0) break
                    near.getOutputStream().write(part, 0, size)
                    Thread.sleep(10)
                }
            }
        }
        val viewer = connect(at = listOf(Address("127.0.0.1", slow.localPort)))
        viewer.send(Message.Open())
        viewer.next<Message.Picture>()
        stage.next()
        // 6 MB a second of pictures, for two seconds.
        val feeder = thread(isDaemon = true) {
            repeat(120) {
                stage.outlet!!.picture(System.nanoTime(), it % 20 == 0, ByteArray(100_000))
                Thread.sleep(16)
            }
            stage.outlet!!.send(Message.Clipboard("last"))
        }
        var oldest = 0L
        var count = 0
        var broken = false
        var sequence = 1
        while (true) {
            when (val message = viewer.receive()) {
                is Message.Picture -> {
                    count++
                    oldest = maxOf(oldest, System.nanoTime() - message.timeUs)
                    if (message.sequence != sequence + 1 && !message.isKeyframe) broken = true
                    sequence = message.sequence
                }
                is Message.Clipboard -> break
                else -> {}
            }
        }
        feeder.join()
        println("$count of 120 pictures, the oldest ${oldest / 1_000_000} ms late")
        assertTrue(count in 20..80, "$count pictures")
        assertTrue(oldest < 900_000_000, "${oldest / 1_000_000} ms late")
        assertTrue(!broken, "after a gap comes a keyframe")
        assertTrue(generateSequence { stage.got.poll() }.any { it == "keyframe" })
        assertNotNull(viewer)
    }

    /** What the screen of the viewer does all the time: it reads. */
    private fun Viewer.reading(got: (Message) -> Unit = {}) = thread(isDaemon = true) {
        runCatching { runBlocking { receiveEach(got) } }
    }

    @Test
    fun `files go both ways, whole and with their folders, while pictures go on`() {
        val viewer = connect(who = pc.also { guests.add(Guest(it.id, "Desk PC")) })
        val here = Shelf()
        viewer.files.receiver = here::take
        val pictures = java.util.concurrent.atomic.AtomicInteger()
        viewer.reading { if (it is Message.Picture) pictures.incrementAndGet() }
        viewer.send(Message.Open())
        stage.next()
        val large = kotlin.random.Random(1).nextBytes(30_000_000)
        val files = listOf(file("Trip/a.jpg", large), file("Trip/empty", ByteArray(0)), file("b.txt", "b".encodeToByteArray()))
        val feeder = thread(isDaemon = true) {
            repeat(60) {
                stage.outlet!!.picture(System.nanoTime(), it % 20 == 0, ByteArray(50_000))
                Thread.sleep(5)
            }
        }
        var last = 0L
        viewer.files.send(files, Message.Files.Use.Save) { last = it }
        assertEquals(30_000_001, last)
        host.send(files, Message.Files.Use.Paste)
        feeder.join()
        for (shelf in listOf(stage.shelf, here)) {
            assertEquals("done", shelf.end())
            assertEquals(files.map { it.name }, shelf.files.keys.toList())
            assertTrue(large.contentEquals(shelf.files.getValue("Trip/a.jpg").toByteArray()))
            assertEquals("b", shelf.files.getValue("b.txt").toString())
        }
        assertTrue(pictures.get() > 40, "$pictures pictures")
    }

    @Test
    fun `files that don't arrive leave nothing, and say why`() {
        val viewer = paired()
        viewer.files.receiver = Shelf().also { it.limit = 0 }::take
        viewer.reading()
        viewer.send(Message.Open())
        stage.next()
        // No room.
        stage.shelf.limit = 10
        assertEquals("The disk is full.", assertFailsWith<FilesFailed> { viewer.files.send(listOf(file("a", ByteArray(100_000))), Message.Files.Use.Save) }.words)
        assertEquals("The disk is full.", assertFailsWith<FilesFailed> { host.send(listOf(file("a", ByteArray(100))), Message.Files.Use.Save) }.words)
        stage.shelf.limit = Long.MAX_VALUE
        // One that is shorter than it said.
        assertTrue("changed" in assertFailsWith<FilesFailed> { viewer.files.send(listOf(file("a", ByteArray(5), size = 9)), Message.Files.Use.Save) }.words)
        assertEquals("Failed", stage.shelf.end())
        // Stopped by the sender, and by the receiver.
        val endless = FileToSend("a", 1L shl 40) { object : java.io.InputStream() {
            override fun read() = 0
            override fun read(data: ByteArray, at: Int, size: Int) = size
        } }
        val sent = java.util.concurrent.CompletableFuture<Throwable?>()
        val sender = thread { sent.complete(runCatching { viewer.files.send(listOf(endless), Message.Files.Use.Save) }.exceptionOrNull()) }
        Thread.sleep(200)
        sender.interrupt()
        assertTrue((sent.get(5, TimeUnit.SECONDS) as FilesFailed).isStopped)
        assertEquals("Stopped", stage.shelf.end())
        val again = java.util.concurrent.CompletableFuture<Throwable?>()
        val here = Shelf()
        var id = 0
        viewer.files.receiver = { id = it.id; here.take(it) }
        thread { again.complete(runCatching { host.send(listOf(endless), Message.Files.Use.Save) }.exceptionOrNull()) }
        while (here.files.isEmpty()) Thread.sleep(5)
        viewer.files.stopReceiving(id)
        assertTrue((again.get(5, TimeUnit.SECONDS) as FilesFailed).isStopped)
        assertEquals("Stopped", here.end())
        // And the next one works.
        viewer.files.send(listOf(file("a", ByteArray(5))), Message.Files.Use.Save)
        assertEquals("done", stage.shelf.end())
        // The connection goes in the middle.
        val lost = java.util.concurrent.CompletableFuture<Throwable?>()
        thread { lost.complete(runCatching { viewer.files.send(listOf(endless), Message.Files.Use.Save) }.exceptionOrNull()) }
        Thread.sleep(200)
        host.disconnect()
        assertEquals("The connection was lost.", (lost.get(5, TimeUnit.SECONDS) as FilesFailed).words)
        assertEquals("Failed", stage.shelf.end())
    }
}
