package app.ciderpane.link

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What travels on the link. `protocol/PROTOCOL.md` describes every one of these: change both together. */
sealed interface Message {
    /** First from both sides. */
    @Serializable
    data class Hello(
        val version: Int = VERSION,
        val name: String,
        /** `phone`, `tablet`, `tv`, `pc` or `mac`. */
        val kind: String,
        /** What the other side may ask of this one. */
        val abilities: List<String> = emptyList(),
        val transports: List<String> = listOf("tcp"),
        /** Everywhere this device can be found, so that the viewer still finds it on another network. */
        val addresses: List<Address> = emptyList(),
        /** From the sharing device: whether it knows the viewer. If not, the viewer can only ask to pair. */
        val paired: Boolean? = null,
        /** Whether this device can be paired with by its PIN now. */
        val pin: Boolean = false,
    ) : Message

    @Serializable
    data class Pair(
        val step: Step,
        val number: String? = null,
        val method: Method? = null,
        /** With [Step.Wrong]: how many more tries there are. */
        val left: Int? = null,
    ) : Message {
        @Serializable
        enum class Step {
            @SerialName("ask") Ask, @SerialName("number") Number, @SerialName("reveal") Reveal,
            @SerialName("allowed") Allowed, @SerialName("declined") Declined, @SerialName("closed") Closed, @SerialName("busy") Busy,
            @SerialName("wait") Wait, @SerialName("prove") Prove, @SerialName("answer") Answer, @SerialName("confirm") Confirm,
            @SerialName("wrong") Wrong, @SerialName("locked") Locked,
        }

        /** What one side proves to know: the PIN set on the other device, or the code that it shows. */
        @Serializable
        enum class Method { @SerialName("pin") Pin, @SerialName("code") Code }
    }

    @Serializable
    data class Displays(val displays: List<Display>) : Message

    @Serializable
    data class Display(val id: Int, val name: String, val width: Int, val height: Int, val density: Int = 160, val virtual: Boolean = false)

    @Serializable
    data class Open(
        val display: Int = 0,
        /** The longest side the viewer has a use for, in pixels, or 0 for all there is. */
        val size: Int = 0,
        /** Best first. */
        val codecs: List<String> = listOf("h265"),
        val fps: Int = 60,
        val mbps: Int = 20,
        val sound: Boolean = true,
        /** The viewer types on real keys, so the host needn't show its own. */
        val keyboard: Boolean = false,
    ) : Message

    data object Close : Message

    /** Pictures with this [number] have this size. Input with an older number is dropped. */
    @Serializable
    data class Stream(val number: Int, val codec: String, val width: Int, val height: Int) : Message

    class Picture(val stream: Int, val sequence: Int, val timeUs: Long, val isKeyframe: Boolean, val data: ByteArray) : Message

    data object Keyframe : Message

    class Sound(val timeUs: Long, val data: ByteArray) : Message

    data class Touch(val stream: Int, val finger: Int, val phase: Phase, val x: Float, val y: Float, val pressure: Float = 1f) : Message {
        enum class Phase { Down, Move, Up, Cancel }
    }

    /**
     * A mouse. [x] and [y] are where it is, as with [Touch], or with [isRelative] how far it moved, in pixels of the picture,
     * which is for games that hide the pointer. [buttons] are all that are held: see [LEFT].
     */
    data class Pointer(val stream: Int, val isRelative: Boolean, val buttons: Int, val x: Float, val y: Float) : Message {
        companion object {
            const val LEFT = 1
            const val RIGHT = 2
            const val MIDDLE = 4
            const val BACK = 8
            const val FORWARD = 16
        }
    }

    /**
     * The host's pointer, which isn't in the picture. The viewer draws it where its own mouse is, so that it moves with the hand.
     *
     * [x] and [y] are sent only when something else than the viewer moved it, and [shape] only when it is another one.
     */
    class Cursor(val stream: Int, val isVisible: Boolean, val x: Float? = null, val y: Float? = null, val shape: Shape? = null) : Message {
        /** [rgba] has four bytes for each pixel, not multiplied by the last. [scale] is how many pixels of the picture one of these is. */
        class Shape(val width: Int, val height: Int, val hotX: Int, val hotY: Int, val scale: Float, val rgba: ByteArray)
    }

    /** In wheel steps. Positive moves the content right and down. */
    data class Scroll(val stream: Int, val x: Float, val y: Float, val dx: Float, val dy: Float) : Message

    /** [usage] is from the keyboard page of the USB HID tables. [modifiers] are those held, as in a HID keyboard report. */
    data class Key(val usage: Int, val isDown: Boolean, val modifiers: Int = 0) : Message

    data class Text(val text: String) : Message

    @Serializable
    data class Action(val action: String) : Message {
        companion object {
            const val BACK = "back"
            const val HOME = "home"
            const val RECENTS = "recents"
            const val POWER = "power"
            const val ROTATE = "rotate"
            const val VOLUME_UP = "volume-up"
            const val VOLUME_DOWN = "volume-down"
            const val SCREEN_OFF = "screen-off"
            const val SCREEN_ON = "screen-on"
            const val NOTIFICATIONS = "notifications"
            const val UP = "up"
            const val DOWN = "down"
            const val LEFT = "left"
            const val RIGHT = "right"
            const val SELECT = "select"
            const val PLAY_PAUSE = "play-pause"
        }
    }

    data class Clipboard(val text: String) : Message

    /** The bytes of these [files] follow, one after the other, as [FilePart]s with this [id]. */
    @Serializable
    data class Files(val id: Int, val use: Use, val files: List<File>) : Message {
        /** [name] may have folders in front, with `/` between them: see [path]. */
        @Serializable
        data class File(val name: String, val size: Long, val type: String? = null, val modified: Long? = null) {
            /** The folders and then the file. Safe to use below a folder. */
            val path: List<String> get() = name.split('/')
        }

        @Serializable
        enum class Use {
            /** To be kept where downloads go. */
            @SerialName("save") Save,

            /** Kept, and on the clipboard too. */
            @SerialName("paste") Paste,

            /** Only on the clipboard, as with a picture that was copied and is no file. */
            @SerialName("clipboard") Clipboard,
        }

        val size: Long get() = files.sumOf { it.size }
    }

    class FilePart(val id: Int, val data: ByteArray) : Message

    /** [isSender] tells whose [id] this is: both sides count their own. */
    @Serializable
    data class FilesEnd(val id: Int, val isSender: Boolean, val result: Result, val detail: String? = null) : Message {
        @Serializable
        enum class Result { @SerialName("done") Done, @SerialName("stopped") Stopped, @SerialName("failed") Failed }
    }

    @Serializable
    data class Notice(val notice: String, val detail: String? = null) : Message {
        companion object {
            const val TAKEN_OVER = "taken-over"
            const val STOPPED = "stopped"
            const val REMOVED = "removed"
            const val CANNOT_SHARE = "cannot-share"

            /** Something there can't be seen or controlled from here for now, such as a question only the person at it may answer. */
            const val BLOCKED = "blocked"
            const val UNBLOCKED = "unblocked"
        }
    }

    data class Ping(val isAnswer: Boolean, val time: Long) : Message

    companion object {
        const val VERSION = 1
    }
}

class BadMessage(why: String) : Exception(why)

/** Messages as bytes: `[u32 length][u8 kind][body]`, all little endian. The length counts the body only. */
object Wire {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    const val HEADER = 5

    fun kindOf(message: Message): Int = when (message) {
        is Message.Hello -> 1
        is Message.Pair -> 2
        is Message.Displays -> 3
        is Message.Open -> 4
        Message.Close -> 5
        is Message.Stream -> 6
        is Message.Picture -> 7
        Message.Keyframe -> 8
        is Message.Sound -> 9
        is Message.Touch -> 10
        is Message.Pointer -> 11
        is Message.Scroll -> 12
        is Message.Key -> 13
        is Message.Text -> 14
        is Message.Action -> 15
        is Message.Cursor -> 16
        is Message.Clipboard -> 17
        is Message.Notice -> 18
        is Message.Ping -> 19
        is Message.Files -> 21
        is Message.FilePart -> 22
        is Message.FilesEnd -> 23
    }

    /** The longest body of each kind. More is a broken or hostile peer. */
    fun limit(kind: Int): Int = when (kind) {
        7 -> 16 shl 20
        16 -> 1 shl 20
        17 -> 4 shl 20
        21 -> 2 shl 20
        5, 8 -> 0
        else -> 64 shl 10
    }

    fun encode(message: Message): ByteArray {
        val body: ByteArray = when (message) {
            is Message.Hello -> json.encodeToString(message).encodeToByteArray()
            is Message.Pair -> json.encodeToString(message).encodeToByteArray()
            is Message.Displays -> json.encodeToString(message).encodeToByteArray()
            is Message.Open -> json.encodeToString(message).encodeToByteArray()
            is Message.Stream -> json.encodeToString(message).encodeToByteArray()
            is Message.Action -> json.encodeToString(message).encodeToByteArray()
            is Message.Notice -> json.encodeToString(message).encodeToByteArray()
            is Message.Files -> json.encodeToString(message).encodeToByteArray()
            is Message.FilesEnd -> json.encodeToString(message).encodeToByteArray()
            is Message.FilePart -> bytes(4 + message.data.size) { putInt(message.id).put(message.data) }
            is Message.Text -> message.text.encodeToByteArray()
            is Message.Clipboard -> message.text.encodeToByteArray()
            Message.Close, Message.Keyframe -> ByteArray(0)
            is Message.Picture -> bytes(17 + message.data.size) {
                putInt(message.stream).putInt(message.sequence).putLong(message.timeUs).put(if (message.isKeyframe) 1 else 0).put(message.data)
            }
            is Message.Sound -> bytes(8 + message.data.size) { putLong(message.timeUs).put(message.data) }
            is Message.Touch -> bytes(18) {
                putInt(message.stream).put(message.finger.toByte()).put(message.phase.ordinal.toByte()).putFloat(message.x).putFloat(message.y).putFloat(message.pressure)
            }
            is Message.Pointer -> bytes(14) {
                putInt(message.stream).put(if (message.isRelative) 1 else 0).put(message.buttons.toByte()).putFloat(message.x).putFloat(message.y)
            }
            is Message.Cursor -> {
                val place = message.x?.let { x -> message.y?.let { y -> x to y } }
                val shape = message.shape
                bytes(5 + (if (place != null) 8 else 0) + (if (shape != null) 12 + shape.rgba.size else 0)) {
                    putInt(message.stream).put(((if (message.isVisible) 1 else 0) or (if (place != null) 2 else 0) or (if (shape != null) 4 else 0)).toByte())
                    if (place != null) putFloat(place.first).putFloat(place.second)
                    if (shape != null) putShort(shape.width.toShort()).putShort(shape.height.toShort()).putShort(shape.hotX.toShort()).putShort(shape.hotY.toShort()).putFloat(shape.scale).put(shape.rgba)
                }
            }
            is Message.Scroll -> bytes(20) { putInt(message.stream).putFloat(message.x).putFloat(message.y).putFloat(message.dx).putFloat(message.dy) }
            is Message.Key -> bytes(4) { putShort(message.usage.toShort()).put(if (message.isDown) 1 else 0).put(message.modifiers.toByte()) }
            is Message.Ping -> bytes(9) { put(if (message.isAnswer) 1 else 0).putLong(message.time) }
        }
        val kind = kindOf(message)
        if (body.size > limit(kind)) throw BadMessage("kind $kind with ${body.size} bytes")
        return bytes(HEADER + body.size) { putInt(body.size).put(kind.toByte()).put(body) }
    }

    /** The message, or null for a kind this version doesn't know. */
    fun decode(kind: Int, body: ByteArray): Message? {
        val data = ByteBuffer.wrap(body).order(ByteOrder.LITTLE_ENDIAN)
        fun rest() = ByteArray(data.remaining()).also(data::get)
        fun fraction() = data.getFloat().also { if (!it.isFinite()) throw BadMessage("not a number") }
        return try {
            when (kind) {
                1 -> json.decodeFromString<Message.Hello>(body.decodeToString())
                2 -> json.decodeFromString<Message.Pair>(body.decodeToString())
                3 -> json.decodeFromString<Message.Displays>(body.decodeToString())
                4 -> json.decodeFromString<Message.Open>(body.decodeToString())
                5 -> Message.Close
                6 -> json.decodeFromString<Message.Stream>(body.decodeToString()).also {
                    if (it.width !in 1..16384 || it.height !in 1..16384) throw BadMessage("a stream of ${it.width} x ${it.height}")
                }
                7 -> Message.Picture(data.getInt(), data.getInt(), data.getLong(), data.get().toInt() and 1 == 1, rest())
                8 -> Message.Keyframe
                9 -> Message.Sound(data.getLong(), rest())
                10 -> Message.Touch(
                    data.getInt(), data.get().toInt().also { if (it !in 0..9) throw BadMessage("finger $it") },
                    Message.Touch.Phase.entries.getOrNull(data.get().toInt()) ?: throw BadMessage("a touch phase"),
                    fraction().coerceIn(0f, 1f), fraction().coerceIn(0f, 1f), fraction().coerceIn(0f, 1f),
                )
                11 -> {
                    val stream = data.getInt()
                    val isRelative = data.get().toInt() and 1 == 1
                    val buttons = data.get().toInt() and 0x1F
                    val range = if (isRelative) -MOST_MOVE..MOST_MOVE else 0f..1f
                    Message.Pointer(stream, isRelative, buttons, fraction().coerceIn(range), fraction().coerceIn(range))
                }
                12 -> Message.Scroll(data.getInt(), fraction().coerceIn(0f, 1f), fraction().coerceIn(0f, 1f), fraction().coerceIn(-16f, 16f), fraction().coerceIn(-16f, 16f))
                13 -> Message.Key(data.getShort().toInt() and 0xFFFF, data.get().toInt() and 1 == 1, data.get().toInt() and 0xFF)
                14 -> Message.Text(body.decodeToString())
                15 -> json.decodeFromString<Message.Action>(body.decodeToString())
                16 -> {
                    val stream = data.getInt()
                    val has = data.get().toInt()
                    val x = if (has and 2 != 0) fraction().coerceIn(0f, 1f) else null
                    val y = if (has and 2 != 0) fraction().coerceIn(0f, 1f) else null
                    Message.Cursor(stream, has and 1 != 0, x, y, if (has and 4 != 0) cursorShape(data) else null)
                }
                17 -> Message.Clipboard(body.decodeToString())
                18 -> json.decodeFromString<Message.Notice>(body.decodeToString())
                19 -> Message.Ping(data.get().toInt() and 1 == 1, data.getLong())
                21 -> json.decodeFromString<Message.Files>(body.decodeToString()).also(::check)
                22 -> Message.FilePart(data.getInt(), rest())
                23 -> json.decodeFromString<Message.FilesEnd>(body.decodeToString())
                else -> null
            }
        } catch (short: java.nio.BufferUnderflowException) {
            throw BadMessage("kind $kind is too short")
        } catch (wrong: IllegalArgumentException) { // what the JSON reader throws
            throw BadMessage("kind $kind can't be read")
        }
    }

    private fun cursorShape(data: ByteBuffer): Message.Cursor.Shape {
        val width = data.getShort().toInt()
        val height = data.getShort().toInt()
        val hotX = data.getShort().toInt()
        val hotY = data.getShort().toInt()
        val scale = data.getFloat()
        if (width !in 1..MOST_CURSOR || height !in 1..MOST_CURSOR || hotX !in 0 until width || hotY !in 0 until height || !(scale > 0 && scale <= 16)) throw BadMessage("a cursor of $width x $height")
        if (data.remaining() != width * height * 4) throw BadMessage("a cursor with ${data.remaining()} bytes")
        return Message.Cursor.Shape(width, height, hotX, hotY, scale, ByteArray(data.remaining()).also(data::get))
    }

    private fun check(files: Message.Files) {
        if (files.files.isEmpty()) throw BadMessage("no files")
        for (file in files.files) {
            if (file.size !in 0..MOST_FILE_BYTES) throw BadMessage("a file of ${file.size} bytes")
            val path = file.path
            if (path.size > 64 || path.any { it.isBlank() || it == "." || it == ".." || it.length > 255 || it.any { sign -> sign == '\\' || sign.isISOControl() } }) throw BadMessage("a file's name")
        }
    }

    private const val MOST_MOVE = 16384f
    private const val MOST_CURSOR = 256
    private const val MOST_FILE_BYTES = 1L shl 44

    private inline fun bytes(size: Int, fill: ByteBuffer.() -> Unit): ByteArray = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
}
