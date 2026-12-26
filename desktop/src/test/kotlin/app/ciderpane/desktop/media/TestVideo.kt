package app.ciderpane.desktop.media

import java.util.stream.IntStream
import org.bytedeco.ffmpeg.avcodec.AVCodec
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avutil.*

/** Makes real HEVC pictures the way the Mac makes them: 4:2:0, full range, no reordering. */
class TestVideo(val width: Int, val height: Int) : AutoCloseable {
    class AccessUnit(val bytes: ByteArray, val isKeyframe: Boolean)

    private val context: AVCodecContext
    private val frame = av_frame_alloc()
    private val packet = av_packet_alloc()
    private var count = 0L

    init {
        val opened = listOf("hevc_nvenc", "hevc_amf", "hevc_qsv", "hevc_mf").firstNotNullOfOrNull { name -> avcodec_find_encoder_by_name(name)?.let(::open) }
        context = checkNotNull(opened) { "no HEVC encoder on this computer" }
        frame.format(AV_PIX_FMT_NV12)
        frame.width(width)
        frame.height(height)
        frame.color_range(AVCOL_RANGE_JPEG)
        check("av_frame_get_buffer", av_frame_get_buffer(frame, 0))
    }

    private fun open(codec: AVCodec): AVCodecContext? {
        val context = avcodec_alloc_context3(codec)
        context.width(width)
        context.height(height)
        context.pix_fmt(AV_PIX_FMT_NV12)
        context.time_base().num(1).den(60)
        context.framerate().num(60).den(1)
        context.gop_size(600)
        context.max_b_frames(0)
        context.bit_rate(40_000_000)
        context.color_range(AVCOL_RANGE_JPEG)
        context.colorspace(AVCOL_SPC_BT709)
        context.color_primaries(AVCOL_PRI_BT709)
        context.color_trc(AVCOL_TRC_IEC61966_2_1)
        context.flags(context.flags() or AV_CODEC_FLAG_LOW_DELAY)
        av_opt_set(context, "tune", "ull", AV_OPT_SEARCH_CHILDREN)
        av_opt_set(context, "delay", "0", AV_OPT_SEARCH_CHILDREN)
        av_opt_set(context, "forced-idr", "1", AV_OPT_SEARCH_CHILDREN)
        if (avcodec_open2(context, codec, null as AVDictionary?) >= 0) return context
        avcodec_free_context(context)
        return null
    }

    /** Encodes one picture that [paint] fills with 0xRRGGBB for each pixel. */
    fun encode(keyframe: Boolean = count == 0L, paint: (x: Int, y: Int) -> Int): AccessUnit {
        val pixels = IntArray(width * height)
        IntStream.range(0, height).parallel().forEach { y -> for (x in 0 until width) pixels[y * width + x] = paint(x, y) }
        return encode(keyframe, pixels)
    }

    fun encode(keyframe: Boolean, pixels: IntArray): AccessUnit {
        check("av_frame_make_writable", av_frame_make_writable(frame))
        val lumaStride = frame.linesize(0)
        val chromaStride = frame.linesize(1)
        val luma = ByteArray(lumaStride * height)
        val chroma = ByteArray(chromaStride * (height / 2))
        IntStream.range(0, height).parallel().forEach { y ->
            for (x in 0 until width) {
                val c = pixels[y * width + x]
                val r = c shr 16 and 255
                val g = c shr 8 and 255
                val b = c and 255
                luma[y * lumaStride + x] = (0.2126 * r + 0.7152 * g + 0.0722 * b + 0.5).toInt().toByte()
                if ((x or y) and 1 == 0) {
                    val at = y / 2 * chromaStride + x
                    chroma[at] = (128.5 - 0.114572 * r - 0.385428 * g + 0.5 * b).toInt().coerceIn(0, 255).toByte()
                    chroma[at + 1] = (128.5 + 0.5 * r - 0.454153 * g - 0.045847 * b).toInt().coerceIn(0, 255).toByte()
                }
            }
        }
        frame.data(0).put(luma, 0, luma.size)
        frame.data(1).put(chroma, 0, chroma.size)
        frame.pts(count++)
        frame.pict_type(if (keyframe) AV_PICTURE_TYPE_I else AV_PICTURE_TYPE_NONE)
        check("avcodec_send_frame", avcodec_send_frame(context, frame))
        check("avcodec_receive_packet", avcodec_receive_packet(context, packet))
        val bytes = ByteArray(packet.size()).also { packet.data().get(it) }
        val isKeyframe = packet.flags() and AV_PKT_FLAG_KEY != 0
        av_packet_unref(packet)
        return AccessUnit(bytes, isKeyframe)
    }

    override fun close() {
        avcodec_free_context(context)
        av_frame_free(frame)
        av_packet_free(packet)
    }
}
