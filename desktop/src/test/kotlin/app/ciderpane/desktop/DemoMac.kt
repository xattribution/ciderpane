package app.ciderpane.desktop

import app.ciderpane.desktop.media.TestVideo
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.testing.ScriptedMac
import dev.sebastiano.geppetto.session.testing.ScriptedMacServer
import dev.sebastiano.geppetto.session.testing.ScriptedMediaPath
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TcpByteStream
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import kotlin.time.Duration.Companion.milliseconds

/**
 * A pretend Mac on this PC. It speaks the real protocol over TCP and UDP, makes a display of the size
 * asked for, and sends it as real HEVC. The display shows what the Mac received.
 */
class DemoMac(consoleUser: String? = null, private val fixedPort: Int = 0) : AutoCloseable {
    private val media = ScriptedMediaPath(pictureInterval = 33.milliseconds, answersSender = fixedPort != 0).also { it.video = ::picture }
    private val options = ScriptedMac.Options(
        username = USER, password = PASSWORD, name = "Studio", securityTypes = listOf(30, 33, 36, 35), consoleUser = consoleUser,
    ).let { it.copy(highPerformance = it.highPerformance.copy(ports = media.namedPorts, layoutDelay = 700.milliseconds)) }
    private var server = ScriptedMacServer(options, fixedPort) { mac -> mac.onMediaStreamStarted = media::start }

    init {
        server.transport.onFailure = { println("the pretend Mac gave up: ${it.javaClass.simpleName} ${it.message?.take(120)} at ${it.stackTrace.firstOrNull { line -> "geppetto" in line.className }}") }
    }

    @Volatile
    private var isDown = false

    /** Goes to this Mac, whatever the address. */
    val connector = HighPerformanceSession.Connector { _ ->
        if (isDown) throw dev.sebastiano.geppetto.session.transport.TransportException.Unreachable("down")
        HighPerformanceSession.Connected(TcpByteStream.connect(Endpoint("127.0.0.1", server.port.toUShort())), media.transport)
    }

    /** Vanishes from the network, as when Wi-Fi drops, and comes back after [away]. */
    fun drop(away: Long) {
        isDown = true
        media.stopMedia()
        server.close()
        Thread.sleep(away)
        server = ScriptedMacServer(options, fixedPort) { mac -> mac.onMediaStreamStarted = media::start }
        isDown = false
    }

    val received: List<ScriptedMac.Received> get() = runCatching { server.transport.latest.record { it.messages.toList() } }.getOrDefault(emptyList())

    val sentPictures get() = media.sent
    val acknowledged get() = media.acknowledgements

    /** The files on it, by path. */
    val disk get() = server.transport.latest.disk

    fun lock(folder: String) = server.transport.latest.lockedFolders.add(folder)

    /** Whoever holds the mouse button starts dragging these files. False when nobody does. */
    fun drag(vararg paths: String) = server.transport.latest.beginDrag(paths.toList(), ByteArray(0))

    /** Copies [text] on the Mac, as its user would. */
    fun copy(text: String) {
        val mac = server.transport.latest
        mac.pasteboard = listOf(ClipboardItem(mapOf(ClipboardItem.PLAIN_TEXT to text.encodeToByteArray())))
        mac.sendStatus(2)
    }

    /** How far it got, for a failed test. */
    override fun toString() = "streams ${media.streamCount}, pictures sent ${sentPictures.size}, acknowledged ${acknowledged.size}, keyframes asked for ${media.keyframeRequests}, last one ${keyframeSize / 1024} KB, received ${received.map { it.toString().take(60) }.takeLast(8)}"

    private var video: TestVideo? = null
    private var tick = 0
    private var keyframeSize = 0

    private fun picture(wantsKeyframe: Boolean): ByteArray? = try {
        makePicture(wantsKeyframe)
    } catch (error: Throwable) {
        // On the sender's thread it would vanish without a word.
        error.printStackTrace()
        null
    }

    private fun makePicture(wantsKeyframe: Boolean): ByteArray? {
        val screen = runCatching { server.transport.latest.media { it.screens.firstOrNull() } }.getOrNull() ?: return null
        val width = screen.pixelWidth.toInt()
        val height = screen.pixelHeight.toInt()
        val isNew = video?.let { it.width != width || it.height != height } ?: true
        if (isNew) {
            video?.close()
            video = TestVideo(width, height)
        }
        val pixels = paint(width, height, width.toDouble() / screen.pointWidth.toInt(), tick++)
        return video!!.encode(wantsKeyframe || isNew, pixels).bytes.also { if (wantsKeyframe || isNew) keyframeSize = it.size }
    }

    private fun paint(width: Int, height: Int, scale: Double, tick: Int): IntArray {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.color = Color(0x2F6F8F)
        g.fillRect(0, 0, width, height)
        g.scale(scale, scale)
        val w = (width / scale).toInt()
        val h = (height / scale).toInt()
        g.color = Color(0x3B7F9F)
        g.fillOval(w / 2, h / 4, w, w)
        g.color = Color(0xF2F2F2)
        g.fillRect(0, 0, w, 24)
        g.color = Color(0x1A1A1A)
        g.font = Font("Segoe UI", Font.BOLD, 13)
        g.drawString("Finder", 16, 17)
        g.font = Font("Segoe UI", Font.PLAIN, 13)
        g.drawString("File    Edit    View    Go    Window    Help", 74, 17)
        g.drawString("$w × $h at ${scale.toInt()}x", w - 130, 17)
        g.color = Color.WHITE
        g.fillRoundRect(60, 70, 560, 330, 20, 20)
        listOf(0xFF5F57, 0xFEBC2E, 0x28C840).forEachIndexed { i, c -> g.color = Color(c); g.fillOval(76 + i * 20, 84, 12, 12) }
        g.color = Color(0x1A1A1A)
        g.drawString("What the Mac received", 270, 95)
        g.font = Font("Consolas", Font.PLAIN, 14)
        val words = received.filter { it is ScriptedMac.Received.Key || it.toString().let { text -> "ointer" in text || "croll" in text } }.takeLast(12)
        words.forEachIndexed { i, message -> g.drawString(message.toString().take(64), 80, 130 + i * 21) }
        g.color = Color(0xE6E6E6)
        g.fillRoundRect(w / 2 - 180, h - 72, 360, 58, 24, 24)
        listOf(0x2F80ED, 0x27AE60, 0xEB5757, 0x9B51E0, 0xF2994A).forEachIndexed { i, c -> g.color = Color(c); g.fillRoundRect(w / 2 - 164 + i * 68, h - 65, 44, 44, 12, 12) }
        // Something that always moves, so a frozen picture shows.
        g.color = Color.WHITE
        g.fillRect((tick * 6) % w, h - 6, 60, 6)
        g.dispose()
        return (image.raster.dataBuffer as DataBufferInt).data
    }

    override fun close() {
        server.close()
        media.close()
        video?.close()
    }

    companion object {
        const val USER = "tester"
        const val PASSWORD = "s3cret"
    }
}
