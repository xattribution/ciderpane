package app.ciderpane.android.share

import android.media.MediaCodecList
import android.media.MediaFormat
import io.github.jaredmdobson.concentus.OpusApplication
import io.github.jaredmdobson.concentus.OpusEncoder

/** Makes Opus of plain sound, for devices that can't themselves. NVIDIA's Shield is one. */
class OpusSound(private val packet: (micros: Long, data: ByteArray) -> Unit) {
    private val encoder = OpusEncoder(RATE, CHANNELS, OpusApplication.OPUS_APPLICATION_AUDIO).apply {
        bitrate = 128_000
        // Enough for this many bits, and light work for a TV.
        complexity = 4
    }
    private val samples = ShortArray(FRAME * CHANNELS)
    private var count = 0
    private var startedAt = 0L
    private val room = ByteArray(1500)

    /** Takes [pcm], 16-bit little-endian stereo that starts at [micros]. */
    fun take(micros: Long, pcm: ByteArray) {
        for (at in 0 until pcm.size / 2) {
            if (count == 0) startedAt = micros + at / CHANNELS * 1_000_000L / RATE
            samples[count++] = ((pcm[2 * at].toInt() and 0xFF) or (pcm[2 * at + 1].toInt() shl 8)).toShort()
            if (count < samples.size) continue
            count = 0
            packet(startedAt, room.copyOf(encoder.encode(samples, 0, FRAME, room, 0, room.size)))
        }
    }

    companion object {
        const val RATE = 48_000
        const val CHANNELS = 2

        /** 20 ms. */
        const val FRAME = RATE / 50

        /** Whether this device makes Opus itself. */
        val isBuiltIn by lazy {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { codec -> codec.isEncoder && codec.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, ignoreCase = true) } }
        }
    }
}
