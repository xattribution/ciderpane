package app.ciderpane.desktop.share

import app.ciderpane.core.Kind
import app.ciderpane.desktop.Settings
import app.ciderpane.desktop.Transfers
import app.ciderpane.desktop.windows.Announcement
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.Address
import app.ciderpane.link.FileSink
import app.ciderpane.link.FileToSend
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.GuestBook
import app.ciderpane.link.Host
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.PinBook
import app.ciderpane.link.Reach
import app.ciderpane.link.Screen
import app.ciderpane.link.Stage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Shares this PC's screen with the devices that were paired. */
class PcSharing(
    folder: File,
    private val identity: () -> Identity,
    private val pin: PinBook,
    private val settings: Settings,
    private val clipboard: () -> ClipboardBridge?,
    private val log: (String) -> Unit,
    private val port: Int = Kind.Pc.usualPort,
    /** Where to listen: everywhere, unless this is a test. */
    private val at: InetAddress? = null,
    private val isAnnounced: Boolean = true,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val guests = GuestBook(File(folder, "viewers.json"))
    private val _host = MutableStateFlow<Host?>(null)

    /** The sharing end of the link, while sharing is on and the network lets it. */
    val host: StateFlow<Host?> = _host.asStateFlow()
    private val _problem = MutableStateFlow<String?>(null)
    val problem: StateFlow<String?> = _problem.asStateFlow()
    private val bridge by lazy { clipboard() }

    /** Files that viewers send. */
    val transfers by lazy { Transfers(scope, bridge ?: ClipboardBridge(log = log), settings.downloads, log) }
    private var running: Job? = null
    private var announcement: Announcement? = null

    @Synchronized
    fun start() {
        if (running?.isActive == true) return
        running = scope.launch {
            while (true) {
                val host = Host(identity(), port, guests, PcStage(), pin, what = "PC", at = at, log = log)
                try {
                    host.start()
                } catch (failure: IOException) {
                    log("port $port is taken: $failure")
                    host.close()
                    _problem.value = "Another program uses the port that sharing needs. Is Ciderpane open twice?"
                    delay(3000)
                    continue
                }
                _problem.value = null
                synchronized(this@PcSharing) {
                    // Turned off in the meantime.
                    if (running?.isActive != true) return@launch host.close()
                    _host.value = host
                    if (isAnnounced) announcement = Announcement(
                        "_ciderpane._tcp", name(), port, mapOf("v" to "${Message.VERSION}", "id" to identity().id, "kind" to Kind.Pc.word, "name" to name()), log,
                    )
                }
                return@launch
            }
        }
    }

    @Synchronized
    fun stop() {
        running?.cancel()
        running = null
        announcement?.close()
        announcement = null
        _host.value?.close()
        _host.value = null
        _problem.value = null
    }

    /** The device has to be paired again before it can see this PC. */
    fun remove(key: String) = _host.value?.remove(key) ?: guests.remove(key)

    /** At home and over Tailscale, nearest first. */
    fun addresses(): List<Address> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback && !it.isVirtual && !isMadeUp(it) }
            .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }
            .map { Address(it.hostAddress!!, port) }.filter { it.reach != Reach.Remote }.sortedBy { it.reach }
    }.getOrDefault(emptyList())

    /** Networks that exist only inside this PC. */
    private fun isMadeUp(network: NetworkInterface) = MADE_UP.any { network.displayName.contains(it, ignoreCase = true) }

    private inner class PcStage : Stage {
        override fun hello() = Message.Hello(name = name(), kind = Kind.Pc.word, abilities = PcScreen.abilities, addresses = addresses())

        override fun displays() = runCatching { PcDisplay.all().described() }.getOrDefault(emptyList())

        override fun open(request: Message.Open, outlet: Outlet): Screen = PcScreen(request, outlet, bridge, ::sendPicture, log)

        override fun receive(files: Message.Files): FileSink {
            if (files.use == Message.Files.Use.Clipboard && files.files.size == 1 && files.size < MOST_PICTURE) return PictureSink()
            return transfers.receive(_host.value?.viewer?.value?.name ?: "another device", files) { }
        }
    }

    private suspend fun sendPicture(png: ByteArray) {
        val picture = FileToSend("Picture.png", png.size.toLong(), "image/png") { png.inputStream() }
        // The viewer may not take files at all. It was only copied, so that is no news.
        try {
            _host.value?.send(listOf(picture), Message.Files.Use.Clipboard)
        } catch (failure: FilesFailed) {
            log("a copied picture wasn't sent: ${failure.words}")
        }
    }

    /** One picture that was copied on the viewer. */
    private inner class PictureSink : FileSink {
        private val bytes = ByteArrayOutputStream()
        override fun next(file: Message.Files.File) = bytes
        override fun done() {
            scope.launch { bridge?.offerPicture(bytes.toByteArray()) }
        }

        override fun undo(why: Message.FilesEnd) = Unit
    }

    companion object {
        private val MADE_UP = listOf("Hyper-V", "VMware", "VirtualBox", "WSL", "Docker")
        private const val MOST_PICTURE = 64L shl 20

        fun name(): String = System.getenv("COMPUTERNAME") ?: "Windows PC"
    }
}
