package app.ciderpane.desktop.media

import app.ciderpane.desktop.windows.com
import app.ciderpane.desktop.windows.comVoid
import app.ciderpane.desktop.windows.make
import app.ciderpane.desktop.windows.release
import app.ciderpane.desktop.windows.succeed
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Pointer
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.avutil.AVHWDeviceContext
import org.bytedeco.ffmpeg.avutil.AVHWFramesContext
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.Pointer.memcpy

/**
 * Gets decoded pictures off the graphics card on a thread of its own, so that the next one is decoded meanwhile. When
 * they come faster than that goes, only the newest is fetched.
 */
internal class PictureFetcher(
    private val surface: VideoSurface,
    /** With the time of a picture that is shown now, or that a newer one overtook. */
    private val onDone: (pts: Long) -> Unit,
    private val onFailure: (Throwable) -> Unit,
) : AutoCloseable {
    private class Waiting(val frame: AVFrame, val colors: VideoColors, val isFullRange: Boolean)

    private val lock = Object()
    private var waiting: Waiting? = null
    private var isClosed = false

    // The thread's own: memory that both the graphics card and the processor reach, and what it was made for.
    private var staging: Pointer? = null
    private var madeFor: Triple<Pointer, Int, Int>? = null
    private val mapped = Memory(16)

    private val thread = Thread(::run, "picture-fetcher").apply {
        isDaemon = true
        priority = Thread.MAX_PRIORITY
        start()
    }

    /** Takes what is in [frame], which is empty afterward. */
    fun fetch(frame: AVFrame, colors: VideoColors, isFullRange: Boolean) {
        val own = av_frame_alloc()
        av_frame_move_ref(own, frame)
        val overtaken = synchronized(lock) {
            waiting.also {
                waiting = Waiting(own, colors, isFullRange)
                lock.notifyAll()
            }
        } ?: return
        val pts = overtaken.frame.pts()
        av_frame_free(overtaken.frame)
        onDone(pts)
    }

    override fun close() {
        synchronized(lock) {
            isClosed = true
            lock.notifyAll()
        }
        thread.join(2000)
    }

    private fun run() {
        while (true) {
            val next = synchronized(lock) {
                while (waiting == null && !isClosed) lock.wait()
                if (isClosed) null else waiting.also { waiting = null }
            } ?: break
            try {
                fetch(next)
                onDone(next.frame.pts())
            } catch (failure: Throwable) {
                onFailure(failure)
            } finally {
                av_frame_free(next.frame)
            }
        }
        synchronized(lock) { waiting?.let { av_frame_free(it.frame) } }
        freeStaging()
    }

    private fun fetch(next: Waiting) {
        val frame = next.frame
        val frames = AVHWFramesContext(frame.hw_frames_ctx().data())
        if (frames.sw_format() != AV_PIX_FMT_NV12) error("unexpected pixel format ${frames.sw_format()}")
        val card = Pointer(AVHWDeviceContext(frames.device_ref().data()).hwctx().address())
        val context = card.getPointer(8)
        // FFmpeg decodes with the same context on another thread, and isn't to be interrupted halfway.
        fun <T> alone(block: () -> T): T {
            Function.getFunction(card.getPointer(32)).invokeVoid(arrayOf(card.getPointer(48)))
            try {
                return block()
            } finally {
                Function.getFunction(card.getPointer(40)).invokeVoid(arrayOf(card.getPointer(48)))
            }
        }

        val to = staging(card.getPointer(0), frames.width(), frames.height())
        alone {
            context.comVoid(COPY_PART, to, 0, 0, 0, 0, Pointer(frame.data(0).address()), frame.data(1)?.address()?.toInt() ?: 0, null)
            context.comVoid(FLUSH)
        }
        // This waits for the copy. Asking again and again instead takes longer, as Windows doesn't sleep that briefly.
        succeed("Map", alone { context.com(MAP, to, 0, READ, 0, mapped) })
        try {
            val from = Pointer.nativeValue(mapped.getPointer(0))
            val stride = mapped.getInt(8)
            surface.Room(frame.width(), frame.height()).use { room ->
                copy(from, stride, room.lumaAddress, room.stride, room.lumaBytes, room.height)
                copy(from + stride.toLong() * frames.height(), stride, room.chromaAddress, room.stride, room.chromaBytes, room.chromaHeight)
                room.publish(next.isFullRange, next.colors)
            }
        } finally {
            alone { context.comVoid(UNMAP, to, 0) }
        }
    }

    /** There may be nothing behind the [bytes] of the last row, neither to read nor to write. */
    private fun copy(from: Long, fromStride: Int, to: Long, toStride: Int, bytes: Int, rows: Int) {
        if (fromStride == toStride) {
            memcpy(at(to), at(from), toStride.toLong() * (rows - 1) + bytes)
        } else {
            for (row in 0L until rows) memcpy(at(to + row * toStride), at(from + row * fromStride), minOf(bytes, fromStride).toLong())
        }
    }

    private fun staging(device: Pointer, width: Int, height: Int): Pointer {
        val key = Triple(device, width, height)
        staging?.let { if (madeFor == key) return it }
        freeStaging()
        val about = Memory(44).apply {
            listOf(width, height, 1, 1, NV12, 1, 0, STAGING, 0, CPU_READ, 0).forEachIndexed { at, value -> setInt(at * 4L, value) }
        }
        return device.make("CreateTexture2D", CREATE_TEXTURE, about, null).also {
            staging = it
            madeFor = key
        }
    }

    private fun freeStaging() {
        staging?.release()
        staging = null
        madeFor = null
    }

    private companion object {
        const val NV12 = 103
        const val STAGING = 3
        const val CPU_READ = 0x20000
        const val READ = 1

        // The numbers of the methods.
        const val CREATE_TEXTURE = 5
        const val MAP = 14
        const val UNMAP = 15
        const val COPY_PART = 46
        const val FLUSH = 111
    }
}
