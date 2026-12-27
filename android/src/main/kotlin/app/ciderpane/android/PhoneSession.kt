package app.ciderpane.android

import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.ciderpane.android.media.HevcRenderer
import app.ciderpane.android.media.SoundPlayer
import app.ciderpane.core.DecoderEvents
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.core.MacLink
import app.ciderpane.core.PictureDecoder
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** One Mac on this phone's screen. */
class PhoneSession(
    val mac: Device,
    val password: String,
    display: DisplayRequest,
    isMuted: Boolean,
    connector: Connector,
    clipboard: PhoneClipboard,
    log: (String) -> Unit,
    onProved: () -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** This phone has no decoder that can show the picture. */
    var cannotDecode by mutableStateOf(false)
        private set

    private lateinit var renderer: HevcRenderer
    private var surface: Surface? = null
    private var display = display
    private val sound = SoundPlayer().also { it.setMuted(isMuted) }
    private val link = MacLink(
        mac, password, display,
        viewerName = Build.MODEL,
        decoder = { events -> decoder(events, log) },
        speaker = sound,
        connector = connector,
        onProved = onProved,
        log = log,
    )

    val state: StateFlow<LinkState> get() = link.state
    val live: StateFlow<HighPerformanceSession?> get() = link.session

    init {
        scope.launch { live.collectLatest { session -> if (session != null) clipboard.run(session) } }
    }

    private fun decoder(events: DecoderEvents, log: (String) -> Unit): PictureDecoder {
        renderer = HevcRenderer(events::decoded, events::failed, { error -> cannotDecode = true; log("no decoder works: $error") }, log)
        return object : PictureDecoder {
            override fun decode(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean, width: Int, height: Int): Boolean {
                renderer.setSize(width, height)
                return renderer.feed(annexB, rtpTimestamp, isKeyframe)
            }

            override fun restart() = renderer.resetChain()

            override fun close() = renderer.close()
        }
    }

    fun setSurface(new: Surface?) {
        surface = new
        renderer.setSurface(new)
        // A new surface starts empty, and only a whole picture can fill it.
        if (new != null) live.value?.requestKeyframe()
    }

    fun resize(new: DisplayRequest) {
        display = new
        link.resize(new)
    }

    /** Picture pixels for each point of the Mac's screen. */
    fun pixelsPerPoint(pictureWidth: Int): Float = (pictureWidth.toFloat() / display.widthPoints).coerceIn(1f, 2f)

    fun setMuted(muted: Boolean) = sound.setMuted(muted)

    fun useOwnSession() = link.useOwnSession()

    fun pause() {
        live.value?.run {
            releaseAll()
            pauseMedia()
        }
        sound.stop()
    }

    fun resume() {
        live.value?.resumeMedia()
        link.retryNow()
    }

    fun movePointer(x: Float, y: Float) {
        live.value?.movePointer(x.toInt(), y.toInt())
    }

    fun button(button: PointerButton, down: Boolean, x: Float, y: Float) {
        val session = live.value ?: return
        if (down) session.pressPointer(button, x.toInt(), y.toInt()) else session.releasePointer(button, x.toInt(), y.toInt())
    }

    fun click(button: PointerButton, x: Float, y: Float) {
        button(button, true, x, y)
        button(button, false, x, y)
    }

    /** In points, down and to the right positive, as the fingers move. */
    fun scroll(dx: Float, dy: Float) {
        live.value?.scroll(dx, dy)
    }

    fun key(keysym: Int, down: Boolean) {
        live.value?.key(keysym, down)
    }

    /** Takes the picture on screen for the list, then ends. */
    fun close(keepPicture: (ByteArray) -> Unit) {
        val end = {
            scope.cancel()
            link.close()
        }
        val from = surface
        val live = state.value as? LinkState.Live
        if (from == null || !from.isValid || live == null) return end()
        val shot = Bitmap.createBitmap(SHOT_WIDTH, maxOf(1, SHOT_WIDTH * live.height / live.width), Bitmap.Config.ARGB_8888)
        runCatching {
            PixelCopy.request(from, shot, { result ->
                if (result == PixelCopy.SUCCESS) {
                    Thread { keepPicture(ByteArrayOutputStream().also { shot.compress(Bitmap.CompressFormat.JPEG, 82, it) }.toByteArray()) }.start()
                }
            }, Handler(Looper.getMainLooper()))
        }
        end()
    }

    private companion object {
        const val SHOT_WIDTH = 960
    }
}
