package app.ciderpane.desktop.ui

import androidx.compose.ui.input.pointer.PointerIcon
import app.ciderpane.core.RemotePointer
import dev.sebastiano.geppetto.ard.core.CursorImage
import dev.sebastiano.geppetto.ard.core.CursorState
import java.awt.Point
import java.awt.RenderingHints
import java.awt.Toolkit
import java.awt.image.BufferedImage

/**
 * Turns the Mac's cursor into Windows' own, so that it moves with the hand and not with the network.
 */
object MacCursor {
    private val blank by lazy { custom(BufferedImage(32, 32, BufferedImage.TYPE_INT_ARGB), 0, 0) }

    fun icon(cursor: CursorState, density: Float): PointerIcon {
        val image = cursor.image
        return when {
            !cursor.isVisible -> blank
            image == null -> PointerIcon.Default
            else -> runCatching { shape(image, density) }.getOrDefault(PointerIcon.Default)
        }
    }

    /** The pointer of another PC. [scale] is how many of this screen's pixels each of its picture's is. */
    fun icon(pointer: RemotePointer?, scale: Float): PointerIcon {
        val shape = pointer?.shape ?: return PointerIcon.Default
        if (!pointer.isVisible) return blank
        val pixels = IntArray(shape.width * shape.height) { at ->
            fun byte(offset: Int) = shape.rgba[at * 4 + offset].toInt() and 0xff
            byte(3) shl 24 or (byte(0) shl 16) or (byte(1) shl 8) or byte(2)
        }
        val image = BufferedImage(shape.width, shape.height, BufferedImage.TYPE_INT_ARGB)
        image.raster.setDataElements(0, 0, shape.width, shape.height, pixels)
        return runCatching { shape(image, shape.hotX.toDouble(), shape.hotY.toDouble(), (shape.scale * scale).toDouble()) }.getOrDefault(PointerIcon.Default)
    }

    private fun shape(image: CursorImage, density: Float): PointerIcon {
        val width = image.pixelSize.width
        val height = image.pixelSize.height
        val source = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB_PRE)
        val pixels = IntArray(width * height) { i ->
            fun byte(offset: Int) = image.bgraPixels[i * 4 + offset].toInt() and 0xff
            byte(3) shl 24 or (byte(2) shl 16) or (byte(1) shl 8) or byte(0)
        }
        source.raster.setDataElements(0, 0, width, height, pixels)
        return shape(source, image.hotspot.x.toDouble(), image.hotspot.y.toDouble(), density / image.scale.toDouble())
    }

    private fun shape(source: BufferedImage, hotX: Double, hotY: Double, wanted: Double): PointerIcon {
        val width = source.width
        val height = source.height
        // Windows gives a cursor a fixed square. A larger one, such as a shaken pointer, is made to fit.
        val room = Toolkit.getDefaultToolkit().getBestCursorSize(width, height)
        val scale = minOf(wanted, room.width.toDouble() / width, room.height.toDouble() / height)
        val target = BufferedImage(room.width, room.height, BufferedImage.TYPE_INT_ARGB)
        target.createGraphics().apply {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
            drawImage(source, 0, 0, (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), null)
            dispose()
        }
        return custom(target, (hotX * scale).toInt().coerceIn(0, room.width - 1), (hotY * scale).toInt().coerceIn(0, room.height - 1))
    }

    private fun custom(image: BufferedImage, x: Int, y: Int) = PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(image, Point(x, y), "mac"))
}
