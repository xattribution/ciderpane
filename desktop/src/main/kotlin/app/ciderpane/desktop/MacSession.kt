package app.ciderpane.desktop

import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.core.MacLink
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.KeyboardCapture
import app.ciderpane.desktop.windows.MacKeyMap
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** One Mac on this PC's screen. */
class MacSession(
    device: Device,
    val password: String,
    display: DisplayRequest,
    settings: Settings,
    pictures: LastPictures,
    connector: Connector,
    clipboard: ClipboardBridge,
    /** Off in tests, which must not take the keyboard of whoever runs them. */
    takesKeyboard: Boolean = true,
    log: (String) -> Unit,
    onProved: () -> Unit,
) : Session(device, settings, pictures, SoundFormat.MacEld, log) {
    private val link = MacLink(
        device, password, display,
        viewerName = System.getenv("COMPUTERNAME") ?: "Windows PC",
        decoder = { events -> HevcDecoder(events, surface, log = log) },
        speaker = speaker,
        connector = connector,
        onProved = onProved,
        log = log,
    )

    override val state: StateFlow<LinkState> get() = link.state
    val live: StateFlow<HighPerformanceSession?> get() = link.session

    private val keys = MacKeyMap(settings.ctrlIsCommand)
    override val keyboard = if (!takesKeyboard) null else KeyboardCapture(
        keys,
        send = { keysym, down -> live.value?.key(keysym, down) },
        releaseAll = { live.value?.releaseAll() },
        onFullScreen = { onFullScreen() },
        log = log,
    )

    init {
        scope.launch { live.collectLatest { session -> if (session != null) clipboard.run(session) } }
    }

    fun toggleCtrlIsCommand() {
        settings.ctrlIsCommand = !settings.ctrlIsCommand
        keys.ctrlIsCommand = settings.ctrlIsCommand
    }

    fun resize(display: DisplayRequest) = link.resize(display)

    fun useOwnSession() = link.useOwnSession()

    fun movePointer(x: Int, y: Int) {
        live.value?.movePointer(x, y)
    }

    fun button(button: PointerButton, down: Boolean, x: Int, y: Int) {
        val session = live.value ?: return
        if (down) session.pressPointer(button, x, y) else session.releasePointer(button, x, y)
    }

    /** [dx] and [dy] in wheel steps, down and to the right positive, as Windows counts them. */
    fun scroll(dx: Float, dy: Float) {
        live.value?.scroll(-dx * POINTS_PER_STEP, -dy * POINTS_PER_STEP)
    }

    override fun closeLink() = link.close()

    override suspend fun awaitLink() = link.closeAndWait()

    private companion object {
        const val POINTS_PER_STEP = 40f
    }
}
