package app.ciderpane.core

/**
 * Where the Mac's picture is on a small screen, and how to move around in it.
 *
 * All sizes are pixels. The picture is fitted to [areaWidth] by [areaHeight]. [visibleHeight] is what
 * the on-screen keyboard leaves of that. The keyboard hides part of the picture and never shrinks it.
 */
data class Viewport(
    val areaWidth: Float,
    val areaHeight: Float,
    val visibleHeight: Float,
    val pictureWidth: Float,
    val pictureHeight: Float,
    val zoom: Float = 1f,
    private val x: Float = 0f,
    private val y: Float = 0f,
) {
    /** Screen pixels for each picture pixel. */
    val scale: Float = minOf(areaWidth / pictureWidth, areaHeight / pictureHeight) * zoom
    val width = pictureWidth * scale
    val height = pictureHeight * scale
    val left = place(x, width, areaWidth)
    val top = place(y, height, visibleHeight)

    /** In the middle when all of it fits, else without a gap at either side. */
    private fun place(wanted: Float, size: Float, room: Float) = if (size <= room + 0.5f) (room - size) / 2 else wanted.coerceIn(room - size, 0f)

    fun toPictureX(screenX: Float) = ((screenX - left) / scale).coerceIn(0f, pictureWidth - 1)

    fun toPictureY(screenY: Float) = ((screenY - top) / scale).coerceIn(0f, pictureHeight - 1)

    fun toScreenX(pictureX: Float) = left + pictureX * scale

    fun toScreenY(pictureY: Float) = top + pictureY * scale

    /** Zooms by [factor], and keeps what is under the fingers under the fingers. */
    fun zoomedBy(factor: Float, focusX: Float, focusY: Float): Viewport {
        val next = (zoom * factor).coerceIn(1f, MAX_ZOOM)
        val change = next / zoom
        return copy(zoom = next, x = focusX - (focusX - left) * change, y = focusY - (focusY - top) * change)
    }

    fun movedBy(dx: Float, dy: Float) = copy(x = left + dx, y = top + dy)

    /** Moves just enough to show the point of the picture, at least [margin] from the edge. */
    fun revealing(pictureX: Float, pictureY: Float, margin: Float): Viewport {
        fun shift(at: Float, room: Float): Float {
            val edge = minOf(margin, room / 2)
            return if (at < edge) edge - at else if (at > room - edge) room - edge - at else 0f
        }
        return movedBy(shift(toScreenX(pictureX), areaWidth), shift(toScreenY(pictureY), visibleHeight))
    }

    private companion object {
        const val MAX_ZOOM = 8f
    }
}
