package app.ciderpane.android

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import app.ciderpane.android.media.HevcRenderer
import app.ciderpane.android.media.SoundFormat
import app.ciderpane.android.media.SoundPlayer
import app.ciderpane.android.ui.KeyMap
import app.ciderpane.core.DecoderEvents
import app.ciderpane.core.Device
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.PictureDecoder
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** The other device's pointer, as it is drawn here. */
class Pointer(
    val image: ImageBitmap? = null,
    /** The pixel of the image that points. */
    val hotX: Float = 0f,
    val hotY: Float = 0f,
    /** Pixels of the picture for each of the image. */
    val scale: Float = 1f,
    /** The least that one of the image's pixels is on this screen, in dp, so that it can be found. */
    val least: Float = 1.1f,
    val isVisible: Boolean = false,
    /** Where something over there put it, in the picture's pixels. */
    val x: Float = 0f,
    val y: Float = 0f,
    /** Goes up each time that happens. */
    val moves: Int = 0,
)

/** One other device's screen on this one. */
abstract class Session(val device: Device, isMuted: Boolean, format: SoundFormat, protected val log: (String) -> Unit) {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** This device has no decoder that can show the picture. */
    var cannotDecode by mutableStateOf(false)
        private set

    private lateinit var renderer: HevcRenderer
    private var surface: Surface? = null
    protected val sound = SoundPlayer(format).also { it.setMuted(isMuted) }

    abstract val state: StateFlow<LinkState>

    /** Whether it is used with a pointer, as a computer is. Otherwise fingers touch it. */
    abstract val hasPointer: Boolean
    abstract val pointer: Flow<Pointer>
    abstract val keys: KeyMap

    protected abstract fun requestKeyframe()

    protected fun decoder(events: DecoderEvents): PictureDecoder {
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
        if (new != null) requestKeyframe()
    }

    fun setMuted(muted: Boolean) = sound.setMuted(muted)

    /** A Mac makes its screen fit this one. */
    open fun resize(new: DisplayRequest) = Unit

    /** Picture pixels for each point of the other screen. */
    abstract fun pixelsPerPoint(pictureWidth: Int): Float

    /** Out of sight. */
    abstract fun pause()

    abstract fun resume()

    /** [x] and [y] are in the picture's pixels. */
    abstract fun movePointer(x: Float, y: Float)

    abstract fun button(button: PointerButton, down: Boolean, x: Float, y: Float)

    fun click(button: PointerButton, x: Float, y: Float) {
        button(button, true, x, y)
        button(button, false, x, y)
    }

    /** In points, down and to the right positive, as the fingers move. */
    abstract fun scroll(dx: Float, dy: Float)

    /** A key as [keys] numbers them. */
    abstract fun key(key: Int, down: Boolean)

    /** Types letters that needn't be on a keyboard. False when only [key] works. */
    open fun type(text: String): Boolean = false

    protected abstract fun closeLink()

    /** Takes the picture on screen for the list, then ends. */
    fun close(keepPicture: (ByteArray) -> Unit) {
        val end = {
            scope.cancel()
            closeLink()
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

    protected companion object {
        private const val SHOT_WIDTH = 960

        /** Four bytes for each pixel, red first. */
        fun bitmap(rgba: ByteArray, width: Int, height: Int, isPremultiplied: Boolean): ImageBitmap {
            if (!isPremultiplied) for (at in rgba.indices step 4) {
                val alpha = rgba[at + 3].toInt() and 0xFF
                for (color in at..at + 2) rgba[color] = ((rgba[color].toInt() and 0xFF) * alpha / 255).toByte()
            }
            return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }.asImageBitmap()
        }
    }
}
