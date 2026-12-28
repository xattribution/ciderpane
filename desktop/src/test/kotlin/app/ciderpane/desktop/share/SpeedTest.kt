package app.ciderpane.desktop.share

import app.ciderpane.core.DecoderEvents
import app.ciderpane.core.Device
import app.ciderpane.core.DeviceLink
import app.ciderpane.core.Kind
import app.ciderpane.core.PictureDecoder
import app.ciderpane.core.Speaker
import app.ciderpane.desktop.LinkSession
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.VideoSurface
import app.ciderpane.link.Address
import app.ciderpane.link.Guest
import app.ciderpane.link.GuestBook
import app.ciderpane.link.Host
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.Screen
import app.ciderpane.link.Stage
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import java.awt.Color
import java.awt.EventQueue
import java.awt.Graphics
import java.awt.Toolkit
import java.net.InetAddress
import java.util.concurrent.ConcurrentLinkedQueue
import javax.swing.JPanel
import javax.swing.JWindow
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue

/**
 * How many pictures a second get through, and how long after a change here the viewer has it: this PC viewed by itself over
 * its own loopback, with a small window that moves. With CIDERPANE_SPEED, a list of size@fps@mbps, and @mbps again for a
 * network that carries no more than that. Nothing of the screen is kept.
 */
class SpeedTest {
    private val wanted = System.getenv("CIDERPANE_SPEED")

    /** Stripes that move with every turn, and in the corner a square that is black or white. */
    private class Moving : JPanel() {
        @Volatile var turn = 0
        @Volatile var isLight = false
        override fun paintComponent(g: Graphics) {
            for (x in 0 until width step 8) for (y in 0 until height step 40) {
                g.color = Color.getHSBColor(((x * 7 + y * 3) % 256) / 256f, 0.7f, if ((x / 8 + y / 40 + turn) % 3 == 0) 0.9f else 0.4f)
                g.fillRect((x + turn * 4) % width, y, 8, 40)
            }
            g.color = if (isLight) Color.WHITE else Color.BLACK
            g.fillRect(0, 0, SQUARE, SQUARE)
        }
    }

    private fun List<Double>.at(part: Double) = if (isEmpty()) Double.NaN else sorted()[((size - 1) * part).toInt()]

    /** Passes everything on to [port], but from there no more than [mbps]. With as little waiting in between as a real network. */
    private class SlowNetwork(port: Int, private val mbps: Int) : AutoCloseable {
        private val server = java.net.ServerSocket(0, 1, InetAddress.getLoopbackAddress()).apply { receiveBufferSize = 32 shl 10 }
        private val sockets = java.util.concurrent.CopyOnWriteArrayList<java.net.Socket>()
        val port get() = server.localPort

        init {
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val near = server.accept().also { it.tcpNoDelay = true; it.sendBufferSize = 32 shl 10; sockets += it }
                        val far = java.net.Socket().also { it.receiveBufferSize = 32 shl 10; it.tcpNoDelay = true; it.connect(java.net.InetSocketAddress(InetAddress.getLoopbackAddress(), port)); sockets += it }
                        thread(isDaemon = true) { runCatching { near.getInputStream().copyTo(far.getOutputStream()) } }
                        thread(isDaemon = true) {
                            runCatching {
                                val part = ByteArray(8 shl 10)
                                var free = System.nanoTime()
                                while (true) {
                                    val count = far.getInputStream().read(part)
                                    if (count < 0) break
                                    near.getOutputStream().write(part, 0, count)
                                    free = maxOf(free, System.nanoTime() - 2_000_000) + count * 8_000L / mbps
                                    while (System.nanoTime() < free) Thread.onSpinWait()
                                }
                            }
                        }
                    }
                }
            }
        }

        override fun close() {
            server.close()
            sockets.forEach { it.close() }
        }
    }

    private fun measure(size: Int, fps: Int, mbps: Int, network: Int?): String {
        val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
        val log = ConcurrentLinkedQueue<String>()
        val there = Identity.create()
        val here = Identity.create()
        val stage = object : Stage {
            override fun hello() = Message.Hello(name = "this PC", kind = "pc", abilities = PcScreen.abilities)
            override fun displays() = PcDisplay.all().described()
            override fun open(request: Message.Open, outlet: Outlet): Screen = PcScreen(request, outlet, null, {}, log::add)
        }
        val host = Host(there, 0, GuestBook(java.io.File(folder, "guests")).apply { add(Guest(here.id, "test")) }, stage, what = "PC", at = InetAddress.getLoopbackAddress(), log = log::add)
        host.start()
        lateinit var panel: Moving
        lateinit var window: JWindow
        EventQueue.invokeAndWait {
            panel = Moving()
            window = JWindow().apply { focusableWindowState = false; isAlwaysOnTop = true; contentPane.add(panel); setBounds(60, 60, 640, 400); isVisible = true }
        }
        val display = PcDisplay.all().first()
        val perPoint = window.graphicsConfiguration.defaultTransform.scaleX
        val seen = ConcurrentLinkedQueue<Pair<Long, Boolean>>()
        val delays = ConcurrentLinkedQueue<Double>()
        val shownAt = ConcurrentLinkedQueue<Long>()
        var bytes = 0L
        lateinit var surface: VideoSurface
        val small = Surface.makeRasterN32Premul(4, 4)
        var last: Boolean? = null
        val pictures = androidx.compose.runtime.mutableIntStateOf(0)
        surface = VideoSurface {
            val now = System.nanoTime()
            val (width, height) = surface.size ?: return@VideoSurface
            val scale = width.toDouble() / display.area.width
            val at = ((60 + SQUARE / 2) * perPoint * scale).toFloat()
            surface.draw(small.canvas, Rect.makeXYWH(-at, -at, width.toFloat(), height.toFloat()))
            val isLight = small.makeImageSnapshot().use(Bitmap::makeFromImage).use { it.getColor(1, 1) and 0xFF > 128 }
            if (isLight != last) { last = isLight; seen += now to isLight }
            shownAt += now
            pictures.intValue++
        }
        lateinit var viewer: androidx.compose.ui.awt.ComposeWindow
        val drawn = java.util.concurrent.atomic.AtomicInteger()
        EventQueue.invokeAndWait {
            viewer = androidx.compose.ui.awt.ComposeWindow().apply {
                focusableWindowState = false
                setBounds(760, 60, 1000, 460)
                setContent {
                    androidx.compose.foundation.Canvas(androidx.compose.ui.Modifier.fillMaxSize()) {
                        pictures.intValue
                        drawIntoCanvas { surface.draw(it.nativeCanvas, Rect.makeWH(this.size.width, this.size.width * 9 / 21)) }
                        drawn.incrementAndGet()
                    }
                }
                isVisible = true
            }
        }
        val decoder = { events: DecoderEvents ->
            val inner = HevcDecoder(object : DecoderEvents by events {
                override fun decoded(rtpTimestamp: Long) {
                    delays += (System.nanoTime() / 1000 - rtpTimestamp) / 1000.0
                    events.decoded(rtpTimestamp)
                }
            }, surface, log = log::add)
            object : PictureDecoder by inner {
                override fun decode(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean, width: Int, height: Int): Boolean {
                    bytes += annexB.size
                    return inner.decode(annexB, rtpTimestamp, isKeyframe, width, height)
                }
            }
        }
        val silent = object : Speaker { override fun play(packet: ByteArray, timestamp: UInt) = Unit; override fun close() = Unit }
        val slow = network?.let { SlowNetwork(host.boundPort, it) }
        val device = Device(kind = Kind.Pc, name = "this PC", addresses = listOf(Address("127.0.0.1", slow?.port ?: host.boundPort)), key = there.id)
        val link = DeviceLink(device, here, LinkSession.thisPc(), { Message.Open(size = size, fps = fps, mbps = mbps, sound = false, keyboard = true) }, decoder, silent, log = log::add)
        val changes = ArrayList<Pair<Long, Boolean>>()
        var paints = 0
        var isOver = false
        val mover = thread(isDaemon = true) {
            var changeAt = 0L
            while (!isOver) {
                val now = System.nanoTime()
                val isChange = now > changeAt
                if (isChange) { changeAt = now + 90_000_000 + (Math.random() * 30_000_000).toLong(); panel.isLight = !panel.isLight }
                panel.turn++
                val light = panel.isLight
                EventQueue.invokeAndWait { panel.paintImmediately(0, 0, panel.width, panel.height); Toolkit.getDefaultToolkit().sync() }
                if (isChange) synchronized(changes) { changes += System.nanoTime() to light }
                paints++
                Thread.sleep(0, 500_000)
            }
        }
        try {
            val end = System.nanoTime() + 6_000_000_000
            while (shownAt.size < 30 && System.nanoTime() < end) Thread.sleep(10)
            Thread.sleep(500)
            delays.clear(); shownAt.clear(); synchronized(changes) { changes.clear() }; seen.clear(); bytes = 0; paints = 0; drawn.set(0)
            val start = System.nanoTime()
            Thread.sleep(5000)
            val seconds = (System.nanoTime() - start) / 1e9
            val shown = shownAt.toList()
            val steps = shown.zipWithNext { a, b -> (b - a) / 1e6 }
            val late = synchronized(changes) { changes.toList() }.mapNotNull { (at, light) -> seen.firstOrNull { it.second == light && it.first >= at - 3_000_000 }?.let { (it.first - at) / 1e6 }?.takeIf { it < 85 } }
            return "%4d@%3d@%3d%s: drawn %5.1f/s, shown %5.1f/s, decoded %5.1f/s, step p50 %.1f p95 %.1f p99 %.1f ms | captured to decoded p50 %.1f p95 %.1f ms | change to shown p50 %.1f p95 %.1f ms (%d) | %.0f Mbps, painted %.0f/s".format(
                size, fps, mbps, network?.let { " through $it" }.orEmpty(), drawn.get() / seconds, shown.size / seconds, delays.size / seconds, steps.at(.5), steps.at(.95), steps.at(.99), delays.toList().at(.5), delays.toList().at(.95),
                late.at(.5), late.at(.95), late.size, bytes * 8 / seconds / 1e6, paints / seconds,
            ) + log.filter { "keep up" in it || "fail" in it || "can't" in it }.take(4).joinToString("") { "\n    $it" }
        } finally {
            isOver = true
            mover.join(1000)
            runBlocking { link.closeAndWait() }
            host.close()
            slow?.close()
            EventQueue.invokeAndWait { window.dispose(); viewer.dispose() }
            surface.close()
            folder.deleteRecursively()
        }
    }

    @Test
    fun `how fast it is`() {
        assumeTrue(wanted != null)
        val lines = wanted!!.split(",").map { one -> one.split("@").map(String::toInt).let { measure(it[0], it[1], it[2], it.getOrNull(3)) } }
        println(lines.joinToString("\n", "SPEED\n"))
        assertTrue(lines.none { "NaN" in it }, lines.joinToString("\n"))
    }

    private companion object { const val SQUARE = 48 }
}
