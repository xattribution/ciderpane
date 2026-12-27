package app.ciderpane.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.core.MacLink
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.VideoSurface
import app.ciderpane.desktop.media.WindowsSpeaker
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.KeyboardCapture
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** One Mac on this PC's screen: its picture, sound, keyboard and clipboard. */
class MacSession(
    val mac: Device,
    val password: String,
    display: DisplayRequest,
    private val settings: Settings,
    private val pictures: LastPictures,
    connector: Connector,
    clipboard: ClipboardBridge,
    /** Off in tests, which must not take the keyboard of whoever runs them. */
    takesKeyboard: Boolean = true,
    log: (String) -> Unit,
    onProved: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val count = AtomicLong()

    /** Goes up with every picture, which redraws the screen. */
    var pictureCount by mutableLongStateOf(0)
        private set

    val surface = VideoSurface { pictureCount = count.incrementAndGet() }
    private val speaker = WindowsSpeaker(log).also { it.isMuted = !settings.playsSound }
    private val link = MacLink(
        mac, password, display,
        viewerName = System.getenv("COMPUTERNAME") ?: "Windows PC",
        decoder = { events -> HevcDecoder(events, surface, log = log) },
        speaker = speaker,
        connector = connector,
        onProved = onProved,
        log = log,
    )

    val state: StateFlow<LinkState> get() = link.state
    val live: StateFlow<HighPerformanceSession?> get() = link.session

    var onFullScreen: () -> Unit = {}
    private val keyboard = if (!takesKeyboard) null else KeyboardCapture(
        send = { keysym, down -> live.value?.key(keysym, down) },
        releaseAll = { live.value?.releaseAll() },
        onFullScreen = { onFullScreen() },
        log = log,
    ).also { it.ctrlIsCommand = settings.ctrlIsCommand }

    init {
        scope.launch { live.collectLatest { session -> if (session != null) clipboard.run(session) } }
    }

    fun setCapturing(on: Boolean) {
        keyboard?.isCapturing = on
    }

    fun toggleSound() {
        settings.playsSound = !settings.playsSound
        speaker.isMuted = !settings.playsSound
    }

    fun toggleCtrlIsCommand() {
        settings.ctrlIsCommand = !settings.ctrlIsCommand
        keyboard?.ctrlIsCommand = settings.ctrlIsCommand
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

    fun close() {
        keepPicture()
        keyboard?.close()
        scope.cancel()
        link.close()
        surface.close()
    }

    suspend fun closeAndWait() {
        close()
        link.closeAndWait()
    }

    private fun keepPicture() {
        val (width, height) = surface.size ?: return
        val shotHeight = maxOf(1, SHOT_WIDTH * height / width)
        Surface.makeRasterN32Premul(SHOT_WIDTH, shotHeight).use { shot ->
            if (!surface.draw(shot.canvas, Rect.makeWH(SHOT_WIDTH.toFloat(), shotHeight.toFloat()))) return
            shot.makeImageSnapshot().use { image -> image.encodeToData(EncodedImageFormat.JPEG, 82)?.use { pictures.save(mac.id, it.bytes) } }
        }
    }

    private companion object {
        const val POINTS_PER_STEP = 40f
        const val SHOT_WIDTH = 960
    }
}
