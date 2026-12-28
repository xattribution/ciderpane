package app.ciderpane.desktop.share

import app.ciderpane.desktop.media.FfmpegException
import app.ciderpane.desktop.media.check
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.AV_PKT_FLAG_KEY
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_encoder_by_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_packet
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_frame
import org.bytedeco.ffmpeg.global.avutil.AVCOL_PRI_BT709
import org.bytedeco.ffmpeg.global.avutil.AVCOL_RANGE_MPEG
import org.bytedeco.ffmpeg.global.avutil.AVCOL_SPC_BT709
import org.bytedeco.ffmpeg.global.avutil.AVCOL_TRC_BT709
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EAGAIN
import org.bytedeco.ffmpeg.global.avutil.AV_PICTURE_TYPE_I
import org.bytedeco.ffmpeg.global.avutil.AV_PICTURE_TYPE_NONE
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_NV12
import org.bytedeco.ffmpeg.global.avutil.av_buffer_ref
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_unref
import org.bytedeco.ffmpeg.global.avutil.av_hwframe_transfer_data
import org.bytedeco.ffmpeg.global.avutil.av_make_q
import org.bytedeco.javacpp.Pointer

/** Which part of the graphics card makes the pictures into H.265. */
internal enum class EncoderKind(val ffmpegName: String, val takesNv12: Boolean) {
    Nvidia("hevc_nvenc", false),

    /** Through Windows, which has one from each maker of graphics cards. */
    Windows("hevc_mf", true),

    /** The same, with the pictures handed over in memory: for a PC whose screen is on another graphics card than the encoder. */
    WindowsByMemory("hevc_mf", true),
}

internal class ScreenEncoder private constructor(val kind: EncoderKind, first: AVFrame, private val framesPerSecond: Int, private var mbps: Int, /** Every pixel with its own color, for viewers that can. */ fullColor: Boolean, /** Takes more bits for the same picture, and less than half the time. */ isFast: Boolean) : AutoCloseable {
    private val context: AVCodecContext
    private val packet = av_packet_alloc()
    private val inMemory = av_frame_alloc()

    init {
        val codec = avcodec_find_encoder_by_name(kind.ffmpegName) ?: error("no ${kind.ffmpegName}")
        context = avcodec_alloc_context3(codec)
        context.width(first.width())
        context.height(first.height())
        if (kind == EncoderKind.WindowsByMemory) {
            context.pix_fmt(AV_PIX_FMT_NV12)
        } else {
            context.pix_fmt(first.format())
            context.hw_frames_ctx(av_buffer_ref(first.hw_frames_ctx()))
        }
        context.time_base(av_make_q(1, 1_000_000))
        context.framerate(av_make_q(framesPerSecond, 1))
        context.max_b_frames(0)
        limit()
        if (kind == EncoderKind.Nvidia) {
            context.gop_size(-1)
        } else {
            context.gop_size(1 shl 20)
            context.color_primaries(AVCOL_PRI_BT709)
            context.color_trc(AVCOL_TRC_BT709)
            context.colorspace(AVCOL_SPC_BT709)
            context.color_range(AVCOL_RANGE_MPEG)
        }
        val options = if (kind != EncoderKind.Nvidia) {
            mapOf("hw_encoding" to "1", "scenario" to "display_remoting", "rate_control" to "ld_vbr")
        } else {
            mapOf("tune" to "ull", "rc" to "vbr", "cq" to "19", "spatial-aq" to "1", "zerolatency" to "1", "delay" to "0", "surfaces" to "4", "forced-idr" to "1") +
                (if (isFast) mapOf("preset" to "p1") else mapOf("preset" to "p4", "multipass" to "qres")) +
                if (fullColor) mapOf("rgb_mode" to "yuv444", "profile" to "rext") else mapOf("rgb_mode" to "yuv420")
        }
        val dictionary = AVDictionary(null as Pointer?)
        options.forEach { (name, value) -> av_dict_set(dictionary, name, value, 0) }
        // Cards with two encoders halve the picture between them.
        if (kind == EncoderKind.Nvidia && hasTwo) av_dict_set(dictionary, "split_encode_mode", "2", 0)
        val opened = avcodec_open2(context, codec, dictionary)
        av_dict_free(dictionary)
        if (opened < 0) {
            close()
            throw FfmpegException(kind.ffmpegName, opened)
        }
    }

    private fun limit() {
        val bits = mbps * 1_000_000L
        context.bit_rate(bits)
        context.rc_max_rate(bits)
        // About a tenth of a second, so that a whole picture doesn't hold up the ones after it.
        context.rc_buffer_size((bits / 10).toInt())
    }

    /** From the next picture on. False when this encoder has to be made anew for that. */
    fun limit(mbps: Int): Boolean {
        if (kind != EncoderKind.Nvidia) return mbps == this.mbps
        this.mbps = mbps
        limit()
        return true
    }

    /** Hands each finished picture to [use]. */
    fun encode(picture: AVFrame, timeUs: Long, asKeyframe: Boolean, use: (data: ByteArray, isKeyframe: Boolean) -> Unit) {
        val frame = if (kind != EncoderKind.WindowsByMemory) picture else inMemory.also {
            av_frame_unref(it)
            check("av_hwframe_transfer_data", av_hwframe_transfer_data(it, picture, 0))
        }
        frame.pts(timeUs)
        frame.pict_type(if (asKeyframe) AV_PICTURE_TYPE_I else AV_PICTURE_TYPE_NONE)
        check("avcodec_send_frame", avcodec_send_frame(context, frame))
        while (true) {
            val result = avcodec_receive_packet(context, packet)
            if (result == AVERROR_EAGAIN()) return
            check("avcodec_receive_packet", result)
            val data = ByteArray(packet.size()).also { packet.data().get(it) }
            val isKeyframe = packet.flags() and AV_PKT_FLAG_KEY != 0
            av_packet_unref(packet)
            use(if (isKeyframe && !startsWithParameters(data)) parameters() + data else data, isKeyframe)
        }
    }

    private fun parameters() = ByteArray(context.extradata_size()).also { if (it.isNotEmpty()) context.extradata().get(it) }

    /** Whether the first unit that isn't a delimiter is a video parameter set. */
    private fun startsWithParameters(data: ByteArray): Boolean {
        var at = 0
        while (at + 3 < minOf(data.size, 256)) {
            if (data[at] == 0.toByte() && data[at + 1] == 0.toByte() && data[at + 2] == 1.toByte()) {
                val type = data[at + 3].toInt() shr 1 and 0x3F
                if (type != 35) return type == 32
                at += 3
            } else {
                at++
            }
        }
        return false
    }

    override fun close() {
        avcodec_free_context(context)
        av_packet_free(packet)
        av_frame_free(inMemory)
    }

    companion object {
        /** Whether NVIDIA's encoder may use two at once. Cards that have only one refuse that. */
        @Volatile
        private var hasTwo = true

        fun open(kind: EncoderKind, first: AVFrame, framesPerSecond: Int, mbps: Int, fullColor: Boolean, isFast: Boolean): ScreenEncoder {
            if (kind == EncoderKind.Nvidia && hasTwo) {
                runCatching { return ScreenEncoder(kind, first, framesPerSecond, mbps, fullColor, isFast) }
                hasTwo = false
            }
            return ScreenEncoder(kind, first, framesPerSecond, mbps, fullColor, isFast)
        }
    }
}
