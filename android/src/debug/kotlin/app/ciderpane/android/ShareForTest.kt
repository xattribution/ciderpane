package app.ciderpane.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.ciderpane.link.Guest
import kotlin.concurrent.thread
import kotlin.math.PI
import kotlin.math.sin

/** 440 Hz on the left and 880 Hz on the right, for six seconds. */
private fun beep() {
    val sound = ShortArray(48_000 * 2 * 6) { at -> (sin(2 * PI * (at / 2) * (if (at % 2 == 0) 440 else 880) / 48_000) * 12_000).toInt().toShort() }
    val format = AudioFormat.Builder().setSampleRate(48_000).setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
    val track = AudioTrack.Builder().setAudioFormat(format).setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()).build()
    track.play()
    track.write(sound, 0, sound.size)
    track.release()
}

/** Turns sharing on, for the viewer with this id. */
class ShareForTest : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as CiderpaneApp
        if (intent.getBooleanExtra("clear", false)) app.sharing.guests.guests.value.forEach { app.sharing.remove(it.key) }
        intent.getStringExtra("viewer")?.let { app.sharing.guests.add(Guest(it, "Test PC")) }
        intent.getStringExtra("remove")?.let { app.sharing.host.value?.remove(it) }
        if (intent.getBooleanExtra("on", true)) app.sharing.turnOn() else app.sharing.turnOff()
        if (intent.getBooleanExtra("beep", false)) thread { beep() }
        intent.getStringExtra("copy")?.let { text ->
            context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("test", text))
        }
    }
}
