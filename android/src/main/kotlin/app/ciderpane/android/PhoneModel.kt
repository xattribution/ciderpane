package app.ciderpane.android

import app.ciderpane.android.share.PhoneFiles
import app.ciderpane.link.Address
import app.ciderpane.core.DevicePairing
import app.ciderpane.core.DevicePlace
import app.ciderpane.core.DeviceWaiting
import app.ciderpane.core.pairByCode
import app.ciderpane.link.Message
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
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
    val here by lazy { ThisDevice(this) }
    val sharing by lazy { Sharing(this) }

    /** How to reach a Mac. Tests put a pretend one here. */
    var connector: Connector = Connector.direct
}

/** The same three as in the Apple apps. */
enum class PointerSpeed(val factor: Float) {
    Slow(0.5f), Standard(1f), Fast(1.75f);

    val next get() = entries[(ordinal + 1) % entries.size]
}

/** Lives as long as the app's process, so that nothing that happens to the screen ends a session. */
class PhoneModel(private val app: CiderpaneApp) {
    val sharing get() = app.sharing
    val here get() = app.here
    private val folder = File(app.filesDir, "macs")
    private val settings = app.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val clipboard = PhoneClipboard(app, ::log)
    val book = DeviceBook(File(folder, "macs.json"), KeystoreSecrets)

    var session by mutableStateOf<Session?>(null)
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

    private var pointerSpeedState by mutableStateOf(PointerSpeed.entries.find { it.name == settings.getString("pointer speed", null) } ?: PointerSpeed.Standard)

    /** How fast a remote or a finger moves another device's pointer. */
    var pointerSpeed
        get() = pointerSpeedState
        set(value) {
            pointerSpeedState = value
            settings.edit { putString("pointer speed", value.name) }
        }

    private var knowsRemoteState by mutableStateOf(settings.getBoolean("knows remote", false))

    /** Whether what the remote's keys do was shown. */
    var knowsRemote
        get() = knowsRemoteState
        set(value) {
            knowsRemoteState = value
            settings.edit { putBoolean("knows remote", value) }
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

    /** [password] is a Mac's. [display] is what a Mac's screen is made like. */
    fun open(device: Device, password: String?, display: DisplayRequest) {
        leave()
        this.display = display
        clipboard.look()
        session = if (device.kind.isLinked) {
            LinkSession(device, sharing.identity, me(), here, isMuted, clipboard, PhoneFiles(app), { addressesOf(app, it) }, { book.learn(device.id, it.addresses) }, ::log)
        } else {
            MacSession(device, password.orEmpty(), display, isMuted, app.connector, clipboard, ::log) { book.markProved(device.id) }
        }
    }

    fun retry(password: String?) {
        val old = session ?: return
        val device = book.devices.value.find { it.id == old.device.id } ?: old.device
        if (password != null && device.sealedPassword != null) book.save(device, password)
        open(device, password ?: (old as? MacSession)?.password, display)
    }

    // Pairing

    private fun me() = Message.Hello(name = here.name, kind = here.kind.word, abilities = listOf("files"), addresses = here.addresses)

    fun findDevices() = findDevices(app, sharing.identity.id)

    fun pair(addresses: List<Address>) = DevicePairing(addresses, sharing.identity, me(), ::log)

    /** What came of a scanned code: a device to see from here, or one that sees this one from now on. */
    sealed interface Scanned {
        class Added(val device: Device) : Scanned
        class LetIn(val name: String) : Scanned
    }

    /** The code doesn't say whether its device wants to see or be seen, so both are tried. */
    suspend fun scanned(code: String, found: List<FoundDevice>): Scanned? = channelFlow {
        launch {
            val places = found.map { DevicePlace(listOf(it.address), it.key) }
            pairByCode(code, places, sharing.identity, me(), ::log)?.let { send(Scanned.Added(book.addPaired(it))) }
        }
        launch { sharing.host.value?.pairByCode(code)?.let { send(Scanned.LetIn(it.name)) } }
    }.firstOrNull()

    /** Lets the devices that are [found] add themselves here, by scanning [code] or typing this one's PIN. Runs until it is canceled. */
    suspend fun waitForDevices(found: () -> List<FoundDevice>, code: () -> String?, onAdded: (Device) -> Unit): Nothing =
        DeviceWaiting(sharing.identity, ::me, sharing.pin, { key -> book.devices.value.any { it.key == key } }, ::log)
            .run({ found().map { DevicePlace(listOf(it.address), it.key) } }, code) { onAdded(book.addPaired(it)) }

    fun leave() {
        val old = session ?: return
        session = null
        old.close { jpeg ->
            runCatching { picture(old.device.id).writeBytes(KeystoreSecrets.seal(jpeg)) }
            app.mainExecutor.execute { pictureCount++ }
        }
    }

    fun remove(device: Device) {
        book.remove(device.id)
        picture(device.id).delete()
    }

    fun loadPicture(id: String): ImageBitmap? = runCatching {
        val bytes = KeystoreSecrets.open(picture(id).readBytes())
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size).asImageBitmap()
    }.getOrNull()

    private fun picture(id: String) = File(folder, "$id.picture")

    /** Out of sight, the other device sends nothing, and the connection waits for a quick return. */
    fun onHidden() {
        leftAt = SystemClock.elapsedRealtime()
        session?.pause()
    }

    fun onShown() {
        sharing.resume()
        val session = session ?: return
        val ended = session.state.value as? LinkState.Ended
        if (ended?.needsPassword == true) return
        val away = SystemClock.elapsedRealtime() - leftAt
        // Android freezes apps out of sight, and the other device gives up on a viewer that says nothing.
        if (away > LONG_AWAY_MS || ended != null) retry(null) else session.resume()
    }

    fun onFocused() = clipboard.look()

    private fun log(text: String) {
        Log.i("Ciderpane", text)
    }

    private companion object {
        const val LONG_AWAY_MS = 60_000L
    }
}
