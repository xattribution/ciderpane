package app.ciderpane.android.share

import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import app.ciderpane.android.helper.IHelper
import app.ciderpane.link.Message
import app.ciderpane.link.Message.Touch.Phase
import app.ciderpane.link.Outlet
import app.ciderpane.link.Screen
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * This phone's screen, through scrcpy. Everything about scrcpy 5.2's own way of talking stays in here:
 * it changes from version to version, and no viewer ever sees it.
 */
class ScrcpyScreen(
    private val helper: IHelper,
    private val request: Message.Open,
    private val outlet: Outlet,
    /** A TV's sound, where that is allowed. scrcpy can't hear it on all of them. */
    ownSound: OwnSound?,
    private val log: (String) -> Unit,
) : Screen {
    private val lock = Any()
    private var isClosed = false
    private var mbps = request.mbps.coerceIn(LEAST_MBPS, 100)
    private lateinit var run: Run
    private var width = 0
    private var height = 0
    private val lostAt = ArrayDeque<Long>()

    /** Where each finger is that is down now. */
    private val fingers = HashMap<Int, Pair<Float, Float>>()
    private val keyboard = HidKeyboard()
    private var lastClipboard: String? = null

    private val ownSound = if (request.sound) ownSound?.listen(outlet::sound) else null
    private val hasSound = request.sound && this.ownSound == null

    init {
        try {
            synchronized(lock) { run = Run() }
        } catch (failure: Exception) {
            this.ownSound?.close()
            throw failure
        }
    }

    /** One start of scrcpy. */
    private inner class Run {
        private val startedAt = System.nanoTime()
        private val sockets: Array<ParcelFileDescriptor>
        private val writer = Executors.newSingleThreadExecutor { Thread(it, "scrcpy control").apply { isDaemon = true } }
        private val output: DataOutputStream

        init {
            val sockets = helper.open(
                arrayOf(
                    "log_level=info", "send_device_meta=false", "cleanup=true", "power_on=true", "keep_active=true", "clipboard_autosync=true",
                    "display_id=${request.display}", "video_codec=h265", "max_size=${request.size.coerceIn(0, 4096)}", "max_fps=${request.fps.coerceIn(10, 240)}",
                    "video_bit_rate=${mbps * 1_000_000}", "audio=$hasSound", "audio_codec=${if (OpusSound.isBuiltIn) "opus" else "raw"}", "audio_bit_rate=128000",
                ).let { if (hasSound) it else it.filterNot { option -> option.startsWith("audio_") }.toTypedArray() },
            )
            // The readers close theirs, so what ends them has its own.
            this.sockets = Array(sockets.size) { sockets[it].dup() }
            val video = sockets.first()
            val control = sockets.last()
            output = DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(control.dup()).buffered())
            thread(name = "scrcpy video", isDaemon = true) { read(video, ::readVideo) { ended(this) } }
            if (hasSound) thread(name = "scrcpy audio", isDaemon = true) { read(sockets[1], ::readAudio) {} }
            thread(name = "scrcpy messages", isDaemon = true) { read(control, ::readMessages) {} }
            if (request.keyboard) send { keyboard.plugIn(this) }
        }

        val ranFor: Long get() = (System.nanoTime() - startedAt) / 1_000_000

        private fun read(from: ParcelFileDescriptor, what: (DataInputStream) -> Unit, then: () -> Unit) {
            try {
                DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(from).buffered(64 shl 10)).use(what)
            } catch (_: IOException) {
                // It has ended.
            }
            then()
        }

        fun send(write: DataOutputStream.() -> Unit) {
            try {
                writer.execute {
                    try {
                        output.write()
                        output.flush()
                    } catch (_: IOException) {
                        // It has ended, which the reader of the picture finds out.
                    }
                }
            } catch (_: RejectedExecutionException) {
                // Too late.
            }
        }

        fun close(endsScrcpy: Boolean) {
            writer.shutdown()
            writer.awaitTermination(300, TimeUnit.MILLISECONDS)
            if (endsScrcpy) runCatching { helper.end() }
            runCatching { output.close() }
            // Without its connections scrcpy ends by itself, also when the helper that started it is gone.
            for (socket in sockets) {
                runCatching { Os.shutdown(socket.fileDescriptor, OsConstants.SHUT_RDWR) }
                runCatching { socket.close() }
            }
        }
    }

    private fun readVideo(input: DataInputStream) {
        val codec = input.readInt()
        if (codec == 0 || codec == 1) throw IOException("no picture")
        var parameters = ByteArray(0)
        while (true) {
            val head = input.readLong()
            val size = input.readInt()
            if (head < 0) {
                // Not a picture but a new size: the flags and width were in the first eight bytes.
                resized((head and 0xFFFFFFFF).toInt(), size)
                continue
            }
            val data = ByteArray(size).also(input::readFully)
            if (head and CONFIG != 0L) {
                parameters = data
                continue
            }
            val isKeyframe = head and KEYFRAME != 0L
            outlet.picture(head and TIME, isKeyframe, if (isKeyframe) parameters + data else data)
        }
    }

    private fun readAudio(input: DataInputStream) {
        val codec = input.readInt()
        if (codec == 0 || codec == 1) return log("this device gives no sound")
        val opus = if (OpusSound.isBuiltIn) null else OpusSound(outlet::sound)
        while (true) {
            val head = input.readLong()
            val data = ByteArray(input.readInt()).also(input::readFully)
            if (head and CONFIG != 0L) continue
            if (opus != null) opus.take(head and TIME, data) else outlet.sound(head and TIME, data)
        }
    }

    private fun readMessages(input: DataInputStream) {
        while (true) {
            when (val type = input.readUnsignedByte()) {
                0 -> {
                    val text = ByteArray(input.readInt()).also(input::readFully).decodeToString()
                    val isNew = synchronized(lock) { (text != lastClipboard).also { lastClipboard = text } }
                    if (isNew) outlet.send(Message.Clipboard(text))
                }
                1 -> input.readLong()
                2 -> {
                    input.readUnsignedShort()
                    input.skipBytes(input.readUnsignedShort())
                }
                else -> throw IOException("message $type")
            }
        }
    }

    /** After a fold or a turn, or at the start. */
    private fun resized(width: Int, height: Int) = synchronized(lock) {
        if (width == this.width && height == this.height) return@synchronized
        this.width = width
        this.height = height
        outlet.stream("h265", width, height)
        // Fingers from before would stay down for good: what they do next is meant for the old picture.
        fingers.keys.toList().forEach { lift(it) }
    }

    private fun ended(which: Run) {
        synchronized(lock) {
            if (isClosed || which != run) return
            log("scrcpy ended after ${which.ranFor} ms")
            if (which.ranFor > 5000) {
                runCatching { restart() }.onSuccess { return }.onFailure { log("and didn't start again: $it") }
            }
        }
        outlet.ended("It stopped sharing its screen.")
    }

    private fun restart() {
        val old = run
        width = 0
        height = 0
        fingers.clear()
        keyboard.forget()
        // This ends the old one too.
        run = Run()
        old.close(endsScrcpy = false)
    }

    override fun touch(touch: Message.Touch) = synchronized(lock) {
        val isKnown = touch.finger in fingers
        when (touch.phase) {
            Phase.Down -> if (isKnown) lift(touch.finger)
            else -> if (!isKnown) return@synchronized
        }
        fingers[touch.finger] = touch.x to touch.y
        when (touch.phase) {
            Phase.Down -> finger(touch.finger, DOWN, touch.pressure)
            Phase.Move -> finger(touch.finger, MOVE, touch.pressure)
            Phase.Up, Phase.Cancel -> lift(touch.finger)
        }
    }

    private fun lift(finger: Int) {
        finger(finger, UP, 0f)
        fingers -= finger
    }

    private fun finger(finger: Int, action: Int, pressure: Float) {
        val (x, y) = fingers[finger] ?: return
        val place = place(x, y)
        run.send {
            writeByte(2)
            writeByte(action)
            writeLong(finger.toLong())
            write(place)
            writeShort((pressure * 0xFFFF).toInt())
            writeInt(0)
            writeInt(0)
        }
    }

    private fun place(x: Float, y: Float): ByteArray {
        val bytes = ByteArrayOutputStream(12)
        DataOutputStream(bytes).run {
            writeInt((x * width).toInt().coerceIn(0, width - 1))
            writeInt((y * height).toInt().coerceIn(0, height - 1))
            writeShort(width)
            writeShort(height)
        }
        return bytes.toByteArray()
    }

    override fun scroll(scroll: Message.Scroll) = synchronized(lock) {
        if (width == 0) return@synchronized
        val place = place(scroll.x, scroll.y)
        fun steps(value: Float) = (value / 16 * 0x7FFF).toInt().coerceIn(-0x8000, 0x7FFF)
        run.send {
            writeByte(3)
            write(place)
            // Android counts sideways the other way around.
            writeShort(steps(-scroll.dx))
            writeShort(steps(scroll.dy))
            writeInt(0)
        }
    }

    override fun key(key: Message.Key) = synchronized(lock) {
        val report = keyboard.report(key) ?: return@synchronized
        run.send {
            if (!keyboard.isPluggedIn) {
                keyboard.plugIn(this)
                flush()
                // Android takes a moment to notice a new keyboard, and what is typed before that is lost.
                Thread.sleep(600)
            }
            keyboard.write(this, report)
        }
    }

    override fun text(text: String) = synchronized(lock) {
        if (text.isEmpty()) return@synchronized
        if (text.all { it in ' '..'~' || it == '\n' }) {
            text.chunked(300).forEach { part ->
                run.send {
                    writeByte(1)
                    writeInt(part.length)
                    writeBytes(part)
                }
            }
        } else {
            // Android can only press the keys it has, so anything else is pasted.
            paste(text, true)
        }
    }

    override fun clipboard(text: String) = synchronized(lock) { paste(text, false) }

    private fun paste(text: String, isTyped: Boolean) {
        val bytes = text.encodeToByteArray()
        if (bytes.size > MOST_CLIPBOARD) return log("a clipboard of ${bytes.size} bytes is too long")
        lastClipboard = text
        run.send {
            writeByte(9)
            writeLong(0)
            writeByte(if (isTyped) 1 else 0)
            writeInt(bytes.size)
            write(bytes)
        }
    }

    override fun action(action: String) = synchronized(lock) {
        when (action) {
            Message.Action.BACK -> run.send { for (up in 0..1) { writeByte(4); writeByte(up) } }
            Message.Action.HOME -> press(3)
            Message.Action.RECENTS -> press(187)
            Message.Action.POWER -> press(26)
            Message.Action.VOLUME_UP -> press(24)
            Message.Action.VOLUME_DOWN -> press(25)
            Message.Action.ROTATE -> run.send { writeByte(11) }
            Message.Action.NOTIFICATIONS -> run.send { writeByte(5) }
            Message.Action.SCREEN_OFF -> run.send { writeByte(10); writeByte(0) }
            Message.Action.SCREEN_ON -> run.send { writeByte(10); writeByte(1) }
            Message.Action.UP -> press(19)
            Message.Action.DOWN -> press(20)
            Message.Action.LEFT -> press(21)
            Message.Action.RIGHT -> press(22)
            Message.Action.SELECT -> press(23)
            Message.Action.PLAY_PAUSE -> press(85)
            else -> log("unknown action")
        }
    }

    private fun press(code: Int) = run.send {
        for (up in 0..1) {
            writeByte(0)
            writeByte(up)
            writeInt(code)
            writeInt(0)
            writeInt(0)
        }
    }

    override fun keyframe() = synchronized(lock) { run.send { writeByte(17) } }

    override fun fallingBehind() = synchronized(lock) {
        val now = System.nanoTime() / 1_000_000
        lostAt += now
        while (lostAt.first() < now - 15_000) lostAt.removeFirst()
        if (lostAt.size >= 3 && mbps > LEAST_MBPS && !isClosed) {
            lostAt.clear()
            mbps = maxOf(LEAST_MBPS, mbps / 2)
            log("the network can't keep up: $mbps Mbps from now on")
            runCatching { restart() }.onFailure { log("couldn't start again: $it") }
        }
    }

    override fun close() = synchronized(lock) {
        if (isClosed) return@synchronized
        fingers.keys.toList().forEach { lift(it) }
        if (keyboard.isPluggedIn) run.send { keyboard.write(this, ByteArray(8)) }
        isClosed = true
        ownSound?.close()
        run.close(endsScrcpy = true)
    }

    private companion object {
        const val CONFIG = 1L shl 62
        const val KEYFRAME = 1L shl 61
        const val TIME = KEYFRAME - 1
        const val DOWN = 0
        const val UP = 1
        const val MOVE = 2
        const val LEAST_MBPS = 2
        const val MOST_CLIPBOARD = (1 shl 18) - 14
    }
}

/** A keyboard that Android takes for a real one, so that every shortcut and layout works as with one plugged in. */
class HidKeyboard {
    @Volatile
    var isPluggedIn = false
        private set
    private val held = LinkedHashSet<Int>()
    private var modifiers = 0

    /** What a real keyboard says after this key, or null when it has no such key. */
    fun report(key: Message.Key): ByteArray? {
        if (key.usage in 0xE0..0xE7) {
            val bit = 1 shl (key.usage - 0xE0)
            modifiers = if (key.isDown) modifiers or bit else modifiers and bit.inv()
        } else {
            if (key.usage !in 4 until KEYS) return null
            if (key.isDown) held += key.usage else held -= key.usage
            // The sender knows best: a modifier let go while its window wasn't in front goes unseen here.
            modifiers = key.modifiers
        }
        return ByteArray(8).also { report ->
            report[0] = modifiers.toByte()
            if (held.size > 6) report.fill(1, 2) else held.forEachIndexed { at, usage -> report[2 + at] = usage.toByte() }
        }
    }

    fun plugIn(to: DataOutputStream) {
        val name = "Ciderpane".encodeToByteArray()
        to.writeByte(12)
        to.writeShort(ID)
        to.writeShort(0)
        to.writeShort(0)
        to.writeByte(name.size)
        to.write(name)
        to.writeShort(DESCRIPTION.size)
        to.write(DESCRIPTION)
        isPluggedIn = true
    }

    fun write(to: DataOutputStream, report: ByteArray) {
        to.writeByte(13)
        to.writeShort(ID)
        to.writeShort(report.size)
        to.write(report)
    }

    fun forget() {
        isPluggedIn = false
        held.clear()
        modifiers = 0
    }

    private companion object {
        const val ID = 1
        const val KEYS = 0x66

        /** The usual keyboard of the HID specification, appendix B.1: eight modifiers, five lights, six keys at once. */
        val DESCRIPTION = intArrayOf(
            0x05, 0x01, 0x09, 0x06, 0xA1, 0x01,
            0x05, 0x07, 0x19, 0xE0, 0x29, 0xE7, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x08, 0x81, 0x02,
            0x75, 0x08, 0x95, 0x01, 0x81, 0x01,
            0x05, 0x08, 0x19, 0x01, 0x29, 0x05, 0x75, 0x01, 0x95, 0x05, 0x91, 0x02, 0x75, 0x03, 0x95, 0x01, 0x91, 0x01,
            0x05, 0x07, 0x19, 0x00, 0x29, KEYS - 1, 0x15, 0x00, 0x25, KEYS - 1, 0x75, 0x08, 0x95, 0x06, 0x81, 0x00,
            0xC0,
        ).map(Int::toByte).toByteArray()
    }
}
