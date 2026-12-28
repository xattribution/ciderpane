package app.ciderpane.desktop

import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.desktop.media.SoundDecoder
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.Address
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import java.awt.datatransfer.Clipboard
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Sees and uses a real TV over the network, with CIDERPANE_TV as its address. "Share this TV" must be open there, and someone
 * at it presses Allow when it shows the digits in tv-digits.txt, and takes this PC away again afterward.
 */
class RealTvTest {
    private val address = System.getenv("CIDERPANE_TV")
    private val output = File(System.getenv("CIDERPANE_SHOTS") ?: "build/shots").apply { mkdirs() }
    private val folder = Files.createTempDirectory("tv").toFile()
    private val identity = Identity.create()
    private val log = java.util.concurrent.CopyOnWriteArrayList<String>()
    private lateinit var session: LinkSession

    private fun until(what: String, millis: Long = 15_000, isSo: () -> Boolean): Long {
        val start = System.nanoTime()
        while (!isSo()) {
            check(System.nanoTime() - start < millis * 1_000_000) { "$what didn't happen" }
            Thread.sleep(2)
        }
        return (System.nanoTime() - start) / 1_000_000
    }

    private object Plain : app.ciderpane.core.SecretBox {
        override fun seal(plain: ByteArray) = plain
        override fun open(sealed: ByteArray) = sealed
    }

    @After
    fun tearDown() {
        if (::session.isInitialized) session.close()
        println(log.joinToString("\n"))
        folder.deleteRecursively()
    }

    @Test
    fun `is seen and used with its arrows`() {
        assumeTrue(address != null)
        val place = listOf(Address(address, 47665))
        val key = runBlocking {
            app.ciderpane.link.Viewer.connect(place, identity, LinkSession.thisPc(), null).use { viewer ->
                assertEquals(Kind.Tv.word, viewer.host.kind)
                viewer.pair { digits -> File(output, "tv-digits.txt").writeText(digits) }
                viewer.hostKey
            }
        }
        val asked = System.nanoTime()
        session = LinkSession(
            Device(kind = Kind.Tv, name = "TV", addresses = place, key = key), identity, Settings(File(folder, "s"), File(folder, "Downloads")),
            LastPictures(folder, Plain), ClipboardBridge(Clipboard("test"), { 0 }, log::add), false, { emptyList() }, {}, { log += it },
        )
        until("the picture", 20_000) { session.state.value is LinkState.Live }
        log += "live after ${(System.nanoTime() - asked) / 1_000_000} ms at ${session.surface.size}"
        Thread.sleep(1500)
        // How long from an arrow here to the next picture here, and how many come while it moves.
        val waits = List(12) {
            val before = session.pictureCount
            session.action(if (it % 2 == 0) Message.Action.DOWN else Message.Action.UP)
            until("a new picture", 3000) { session.pictureCount > before }.also { Thread.sleep(400) }
        }
        log += "arrow to picture, in ms: ${waits.sorted()}"
        val start = System.nanoTime()
        val first = session.pictureCount
        repeat(30) {
            session.action(if (it % 2 == 0) Message.Action.DOWN else Message.Action.UP)
            Thread.sleep(100)
        }
        log += "%.0f pictures a second".format((session.pictureCount - first) * 1e9 / (System.nanoTime() - start))
        assertTrue(session.state.value is LinkState.Live)
        session.close()
        listen(place, key)
    }

    /** What plays there, if anything does: how loud, how high in each ear, and whether all of it comes. */
    private fun listen(place: List<Address>, key: String) = runBlocking(kotlinx.coroutines.Dispatchers.IO) {
        val pcm = java.io.ByteArrayOutputStream()
        val times = ArrayList<Long>()
        SoundDecoder(SoundFormat.Opus).use { decoder ->
            app.ciderpane.link.Viewer.connect(place, identity, LinkSession.thisPc(), key).use { viewer ->
                viewer.send(Message.Open(fps = 60, mbps = 10, keyboard = true))
                kotlinx.coroutines.withTimeoutOrNull(9_000) {
                    viewer.receiveEach { message ->
                        if (message !is Message.Sound) return@receiveEach
                        times += message.timeUs
                        decoder.decode(message.data)?.let(pcm::writeBytes)
                    }
                }
            }
        }
        val gaps = times.zipWithNext { a, b -> (b - a) / 1000 }
        log += "${times.size} parts of sound in 9 s, at most ${gaps.maxOrNull()} ms apart"
        val samples = java.nio.ByteBuffer.wrap(pcm.toByteArray()).order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val all = samples.remaining() / 2
        log += "loudest in each second: ${(0 until all).chunked(48_000).map { second -> second.maxOf { kotlin.math.abs(samples[it * 2].toInt()) } }}"
        val start = (0 until all).firstOrNull { kotlin.math.abs(samples[it * 2].toInt()) > 700 }?.plus(24_000) ?: return@runBlocking
        if (start + 96_000 >= all) return@runBlocking
        fun pitch(ear: Int) = (start + 1 until start + 96_000).count { samples[(it - 1) * 2 + ear] < 0 && samples[it * 2 + ear] >= 0 } / 2.0
        log += "left ${pitch(0)} Hz, right ${pitch(1)} Hz"
    }
}
