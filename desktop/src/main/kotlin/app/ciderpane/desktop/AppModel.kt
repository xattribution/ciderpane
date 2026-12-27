package app.ciderpane.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.DeviceBook
import app.ciderpane.core.DevicePairing
import app.ciderpane.core.DevicePlace
import app.ciderpane.core.DeviceWaiting
import app.ciderpane.core.SecretBox
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.DeviceFinder
import app.ciderpane.desktop.windows.Explorer
import app.ciderpane.link.Address
import app.ciderpane.link.Identity
import app.ciderpane.link.PinBook
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import app.ciderpane.desktop.share.PcSharing
import java.io.File
import java.net.InetAddress
import java.util.Properties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image

/** The choices that hold for every Mac. */
class Settings(
    private val file: File,
    /** Where files from other devices go. */
    val downloads: File = Explorer.downloads,
) {
    private val values = Properties().apply { if (file.exists()) file.inputStream().use(::load) }

    var ctrlIsCommand by saved("ctrlIsCommand", true, String::toBooleanStrictOrNull)
    /** Whether this PC can be seen from other devices, also with the window closed. */
    var sharesPc by saved("sharesPc", false, String::toBooleanStrictOrNull)

    /** Whether it was said that Ciderpane goes on with the window closed. */
    var knowsTray by saved("knowsTray", false, String::toBooleanStrictOrNull)
    var playsSound by saved("playsSound", true, String::toBooleanStrictOrNull)

    /** Whether the bar stays in full screen, and where along the top it is: 0 is the left end, 1 the right. */
    var isBarPinned by saved("isBarPinned", false, String::toBooleanStrictOrNull)
    var barPlace by saved("barPlace", 0.5f) { text -> text.toFloatOrNull()?.takeIf { it in 0f..1f } }

    private fun <T : Any> saved(name: String, default: T, read: (String) -> T?) = object {
        private var state by mutableStateOf(values.getProperty(name)?.let(read) ?: default)

        operator fun getValue(settings: Settings, property: kotlin.reflect.KProperty<*>) = state

        operator fun setValue(settings: Settings, property: kotlin.reflect.KProperty<*>, value: T) {
            state = value
            values.setProperty(name, value.toString())
            file.absoluteFile.parentFile.mkdirs()
            file.outputStream().use { values.store(it, null) }
        }
    }
}

/** The last thing each Mac showed, so that the list shows the Macs as they are. Encrypted, as it may show anything. */
class LastPictures(private val folder: File, private val secrets: SecretBox) {
    private fun file(id: String) = File(folder, "$id.picture")

    fun load(id: String): ImageBitmap? = runCatching { Image.makeFromEncoded(secrets.open(file(id).readBytes())).toComposeImageBitmap() }.getOrNull()

    fun save(id: String, jpeg: ByteArray) {
        runCatching {
            folder.mkdirs()
            file(id).writeBytes(secrets.seal(jpeg))
        }
    }

    fun remove(id: String) {
        file(id).delete()
    }
}

class AppModel(
    folder: File,
    secrets: SecretBox,
    private val connector: Connector = Connector.direct,
    private val clipboard: (log: (String) -> Unit) -> ClipboardBridge = { ClipboardBridge(log = it) },
    private val takesKeyboard: Boolean = true,
    private val findPhone: suspend (key: String) -> List<Address> = DeviceFinder::addressesOf,
    /** Where this PC is shared: everywhere, unless this is a test. */
    shareAt: InetAddress? = null,
    downloads: File = Explorer.downloads,
) {
    val book = DeviceBook(File(folder, "macs.json"), secrets)
    val settings = Settings(File(folder, "settings.properties"), downloads)
    val pictures = LastPictures(folder, secrets)
    private val log = SessionLog(File(folder, "session.log"))

    /** The device on screen, or null for the list. */
    var session by mutableStateOf<Session?>(null)
        private set

    /** Who this PC is to devices with Ciderpane. */
    private val identity by lazy {
        val file = File(folder, "link.key")
        runCatching { Identity.fromBytes(secrets.open(file.readBytes())) }.getOrElse {
            Identity.create().also { new ->
                folder.mkdirs()
                file.writeBytes(secrets.seal(new.toBytes()))
            }
        }
    }

    /** What to type on another device to pair it with this PC from there. */
    val pin = PinBook(File(folder, "pin"), secrets::seal, secrets::open)

    val sharing = PcSharing(
        folder, { identity }, pin, settings, { runCatching { clipboard(log::write) }.getOrNull() }, log::write,
        if (shareAt == null) Kind.Pc.usualPort else 0, shareAt, isAnnounced = shareAt == null,
    )

    init {
        if (settings.sharesPc) sharing.start()
    }

    fun sharePc(on: Boolean) {
        settings.sharesPc = on
        if (on) sharing.start() else sharing.stop()
    }

    /** What this PC says it is on the network, so that it doesn't find itself. */
    suspend fun ownId() = withContext(Dispatchers.IO) { identity.id }

    private fun thisPc() = LinkSession.thisPc().copy(pin = pin.state.value == PinBook.State.On)

    fun pair(addresses: List<Address>) = DevicePairing(addresses, identity, thisPc(), log::write)

    /** Lets the devices at [places] pair with this PC from their side, until it is canceled. */
    suspend fun waitForPhones(places: () -> List<DevicePlace>, code: () -> String?, onPaired: (Device) -> Unit) {
        // Making or reading the key takes a moment.
        val identity = withContext(Dispatchers.IO) { identity }
        DeviceWaiting(identity, ::thisPc, pin, { key -> book.devices.value.any { it.key == key } }, log::write).run(places, code, onPaired)
    }

    fun open(phone: Device) {
        session?.close()
        session = LinkSession(phone, identity, settings, pictures, clipboard(log::write), takesKeyboard, findPhone, { book.learn(phone.id, it.addresses) }, log::write)
    }

    fun open(mac: Device, password: String, display: DisplayRequest) {
        session?.close()
        session = MacSession(mac, password, display, settings, pictures, connector, clipboard(log::write), takesKeyboard, log::write) { book.markProved(mac.id) }
    }

    /** Opens the same device again, with a new [password] if the old one was wrong. */
    fun retry(password: String?, display: DisplayRequest) {
        val old = session ?: return
        val mac = book.devices.value.find { it.id == old.device.id } ?: old.device
        if (old !is MacSession) return open(mac)
        if (password != null && mac.sealedPassword != null) book.save(mac, password)
        open(mac, password ?: old.password, display)
    }

    fun leave() {
        session?.close()
        session = null
    }

    suspend fun quit() {
        session?.closeAndWait()
        withContext(Dispatchers.IO) { sharing.stop() }
    }
}

/** What happened in recent sessions, for finding faults. It never holds passwords, typed text or names. */
class SessionLog(private val file: File) {
    @Synchronized
    fun write(text: String) {
        runCatching {
            file.parentFile.mkdirs()
            if (file.length() > MAX_BYTES) file.delete()
            file.appendText("${java.time.LocalDateTime.now()} $text\n")
        }
    }

    private companion object {
        const val MAX_BYTES = 1_000_000L
    }
}
