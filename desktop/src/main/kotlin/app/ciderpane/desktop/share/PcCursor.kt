package app.ciderpane.desktop.share

import app.ciderpane.link.Message
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.awt.Rectangle
import kotlin.math.abs

/** Follows this PC's pointer, and tells what the viewer has to draw. */
internal class PcCursor {
    private var lastCursor: Pointer? = null
    private var lastPlace: Pair<Int, Int>? = null
    private var wasVisible: Boolean? = null
    private var lastStream = 0
    private var lastArea: Rectangle? = null

    /**
     * What changed since the last call, or null. [width] is how wide the picture of [area] is, and [expected] where the
     * viewer put the pointer itself.
     */
    fun look(stream: Int, area: Rectangle, dotsPerInch: Int, width: Int, expected: Pair<Int, Int>?, isViewerMoving: Boolean): Message.Cursor? = inRealPixels {
        val info = Memory(24).apply { clear(); setInt(0, 24) }
        if (!user.GetCursorInfo(info)) return@inRealPixels null
        val cursor = info.getPointer(8)
        val place = info.getInt(16) to info.getInt(20)
        // The second bit says that Windows hides it because of a finger or pen.
        val isVisible = info.getInt(4) == 1 && cursor != null && area.contains(place.first, place.second)
        val isNew = stream != lastStream || area != lastArea
        lastStream = stream
        lastArea = area
        val hasMoved = place != lastPlace && !isViewerMoving && (expected == null || abs(place.first - expected.first) > 1 || abs(place.second - expected.second) > 1)
        val hasAppeared = isVisible && wasVisible == false
        val shape = if (isVisible && (isNew || cursor != lastCursor)) runCatching { shape(cursor, dotsPerInch, width.toFloat() / area.width) }.getOrNull() else null
        if (!isNew && isVisible == wasVisible && shape == null && !(hasMoved && isVisible)) return@inRealPixels null
        if (isVisible) lastCursor = cursor
        wasVisible = isVisible
        val tellsPlace = isVisible && (isNew || hasMoved || hasAppeared)
        if (tellsPlace || !isVisible) lastPlace = place
        Message.Cursor(
            stream, isVisible, if (tellsPlace) (place.first - area.x + 0.5f) / area.width else null, if (tellsPlace) (place.second - area.y + 0.5f) / area.height else null, shape,
        )
    }

    private interface Gdi : Library {
        fun GetObjectW(item: Pointer, size: Int, into: Pointer): Int
        fun GetDIBits(context: Pointer, bitmap: Pointer, first: Int, count: Int, bits: Pointer, about: Pointer, usage: Int): Int
        fun CreateCompatibleDC(context: Pointer?): Pointer
        fun DeleteDC(context: Pointer): Boolean
        fun DeleteObject(item: Pointer): Boolean
    }

    internal companion object {
        private val gdi by lazy { Native.load("gdi32", Gdi::class.java) }
        private const val MOST = 256

        /** How large the person has made the pointer in the settings of Windows, at the usual resolution. */
        private fun baseSize() = runCatching { Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, "Control Panel\\Cursors", "CursorBaseSize") }.getOrDefault(32).coerceIn(32, 256)

        /** The picture of [cursor], as large as Windows draws it on a screen of [dotsPerInch]. */
        fun shape(cursor: Pointer, dotsPerInch: Int, scale: Float): Message.Cursor.Shape? {
            val size = (baseSize() * dotsPerInch / 96).coerceAtMost(MOST)
            // The one meant for this size, where there is one. A program's own pointers have only the one they were made with.
            val larger = user.CopyImage(cursor, 2, size, size, 0x4000)
            try {
                return pixels(larger ?: cursor)?.let { it.copy(scale) }
            } finally {
                larger?.let(user::DestroyCursor)
            }
        }

        private fun Message.Cursor.Shape.copy(scale: Float) = Message.Cursor.Shape(width, height, hotX, hotY, scale.coerceIn(0.05f, 16f), rgba)

        private fun pixels(cursor: Pointer): Message.Cursor.Shape? {
            val info = Memory(32).apply { clear() }
            if (!user.GetIconInfo(cursor, info)) return null
            val mask = info.getPointer(16)
            val color = info.getPointer(24)
            val context = gdi.CreateCompatibleDC(null)
            try {
                val about = Memory(32).apply { clear() }
                gdi.GetObjectW(color ?: mask ?: return null, 32, about)
                val width = about.getInt(4)
                // Without colors the mask has a second half, with what to turn around.
                val height = about.getInt(8).let { if (color == null) it / 2 else it }
                if (width !in 1..MOST || height !in 1..MOST) return null
                val masked = mask?.let { read(context, it, width, if (color == null) height * 2 else height) }
                val rgba = if (color != null) colored(read(context, color, width, height), masked) else plain(masked!!, width, height)
                return Message.Cursor.Shape(width, height, info.getInt(4).coerceIn(0, width - 1), info.getInt(8).coerceIn(0, height - 1), 1f, rgba)
            } finally {
                gdi.DeleteDC(context)
                mask?.let(gdi::DeleteObject)
                color?.let(gdi::DeleteObject)
            }
        }

        private fun read(context: Pointer, bitmap: Pointer, width: Int, height: Int): IntArray {
            val header = Memory(40).apply { clear(); setInt(0, 40); setInt(4, width); setInt(8, -height); setShort(12, 1); setShort(14, 32) }
            val bits = Memory(width * height * 4L)
            if (gdi.GetDIBits(context, bitmap, 0, height, bits, header, 0) == 0) error("no pixels")
            return bits.getIntArray(0, width * height)
        }

        private fun bytes(pixels: IntArray) = ByteArray(pixels.size * 4).also {
            pixels.forEachIndexed { at, argb ->
                it[at * 4] = (argb shr 16).toByte()
                it[at * 4 + 1] = (argb shr 8).toByte()
                it[at * 4 + 2] = argb.toByte()
                it[at * 4 + 3] = (argb ushr 24).toByte()
            }
        }

        private fun colored(pixels: IntArray, mask: IntArray?): ByteArray {
            val hasAlpha = pixels.any { it ushr 24 != 0 }
            return bytes(if (hasAlpha) pixels else IntArray(pixels.size) { at -> if (mask == null || mask[at] and 0xFFFFFF == 0) pixels[at] or OPAQUE else 0 })
        }

        /** Black and white. What Windows would turn around, such as the line in a text, gets black with a white edge, to be seen on anything. */
        fun plain(mask: IntArray, width: Int, height: Int): ByteArray {
            fun isSet(x: Int, y: Int) = mask[y * width + x] and 0xFFFFFF != 0
            fun turns(x: Int, y: Int) = x in 0 until width && y in 0 until height && isSet(x, y) && isSet(x, y + height)
            return bytes(IntArray(width * height) { at ->
                val x = at % width
                val y = at / width
                when {
                    turns(x, y) -> OPAQUE
                    !isSet(x, y) -> if (isSet(x, y + height)) -1 else OPAQUE
                    (-1..1).any { dx -> (-1..1).any { dy -> turns(x + dx, y + dy) } } -> -1
                    else -> 0
                }
            })
        }

        private const val OPAQUE = 0xFF000000.toInt()
    }
}
