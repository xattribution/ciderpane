package app.ciderpane.desktop

import app.ciderpane.core.Device
import app.ciderpane.core.DeviceLink
import app.ciderpane.core.Kind
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.KeyboardCapture
import app.ciderpane.desktop.windows.PhoneKeys
import app.ciderpane.link.Address
import app.ciderpane.link.FileToSend
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Message.Files.Use
import app.ciderpane.link.Message.Touch.Phase
import app.ciderpane.link.Reach
import java.awt.DisplayMode
import java.awt.GraphicsEnvironment
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** One phone, PC or TV on this PC's screen. The keyboard is one that is plugged into it, and the mouse is a finger or, on a PC, a mouse. */
class LinkSession(
    device: Device,
    identity: Identity,
    settings: Settings,
    pictures: LastPictures,
    clipboard: ClipboardBridge,
    takesKeyboard: Boolean = true,
    find: suspend (key: String) -> List<Address>,
    onHello: (Message.Hello) -> Unit,
    log: (String) -> Unit,
) : Session(device, settings, pictures, SoundFormat.Opus, clipboard, log) {
    private val link = DeviceLink(
        device, identity, thisPc(),
        request = { reach ->
            if (device.kind == Kind.Pc) Message.Open(size = longestSide(), fps = device.fps(framesPerSecond(240)), mbps = if (reach == Reach.Local) 150 else 20, keyboard = true)
            else Message.Open(fps = device.fps(framesPerSecond(240)), mbps = if (reach == Reach.Local) 60 else 10, keyboard = true)
        },
        decoder = { events -> HevcDecoder(events, surface, log = log) },
        speaker = speaker, find = find, onHello = onHello, log = log,
    )

    override val state get() = link.state

    /** The shape of the other screen, which changes when it is folded or turned. */
    val stream get() = link.stream

    val displays get() = link.displays
    val display get() = link.display
    val pointer get() = link.pointer
    val blocked get() = link.blocked

    // Which keys are down there. Only on the keyboard's thread, but for the modifiers.
    private val held = LinkedHashSet<Int>()

    @Volatile
    private var modifiers = 0

    override val keyboard = if (!takesKeyboard) null else KeyboardCapture(PhoneKeys, ::key, ::releaseKeys, { onFullScreen() }, log)

    init {
        link.receiver = { files -> transfers.receive(device.name, files.files, files.stop) }
        scope.launch { link.viewer.collectLatest { viewer -> if (viewer != null) clipboard.runPhone(link::copy, ::sendPicture, link.clipboard) } }
    }

    // Files

    private suspend fun sendPicture(png: ByteArray) {
        val picture = FileToSend("Picture.png", png.size.toLong(), "image/png") { png.inputStream() }
        // Copied to be pasted here, most likely, so its failing is no news to the user.
        runCatching { link.send(listOf(picture), Use.Clipboard) }.onFailure { if (it is CancellationException) throw it }
    }

    private fun send(files: List<File>, use: Use, then: () -> Unit = {}) {
        transfers.start("Copying ${Transfers.describe(files.map { it.name })} to ${device.name}") { progress ->
            val all = Transfers.toSend(files)
            val total = all.sumOf { it.size }
            progress(0, total)
            link.send(all, use) { progress(it, total) }
            then()
            Transfers.Outcome("${Transfers.isOrAre(Transfers.describe(files.map { it.name }), files.size)} in Downloads on ${device.name}")
        }
    }

    override fun dragOver(names: List<String>, x: Float, y: Float) = Unit

    override fun dragAway() = Unit

    override fun drop(files: List<File>) = send(files, Use.Save)

    /** The V of a paste that brings files along first, and so isn't pressed yet. */
    private var isPasting = false

    /** Presses Ctrl+V there, whatever is held down by then. */
    private fun pressPaste() {
        val before = modifiers
        val withCtrl = if (before and CTRL == 0) before or 1 else before
        if (withCtrl != before) link.key(LEFT_CTRL, true, withCtrl)
        link.key(V, true, withCtrl)
        link.key(V, false, withCtrl)
        if (withCtrl != before) link.key(LEFT_CTRL, false, before)
    }

    /** Whether this key was the paste of files, which has to wait for them. */
    private fun isFilePaste(usage: Int, down: Boolean): Boolean {
        if (usage == V && !down && isPasting) return true.also { isPasting = false }
        if (!down || modifiers and CTRL == 0 || modifiers and CTRL.inv() != 0) return false
        if (usage == C || usage == X) clipboard.copiedThere()
        if (usage != V) return false
        isPasting = pastes { files -> send(files, Use.Paste, ::pressPaste) }
        return isPasting
    }

    internal fun key(usage: Int, down: Boolean) {
        if (isFilePaste(usage, down)) return
        if (usage in 0xE0..0xE7) {
            val bit = 1 shl (usage - 0xE0)
            modifiers = if (down) modifiers or bit else modifiers and bit.inv()
        } else {
            if (down) held += usage else held -= usage
        }
        link.key(usage, down, modifiers)
    }

    private fun releaseKeys() {
        held.toList().forEach { key(it, false) }
        (0..7).filter { modifiers and (1 shl it) != 0 }.forEach { key(0xE0 + it, false) }
    }

    /** Shows the next of its screens. */
    fun nextDisplay() {
        val all = displays.value.ifEmpty { return }
        link.show(all[(shownDisplay(all) + 1) % all.size].id)
    }

    /** Which of [all] is on this screen. Until one is asked for, it is the first. */
    fun shownDisplay(all: List<Message.Display>) = all.indexOfFirst { it.id == display.value }.coerceAtLeast(0)

    // The mouse as a mouse

    fun movePointer(x: Float, y: Float, buttons: Int) = link.pointer(x, y, buttons)

    fun movePointerBy(dx: Float, dy: Float, buttons: Int) = link.pointerBy(dx, dy, buttons)

    // The mouse as a finger. With Ctrl held it is two, for zooming: the second one mirrors the first around the middle.

    private var isPressed = false
    private var isPinching = false

    fun press(x: Float, y: Float) {
        isPressed = true
        isPinching = modifiers and CTRL != 0
        fingers(Phase.Down, x, y)
    }

    fun drag(x: Float, y: Float) {
        if (isPressed) fingers(Phase.Move, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
    }

    fun release(x: Float, y: Float) {
        if (!isPressed) return
        fingers(Phase.Up, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        isPressed = false
    }

    private fun fingers(phase: Phase, x: Float, y: Float) {
        link.touch(0, phase, x, y)
        if (isPinching) link.touch(1, phase, 1 - x, 1 - y)
    }

    /** [dx] and [dy] in wheel steps, down and to the right positive, as Windows counts them. */
    fun scroll(x: Float, y: Float, dx: Float, dy: Float) = link.scroll(x, y, -dx, -dy)

    fun action(action: String) = link.action(action)

    override fun closeLink() = link.close()

    override suspend fun awaitLink() = link.closeAndWait()

    companion object {
        private const val CTRL = 0x11
        private const val LEFT_CTRL = 0xE0
        private const val V = 0x19
        private const val C = 0x06
        private const val X = 0x1B

        fun thisPc() = Message.Hello(name = System.getenv("COMPUTERNAME") ?: "Windows PC", kind = "pc", abilities = listOf("files"))

        private fun <T> screens(read: (DisplayMode) -> T) = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { read(it.displayMode) } }.getOrDefault(emptyList())

        /** As many as this PC's screens can show. */
        private fun framesPerSecond(most: Int) = (screens { it.refreshRate }.maxOrNull() ?: 60).coerceIn(60, most)

        /** More than this would only be made smaller again. */
        private fun longestSide() = screens { maxOf(it.width, it.height) }.maxOrNull() ?: 0
    }
}
