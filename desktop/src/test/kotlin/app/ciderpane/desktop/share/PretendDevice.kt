package app.ciderpane.desktop.share

import app.ciderpane.link.FileSink
import app.ciderpane.link.GuestBook
import app.ciderpane.link.Host
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.PinBook
import app.ciderpane.link.Screen
import app.ciderpane.link.Stage
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferInt
import java.io.File
import java.io.OutputStream
import java.net.InetAddress
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.test.Test
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.AV_PKT_FLAG_KEY
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_packet
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_frame
import org.bytedeco.ffmpeg.global.avutil.AV_PICTURE_TYPE_I
import org.bytedeco.ffmpeg.global.avutil.AV_PICTURE_TYPE_NONE
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGR0
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_get_buffer
import org.bytedeco.ffmpeg.global.avutil.av_frame_make_writable
import org.bytedeco.ffmpeg.global.avutil.av_make_q
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.Pointer
import org.junit.Assume.assumeTrue

/**
 * A device to look at from an emulator, which reaches it at 10.0.2.2, with nothing private on its screen. It draws what it is told.
 * CIDERPANE_PRETEND says for how many seconds, and as what: `120 pc`, `120 phone`, `120 tv` or `120 all`. Its PIN is 4821.
 * With CIDERPANE_PRETEND_SPEED a PC is a large screen that moves as often as it is asked to, to see how a device keeps up.
 */
class PretendDevice {
    private val isSpeed = System.getenv("CIDERPANE_PRETEND_SPEED") != null
    private val told = File(System.getenv("CIDERPANE_BUILD_DIR") ?: ".", "pretend.log")

    @Test
    fun `is there for a while`() {
        val (seconds, kind) = (System.getenv("CIDERPANE_PRETEND") ?: "").split(' ').takeIf { it.size == 2 } ?: return assumeTrue(false)
        val folder = kotlin.io.path.createTempDirectory("ciderpane").toFile()
        told.writeText("")
        val hosts = mapOf("pc" to 47675, "phone" to 47676, "tv" to 47677).filterKeys { it == kind || kind == "all" }.map { (kind, port) ->
            val pin = PinBook(File(folder, "pin-$kind"), { it }, { it }).also { it.set("4821") }
            Host(Identity.create(), port, GuestBook(File(folder, "guests-$kind")), Pretend(kind), pin, kind, InetAddress.getLoopbackAddress()) { say(it) }.also { it.start() }
        }
        Thread.sleep(seconds.toLong() * 1000)
        hosts.forEach { it.close() }
        folder.deleteRecursively()
    }

    @Synchronized
    private fun say(words: String) = told.appendText(words + "\n")

    private inner class Pretend(val kind: String) : Stage {
        val isPc = kind == "pc"
        val name = mapOf("pc" to "Office PC", "phone" to "Galaxy Fold", "tv" to "Living room")[kind]!!
        override fun hello() = Message.Hello(name = name, kind = kind, abilities = if (isPc) listOf("sound", "pointer", "keyboard", "files", "clipboard") else listOf("back", "home", "recents"))
        override fun displays() = if (isPc) listOf(Message.Display(1, "Left", 2560, 1440, 96), Message.Display(2, "Right", 1920, 1200, 96)) else listOf(Message.Display(0, name, 1080, 2520, 420))
        /** Only counts them. */
        override fun receive(files: Message.Files) = object : FileSink {
            private val sum = MessageDigest.getInstance("MD5")
            override fun next(file: Message.Files.File): OutputStream = DigestOutputStream(OutputStream.nullOutputStream(), sum)
            override fun done() = say("files ${files.files.map { "${it.name} ${it.size}" }} ${sum.digest().joinToString("") { "%02x".format(it) }}")
            override fun undo(why: Message.FilesEnd) = say("no files: $why")
        }

        override fun open(request: Message.Open, outlet: Outlet): Screen {
            say("open $request")
            val (w, h) = when {
                kind == "phone" -> 1080 to 2520
                kind == "tv" -> 1920 to 1080
                isSpeed -> 3840 to 1620
                request.display == 2 -> 1920 to 1200
                else -> 2560 to 1440
            }
            return Drawn(kind, w, h, if (isSpeed) request.fps else 0, outlet)
        }
    }

    private inner class Drawn(val kind: String, val width: Int, val height: Int, /** Or 0 for a slow one that shows what it is told. */ val fps: Int, val outlet: Outlet) : Screen {
        private val wantsKeyframe = AtomicBoolean(true)

        @Volatile
        private var isOver = false
        private val marks = java.util.Collections.synchronizedList(ArrayList<Pair<Float, Float>>())

        @Volatile
        private var last = ""

        private fun note(words: String) {
            say(words)
            last = words
        }

        private val stream = outlet.stream("h265", width, height)
        private val drawing = thread(name = "pretend") { run() }

        private fun draw(g: Graphics2D) {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = mapOf("pc" to Color(0x1D4E5F), "phone" to Color(0x2C3E2F), "tv" to Color(0x20232A))[kind]
            g.fillRect(0, 0, width, height)
            g.font = Font("Segoe UI", Font.PLAIN, 34)
            if (kind == "pc") {
                g.color = Color(0xE9EEF0); g.fillRect(300, 220, 1100, 700)
                g.color = Color(0x34434A); g.fillRect(300, 220, 1100, 56); g.fillRect(0, height - 72, width, 72)
                g.color = Color.WHITE; g.drawString("Report", 324, 260)
                g.color = Color.BLACK
                for (line in 0..9) g.fillRect(340, 330 + line * 54, 980 - line % 3 * 160, 10)
            } else {
                val columns = if (kind == "tv") 6 else 4
                for (at in 0 until columns * 3) {
                    g.color = Color.getHSBColor(at / 18f, 0.45f, 0.75f)
                    val cell = width / columns
                    g.fillRoundRect(at % columns * cell + cell / 8, height / 4 + at / columns * cell, cell * 3 / 4, cell * 3 / 4, 40, 40)
                }
            }
            g.color = Color.WHITE
            g.drawString(last.take(60), 60, 90)
            g.stroke = BasicStroke(5f)
            synchronized(marks) { marks.takeLast(60) }.forEach { (x, y) -> g.drawOval((x * width).toInt() - 14, (y * height).toInt() - 14, 28, 28) }
        }

        private fun run() {
            val codec = avcodec_find_encoder_by_name("hevc_nvenc")
            val context = avcodec_alloc_context3(codec)
            context.width(width); context.height(height); context.pix_fmt(AV_PIX_FMT_BGR0)
            context.time_base(av_make_q(1, 1_000_000)); context.framerate(av_make_q(30, 1)); context.max_b_frames(0); context.gop_size(-1); context.bit_rate(12_000_000)
            val options = AVDictionary(null as Pointer?)
            mapOf("preset" to "p4", "tune" to "ull", "zerolatency" to "1", "delay" to "0", "forced-idr" to "1", "rgb_mode" to "yuv420").forEach { (name, value) -> av_dict_set(options, name, value, 0) }
            check(avcodec_open2(context, codec, options) >= 0) { "no encoder" }
            val frame = av_frame_alloc()
            frame.width(width); frame.height(height); frame.format(AV_PIX_FMT_BGR0)
            av_frame_get_buffer(frame, 0)
            val packet = av_packet_alloc()
            val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
            val pixels = (image.raster.dataBuffer as DataBufferInt).data
            if (kind == "pc") outlet.send(Message.Cursor(stream, true, 0.3f, 0.4f, arrow()))
            var dueAt = System.nanoTime()
            var turn = 0
            while (!isOver) {
                val timeUs = System.nanoTime() / 1000
                if (fps == 0 || turn == 0) image.createGraphics().also(::draw).dispose()
                av_frame_make_writable(frame)
                val row = frame.linesize(0) / 4
                IntPointer(frame.data(0)).let { to ->
                    val moving = if (fps == 0 || turn == 0) 0 until height else 1000 until 1400
                    for (y in moving) {
                        if (fps > 0) for (x in 0 until 1200) pixels[y * width + x] = if ((x + turn * 8) / 60 % 2 == 0) 0xE8E8E8 else (x * 200 / 1200) shl 16
                        to.position(y.toLong() * row).put(pixels, y * width, width)
                    }
                }
                turn++
                frame.pts(timeUs)
                frame.pict_type(if (wantsKeyframe.getAndSet(false)) AV_PICTURE_TYPE_I else AV_PICTURE_TYPE_NONE)
                avcodec_send_frame(context, frame)
                while (avcodec_receive_packet(context, packet) >= 0) {
                    outlet.picture(timeUs, packet.flags() and AV_PKT_FLAG_KEY != 0, ByteArray(packet.size()).also { packet.data().get(it) })
                    av_packet_unref(packet)
                }
                if (fps == 0) {
                    Thread.sleep(25)
                } else {
                    dueAt = maxOf(dueAt + 1_000_000_000L / fps, System.nanoTime() - 20_000_000)
                    val wait = dueAt - System.nanoTime()
                    if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
                }
            }
            avcodec_free_context(context)
        }

        private fun arrow(): Message.Cursor.Shape {
            val image = BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB)
            image.createGraphics().apply {
                val shape = java.awt.Polygon(intArrayOf(1, 1, 6, 10, 14, 10, 17), intArrayOf(1, 23, 18, 27, 25, 17, 17), 7)
                color = Color.WHITE; fill(shape)
                color = Color.BLACK; draw(shape)
            }
            val rgba = ByteArray(32 * 32 * 4)
            for (at in 0 until 32 * 32) {
                val argb = image.getRGB(at % 32, at / 32)
                for ((offset, shift) in listOf(16, 8, 0, 24).withIndex()) rgba[at * 4 + offset] = (argb shr shift).toByte()
            }
            return Message.Cursor.Shape(32, 32, 1, 1, 1f, rgba)
        }

        override fun touch(touch: Message.Touch) {
            note("touch ${touch.finger} ${touch.phase} %.3f %.3f".format(touch.x, touch.y))
            marks += touch.x to touch.y
        }

        override fun pointer(pointer: Message.Pointer) {
            note("pointer ${pointer.buttons} %.3f %.3f".format(pointer.x, pointer.y))
            if (pointer.buttons != 0) marks += pointer.x to pointer.y
        }

        override fun scroll(scroll: Message.Scroll) = note("scroll %.2f %.2f".format(scroll.dx, scroll.dy))
        override fun key(key: Message.Key) = note("key ${key.usage.toString(16)} ${key.isDown} ${key.modifiers}")
        override fun text(text: String) = note("text $text")
        override fun action(action: String) = note("action $action")
        override fun clipboard(text: String) = note("clipboard $text")
        override fun keyframe() = wantsKeyframe.set(true)
        override fun fallingBehind() = Unit
        override fun close() {
            say("closed")
            isOver = true
            drawing.join()
        }
    }
}
