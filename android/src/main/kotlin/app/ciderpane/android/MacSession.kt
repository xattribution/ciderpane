package app.ciderpane.android

import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import app.ciderpane.android.media.SoundFormat
import app.ciderpane.android.ui.KeyMap
import app.ciderpane.android.ui.MacKeys
import app.ciderpane.core.Device
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.MacLink
import dev.sebastiano.geppetto.ard.core.CursorImage
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** One Mac on this screen. */
class MacSession(
    mac: Device,
    val password: String,
    private var display: DisplayRequest,
    isMuted: Boolean,
    connector: Connector,
    clipboard: PhoneClipboard,
    log: (String) -> Unit,
    onProved: () -> Unit,
) : Session(mac, isMuted, SoundFormat.Mac, log) {
    private val link = MacLink(
        mac, password, display,
        viewerName = Build.MODEL,
        decoder = ::decoder,
        speaker = sound,
        connector = connector,
        onProved = onProved,
        log = log,
    )

    override val state: StateFlow<LinkState> get() = link.state
    private val live: StateFlow<HighPerformanceSession?> get() = link.session

    init {
        scope.launch { live.collectLatest { session -> if (session != null) clipboard.run(session) } }
    }

    override val hasPointer = true
    override val keys: KeyMap = MacKeys

    private var shown: Pair<CursorImage, ImageBitmap>? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override val pointer: Flow<Pointer>
        get() = live.flatMapLatest { it?.cursor ?: emptyFlow() }.map { cursor ->
            val shape = cursor.image
            val image = shape?.let { shown?.takeIf { (from, _) -> from === shape }?.second ?: bitmap(shape).also { made -> shown = shape to made } }
            val points = shape?.scale?.toFloat() ?: 1f
            val width = (state.value as? LinkState.Live)?.width ?: display.widthPoints
            Pointer(
                image, shape?.hotspot?.x?.toFloat() ?: 0f, shape?.hotspot?.y?.toFloat() ?: 0f, pixelsPerPoint(width) / points, 1.1f / points,
                cursor.isVisible && !cursor.isCompositedInFrames, cursor.position?.x?.toFloat() ?: 0f, cursor.position?.y?.toFloat() ?: 0f, if (cursor.position == null) 0 else cursor.remoteMoves.toInt() + 1,
            )
        }

    private fun bitmap(image: CursorImage): ImageBitmap {
        val rgba = image.bgraPixels.copyOf()
        for (i in rgba.indices step 4) {
            val blue = rgba[i]
            rgba[i] = rgba[i + 2]
            rgba[i + 2] = blue
        }
        return bitmap(rgba, image.pixelSize.width, image.pixelSize.height, isPremultiplied = true)
    }

    override fun requestKeyframe() {
        live.value?.requestKeyframe()
    }

    override fun resize(new: DisplayRequest) {
        display = new
        link.resize(new)
    }

    override fun pixelsPerPoint(pictureWidth: Int): Float = (pictureWidth.toFloat() / display.widthPoints).coerceIn(1f, 2f)

    fun useOwnSession() = link.useOwnSession()

    override fun pause() {
        live.value?.run {
            releaseAll()
            pauseMedia()
        }
        sound.stop()
    }

    override fun resume() {
        live.value?.resumeMedia()
        link.retryNow()
    }

    override fun movePointer(x: Float, y: Float) {
        live.value?.movePointer(x.toInt(), y.toInt())
    }

    override fun button(button: PointerButton, down: Boolean, x: Float, y: Float) {
        val session = live.value ?: return
        if (down) session.pressPointer(button, x.toInt(), y.toInt()) else session.releasePointer(button, x.toInt(), y.toInt())
    }

    override fun scroll(dx: Float, dy: Float) {
        live.value?.scroll(dx, dy)
    }

    override fun key(key: Int, down: Boolean) {
        live.value?.key(key, down)
    }

    override fun closeLink() = link.close()
}
