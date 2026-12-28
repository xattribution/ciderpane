package app.ciderpane.android

import androidx.compose.ui.graphics.ImageBitmap
import app.ciderpane.android.media.HevcRenderer
import app.ciderpane.android.media.SoundFormat
import app.ciderpane.android.share.PhoneFiles
import app.ciderpane.android.ui.KeyMap
import app.ciderpane.android.ui.UsbKeys
import app.ciderpane.link.Address
import app.ciderpane.core.Device
import app.ciderpane.core.DeviceLink
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.link.Reach
import app.ciderpane.link.FileToSend
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Message.Touch.Phase
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One PC, phone or TV on this screen. */
class LinkSession(
    device: Device,
    identity: Identity,
    me: Message.Hello,
    here: ThisDevice,
    isMuted: Boolean,
    clipboard: PhoneClipboard,
    files: PhoneFiles,
    find: suspend (key: String) -> List<Address>,
    onHello: (Message.Hello) -> Unit,
    log: (String) -> Unit,
) : Session(device, isMuted, SoundFormat.Opus, log) {
    /** Whether real keys are typed on, so that a phone over there needn't show its own. */
    @Volatile
    private var hasKeyboard = here.isTv

    private val link = DeviceLink(
        device, identity, me,
        request = { reach ->
            val mbps = if (device.kind == Kind.Pc) (if (reach == Reach.Local) 80 else 15) else if (reach == Reach.Local) 60 else 10
            val codecs = if (device.kind == Kind.Pc && HevcRenderer.supportsHevc444()) listOf("h265-444", "h265") else listOf("h265")
            Message.Open(codecs = codecs, size = here.longestSide, fps = device.fps(here.framesPerSecond), mbps = mbps, keyboard = hasKeyboard)
        },
        decoder = ::decoder, speaker = sound, find = find, onHello = onHello, log = log,
    )

    override val state: StateFlow<LinkState> get() = link.state
    val displays get() = link.displays
    val blocked get() = link.blocked

    init {
        link.receiver = { incoming -> files.receive(incoming.files) }
        scope.launch { link.viewer.collectLatest { viewer -> if (viewer != null) clipboard.run(link::copy, link.clipboard) } }
    }

    override val hasPointer = device.kind == Kind.Pc
    override val keys: KeyMap = if (hasPointer) UsbKeys.Pc else UsbKeys.Phone

    private var shown: Pair<Message.Cursor.Shape, ImageBitmap>? = null

    override val pointer: Flow<Pointer>
        get() = link.pointer.filterNotNull().map { now ->
            val shape = now.shape
            val image = shape?.let {
                shown?.takeIf { (from, _) -> from === shape }?.second
                    ?: bitmap(shape.rgba.copyOf(), shape.width, shape.height, isPremultiplied = false).also { made -> shown = shape to made }
            }
            val stream = link.stream.value
            Pointer(
                image, shape?.hotX?.toFloat() ?: 0f, shape?.hotY?.toFloat() ?: 0f, shape?.scale ?: 1f, 35f / maxOf(shape?.width ?: 0, shape?.height ?: 0, 32),
                now.isVisible, now.x * (stream?.width ?: 1), now.y * (stream?.height ?: 1), now.moves,
            )
        }

    override fun requestKeyframe() = link.askForPicture()

    override fun pixelsPerPoint(pictureWidth: Int): Float {
        val display = displays.value.let { all -> all.find { it.id == link.display.value } ?: all.firstOrNull() } ?: return 1f
        return (pictureWidth.toFloat() / display.width * display.density / 96).coerceIn(0.5f, 4f)
    }

    override fun pause() {
        letGo()
        link.pause()
        sound.stop()
    }

    override fun resume() = link.ask()

    /** Shows the next of its screens. */
    fun nextDisplay() {
        val all = displays.value.ifEmpty { return }
        link.show(all[(all.indexOfFirst { it.id == link.display.value }.coerceAtLeast(0) + 1) % all.size].id)
    }

    // The mouse

    private var buttons = 0
    private var x = 0.5f
    private var y = 0.5f

    private fun put(x: Float, y: Float) {
        val stream = link.stream.value ?: return
        this.x = (x / stream.width).coerceIn(0f, 1f)
        this.y = (y / stream.height).coerceIn(0f, 1f)
    }

    override fun movePointer(x: Float, y: Float) {
        put(x, y)
        if (hasPointer) link.pointer(this.x, this.y, buttons) else if (buttons != 0) link.touch(MOUSE, Phase.Move, this.x, this.y)
    }

    /** On a phone or TV the first button is a finger, and the others are its own buttons. */
    override fun button(button: PointerButton, down: Boolean, x: Float, y: Float) {
        put(x, y)
        val bit = when (button) {
            PointerButton.Primary -> Message.Pointer.LEFT
            PointerButton.Secondary -> Message.Pointer.RIGHT
            else -> Message.Pointer.MIDDLE
        }
        if (!hasPointer && bit != Message.Pointer.LEFT) {
            if (down) action(if (bit == Message.Pointer.RIGHT) Message.Action.BACK else Message.Action.HOME)
            return
        }
        buttons = if (down) buttons or bit else buttons and bit.inv()
        if (hasPointer) link.pointer(this.x, this.y, buttons) else link.touch(MOUSE, if (down) Phase.Down else Phase.Up, this.x, this.y)
    }

    override fun scroll(dx: Float, dy: Float) = link.scroll(x, y, dx / POINTS_PER_STEP, dy / POINTS_PER_STEP)

    // Fingers. Positions are from 0 to 1.

    fun finger(finger: Int, phase: Phase, x: Float, y: Float) = link.touch(finger, phase, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))

    fun action(action: String) = link.action(action)

    // Keys

    private val held = LinkedHashSet<Int>()
    private var modifiers = 0

    override fun key(key: Int, down: Boolean) {
        if (key in 0xE0..0xE7) {
            val bit = 1 shl (key - 0xE0)
            modifiers = if (down) modifiers or bit else modifiers and bit.inv()
        } else if (down) held += key else held -= key
        link.key(key, down, modifiers)
    }

    override fun type(text: String): Boolean {
        link.text(text)
        return true
    }

    /** Nothing may stay pressed over there. */
    private fun letGo() {
        held.toList().forEach { key(it, false) }
        (0..7).filter { modifiers and (1 shl it) != 0 }.forEach { key(0xE0 + it, false) }
        if (buttons != 0) {
            buttons = 0
            if (hasPointer) link.pointer(x, y, 0) else link.touch(MOUSE, Phase.Up, x, y)
        }
    }

    val canSend: Boolean get() = link.viewer.value != null

    suspend fun send(files: List<FileToSend>, use: Message.Files.Use) = link.send(files, use)

    fun copy(text: String) = link.copy(text)

    override fun closeLink() {
        letGo()
        link.close()
    }

    private companion object {
        /** Apart from real fingers. */
        const val MOUSE = 9

        /** What a step of a mouse wheel moves on most pages. */
        const val POINTS_PER_STEP = 100f
    }
}
