package app.ciderpane.android.share

import android.widget.Toast
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import app.ciderpane.android.CiderpaneApp
import app.ciderpane.android.MainActivity
import app.ciderpane.android.R
import app.ciderpane.android.adb.WirelessDebugging
import app.ciderpane.link.Guest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Keeps sharing alive while the app isn't on screen, and always shows that it is on and who is watching. */
class SharingService : Service() {
    private val app get() = application as CiderpaneApp
    private val noun get() = app.here.noun
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Set while the person is on Android's page with the pairing code. The code is typed into the notification, as leaving that page ends the pairing. */
    private val setup = MutableStateFlow<SetupStep?>(null)
    private var settingUp: Job? = null
    private val pairingPort = MutableStateFlow<Int?>(null)

    private sealed interface SetupStep {
        data object Waiting : SetupStep
        data object TypeCode : SetupStep
        data object Working : SetupStep
        data class Failed(val why: String) : SetupStep
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).run {
            createNotificationChannel(NotificationChannel(CHANNEL, "Sharing this $noun", NotificationManager.IMPORTANCE_LOW))
            createNotificationChannel(NotificationChannel(ADDED_CHANNEL, "Devices added with the PIN", NotificationManager.IMPORTANCE_HIGH))
            createNotificationChannel(NotificationChannel(SETUP_CHANNEL, "Setting up sharing", NotificationManager.IMPORTANCE_HIGH))
        }
        scope.launch {
            val viewer = app.sharing.host.flatMapLatest { it?.viewer ?: flowOf(null) }
            combine(viewer, app.sharing.state, setup) { who, state, step -> Triple(who, state, step) }.collectLatest { (who, state, step) ->
                getSystemService(NotificationManager::class.java).notify(ID, notification(who?.name, state, step))
            }
        }
        scope.launch { app.sharing.host.flatMapLatest { it?.letIn ?: emptyFlow() }.collect { if (!it.byCode) tellAbout(it.guest) } }
        // A TV hides notifications, but whoever sits in front of it should know.
        if (app.here.isTv) scope.launch {
            app.sharing.host.flatMapLatest { it?.viewer ?: flowOf(null) }.collect { who ->
                if (who != null) Toast.makeText(this@SharingService, "${who.name} sees and controls this TV", Toast.LENGTH_LONG).show()
            }
        }
        scope.launch {
            // Without this, Wi-Fi naps between packets, which shows as stutter.
            val wifi = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "ciderpane")
            try {
                app.sharing.host.flatMapLatest { it?.viewer ?: flowOf(null) }.collect { if (it != null) wifi.acquire() else if (wifi.isHeld) wifi.release() }
            } finally {
                if (wifi.isHeld) wifi.release()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = notification(app.sharing.host.value?.viewer?.value?.name, app.sharing.state.value, setup.value)
        // Android counts a service as one that records only once the person has said yes. Before Android 14 it takes every type in the manifest.
        val sound = intent?.takeIf { it.action == SOUND }?.let { if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra(SOUND, Intent::class.java) else @Suppress("DEPRECATION") it.getParcelableExtra(SOUND) }
        if (Build.VERSION.SDK_INT >= 34) {
            val records = if (sound != null || app.sharing.sound.isReady) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
            startForeground(ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or records)
        } else startForeground(ID, notification)
        if (sound != null) app.sharing.soundAllowed(sound)
        when (intent?.action) {
            DISCONNECT -> app.sharing.host.value?.disconnect()
            REMOVE -> intent.data?.schemeSpecificPart?.let { key ->
                app.sharing.remove(key)
                getSystemService(NotificationManager::class.java).cancel(key, ADDED_ID)
            }
            SET_UP -> waitForCode()
            CODE -> RemoteInput.getResultsFromIntent(intent)?.getCharSequence(CODE)?.let { pair(it.filter(Char::isDigit).toString()) }
        }
        if (app.sharing.isOn) app.sharing.run() else if (setup.value == null) stopSelf()
        return START_STICKY
    }

    /** Nobody has to be at the phone for the PIN, so it says who used it. */
    private fun tellAbout(guest: Guest) {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val remove = Intent(this, SharingService::class.java).setAction(REMOVE).setData(Uri.fromParts("guest", guest.key, null))
        val notification = Notification.Builder(this, ADDED_CHANNEL).setSmallIcon(R.drawable.ic_mug_plain).setContentIntent(open).setAutoCancel(true)
            .setContentTitle("${guest.name} was added with the PIN").setContentText("It can see and control this $noun.")
            .addAction(Notification.Action.Builder(null as Icon?, "Remove", PendingIntent.getForegroundService(this, 3, remove, PendingIntent.FLAG_IMMUTABLE)).build())
            .build()
        getSystemService(NotificationManager::class.java).notify(guest.key, ADDED_ID, notification)
    }

    private fun waitForCode() {
        settingUp?.cancel()
        setup.value = SetupStep.Waiting
        settingUp = scope.launch {
            pairingPort.value = null
            WirelessDebugging.pairingPorts(this@SharingService).collect {
                pairingPort.value = it
                if (setup.value != SetupStep.Working) setup.value = SetupStep.TypeCode
            }
        }
    }

    private fun pair(code: String) {
        setup.value = SetupStep.Working
        scope.launch {
            val port = withTimeoutOrNull(5000) { pairingPort.filterNotNull().first() }
            try {
                if (port == null) throw java.io.IOException("The page with the code isn't open.")
                app.sharing.setUp(port, code)
                settingUp?.cancel()
                setup.value = null
                app.sharing.turnOn()
                startActivity(Intent(this@SharingService, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (failure: Exception) {
                Log.i("Ciderpane", "setting up failed: $failure")
                setup.value = SetupStep.Failed(if (Sharing.isWrongCode(failure)) "That wasn't the code. Open the page for a new one." else failure.message ?: "That didn't work.")
            }
        }
    }

    private fun notification(viewer: String?, state: Sharing.State, step: SetupStep?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(this, if (step != null) SETUP_CHANNEL else CHANNEL)
            .setSmallIcon(R.drawable.ic_mug_plain).setContentIntent(open).setOngoing(true).setOnlyAlertOnce(step != SetupStep.TypeCode).setShowWhen(false)
        if (Build.VERSION.SDK_INT >= 31) builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        when (step) {
            SetupStep.Waiting -> builder.setContentTitle("Tap “Pair device with pairing code”").setContentText("It's inside Wireless debugging.")
            SetupStep.TypeCode, is SetupStep.Failed -> {
                val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                val reply = PendingIntent.getForegroundService(this, 1, Intent(this, SharingService::class.java).setAction(CODE), flags)
                val type = Notification.Action.Builder(null as Icon?, "Type the code", reply).addRemoteInput(RemoteInput.Builder(CODE).setLabel("6 digits").build()).build()
                builder.setContentTitle(if (step is SetupStep.Failed) step.why else "Type the pairing code here").addAction(type)
            }
            SetupStep.Working -> builder.setContentTitle("Setting up")
            null -> when {
                viewer != null -> builder.setContentTitle("$viewer sees and controls this $noun").addAction(
                    Notification.Action.Builder(
                        null as Icon?, "Disconnect",
                        PendingIntent.getForegroundService(this, 2, Intent(this, SharingService::class.java).setAction(DISCONNECT), PendingIntent.FLAG_IMMUTABLE),
                    ).build(),
                )
                state == Sharing.State.NeedsWifi -> builder.setContentTitle("Connect to Wi-Fi to share this $noun")
                state == Sharing.State.NeedsSetup -> builder.setContentTitle("Sharing isn't set up yet")
                state == Sharing.State.Starting -> builder.setContentTitle("Getting ready to share this $noun")
                else -> builder.setContentTitle("This $noun can be shared")
            }
        }
        return builder.build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ID = 1
        private const val CHANNEL = "sharing"
        private const val SETUP_CHANNEL = "setup"
        private const val DISCONNECT = "disconnect"
        private const val REMOVE = "remove"
        private const val ADDED_CHANNEL = "added"
        private const val ADDED_ID = 2
        private const val SET_UP = "set up"
        private const val SOUND = "sound"
        private const val CODE = "code"

        fun start(context: Context) {
            // From the background, Android allows this to an app that may use the battery freely, which setting up makes it.
            runCatching { context.startForegroundService(Intent(context, SharingService::class.java)) }.onFailure { Log.w("Ciderpane", "sharing can't start now: $it") }
        }

        /** [data] is what Android gives when the person lets this device's sound be taken. */
        fun allowSound(context: Context, data: Intent) {
            context.startForegroundService(Intent(context, SharingService::class.java).setAction(SOUND).putExtra(SOUND, data))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SharingService::class.java))
        }

        /** Waits for the pairing code, before the person goes to the page that shows it. */
        fun startSetup(context: Context) {
            context.startForegroundService(Intent(context, SharingService::class.java).setAction(SET_UP))
        }

        fun mayNotify(context: Context) = Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }
}

/** Goes on sharing after the phone was restarted, or the app updated. */
class Restarted : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as CiderpaneApp
        if (intent.action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED) && app.sharing.isOn) SharingService.start(app)
    }
}
