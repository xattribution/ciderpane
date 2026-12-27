package app.ciderpane.desktop.share

import app.ciderpane.desktop.media.check
import app.ciderpane.desktop.windows.com
import app.ciderpane.desktop.windows.comVoid
import app.ciderpane.desktop.windows.make
import app.ciderpane.desktop.windows.release
import app.ciderpane.desktop.windows.succeed
import com.sun.jna.Memory
import com.sun.jna.Pointer
import kotlin.math.roundToInt
import org.bytedeco.ffmpeg.avfilter.AVFilterContext
import org.bytedeco.ffmpeg.avfilter.AVFilterGraph
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVHWDeviceContext
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext
import org.bytedeco.ffmpeg.global.avfilter.av_buffersink_get_frame
import org.bytedeco.ffmpeg.global.avfilter.avfilter_get_by_name
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_alloc
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_alloc_filter
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_config
import org.bytedeco.ffmpeg.global.avfilter.avfilter_graph_free
import org.bytedeco.ffmpeg.global.avfilter.avfilter_init_str
import org.bytedeco.ffmpeg.global.avfilter.avfilter_link
import org.bytedeco.ffmpeg.global.avutil.AV_HWDEVICE_TYPE_D3D11VA
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_BGRA
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_D3D11
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_NV12
import org.bytedeco.ffmpeg.global.avutil.av_buffer_ref
import org.bytedeco.ffmpeg.global.avutil.av_buffer_unref
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_ref
import org.bytedeco.ffmpeg.global.avutil.av_frame_unref
import org.bytedeco.ffmpeg.global.avutil.av_hwdevice_ctx_create
import org.bytedeco.ffmpeg.global.avutil.av_hwframe_ctx_alloc
import org.bytedeco.ffmpeg.global.avutil.av_hwframe_ctx_init
import org.bytedeco.ffmpeg.global.avutil.av_hwframe_get_buffer
import org.bytedeco.javacpp.BytePointer

/**
 * What [display] shows, without the pointer, as pictures that stay on the graphics card. Used from one thread.
 *
 * Throws when Windows doesn't let this app look, which is also how a change of the screen's size shows.
 */
internal class ScreenCapture(display: PcDisplay, framesPerSecond: Int, /** The longest side, or 0 for as it is. */ size: Int, /** For encoders that take only this. */ asNv12: Boolean) : AutoCloseable {
    private val device: AVBufferRef = AVBufferRef(null as org.bytedeco.javacpp.Pointer?)
    private var graph: AVFilterGraph? = null
    private lateinit var sink: AVFilterContext
    private var painter: Painter? = null

    /** The last picture as it came from Windows, and as it is given out. */
    private val raw = av_frame_alloc()
    val frame: AVFrame = av_frame_alloc()
    val width: Int
    val height: Int

    init {
        try {
            check("graphics card ${display.card}", av_hwdevice_ctx_create(device, AV_HWDEVICE_TYPE_D3D11VA, "${display.card}", null, 0))
            val graph = avfilter_graph_alloc().also { graph = it }
            val grab = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("ddagrab"), "grab")
            grab.hw_device_ctx(av_buffer_ref(device))
            check("ddagrab", avfilter_init_str(grab, "output_idx=${display.output}:draw_mouse=0:framerate=$framesPerSecond:dup_frames=1"))
            sink = avfilter_graph_alloc_filter(graph, avfilter_get_by_name("buffersink"), "sink")
            check("buffersink", avfilter_init_str(sink, null as String?))
            check("avfilter_link", avfilter_link(grab, 0, sink, 0))
            check("ddagrab", avfilter_graph_config(graph, null))
            val (w, h) = scaled(display.area.width, display.area.height, size)
            width = w
            height = h
            if (w != display.area.width || h != display.area.height || display.turns != 0 || asNv12) {
                val isTurned = display.turns % 2 == 1
                painter = Painter(device, if (isTurned) display.area.height else display.area.width, if (isTurned) display.area.width else display.area.height, w, h, display.turns, asNv12)
            }
            if (!next()) error("no picture")
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    /** Waits for the next turn, and puts what is on the screen in [frame]. False when that is still the same. */
    fun next(): Boolean {
        val next = av_frame_alloc()
        try {
            check("av_buffersink_get_frame", av_buffersink_get_frame(sink, next))
            fun AVFrame.place() = data(0)?.address() to data(1)?.address()
            if (raw.width() != 0 && next.place() == raw.place()) return false
            av_frame_unref(raw)
            check("av_frame_ref", av_frame_ref(raw, next))
            av_frame_unref(frame)
            painter?.paint(raw, frame) ?: check("av_frame_ref", av_frame_ref(frame, raw))
            return true
        } finally {
            av_frame_free(next)
        }
    }

    override fun close() {
        av_frame_free(frame)
        av_frame_free(raw)
        painter?.close()
        graph?.let(::avfilter_graph_free)
        graph = null
        if (!device.isNull) av_buffer_unref(device)
    }

    companion object {
        /** Even numbers, which every encoder takes. */
        fun scaled(width: Int, height: Int, size: Int): Pair<Int, Int> {
            val scale = if (size <= 0) 1.0 else minOf(1.0, size.toDouble() / maxOf(width, height))
            fun even(value: Int) = maxOf(2, (value * scale).roundToInt() / 2 * 2)
            return even(width) to even(height)
        }
    }

    /** Resizes, turns and recolors on the graphics card, through its own part for video. */
    private class Painter(device: AVBufferRef, fromWidth: Int, fromHeight: Int, width: Int, height: Int, turns: Int, asNv12: Boolean) : AutoCloseable {
        // An AVD3D11VADeviceContext: device, its context, the same two for video, then a lock.
        private val card = Pointer(AVHWDeviceContext(device.data()).hwctx().address())
        private val video: Pointer = card.getPointer(16)
        private val context: Pointer = card.getPointer(24)
        private val pool: AVBufferRef = av_hwframe_ctx_alloc(device)
        private var about: Pointer? = null
        private var processor: Pointer? = null

        init {
            try {
                AVHWFramesContext(pool.data()).apply {
                    format(AV_PIX_FMT_D3D11)
                    sw_format(if (asNv12) AV_PIX_FMT_NV12 else AV_PIX_FMT_BGRA)
                    width(width)
                    height(height)
                    // Single textures, as many as are needed: not every graphics card makes a list of ones it can paint on.
                    initial_pool_size(0)
                    Pointer(hwctx().address()).setInt(8, BIND_RENDER_TARGET)
                }
                check("av_hwframe_ctx_init", av_hwframe_ctx_init(pool))
                val content = Memory(40).apply {
                    clear()
                    intArrayOf(0, 60, 1, fromWidth, fromHeight, 60, 1, width, height, 0).forEachIndexed { at, value -> setInt(at * 4L, value) }
                }
                about = video.make("CreateVideoProcessorEnumerator", 10, content)
                processor = video.make("CreateVideoProcessor", 4, about, 0)
                context.comVoid(SET_AUTO_PROCESSING, processor, 0, 0)
                context.comVoid(SET_STREAM_FORMAT, processor, 0, 0)
                context.comVoid(SET_STREAM_COLORS, processor, 0, Memory(4).apply { setInt(0, FULL_RANGE) })
                context.comVoid(SET_OUTPUT_COLORS, processor, Memory(4).apply { setInt(0, if (asNv12) BT709 or VIDEO_RANGE else FULL_RANGE) })
                if (turns != 0) context.comVoid(SET_ROTATION, processor, 0, 1, turns)
            } catch (failure: Throwable) {
                close()
                throw failure
            }
        }

        fun paint(from: AVFrame, to: AVFrame) {
            check("av_hwframe_get_buffer", av_hwframe_get_buffer(pool, to, 0))
            val input = Memory(16).apply { clear(); setInt(4, 1); setInt(12, from.data(1)?.address()?.toInt() ?: 0) }
            val output = Memory(16).apply { clear(); setInt(0, 1) }
            val source = video.make("CreateVideoProcessorInputView", 8, Pointer(from.data(0).address()), about, input)
            try {
                val target = video.make("CreateVideoProcessorOutputView", 9, Pointer(to.data(0).address()), about, output)
                try {
                    val stream = Memory(72).apply { clear(); setInt(0, 1); setPointer(32, source) }
                    succeed("VideoProcessorBlt", context.com(PAINT, processor, target, 0, 1, stream))
                } finally {
                    target.release()
                }
            } finally {
                source.release()
            }
        }

        override fun close() {
            processor?.release()
            processor = null
            about?.release()
            about = null
            av_buffer_unref(pool)
        }

        private companion object {
            const val BIND_RENDER_TARGET = 0x20
            const val SET_OUTPUT_COLORS = 15
            const val SET_STREAM_FORMAT = 27
            const val SET_STREAM_COLORS = 28
            const val SET_AUTO_PROCESSING = 37
            const val PAINT = 53
            const val SET_ROTATION = 63

            // Bits of D3D11_VIDEO_PROCESSOR_COLOR_SPACE.
            const val BT709 = 1 shl 2
            const val VIDEO_RANGE = 1 shl 4
            const val FULL_RANGE = 2 shl 4
        }
    }
}
