package app.ciderpane.desktop.media

import app.ciderpane.core.PlayoutCushion
import app.ciderpane.core.Speaker
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.microseconds
import kotlin.time.Duration.Companion.nanoseconds
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.FloatPointer

/** How a device sends its sound, with this many samples in each packet. Always 48 kHz and stereo. */
enum class SoundFormat(val samples: Int) {
    /** AAC-ELD. A Mac's stream never says so. */
    MacEld(480),
    Opus(960),
}

class SoundDecoder(format: SoundFormat = SoundFormat.MacEld) : AutoCloseable {
    private val context: AVCodecContext
    private val packet = av_packet_alloc()
    private val frame = av_frame_alloc()

    init {
        val codec = checkNotNull(avcodec_find_decoder(if (format == SoundFormat.Opus) AV_CODEC_ID_OPUS else AV_CODEC_ID_AAC)) { "FFmpeg has no $format decoder" }
        context = avcodec_alloc_context3(codec)
        context.sample_rate(SAMPLE_RATE)
        if (format == SoundFormat.MacEld) {
            val config = BytePointer(av_mallocz((ELD_CONFIG.size + AV_INPUT_BUFFER_PADDING_SIZE).toLong()))
            config.put(ELD_CONFIG, 0, ELD_CONFIG.size)
            context.extradata(config)
            context.extradata_size(ELD_CONFIG.size)
        } else {
            av_channel_layout_default(context.ch_layout(), 2)
        }
        check("avcodec_open2", avcodec_open2(context, codec, null as AVDictionary?))
    }

    /** One packet as 16-bit stereo, or null when it gives no sound yet. */
    fun decode(bytes: ByteArray): ByteArray? {
        check("av_new_packet", av_new_packet(packet, bytes.size))
        packet.data().put(bytes, 0, bytes.size)
        val sent = avcodec_send_packet(context, packet)
        av_packet_unref(packet)
        check("avcodec_send_packet", sent)
        val result = avcodec_receive_frame(context, frame)
        if (result == AVERROR_EAGAIN()) return null
        check("avcodec_receive_frame", result)
        try {
            check(frame.format() == AV_SAMPLE_FMT_FLTP) { "unexpected sound format ${frame.format()}" }
            val count = frame.nb_samples()
            val right = if (frame.ch_layout().nb_channels() > 1) 1 else 0
            val channels = listOf(0, right).map { index -> FloatArray(count).also { FloatPointer(frame.data(index)).get(it) } }
            val pcm = ByteArray(count * FRAME_BYTES)
            for (i in 0 until count) {
                for (channel in 0..1) {
                    val sample = (channels[channel][i] * 32767f).toInt().coerceIn(-32768, 32767)
                    pcm[i * FRAME_BYTES + channel * 2] = sample.toByte()
                    pcm[i * FRAME_BYTES + channel * 2 + 1] = (sample shr 8).toByte()
                }
            }
            return pcm
        } finally {
            av_frame_unref(frame)
        }
    }

    override fun close() {
        avcodec_free_context(context)
        av_packet_free(packet)
        av_frame_free(frame)
    }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val FRAME_BYTES = 4

        /** Object type 39 (AAC-ELD), 48 kHz, two channels, 480 samples in each frame. */
        private val ELD_CONFIG = byteArrayOf(0xF8.toByte(), 0xE6.toByte(), 0x50, 0x00)
    }
}

/** Plays the other device's sound on the default output. Trouble with sound never touches the picture. */
class WindowsSpeaker(private val format: SoundFormat = SoundFormat.MacEld, private val log: (String) -> Unit = {}) : Speaker {
    private class Packet(val bytes: ByteArray, val timestamp: UInt)

    private val queue = ArrayBlockingQueue<Packet>(100)

    @Volatile
    var isMuted = false

    @Volatile
    private var isClosed = false

    private val thread = Thread(::run, "sound").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        start()
    }

    override fun play(packet: ByteArray, timestamp: UInt) {
        if (!isClosed && !isMuted && packet.isNotEmpty()) queue.offer(Packet(packet, timestamp))
    }

    override fun close() {
        isClosed = true
        thread.join(1000)
    }

    private fun run() {
        var decoder: SoundDecoder? = null
        var line: SourceDataLine? = null
        val cushion = PlayoutCushion()
        var written = 0L
        var expected: UInt? = null
        var retryAt = 0L
        var idleSince = System.nanoTime()

        fun release() {
            line?.close()
            line = null
            decoder?.close()
            decoder = null
            written = 0
            expected = null
            cushion.restart()
        }

        while (!isClosed) {
            val packet = queue.poll(200, TimeUnit.MILLISECONDS)
            if (packet == null) {
                // After a quiet while, the next sound opens whatever output is the default by then.
                if (line != null && System.nanoTime() - idleSince > IDLE_NS) release()
                continue
            }
            idleSince = System.nanoTime()
            if (System.nanoTime() < retryAt) continue
            try {
                val gap = expected?.let { abs((packet.timestamp - it).toInt()) } ?: 0
                if (gap > SoundDecoder.SAMPLE_RATE / 4) release()
                expected = packet.timestamp + format.samples.toUInt()
                val pcm = (decoder ?: SoundDecoder(format).also { decoder = it }).decode(packet.bytes) ?: continue
                val output = line ?: open().also { line = it }
                val waiting = maxOf(0L, written - output.longFramePosition)
                val decision = cushion.admit((waiting * 1_000_000 / SoundDecoder.SAMPLE_RATE).microseconds, System.nanoTime().nanoseconds)
                if (decision !is PlayoutCushion.Decision.Play) continue
                if (decision.leadIn > Duration.ZERO) {
                    val frames = (decision.leadIn.inWholeMicroseconds * SoundDecoder.SAMPLE_RATE / 1_000_000).toInt()
                    // An output that ran dry counts its position on from where it stood.
                    written = output.longFramePosition
                    written += output.write(ByteArray(frames * SoundDecoder.FRAME_BYTES), 0, frames * SoundDecoder.FRAME_BYTES) / SoundDecoder.FRAME_BYTES
                }
                if (output.available() < pcm.size) continue
                written += output.write(pcm, 0, pcm.size) / SoundDecoder.FRAME_BYTES
            } catch (error: Exception) {
                log("sound failed: $error")
                release()
                retryAt = System.nanoTime() + RETRY_NS
            }
        }
        release()
    }

    private fun open(): SourceDataLine {
        val format = AudioFormat(SoundDecoder.SAMPLE_RATE.toFloat(), 16, 2, true, false)
        val line = AudioSystem.getSourceDataLine(format)
        line.open(format, SoundDecoder.SAMPLE_RATE / 2 * SoundDecoder.FRAME_BYTES)
        line.start()
        return line
    }

    private companion object {
        const val IDLE_NS = 5_000_000_000L
        const val RETRY_NS = 1_000_000_000L
    }
}
