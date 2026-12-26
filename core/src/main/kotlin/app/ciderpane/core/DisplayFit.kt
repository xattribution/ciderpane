package app.ciderpane.core

/** A virtual display to ask the Mac for: its size in points, and 2 for Retina. */
data class DisplayRequest(val widthPoints: Int, val heightPoints: Int, val scale: Int)

/** The largest picture a Mac makes for one virtual display, long side by short side. */
private const val MAX_LONG = 3840.0
private const val MAX_SHORT = 2160.0

/**
 * The display that fills a window of [widthPx] by [heightPx] pixels exactly, at the window's own
 * [density] (1.5 on a monitor set to 150%).
 *
 * It is Retina when the Mac can make one that large, because the extra pixels keep small text sharp.
 * [smallestLong] and [smallestShort] keep macOS usable in a small window: the display is then larger
 * than the window, in the same shape.
 */
fun fitDisplay(
    widthPx: Int,
    heightPx: Int,
    density: Double,
    smallestLong: Int = 800,
    smallestShort: Int = 600,
): DisplayRequest {
    var long = maxOf(widthPx, heightPx, 1) / density
    var short = maxOf(minOf(widthPx, heightPx), 1) / density
    val grow = maxOf(1.0, smallestLong / long, smallestShort / short)
    val shrink = minOf(1.0, MAX_LONG / (long * grow), MAX_SHORT / (short * grow))
    long *= grow * shrink
    short *= grow * shrink
    val scale = if (long * 2 <= MAX_LONG && short * 2 <= MAX_SHORT) 2 else 1
    return if (widthPx >= heightPx) DisplayRequest(even(long), even(short), scale) else DisplayRequest(even(short), even(long), scale)
}

/** The Mac's encoder wants even sides. The small addition undoes rounding errors such as 1619.9999. */
private fun even(value: Double): Int = maxOf((value + 1e-6).toInt() and 1.inv(), 2)
