package app.ciderpane.android.share

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit
import app.ciderpane.android.CiderpaneApp
import app.ciderpane.android.LINK_SERVICE
import app.ciderpane.android.KeystoreSecrets
import app.ciderpane.android.adb.Adb
import app.ciderpane.android.adb.WirelessDebugging
import app.ciderpane.android.adb.WrongCode
import app.ciderpane.android.helper.Helper
import app.ciderpane.android.helper.HelperProvider
import app.ciderpane.android.helper.IHelper
import app.ciderpane.core.Kind
import app.ciderpane.link.Address
import app.ciderpane.link.GuestBook
import app.ciderpane.link.Host
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.PinBook
import app.ciderpane.link.Reach
import app.ciderpane.link.Screen
import app.ciderpane.link.Stage
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Shares this device's screen with the devices that were paired. */
class Sharing(private val app: CiderpaneApp) {
    enum class State {
        Off,

        /** Android doesn't let this app do it yet: see [Setup]. */
        NeedsSetup,
        Starting,
        Ready,

        /** Set up, but the helper isn't running, and this phone is not on Wi-Fi, where it could be started. */
        NeedsWifi,
    }

    private val folder = File(app.filesDir, "share")
    private val settings = app.getSharedPreferences("sharing", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val here get() = app.here

    /** Who this device is, for whoever it sees and whoever sees it. */
    val identity by lazy { identity("link", Identity::create) }
    private val adb by lazy { Adb(identity("debugging", Adb::newIdentity)) }
    val guests = GuestBook(File(folder, "viewers.json"))

    /** What this device plays, where the helper can't hear it. Only TVs need it. */
    val sound = OwnSound(app, ::log)

    /** What to type on a computer to pair it with this phone from there. */
    val pin = PinBook(File(folder, "pin"), KeystoreSecrets::seal, KeystoreSecrets::open)

    private val _state = MutableStateFlow(State.Off)
    val state: StateFlow<State> = _state.asStateFlow()
    private val _host = MutableStateFlow<Host?>(null)

    /** The sharing end of the link, while sharing is on. */
    val host: StateFlow<Host?> = _host.asStateFlow()

    val isOn: Boolean get() = settings.getBoolean("on", false)
    private var running: Job? = null
    private var announcement: NsdManager.RegistrationListener? = null

    /** Kept across restarts of the phone, until it is turned off. */
    fun turnOn() {
        settings.edit { putBoolean("on", true) }
        if (_state.value == State.Off) _state.value = State.Starting
        SharingService.start(app)
    }

    fun turnOff() {
        settings.edit { putBoolean("on", false) }
        stop()
        SharingService.stop(app)
    }

    /** Goes on with what was turned on. Android ends it for good when the app is stopped by force, until someone opens it. */
    fun resume() {
        if (isOn && _state.value == State.Off) turnOn()
    }

    /** What [SharingService] does for as long as it runs. */
    @Synchronized
    fun run() {
        if (running?.isActive == true) return
        running = scope.launch {
            _state.value = State.Starting
            openHost()
            while (true) {
                val helper = helper()
                if (helper != null) {
                    _state.value = State.Ready
                    val fetching = if (here.isTv) launch { fetchSound(helper) } else null
                    HelperProvider.helper.first { it != helper }
                    fetching?.cancel()
                    log("the helper has ended")
                    _state.value = State.Starting
                    continue
                }
                _state.value = if (isSetUp()) State.NeedsWifi else State.NeedsSetup
                // Back on a network, or set up in the meantime. Otherwise again after a while.
                withTimeoutOrNull(RETRY_MS) { HelperProvider.helper.filterNotNull().first() } ?: networkChanges.firstChange()
            }
        }
    }

    /** After a restart, gets the sound that the person has allowed. That needs the app in front for a moment, so not while something plays. */
    private suspend fun fetchSound(helper: IHelper) {
        repeat(FETCHES) {
            while (!sound.isOn.value || sound.isReady || !sound.isKept() || sound.isPlaying) delay(RETRY_MS)
            runCatching { helper.fetchSound() }.onFailure { log("couldn't fetch the sound: $it") }
            delay(RETRY_MS)
        }
    }

    /** The person said yes to Android. The helper keeps that, for the next start. */
    fun soundAllowed(data: Intent) {
        sound.allowed(data)
        if (sound.isReady) scope.launch { runCatching { HelperProvider.helper.value?.keepSound(true) }.onFailure { log("the yes isn't kept: $it") } }
    }

    fun turnSoundOff() {
        sound.turnOff()
        scope.launch { runCatching { HelperProvider.helper.value?.keepSound(false) } }
    }

    @Synchronized
    fun stop() {
        running?.cancel()
        running = null
        announcement?.let { runCatching { app.getSystemService(NsdManager::class.java).unregisterService(it) } }
        announcement = null
        _host.value?.close()
        _host.value = null
        sound.release()
        runCatching { HelperProvider.helper.value?.stop() }
        _state.value = State.Off
    }

    /** The device has to be paired again before it can see this phone. */
    fun remove(key: String) = _host.value?.remove(key) ?: guests.remove(key)

    private suspend fun openHost() {
        while (_host.value == null) {
            val host = Host(identity, here.kind.usualPort, guests, PhoneStage(), pin, here.noun, log = ::log)
            try {
                host.start()
                _host.value = host
                announce()
            } catch (failure: IOException) {
                log("port ${here.kind.usualPort} is taken: $failure")
                host.close()
                delay(3000)
            }
        }
    }

    private fun announce() {
        val service = NsdServiceInfo().apply {
            serviceName = here.name
            serviceType = LINK_SERVICE
            port = here.kind.usualPort
            setAttribute("v", "${Message.VERSION}")
            setAttribute("id", identity.id)
            setAttribute("kind", here.kind.word)
            setAttribute("name", here.name)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(service: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(service: NsdServiceInfo, error: Int) = log("can't be found on the network: $error")
            override fun onServiceUnregistered(service: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(service: NsdServiceInfo, error: Int) = Unit
        }
        announcement = listener
        app.getSystemService(NsdManager::class.java).registerService(service, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    // The helper

    private fun mayChangeSettings() = app.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun isSetUp() = mayChangeSettings()

    private suspend fun helper(): IHelper? {
        val running = HelperProvider.helper.value ?: withTimeoutOrNull(1500) { HelperProvider.helper.filterNotNull().first() }
        if (running != null) {
            if (runCatching { running.apk() }.getOrNull() == app.applicationInfo.sourceDir) return running
            // From before an update: it has the rights to put the new one in its place.
            log("replacing the helper from before the update")
            runCatching { running.renew() }
            withTimeoutOrNull(HELPER_MS) { HelperProvider.helper.first { it != null && it != running } }?.let { return it }
        }
        return if (isSetUp()) startHelper() else null
    }

    /** Starts the helper through Wireless debugging, which is on only for as long as that takes. A TV's debugging stays on. */
    private suspend fun startHelper(): IHelper? = withContext(Dispatchers.IO) {
        val wasOn = Setup.isWirelessDebuggingOn(app)
        try {
            val command = Helper.command(app.applicationInfo.sourceDir, app.packageName, app.applicationInfo.uid)
            if (here.isTv) {
                adb.shell(NETWORK_DEBUGGING, command)
                return@withContext withTimeoutOrNull(HELPER_MS) { HelperProvider.helper.filterNotNull().first() }
            }
            if (!wasOn) Settings.Global.putInt(app.contentResolver, Setup.WIRELESS_DEBUGGING, 1)
            // Android can remember a port from before for a while.
            val started = withTimeoutOrNull(START_MS) {
                WirelessDebugging.ports(app).firstOrNull { port -> runCatching { adb.shell(port, command) }.onFailure { log("not at port $port: $it") }.isSuccess }
            }
            if (started == null) null else withTimeoutOrNull(HELPER_MS) { HelperProvider.helper.filterNotNull().first() }
        } catch (failure: Exception) {
            log("couldn't start the helper: $failure")
            null
        } finally {
            // Without USB debugging, this would end everything that debugging has started, the helper too.
            if (!wasOn && !here.isTv && Setup.isUsbDebuggingOn(app)) runCatching { Settings.Global.putInt(app.contentResolver, Setup.WIRELESS_DEBUGGING, 0) }
        }
    }

    /** Pairs this app with the phone's own Wireless debugging, once, with the [code] on the page at [port]. */
    suspend fun setUp(port: Int, code: String): Unit = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 31) throw IOException("This needs Android 12.")
        adb.pair(port, code)
        val start = setUpCommand()
        withTimeoutOrNull(START_MS) { WirelessDebugging.ports(app).firstOrNull { at -> runCatching { adb.shell(at, start) }.isSuccess } }
            ?: throw IOException("Wireless debugging was turned off.")
        withTimeoutOrNull(HELPER_MS) { HelperProvider.helper.filterNotNull().first() } ?: throw IOException("Android didn't start the helper.")
    }

    private fun setUpCommand() = "pm grant ${app.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}; cmd deviceidle whitelist +${app.packageName}; " +
        Helper.command(app.applicationInfo.sourceDir, app.packageName, app.applicationInfo.uid)

    suspend fun hasNetworkDebugging(): Boolean = withContext(Dispatchers.IO) { adb.isOpen(NETWORK_DEBUGGING) }

    /** Has the TV ask whether this app may use its debugging, once. */
    suspend fun setUpTv(): Unit = withContext(Dispatchers.IO) {
        try {
            adb.shell(NETWORK_DEBUGGING, setUpCommand(), asks = true)
        } catch (failure: IOException) {
            log("the TV's debugging said no: $failure")
            throw IOException("The TV didn't allow it. Try again, and choose “Always allow”.")
        }
        withTimeoutOrNull(HELPER_MS) { HelperProvider.helper.filterNotNull().first() } ?: throw IOException("Android didn't start the helper.")
    }

    private fun identity(name: String, create: () -> Identity): Identity {
        val file = File(folder, "$name.key")
        if (file.exists()) runCatching { return Identity.fromBytes(KeystoreSecrets.open(file.readBytes())) }.onFailure { log("a new key, the old can't be read: $it") }
        folder.mkdirs()
        return create().also { file.writeBytes(KeystoreSecrets.seal(it.toBytes())) }
    }

    // What viewers get to see

    private inner class PhoneStage : Stage {
        override fun hello() = Message.Hello(
            name = here.name, kind = here.kind.word,
            abilities = listOf(
                "touch", "scroll", "key", "text", "clipboard", "sound", "files", Message.Action.BACK, Message.Action.HOME, Message.Action.RECENTS, Message.Action.NOTIFICATIONS,
                Message.Action.POWER, Message.Action.SCREEN_OFF, Message.Action.SCREEN_ON, Message.Action.ROTATE, Message.Action.VOLUME_UP, Message.Action.VOLUME_DOWN,
                Message.Action.UP, Message.Action.DOWN, Message.Action.LEFT, Message.Action.RIGHT, Message.Action.SELECT, Message.Action.PLAY_PAUSE,
            ),
            addresses = here.addresses,
        )

        override fun receive(files: Message.Files) = PhoneFiles(app).receive(files)

        override fun displays(): List<Message.Display> {
            val metrics = app.resources.displayMetrics
            return listOf(Message.Display(0, here.name, metrics.widthPixels, metrics.heightPixels, metrics.densityDpi))
        }

        override fun open(request: Message.Open, outlet: Outlet): Screen {
            val helper = HelperProvider.helper.value ?: throw IOException(
                if (isSetUp()) "The ${here.noun} needs Wi-Fi once to start sharing again." else "Finish “Share this ${here.noun}” in Ciderpane on the ${here.noun}.",
            )
            return try {
                ScrcpyScreen(helper, request, outlet, if (here.isTv) sound else null, ::log)
            } catch (failure: Exception) {
                log("scrcpy didn't start: $failure")
                throw IOException("The ${here.noun} couldn't start sharing its screen.")
            }
        }
    }

    private val networkChanges = object {
        /** Returns when a network comes up, or after a while. */
        suspend fun firstChange() {
            val change = MutableStateFlow(0)
            val manager = app.getSystemService(ConnectivityManager::class.java)
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    change.value++
                }
            }
            manager.registerDefaultNetworkCallback(callback)
            try {
                // The first call is about the network that is there already.
                withTimeoutOrNull(LONG_RETRY_MS) { change.first { it >= 2 } }
            } finally {
                manager.unregisterNetworkCallback(callback)
            }
        }
    }

    private fun log(text: String) {
        Log.i("Ciderpane", text)
    }

    companion object {
        /** Where a TV's debugging listens. */
        private const val NETWORK_DEBUGGING = 5555
        private const val RETRY_MS = 5_000L
        private const val FETCHES = 3
        private const val LONG_RETRY_MS = 60_000L
        private const val START_MS = 15_000L
        private const val HELPER_MS = 10_000L

        fun isWrongCode(failure: Throwable) = failure is WrongCode
    }
}

/** What the person has to turn on before Android allows sharing. */
object Setup {
    const val WIRELESS_DEBUGGING = "adb_wifi_enabled"

    private fun isOn(context: Context, setting: String) = runCatching { Settings.Global.getInt(context.contentResolver, setting, 0) == 1 }.getOrDefault(false)

    fun areDeveloperOptionsOn(context: Context) = isOn(context, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED)
    fun isUsbDebuggingOn(context: Context) = isOn(context, Settings.Global.ADB_ENABLED)
    fun isWirelessDebuggingOn(context: Context) = isOn(context, WIRELESS_DEBUGGING)
}
