package app.ciderpane.android.helper

import android.os.Build
import android.annotation.SuppressLint
import android.content.AttributionSource
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.Process
import android.util.Log
import app.ciderpane.android.BuildConfig
import app.ciderpane.android.share.SoundActivity
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.zip.ZipFile
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.system.exitProcess

/**
 * Runs outside the app, started through Wireless debugging, with the rights of Android's debugging shell. Those let
 * scrcpy take the screen and give it touches, which no app may do. It speaks to nobody but the app.
 *
 * It holds on to the app's [HelperProvider], which keeps the app running, and brings it back when it dies.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "BlockedPrivateApi") // The shell has no public API, and no limits on this one.
object Helper {
    private const val TAG = "CiderpaneHelper"
    private const val SCRCPY = "5.2"
    private const val SHELL = "com.android.shell"
    private const val START_LIMIT_MS = 10_000L
    private const val MUSIC = 3
    private const val REMOTE_SUBMIX = 0x8000

    private val user = Process.myUserHandle().hashCode()
    private val servers = CopyOnWriteArraySet<java.lang.Process>()
    private val token = Binder()
    private lateinit var main: Handler
    private lateinit var app: String
    private var appUid = -1

    /** The shell command that starts a helper and leaves it running. */
    fun command(apk: String, app: String, uid: Int) =
        // Ending the shell hangs up on everything that hasn't left its session by then.
        "trap '' HUP; CLASSPATH='$apk' setsid app_process /system/bin --nice-name=ciderpane_helper ${Helper::class.java.name} $app $uid </dev/null >/dev/null 2>&1 &"

    @JvmStatic
    fun main(args: Array<String>) {
        app = args[0]
        appUid = args[1].toInt()
        @Suppress("DEPRECATION")
        Looper.prepareMainLooper()
        main = Handler(Looper.getMainLooper())
        main.post(::meetApp)
        Log.i(TAG, "started, version ${BuildConfig.VERSION_CODE}, user ${Process.myUid()}")
        Looper.loop()
    }

    /** Kept, because nobody is told about the end of something that was forgotten. */
    private var met: IBinder? = null

    /** Hands the app this helper, and does so again each time the app starts anew. */
    private fun meetApp() {
        val provider = runCatching { provider() }.onFailure { Log.w(TAG, "no app: $it") }.getOrNull()
        if (provider == null) {
            if (!isAppInstalled()) stop()
            main.postDelayed(::meetApp, 2000)
            return
        }
        try {
            met = provider.asBinder().also { it.linkToDeath({ main.postDelayed(::meetApp, 500) }, 0) }
            val extras = Bundle().apply { putBinder(HelperProvider.HELPER, service) }
            val authority = HelperProvider.authority(app)
            if (Build.VERSION.SDK_INT >= 31) {
                provider.javaClass.getMethod("call", AttributionSource::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
                    .invoke(provider, AttributionSource.Builder(Process.myUid()).setPackageName(SHELL).build(), authority, HelperProvider.MEET, null, extras)
            } else {
                provider.javaClass.getMethod("call", String::class.java, String::class.java, String::class.java, String::class.java, String::class.java, Bundle::class.java)
                    .invoke(provider, SHELL, null, authority, HelperProvider.MEET, null, extras)
            }
        } catch (failure: Exception) {
            Log.w(TAG, "the app didn't answer", failure)
            main.postDelayed(::meetApp, 2000)
        }
    }

    private fun provider(): android.os.IInterface? {
        val manager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
        val holder = manager.javaClass.getMethod("getContentProviderExternal", String::class.java, Int::class.java, IBinder::class.java, String::class.java)
            .invoke(manager, HelperProvider.authority(app), user, token, TAG) ?: return null
        return holder.javaClass.getField("provider").get(holder) as android.os.IInterface?
    }

    private fun apk(): String? {
        val process = ProcessBuilder("pm", "path", "--user", "$user", app).start()
        return process.inputStream.bufferedReader().readLines().firstOrNull { it.endsWith("base.apk") }?.removePrefix("package:")
    }

    // An update takes the app away for a moment.
    private fun isAppInstalled() = (1..5).any { apk() != null || run { Thread.sleep(3000); false } }

    private fun stop() {
        servers.forEach { it.destroy() }
        exitProcess(0)
    }

    private val service = object : IHelper.Stub() {
        private fun checkCaller() {
            if (Binder.getCallingUid() != appUid) throw SecurityException("only for $app")
        }

        override fun apk(): String {
            checkCaller()
            return System.getenv("CLASSPATH").orEmpty()
        }

        override fun open(options: Array<String>): Array<ParcelFileDescriptor> {
            checkCaller()
            servers.forEach { it.destroy() }
            // Binder carries only a few kinds of exceptions, and returns nothing at all for the rest.
            return try {
                start(options)
            } catch (failure: Exception) {
                Log.w(TAG, "scrcpy didn't start", failure)
                throw IllegalStateException(failure.message ?: failure.toString())
            }
        }

        override fun end() {
            checkCaller()
            servers.forEach { it.destroy() }
        }

        override fun renew() {
            checkCaller()
            val apk = this@Helper.apk() ?: return
            Log.i(TAG, "renewing")
            ProcessBuilder("sh", "-c", command(apk, app, appUid)).start().waitFor()
            main.post { this@Helper.stop() }
        }

        override fun stop() {
            checkCaller()
            main.post { this@Helper.stop() }
        }

        override fun keepSound(isKept: Boolean) {
            checkCaller()
            command("appops", "set", "--user", "$user", app, "PROJECT_MEDIA", if (isKept) "allow" else "default")
        }

        override fun fetchSound() {
            checkCaller()
            command("am", "start", "--user", "$user", "-f", "0x10010000", "-n", "$app/${SoundActivity::class.java.name}", "--ez", SoundActivity.QUIET, "true")
        }

        private fun command(vararg command: String) {
            val said = ProcessBuilder(*command).redirectErrorStream(true).start().run { inputStream.bufferedReader().readText().also { waitFor() } }
            if (said.isNotBlank()) Log.i(TAG, "${command[0]}: ${said.trim()}")
        }
    }

    private fun start(options: Array<String>): Array<ParcelFileDescriptor> {
        val id = Random.nextInt(1, Int.MAX_VALUE)
        val name = "scrcpy_%08x".format(id)
        // scrcpy deletes its own file when it starts, so each start gets a new one.
        val jar = File("/data/local/tmp/ciderpane-$name.jar")
        ZipFile(System.getenv("CLASSPATH")!!).use { apk -> apk.getInputStream(apk.getEntry("assets/scrcpy-server")).use { from -> jar.outputStream().use(from::copyTo) } }
        jar.setReadOnly()
        val waiting = LocalServerSocket(name)
        val sockets = ArrayList<LocalSocket>()
        val hasSound = "audio=true" in options
        val count = if (hasSound) 3 else 2
        val said = StringBuffer()
        val server = ProcessBuilder("app_process", "/", "com.genymobile.scrcpy.Server", SCRCPY, "scid=%08x".format(id), *options)
            .redirectErrorStream(true).apply { environment()["CLASSPATH"] = jar.path }.start()
        servers += server
        thread(name = "scrcpy") {
            // Ending the server closes this under the reader.
            runCatching {
                server.inputStream.bufferedReader().forEachLine {
                    Log.i(TAG, it)
                    if (said.length < 4000) said.append(it).append('\n')
                }
            }
            server.waitFor()
            servers -= server
            jar.delete()
            // Wakes whoever still waits for its connections.
            unblock(name)
        }
        val limit = thread(name = "limit") {
            runCatching {
                Thread.sleep(START_LIMIT_MS)
                server.destroy()
            }
        }
        try {
            while (sockets.size < count) {
                val socket = waiting.accept()
                if (!server.isAlive) throw IllegalStateException("scrcpy didn't start: $said")
                if (socket.peerCredentials.uid != Process.myUid() || socket.peerCredentials.pid == Process.myPid()) socket.close() else sockets += socket
            }
            if (hasSound) thread(name = "volume") { runCatching(::captureAtFullVolume).onFailure { Log.i(TAG, "volume: $it") } }
            return Array(count) { ParcelFileDescriptor.dup(sockets[it].fileDescriptor) }
        } catch (failure: Exception) {
            server.destroy()
            throw failure
        } finally {
            limit.interrupt()
            waiting.close()
            sockets.forEach { it.close() }
        }
    }

    /**
     * Android has a volume of its own for sound that is captured, which starts as low as the phone's. The viewer has one
     * too, so this one is best at full. The phone's speaker keeps its own. Android before 14 doesn't know this command.
     */
    private fun captureAtFullVolume() {
        fun said(vararg command: String) = ProcessBuilder(*command).redirectErrorStream(true).start().inputStream.bufferedReader().readText()
        val most = Regex("""\[0\.\.(\d+)]""").find(said("cmd", "media_session", "volume", "--stream", "$MUSIC", "--get"))?.groupValues?.get(1) ?: return
        said("cmd", "audio", "set-device-volume", "$MUSIC", most, "$REMOTE_SUBMIX")
    }

    private fun unblock(name: String) {
        runCatching { LocalSocket().use { it.connect(android.net.LocalSocketAddress(name)) } }
    }
}
