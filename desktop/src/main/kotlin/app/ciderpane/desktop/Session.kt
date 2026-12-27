package app.ciderpane.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import app.ciderpane.core.Device
import app.ciderpane.core.LinkState
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.media.VideoSurface
import app.ciderpane.desktop.media.WindowsSpeaker
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.KeyboardCapture
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

/** One device on this PC's screen: its picture and sound, and this PC's keyboard. */
abstract class Session(val device: Device, protected val settings: Settings, private val pictures: LastPictures, sound: SoundFormat, protected val clipboard: ClipboardBridge, log: (String) -> Unit) {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val count = AtomicLong()

    /** Goes up with every picture, which redraws the screen. */
    var pictureCount by mutableLongStateOf(0)
        private set

    val surface = VideoSurface { pictureCount = count.incrementAndGet() }
    protected val speaker = WindowsSpeaker(sound, log).also { it.isMuted = !settings.playsSound }

    abstract val state: StateFlow<LinkState>

    val transfers = Transfers(scope, clipboard, settings.downloads, log)

    /** Files are being dragged over the picture, at ([x], [y]) of it, from 0 to 1. Each call moves them on. */
    abstract fun dragOver(names: List<String>, x: Float, y: Float)

    /** They were taken away again. */
    abstract fun dragAway()

    /** They were let go over the picture. */
    abstract fun drop(files: List<File>)

    /** Pastes the files on the clipboard of Windows into the other device. False when there are none. */
    protected fun pastes(send: (List<File>) -> Unit): Boolean {
        val files = clipboard.files()
        if (files.isEmpty()) return false
        send(files)
        return true
    }

    /** Null in tests, which must not take the keyboard of whoever runs them. */
    protected abstract val keyboard: KeyboardCapture?
    var onFullScreen: () -> Unit = {}

    fun setCapturing(on: Boolean) {
        keyboard?.isCapturing = on
    }

    /** In full screen another PC gets the keys that switch between programs, too. */
    fun takeSwitching(on: Boolean) {
        keyboard?.takesSwitching = on
    }

    fun toggleSound() {
        settings.playsSound = !settings.playsSound
        speaker.isMuted = !settings.playsSound
    }

    fun close() {
        keepPicture()
        keyboard?.close()
        scope.cancel()
        closeLink()
        surface.close()
    }

    suspend fun closeAndWait() {
        close()
        awaitLink()
    }

    protected abstract fun closeLink()

    protected abstract suspend fun awaitLink()

    private fun keepPicture() {
        val (width, height) = surface.size ?: return
        val scale = SHOT_SIDE / maxOf(width, height)
        val shotWidth = maxOf(1, (width * scale).toInt())
        val shotHeight = maxOf(1, (height * scale).toInt())
        Surface.makeRasterN32Premul(shotWidth, shotHeight).use { shot ->
            if (!surface.draw(shot.canvas, Rect.makeWH(shotWidth.toFloat(), shotHeight.toFloat()))) return
            shot.makeImageSnapshot().use { image -> image.encodeToData(EncodedImageFormat.JPEG, 82)?.use { pictures.save(device.id, it.bytes) } }
        }
    }

    private companion object {
        const val SHOT_SIDE = 960f
    }
}
