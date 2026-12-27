package app.ciderpane.desktop.media

import app.ciderpane.core.DecoderEvents
import app.ciderpane.core.PictureDecoder
import java.util.ArrayDeque
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.BytePointer

/**
 * Decodes the Mac's HEVC pictures with FFmpeg: on the graphics card through Direct3D 11 where that
 * works, otherwise on the processor. Windows' own HEVC decoder is a paid extension, so it isn't used.
 */
class HevcDecoder(
    private val events: DecoderEvents,
    private val surface: VideoSurface,
    /** False decodes on the processor only. */
    private val useGraphicsCard: Boolean = true,
    private val log: (String) -> Unit = {},
) : PictureDecoder {
    private class AccessUnit(val bytes: ByteArray, val timestamp: Long, val epoch: Int)

    private val lock = Object()
    private val queue = ArrayDeque<AccessUnit>()
    private var epoch = 0
    private var waitingForKeyframe = true
    private var size = 0 to 0
    private var isClosed = false

    // The decoder thread's own.
    private var context: AVCodecContext? = null
    private var device: AVBufferRef? = null
    private var hardwareFailures = 0
    private var shownAt = 0L

    /** Whether pictures come from the graphics card. Known once the first one is out. */
    @Volatile
    var isHardware = false
        private set

    private val thread = Thread(::run, "hevc-decoder").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        start()
    }

    override fun decode(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean, width: Int, height: Int): Boolean = synchronized(lock) {
        if (isClosed) return false
        if (width to height != size) {
            size = width to height
            startOver()
        }
        if (waitingForKeyframe && !isKeyframe) return false
        // A backlog is only delay. Pictures build on each other, so none can be skipped: start at a keyframe.
        if (queue.size >= MAX_QUEUED) {
            startOver()
            if (!isKeyframe) return false
        }
        waitingForKeyframe = false
        queue += AccessUnit(annexB, rtpTimestamp, epoch)
        lock.notifyAll()
        true
    }

    override fun restart() = synchronized(lock) { startOver() }

    override fun close() {
        synchronized(lock) {
            isClosed = true
            queue.clear()
            lock.notifyAll()
        }
        if (Thread.currentThread() !== thread) thread.join(2000)
    }

    private fun startOver() {
        epoch++
        queue.clear()
        waitingForKeyframe = true
    }

    private fun next(): AccessUnit? = synchronized(lock) {
        while (queue.isEmpty() && !isClosed) lock.wait()
        queue.pollFirst()
    }

    private fun run() {
        val packet = av_packet_alloc()
        val decoded = av_frame_alloc()
        // Reused for every picture, so its memory is allocated once for each size.
        val downloaded = av_frame_alloc()
        var openEpoch = -1
        try {
            // Before there is a picture, because the first time takes a second. If it fails, it is tried again with one.
            var isUnused = runCatching { context = open() }.isSuccess
            while (true) {
                val unit = next() ?: break
                try {
                    if (context == null || (unit.epoch != openEpoch && !isUnused)) {
                        free()
                        av_frame_unref(downloaded)
                        context = open()
                    }
                    openEpoch = unit.epoch
                    isUnused = false
                    decodeOne(context!!, packet, decoded, downloaded, unit)
                } catch (error: Throwable) {
                    if (device != null && ++hardwareFailures >= MAX_HARDWARE_FAILURES) log("the graphics card can't decode this; using the processor")
                    free()
                    synchronized(lock) { if (unit.epoch == epoch) startOver() }
                    events.failed(error)
                }
            }
        } finally {
            free()
            av_packet_free(packet)
            av_frame_free(decoded)
            av_frame_free(downloaded)
        }
    }

    private fun open(): AVCodecContext {
        val codec = avcodec_find_decoder(AV_CODEC_ID_HEVC) ?: error("FFmpeg has no HEVC decoder")
        val context = avcodec_alloc_context3(codec)
        context.flags(context.flags() or AV_CODEC_FLAG_LOW_DELAY)
        context.flags2(context.flags2() or AV_CODEC_FLAG2_FAST)
        if (useGraphicsCard && hardwareFailures < MAX_HARDWARE_FAILURES) {
            val made = AVBufferRef(null as org.bytedeco.javacpp.Pointer?)
            if (av_hwdevice_ctx_create(made, AV_HWDEVICE_TYPE_D3D11VA, null as BytePointer?, null, 0) >= 0) {
                device = made
                // FFmpeg's default choice of format takes this device whenever it fits the stream.
                context.hw_device_ctx(av_buffer_ref(made))
                context.thread_count(1)
            } else {
                hardwareFailures = MAX_HARDWARE_FAILURES
            }
        }
        if (device == null) {
            // Threads that share one picture add no delay, unlike threads that take a picture each.
            context.thread_type(AVCodecContext.FF_THREAD_SLICE)
            context.thread_count(minOf(Runtime.getRuntime().availableProcessors(), 16))
        }
        val opened = avcodec_open2(context, codec, null as AVDictionary?)
        if (opened < 0) {
            avcodec_free_context(context)
            throw FfmpegException("avcodec_open2", opened)
        }
        return context
    }

    private fun decodeOne(context: AVCodecContext, packet: AVPacket, decoded: AVFrame, downloaded: AVFrame, unit: AccessUnit) {
        check("av_new_packet", av_new_packet(packet, unit.bytes.size))
        packet.data().put(unit.bytes, 0, unit.bytes.size)
        packet.pts(unit.timestamp)
        val sent = avcodec_send_packet(context, packet)
        av_packet_unref(packet)
        check("avcodec_send_packet", sent)
        while (true) {
            val result = avcodec_receive_frame(context, decoded)
            if (result == AVERROR_EAGAIN() || result == AVERROR_EOF()) return
            check("avcodec_receive_frame", result)
            try {
                // A picture with a missing reference decodes to garbage without an error.
                if (decoded.decode_error_flags() != 0) throw FfmpegException("picture", decoded.decode_error_flags())
                // Getting it off the graphics card takes longer than decoding it. With a newer one waiting, that would only be delay.
                val now = System.nanoTime()
                if (now - shownAt < LONGEST_SKIP_NS && synchronized(lock) { queue.isNotEmpty() }) {
                    events.decoded(decoded.pts())
                    continue
                }
                shownAt = now
                val inMemory = if (decoded.format() == AV_PIX_FMT_D3D11) {
                    check("av_hwframe_transfer_data", av_hwframe_transfer_data(downloaded, decoded, 0))
                    isHardware = true
                    downloaded
                } else {
                    isHardware = false
                    decoded
                }
                val colors = when (decoded.colorspace()) {
                    AVCOL_SPC_BT470BG, AVCOL_SPC_SMPTE170M -> VideoColors.Bt601
                    else -> VideoColors.Bt709
                }
                publish(inMemory, colors, isFullRange = decoded.color_range() == AVCOL_RANGE_JPEG || inMemory.format() == AV_PIX_FMT_YUVJ420P, decoded.width(), decoded.height())
                events.decoded(decoded.pts())
            } finally {
                av_frame_unref(decoded)
            }
        }
    }

    private fun publish(frame: AVFrame, colors: VideoColors, isFullRange: Boolean, width: Int, height: Int) {
        fun plane(index: Int) = Plane(frame.data(index).address(), frame.linesize(index))
        val chroma = when (frame.format()) {
            AV_PIX_FMT_NV12 -> listOf(plane(1))
            AV_PIX_FMT_YUV420P, AV_PIX_FMT_YUVJ420P -> listOf(plane(1), plane(2))
            else -> error("unexpected pixel format ${frame.format()}")
        }
        surface.publish(width, height, isFullRange, plane(0), chroma, colors)
    }

    private fun free() {
        context?.let { avcodec_free_context(it) }
        context = null
        device?.let { av_buffer_unref(it) }
        device = null
    }

    private companion object {
        const val MAX_QUEUED = 8
        const val LONGEST_SKIP_NS = 30_000_000L
        const val MAX_HARDWARE_FAILURES = 2
    }
}

class FfmpegException(what: String, val code: Int) : Exception("$what failed: $code ${describe(code)}") {
    private companion object {
        fun describe(code: Int): String = BytePointer(128L).use { text ->
            if (av_strerror(code, text, 128) == 0) text.string.substringBefore('\u0000') else ""
        }
    }
}

internal fun check(what: String, code: Int) {
    if (code < 0) throw FfmpegException(what, code)
}
