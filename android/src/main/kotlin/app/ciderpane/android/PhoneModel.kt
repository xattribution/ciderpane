package app.ciderpane.android

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.content.edit
import app.ciderpane.android.share.Sharing
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.core.DeviceBook
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import java.io.File

class CiderpaneApp : Application() {
    val model by lazy { PhoneModel(this) }
    val sharing by lazy { Sharing(this) }

    /** How to reach a Mac. Tests put a pretend one here. */
    var connector: Connector = Connector.direct
}

/** Lives as long as the app's process, so that nothing that happens to the screen ends a session. */
class PhoneModel(private val app: CiderpaneApp) {
    val sharing get() = app.sharing
    private val folder = File(app.filesDir, "macs")
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val clipboard = PhoneClipboard(app, ::log)
    val book = DeviceBook(File(folder, "macs.json"), KeystoreSecrets)

    var session by mutableStateOf<PhoneSession?>(null)
        private set

    /** Counts the pictures saved, so that the list shows a new one. */
    var pictureCount by mutableStateOf(0)
        private set

    private var isTouchDirectState by mutableStateOf(settings.getBoolean("direct", false))
    var isTouchDirect
        get() = isTouchDirectState
        set(value) {
            isTouchDirectState = value
            settings.edit { putBoolean("direct", value) }
        }

    private var isMutedState by mutableStateOf(settings.getBoolean("muted", false))
    var isMuted
        get() = isMutedState
        set(value) {
            isMutedState = value
            settings.edit { putBoolean("muted", value) }
            session?.setMuted(value)
        }

    private var display = DisplayRequest(1280, 800, 2)
    private var leftAt = 0L

    fun open(mac: Device, password: String, display: DisplayRequest) {
        leave()
        this.display = display
        clipboard.look()
        session = PhoneSession(mac, password, display, isMuted, app.connector, clipboard, ::log) { book.markProved(mac.id) }
    }

    fun retry(password: String?) {
        val old = session ?: return
        val mac = book.devices.value.find { it.id == old.mac.id } ?: old.mac
        if (password != null && mac.sealedPassword != null) book.save(mac, password)
        open(mac, password ?: old.password, display)
    }

    fun leave() {
        val old = session ?: return
        session = null
        old.close { jpeg ->
            runCatching { picture(old.mac.id).writeBytes(KeystoreSecrets.seal(jpeg)) }
            app.mainExecutor.execute { pictureCount++ }
        }
    }

    fun remove(mac: Device) {
        book.remove(mac.id)
        picture(mac.id).delete()
    }

    fun loadPicture(id: String): ImageBitmap? = runCatching {
        val bytes = KeystoreSecrets.open(picture(id).readBytes())
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
    }.getOrNull()

    private fun picture(id: String) = File(folder, "$id.picture")

    /** Out of sight, the Mac sends nothing, and the connection waits for a quick return. */
    fun onHidden() {
        leftAt = SystemClock.elapsedRealtime()
        session?.pause()
    }

    fun onShown() {
        val session = session ?: return
        val away = SystemClock.elapsedRealtime() - leftAt
        val ended = session.state.value as? LinkState.Ended
        // Android freezes apps out of sight, and the Mac gives up on a viewer that says nothing.
        if (away > LONG_AWAY_MS || (ended != null && !ended.needsPassword)) retry(null) else session.resume()
    }

    fun onFocused() = clipboard.look()

    private fun log(text: String) {
        Log.i("Ciderpane", text)
    }

    private companion object {
        const val LONG_AWAY_MS = 60_000L
    }
}
