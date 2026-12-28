package app.ciderpane.android.share

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import androidx.core.content.edit
import app.ciderpane.android.CiderpaneApp
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * What a TV plays, taken from its apps before the TV mixes them. Some TVs, NVIDIA's Shield among them, send their sound
 * past the place where the helper listens, and there it hears only silence.
 *
 * Android asks the person before it lets an app do this, and an app that doesn't want to be recorded stays silent.
 */
class OwnSound(private val app: Context, private val log: (String) -> Unit) {
    private val settings = app.getSharedPreferences("sharing", Context.MODE_PRIVATE)
    private val _isOn = MutableStateFlow(settings.getBoolean("own sound", false))

    /** Whether the person said yes to it. */
    val isOn: StateFlow<Boolean> = _isOn.asStateFlow()

    @Volatile
    private var projection: MediaProjection? = null

    /** Whether it can be used right now. After each start of the app, Android wants to be asked again. */
    val isReady get() = projection != null

    val isPlaying: Boolean get() = app.getSystemService(AudioManager::class.java).isMusicActive

    /** Whether Android would say yes without asking the person, because the helper kept their answer. */
    fun isKept(): Boolean = app.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(OP, Process.myUid(), app.packageName) == AppOpsManager.MODE_ALLOWED && mayRecord(app)

    /** Takes what Android gave for the person's yes. The service must be running by then as one that records. */
    fun allowed(data: Intent) {
        val given = try {
            app.getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data)
        } catch (failure: RuntimeException) {
            return log("Android didn't allow the sound: $failure")
        } ?: return
        given.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                log("Android ended the sound")
                if (projection == given) projection = null
            }
        }, Handler(Looper.getMainLooper()))
        projection = given
        settings.edit { putBoolean("own sound", true) }
        _isOn.value = true
        log("the sound can be sent")
    }

    fun turnOff() {
        settings.edit { putBoolean("own sound", false) }
        _isOn.value = false
        release()
    }

    /** Gives it back to Android until it is fetched again. */
    fun release() {
        val old = projection
        projection = null
        old?.stop()
    }

    /** Sends what plays, as Opus, until it is closed. Null when that isn't allowed now. */
    @SuppressLint("MissingPermission") // Without it the projection isn't asked for.
    fun listen(packet: (micros: Long, data: ByteArray) -> Unit): AutoCloseable? {
        val projection = projection ?: return null
        val record = try {
            val what = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            val format = AudioFormat.Builder().setSampleRate(OpusSound.RATE).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
            AudioRecord.Builder().setAudioFormat(format).setAudioPlaybackCaptureConfig(what).setBufferSizeInBytes(CHUNK * 10).build().apply { startRecording() }
        } catch (failure: RuntimeException) {
            log("the sound can't be taken: $failure")
            return null
        }
        return Listening(record, OpusSound(packet))
    }

    private inner class Listening(private val record: AudioRecord, private val opus: OpusSound) : AutoCloseable {
        @Volatile
        private var isClosed = false
        private val thread = thread(name = "own sound", isDaemon = true) {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val pcm = ByteArray(CHUNK)
            var micros = 0L
            while (!isClosed) {
                val size = record.read(pcm, 0, pcm.size)
                if (size < 0) return@thread log("the sound stopped: $size")
                val long = size / FRAME_BYTES * 1_000_000L / OpusSound.RATE
                val now = System.nanoTime() / 1000 - long
                // Counted, because what is read comes in bursts, and set right again when the clocks drift apart.
                if (micros == 0L || now - micros !in -DRIFT_US..DRIFT_US) micros = now
                opus.take(micros, if (size == pcm.size) pcm else pcm.copyOf(size))
                micros += long
            }
        }

        override fun close() {
            isClosed = true
            runCatching { record.stop() }
            thread.join(500)
            record.release()
        }
    }

    companion object {
        private const val OP = "android:project_media"
        private const val FRAME_BYTES = 2 * OpusSound.CHANNELS

        /** 20 ms. */
        private const val CHUNK = OpusSound.FRAME * FRAME_BYTES
        private const val DRIFT_US = 150_000L

        fun mayRecord(context: Context) = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }
}

/** Has Android ask the person whether this TV's sound may be sent. It shows nothing itself. */
class SoundActivity : Activity() {
    private val sharing get() = (application as CiderpaneApp).sharing

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        // Someone may be watching: then it comes up only when Android has nothing to ask.
        if (intent.getBooleanExtra(QUIET, false) && !sharing.sound.isKept()) return finish()
        if (OwnSound.mayRecord(this)) ask() else requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), RECORD)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (OwnSound.mayRecord(this)) ask() else finish()
    }

    private fun ask() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent(), CAPTURE)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(code, result, data)
        if (code == CAPTURE && result == RESULT_OK && data != null) SharingService.allowSound(this, data)
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        const val QUIET = "quiet"
        private const val RECORD = 1
        private const val CAPTURE = 2
    }
}
