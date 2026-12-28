package app.ciderpane.desktop.share

import app.ciderpane.desktop.media.check
import app.ciderpane.desktop.windows.com
import app.ciderpane.desktop.windows.comVoid
import app.ciderpane.desktop.windows.guid
import app.ciderpane.desktop.windows.make
import app.ciderpane.desktop.windows.release
import app.ciderpane.desktop.windows.succeed
import com.sun.jna.Memory
import com.sun.jna.Pointer
import com.sun.jna.ptr.PointerByReference
import kotlin.math.roundToInt
import org.bytedeco.ffmpeg.avutil.AVBufferRef
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVHWDeviceContext
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext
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

/**
 * What [display] shows, without the pointer, as pictures that stay on the graphics card. Used from one thread.
 *
 * Windows says when it has drawn something, so a picture is taken right then, as often as the screen itself changes, and
 * never more than [framesPerSecond] times a second. Throws when Windows doesn't let this app look, which is also how a
 * change of the screen's size shows.
 */
internal class ScreenCapture(display: PcDisplay, framesPerSecond: Int, /** The longest side, or 0 for as it is. */ size: Int, /** For encoders that take only this. */ asNv12: Boolean) : AutoCloseable {
    private val device: AVBufferRef = AVBufferRef(null as org.bytedeco.javacpp.Pointer?)
    private var duplication: Pointer? = null
    private var pool: AVBufferRef? = null
    private var painter: Painter? = null

    /** The last picture as it came from Windows, and as it is given out. */
    private val raw = av_frame_alloc()
    val frame: AVFrame = av_frame_alloc()
    val width: Int
    val height: Int
    private val about = Memory(48)

    /** How long to leave between two pictures, or 0 when the screen changes no more often than was asked for. */
    private val betweenNs: Long
    private var dueAt = 0L

    init {
        try {
            check("graphics card ${display.card}", av_hwdevice_ctx_create(device, AV_HWDEVICE_TYPE_D3D11VA, "${display.card}", null, 0))
            val made = duplicate(display).also { duplication = it }
            val mode = Memory(36).also { made.comVoid(GET_DESC, it) }
            val refreshRate = mode.getInt(8).toDouble() / maxOf(1, mode.getInt(12))
            betweenNs = if (framesPerSecond >= refreshRate - 1) 0 else 1_000_000_000L / framesPerSecond
            val isTurned = display.turns % 2 == 1
            val rawWidth = if (isTurned) display.area.height else display.area.width
            val rawHeight = if (isTurned) display.area.width else display.area.height
            pool = texturePool(device, rawWidth, rawHeight, AV_PIX_FMT_BGRA)
            val (w, h) = scaled(display.area.width, display.area.height, size)
            width = w
            height = h
            if (w != display.area.width || h != display.area.height || display.turns != 0 || asNv12) painter = Painter(device, rawWidth, rawHeight, w, h, display.turns, asNv12)
            first()
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    private fun duplicate(display: PcDisplay): Pointer {
        val card = Pointer(AVHWDeviceContext(device.data()).hwctx().address()).getPointer(0)
        val asDxgi = card.make("IDXGIDevice", QUERY, guid("54ec77fa-1377-44e6-8c32-88fd5f44c84c"))
        val adapter = try { asDxgi.make("GetAdapter", GET_ADAPTER) } finally { asDxgi.release() }
        val output = try { adapter.make("EnumOutputs", ENUM_OUTPUTS, display.output) } finally { adapter.release() }
        try {
            // The newer way also works while the screen shows HDR.
            runCatching {
                val newer = output.make("IDXGIOutput5", QUERY, guid("80a07424-ab52-42eb-833c-0c42fd282d98"))
                try {
                    return inRealPixels { newer.make("DuplicateOutput1", DUPLICATE_1, card, 0, 1, Memory(4).apply { setInt(0, BGRA) }) }
                } finally {
                    newer.release()
                }
            }
            val older = output.make("IDXGIOutput1", QUERY, guid("00cddea8-939b-4b83-a340-a685226666cc"))
            try {
                return older.make("DuplicateOutput", DUPLICATE, card)
            } finally {
                older.release()
            }
        } finally {
            output.release()
        }
    }

    /** Before Windows has drawn anything new, what it hands out can be empty. That is used only when nothing else comes. */
    private fun first() {
        val end = System.nanoTime() + FIRST_NS
        var hasAny = false
        while (true) {
            val isOver = System.nanoTime() > end
            if (take(50, evenIfOld = true) { isNew -> hasAny = true; isNew }) return
            if (isOver && hasAny) return
            if (isOver && System.nanoTime() > end + FIRST_NS * 3) error("no picture")
        }
    }

    /**
     * Waits until the screen has changed, and then has that in [frame]. False when it hasn't for [patienceMs], or only the
     * pointer has moved.
     */
    fun next(patienceMs: Int): Boolean {
        if (betweenNs > 0) {
            val wait = dueAt - System.nanoTime()
            // What changes meanwhile is there at once afterward.
            if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        }
        if (!take(patienceMs, evenIfOld = false) { true }) return false
        if (betweenNs > 0) dueAt = maxOf(dueAt + betweenNs, System.nanoTime())
        return true
    }

    private inline fun take(patienceMs: Int, evenIfOld: Boolean, then: (isNew: Boolean) -> Boolean): Boolean {
        val from = duplication ?: error("closed")
        val got = PointerByReference()
        val result = from.com(ACQUIRE, patienceMs, about, got)
        if (result == WAIT_TIMEOUT) return false
        succeed("AcquireNextFrame", result)
        try {
            val isNew = about.getLong(0) != 0L
            if (!isNew && !evenIfOld) return false
            val texture = got.value.make("ID3D11Texture2D", QUERY, guid("6f15aaf2-d208-4e89-9ab4-489535d34f9c"))
            try {
                av_frame_unref(raw)
                check("av_hwframe_get_buffer", av_hwframe_get_buffer(pool, raw, 0))
                val context = Pointer(AVHWDeviceContext(device.data()).hwctx().address()).getPointer(8)
                context.comVoid(COPY, Pointer(raw.data(0).address()), texture)
            } finally {
                texture.release()
            }
            av_frame_unref(frame)
            painter?.paint(raw, frame) ?: check("av_frame_ref", av_frame_ref(frame, raw))
            return then(isNew)
        } finally {
            got.value?.release()
            from.com(RELEASE_FRAME)
        }
    }

    override fun close() {
        av_frame_free(frame)
        av_frame_free(raw)
        painter?.close()
        duplication?.release()
        duplication = null
        pool?.let { av_buffer_unref(it) }
        pool = null
        if (!device.isNull) av_buffer_unref(device)
    }

    companion object {
        /** Even numbers, which every encoder takes. */
        fun scaled(width: Int, height: Int, size: Int): Pair<Int, Int> {
            val scale = if (size <= 0) 1.0 else minOf(1.0, size.toDouble() / maxOf(width, height))
            fun even(value: Int) = maxOf(2, (value * scale).roundToInt() / 2 * 2)
            return even(width) to even(height)
        }

        /** Single textures, as many as are needed: not every graphics card makes a list of ones it can paint on. */
        private fun texturePool(device: AVBufferRef, width: Int, height: Int, format: Int): AVBufferRef {
            val pool = av_hwframe_ctx_alloc(device)
            AVHWFramesContext(pool.data()).apply {
                format(AV_PIX_FMT_D3D11)
                sw_format(format)
                width(width)
                height(height)
                initial_pool_size(0)
                Pointer(hwctx().address()).setInt(8, BIND_RENDER_TARGET)
            }
            val result = av_hwframe_ctx_init(pool)
            if (result < 0) av_buffer_unref(pool)
            check("av_hwframe_ctx_init", result)
            return pool
        }

        private const val BIND_RENDER_TARGET = 0x20
        private const val BGRA = 87
        private const val FIRST_NS = 250_000_000L
        private const val WAIT_TIMEOUT = 0x887A0027.toInt()

        // The numbers of the methods.
        private const val QUERY = 0
        private const val GET_ADAPTER = 7
        private const val ENUM_OUTPUTS = 7
        private const val DUPLICATE = 22
        private const val DUPLICATE_1 = 26
        private const val GET_DESC = 7
        private const val ACQUIRE = 8
        private const val RELEASE_FRAME = 14
        private const val COPY = 47
    }

    /** Resizes, turns and recolors on the graphics card, through its own part for video. */
    private class Painter(device: AVBufferRef, fromWidth: Int, fromHeight: Int, width: Int, height: Int, turns: Int, asNv12: Boolean) : AutoCloseable {
        // An AVD3D11VADeviceContext: device, its context, the same two for video, then a lock.
        private val card = Pointer(AVHWDeviceContext(device.data()).hwctx().address())
        private val video: Pointer = card.getPointer(16)
        private val context: Pointer = card.getPointer(24)
        private val pool: AVBufferRef = texturePool(device, width, height, if (asNv12) AV_PIX_FMT_NV12 else AV_PIX_FMT_BGRA)
        private var about: Pointer? = null
        private var processor: Pointer? = null

        init {
            try {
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
