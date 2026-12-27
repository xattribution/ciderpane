package app.ciderpane.desktop.share

import app.ciderpane.desktop.media.SoundDecoder
import app.ciderpane.desktop.media.check
import app.ciderpane.desktop.windows.com
import app.ciderpane.desktop.windows.guid
import app.ciderpane.desktop.windows.make
import app.ciderpane.desktop.windows.release
import app.ciderpane.desktop.windows.succeed
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import kotlin.concurrent.thread
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_packet
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_frame
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_S16
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_copy
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_get_buffer
import org.bytedeco.ffmpeg.global.avutil.av_frame_make_writable

/** 20 ms of 16-bit stereo at a time, as Opus. */
internal class SoundEncoder : AutoCloseable {
    private val context = avcodec_alloc_context3(checkNotNull(avcodec_find_encoder_by_name("libopus")) { "FFmpeg has no Opus encoder" })
    private val frame = av_frame_alloc()
    private val packet = av_packet_alloc()
    private var samples = 0L

    init {
        context.sample_rate(SoundDecoder.SAMPLE_RATE)
        context.sample_fmt(AV_SAMPLE_FMT_S16)
        av_channel_layout_default(context.ch_layout(), 2)
        context.bit_rate(160_000)
        val options = AVDictionary(null as org.bytedeco.javacpp.Pointer?)
        av_dict_set(options, "frame_duration", "20", 0)
        val opened = avcodec_open2(context, context.codec(), options)
        av_dict_free(options)
        check("libopus", opened)
        frame.nb_samples(SAMPLES)
        frame.format(AV_SAMPLE_FMT_S16)
        frame.sample_rate(SoundDecoder.SAMPLE_RATE)
        av_channel_layout_copy(frame.ch_layout(), context.ch_layout())
        check("av_frame_get_buffer", av_frame_get_buffer(frame, 0))
    }

    fun encode(pcm: ByteArray): ByteArray? {
        check("av_frame_make_writable", av_frame_make_writable(frame))
        frame.data(0).position(0).put(pcm, 0, BYTES)
        frame.pts(samples)
        samples += SAMPLES
        check("avcodec_send_frame", avcodec_send_frame(context, frame))
        if (avcodec_receive_packet(context, packet) < 0) return null
        return ByteArray(packet.size()).also { packet.data().get(it); av_packet_unref(packet) }
    }

    override fun close() {
        avcodec_free_context(context)
        av_frame_free(frame)
        av_packet_free(packet)
    }

    companion object {
        const val SAMPLES = 960
        const val BYTES = SAMPLES * SoundDecoder.FRAME_BYTES
    }
}

/** Everything this PC plays, as Windows mixes it for its speakers. They go on playing. */
internal class PcSound(private val log: (String) -> Unit, private val send: (timeUs: Long, data: ByteArray) -> Unit) : AutoCloseable {
    @Volatile
    private var isClosed = false

    private val thread = thread(name = "pc sound", isDaemon = true, priority = Thread.MAX_PRIORITY) { run() }

    override fun close() {
        isClosed = true
        thread.join(500)
    }

    private fun run() {
        ole.CoInitializeEx(null, 0)
        try {
            while (!isClosed) {
                try {
                    listen()
                } catch (failure: Exception) {
                    // Unplugged, or no speakers at all. The picture goes on.
                    log("no sound for now: ${failure.message}")
                    for (wait in 0 until 20) if (!isClosed) Thread.sleep(100)
                }
            }
        } finally {
            ole.CoUninitialize()
        }
    }

    private interface Ole : Library {
        fun CoInitializeEx(reserved: Pointer?, kind: Int): Int
        fun CoUninitialize()
        fun CoCreateInstance(kind: Pointer, outer: Pointer?, where: Int, face: Pointer, made: PointerByReference): Int
        fun CoTaskMemFree(memory: Pointer)
    }

    /** Until the speakers change or this is closed. */
    private fun listen() {
        val made = PointerByReference()
        succeed("CoCreateInstance", ole.CoCreateInstance(guid("bcde0395-e52f-467c-8e3d-c4579291692e"), null, 1, guid("a95664d2-9614-4f35-a746-de8db63617e6"), made))
        val devices = made.value
        try {
            val speakers = devices.make("GetDefaultAudioEndpoint", 4, 0, 0)
            try {
                val id = id(speakers)
                val client = speakers.make("Activate", 3, guid("1cb9ad4c-dbfa-4c32-b178-c2f568a703b2"), 1, null)
                try {
                    // 16-bit stereo at 48 kHz: Windows converts, whatever the speakers take.
                    val format = Memory(18).apply { setShort(0, 1); setShort(2, 2); setInt(4, SoundDecoder.SAMPLE_RATE); setInt(8, SoundDecoder.SAMPLE_RATE * 4); setShort(12, 4); setShort(14, 16); setShort(16, 0) }
                    succeed("Initialize", client.com(3, 0, LOOPBACK or CONVERT or GOOD_QUALITY, 2_000_000L, 0L, format, null))
                    val reader = client.make("GetService", 14, guid("c8adbd64-e71e-48a0-a4de-185c395cd317"))
                    try {
                        succeed("Start", client.com(10))
                        read(reader) { runCatching { val now = devices.make("GetDefaultAudioEndpoint", 4, 0, 0); try { id(now) } finally { now.release() } }.getOrNull() == id }
                        client.com(11)
                    } finally {
                        reader.release()
                    }
                } finally {
                    client.release()
                }
            } finally {
                speakers.release()
            }
        } finally {
            devices.release()
        }
    }

    private fun id(device: Pointer): String = device.make("GetId", 5).let { text -> text.getWideString(0).also { ole.CoTaskMemFree(text) } }

    private fun read(reader: Pointer, isStillThere: () -> Boolean) = SoundEncoder().use { encoder ->
        val packet = ByteArray(SoundEncoder.BYTES)
        var filled = 0
        var samples = 0L
        val start = System.nanoTime() / 1000
        var lastHeard = System.nanoTime()
        var lastCheck = lastHeard
        var silent = 0
        while (!isClosed) {
            val now = System.nanoTime()
            if (now - lastCheck > 1_000_000_000) {
                lastCheck = now
                if (!isStillThere()) return@use
            }
            val waiting = IntByReference()
            succeed("GetNextPacketSize", reader.com(5, waiting))
            if (waiting.value == 0) {
                Thread.sleep(3)
                continue
            }
            val data = PointerByReference()
            val frames = IntByReference()
            val flags = IntByReference()
            succeed("GetBuffer", reader.com(3, data, frames, flags, null, null))
            // After a pause the clock has gone on, while no sound was made.
            if (now - lastHeard > 200_000_000) samples = maxOf(samples, (now / 1000 - start) * SoundDecoder.SAMPLE_RATE / 1_000_000)
            lastHeard = now
            val size = frames.value * SoundDecoder.FRAME_BYTES
            val bytes = if (flags.value and SILENT != 0) ByteArray(size) else data.value.getByteArray(0, size)
            reader.com(4, frames.value)
            var at = 0
            while (at < size) {
                val part = minOf(size - at, packet.size - filled)
                bytes.copyInto(packet, filled, at, at + part)
                at += part
                filled += part
                if (filled < packet.size) break
                filled = 0
                // Some programs play silence all day. That needn't be sent.
                silent = if (packet.all { it == 0.toByte() }) silent + 1 else 0
                val encoded = encoder.encode(packet)
                if (encoded != null && silent < QUIET_PACKETS) send(start + samples * 1_000_000 / SoundDecoder.SAMPLE_RATE, encoded)
                samples += SoundEncoder.SAMPLES
            }
        }
    }

    private companion object {
        val ole: Ole by lazy { Native.load("ole32", Ole::class.java) }
        const val LOOPBACK = 0x00020000
        const val CONVERT = 0x80000000.toInt()
        const val GOOD_QUALITY = 0x08000000
        const val SILENT = 2
        const val QUIET_PACKETS = 25
    }
}
