package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.Guest
import app.ciderpane.link.GuestBook
import app.ciderpane.link.Host
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.Screen
import app.ciderpane.link.Stage
import java.io.File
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
import kotlin.test.assertNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class DeviceLinkTest {
    private val folder: File = Files.createTempDirectory("device-link").toFile()
    private val got = LinkedBlockingQueue<String>()
    private val here = InetAddress.getLoopbackAddress()

    private val stage = object : Stage {
        override fun hello() = Message.Hello(name = "TV", kind = "tv")
        override fun displays() = emptyList<Message.Display>()
        override fun open(request: Message.Open, outlet: Outlet): Screen {
            got += "open"
            outlet.stream("h265", 1920, 1080)
            outlet.picture(1, true, ByteArray(10))
            return object : Screen {
                override fun touch(touch: Message.Touch) = Unit
                override fun pointer(pointer: Message.Pointer) = Unit
                override fun scroll(scroll: Message.Scroll) = Unit
                override fun key(key: Message.Key) = Unit
                override fun text(text: String) = Unit
                override fun action(action: String) = Unit
                override fun clipboard(text: String) = Unit
                override fun keyframe() { got += "keyframe" }
                override fun fallingBehind() = Unit
                override fun close() { got += "close" }
            }
        }
    }

    /** Stands between the two, so that the connection can be cut. */
    private inner class Wire(private val to: Int) : AutoCloseable {
        private val server = ServerSocket(0, 5, here)
        private val open = CopyOnWriteArrayList<Socket>()
        val port get() = server.localPort

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val near = server.accept()
                        val far = Socket(here, to)
                        open += listOf(near, far)
                        for ((from, into) in listOf(near to far, far to near)) thread(isDaemon = true) { runCatching { from.getInputStream().copyTo(into.getOutputStream()) } }
                    }
                }
            }
        }

        fun cut() = open.forEach { it.close() }.also { open.clear() }
        override fun close() { server.close(); cut() }
    }

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    private fun next(): String? = got.poll(6, TimeUnit.SECONDS)

    /** A phone in a pocket must not ask a TV for pictures again and again. */
    @Test
    fun `a connection that is lost out of sight comes back only when it is looked at`() {
        val tv = Identity.create()
        val phone = Identity.create()
        val guests = GuestBook(File(folder, "guests.json")).apply { add(Guest(phone.id, "Phone")) }
        Host(tv, 0, guests, stage, at = here, log = {}).use { host ->
            host.start()
            Wire(host.boundPort).use { wire ->
                val link = DeviceLink(
                    Device(kind = Kind.Tv, name = "TV", addresses = listOf(Address("127.0.0.1", wire.port)), key = tv.id), phone, Message.Hello(name = "Phone", kind = "phone"),
                    request = { Message.Open() },
                    decoder = { events ->
                        object : PictureDecoder {
                            override fun decode(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean, width: Int, height: Int): Boolean = true.also { events.decoded(rtpTimestamp) }
                            override fun restart() = Unit
                            override fun close() = Unit
                        }
                    },
                    speaker = object : Speaker {
                        override fun play(packet: ByteArray, timestamp: UInt) = Unit
                        override fun close() = Unit
                    },
                    find = { emptyList() }, onHello = {}, log = {},
                )
                link.use {
                    fun live() = runBlocking { withTimeout(8000) { link.state.first { it is LinkState.Live } } }
                    assertEquals("open", next())
                    live()
                    link.pause()
                    assertEquals("close", next())
                    wire.cut()
                    assertNull(got.poll(4, TimeUnit.SECONDS))
                    link.ask()
                    assertEquals("open", next())
                    live()
                    // Looked at, it comes back by itself.
                    wire.cut()
                    assertEquals("close", next())
                    assertEquals("open", next())
                }
            }
        }
    }
}
