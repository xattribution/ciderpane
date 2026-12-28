package app.ciderpane.desktop.media

import org.bytedeco.javacpp.Pointer
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorInfo
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import org.jetbrains.skiko.Library

/** What is at this address in native memory. */
internal fun at(address: Long): Pointer = object : Pointer() {
    init {
        this.address = address
    }
}

/** One plane of a decoded picture in native memory. */
class Plane(val address: Long, val stride: Int)

/** How a video's U and V make up red, green and blue. */
enum class VideoColors(val redV: Float, val greenU: Float, val greenV: Float, val blueU: Float) {
    /** What a Mac sends, and a phone at most sizes. */
    Bt709(1.5748f, 0.187324f, 0.468124f, 1.8556f),

    /** What Android may pick for small pictures. */
    Bt601(1.402f, 0.344136f, 0.714136f, 1.772f),
}

/**
 * Holds the newest picture and draws it. The graphics card turns the video's colors into RGB, so a
 * picture is copied only once on its way from the decoder.
 */
class VideoSurface(private val onNewPicture: () -> Unit) : AutoCloseable {
    private class Picture(val width: Int, val height: Int, val isFullRange: Boolean, val colors: VideoColors, val planes: List<Image>) {
        fun close() = planes.forEach(Image::close)
    }

    private val lock = Any()
    private var picture: Picture? = null
    private var isClosed = false

    init {
        // Pixmap, unlike the rest of Skia's classes, doesn't load the native library itself.
        Library.load()
    }

    val size: Pair<Int, Int>? get() = synchronized(lock) { picture?.let { it.width to it.height } }

    /**
     * Memory for one 4:2:0 picture, with U and V side by side, that is drawn from right where it was written. The last row of
     * each plane ends after its [lumaBytes] or [chromaBytes], and not after a whole [stride].
     */
    inner class Room(val width: Int, val height: Int) : AutoCloseable {
        val chromaHeight = (height + 1) / 2
        private val chromaWidth = ((width + 1) / 2 + 1) / 2

        val lumaBytes = width
        val chromaBytes = chromaWidth * 4

        /** Of both planes. */
        val stride = (maxOf(width, chromaWidth * 4) + 63) / 64 * 64
        private val luma = room(ImageInfo(GRAY, width, height), stride)
        private val chroma = room(ImageInfo(PAIRS, chromaWidth, chromaHeight), stride)
        val lumaAddress = checkNotNull(luma.peekPixels()) { "the bitmap has no pixels" }.addr
        val chromaAddress = checkNotNull(chroma.peekPixels()) { "the bitmap has no pixels" }.addr

        /** Makes what was written the picture on screen. Nothing may be written after that. */
        fun publish(isFullRange: Boolean, colors: VideoColors) = show(Picture(width, height, isFullRange, colors, listOf(luma, chroma).map { it.setImmutable(); Image.makeFromBitmap(it) }))

        override fun close() {
            luma.close()
            chroma.close()
        }
    }

    /**
     * Copies a 4:2:0 picture and makes it the one on screen. [chroma] is one plane of U and V side by
     * side, or one plane of each.
     */
    fun publish(width: Int, height: Int, isFullRange: Boolean, luma: Plane, chroma: List<Plane>, colors: VideoColors = VideoColors.Bt709) {
        val chromaWidth = (width + 1) / 2
        val chromaHeight = (height + 1) / 2
        val next = Picture(
            width, height, isFullRange, colors,
            listOf(copy(luma, width, height, GRAY)) +
                if (chroma.size == 1) listOf(copy(chroma[0], (chromaWidth + 1) / 2, chromaHeight, PAIRS)) else chroma.map { copy(it, chromaWidth, chromaHeight, GRAY) },
        )
        show(next)
    }

    private fun show(next: Picture) {
        synchronized(lock) {
            if (isClosed) return next.close()
            // What was already recorded for drawing keeps its own reference to the old picture.
            picture?.close()
            picture = next
        }
        onNewPicture()
    }

    /** Draws the picture into [target]. Returns false while there is none. */
    fun draw(canvas: Canvas, target: Rect): Boolean = synchronized(lock) {
        val picture = picture ?: return false
        val scale = target.width / picture.width
        // Enlarging needs the sharper filter. At half size the plain one averages exactly four pixels.
        val sampling: SamplingMode = if (scale > 1.001f) SamplingMode.CATMULL_ROM else FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
        val builder = RuntimeShaderBuilder(if (picture.planes.size == 2) twoPlanes else threePlanes)
        // Each of these keeps its whole picture in memory until it is closed.
        val planes = listOf("luma", "chroma", "chroma2").zip(picture.planes).map { (name, plane) ->
            plane.makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, if (name == "luma") sampling else if (picture.planes.size == 2) NEAREST else LINEAR, null)
                .also { builder.child(name, it) }
        }
        if (picture.planes.size == 2) builder.uniform("last", (picture.width + 1) / 2 - 1f, (picture.height + 1) / 2 - 1f)
        val (offset, lumaGain, chromaGain) = if (picture.isFullRange) Triple(0f, 1f, 1f) else Triple(16f / 255, 255f / 219, 255f / 224)
        builder.uniform("range", offset, lumaGain, chromaGain)
        with(picture.colors) { builder.uniform("colors", redV, greenU, greenV, blueU) }
        val shader = builder.makeShader()
        canvas.save()
        canvas.translate(target.left, target.top)
        canvas.scale(scale, target.height / picture.height)
        Paint().use { paint ->
            paint.shader = shader
            canvas.drawRect(Rect.makeWH(picture.width.toFloat(), picture.height.toFloat()), paint)
        }
        canvas.restore()
        shader.close()
        builder.close()
        planes.forEach { it.close() }
        true
    }

    override fun close() = synchronized(lock) {
        isClosed = true
        picture?.close()
        picture = null
    }

    private fun copy(plane: Plane, width: Int, height: Int, color: ColorInfo): Image {
        val info = ImageInfo(color, width, height)
        return room(info, plane.stride).use { bitmap ->
            val target = checkNotNull(bitmap.peekPixels()) { "the bitmap has no pixels" }
            // The last row may end right after its pixels.
            val bytes = plane.stride.toLong() * (height - 1) + info.minRowBytes
            Pointer.memcpy(at(target.addr), at(plane.address), bytes)
            bitmap.setImmutable()
            Image.makeFromBitmap(bitmap)
        }
    }

    private fun room(info: ImageInfo, stride: Int) = Bitmap().also { check(it.allocPixels(info, stride)) { "no memory for a ${info.width} x ${info.height} picture" } }

    private companion object {
        val LINEAR = FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE)
        val NEAREST = FilterMipmap(FilterMode.NEAREST, MipmapMode.NONE)
        val GRAY = ColorInfo(ColorType.GRAY_8, ColorAlphaType.OPAQUE, null)

        /**
         * Two U and V pairs in one pixel. Skiko 0.156 numbers its two-channel type wrongly, so the
         * pairs travel as RGBA. "Premultiplied" makes Skia hand over the four bytes as they are.
         */
        val PAIRS = ColorInfo(ColorType.RGBA_8888, ColorAlphaType.PREMUL, null)

        /** The color samples sit on the left pixel of each pair, hence the quarter. */
        fun effect(children: String, read: String) = RuntimeEffect.makeForShader(
            """
            uniform shader luma;
            $children
            uniform float3 range;
            uniform float4 colors;
            half4 main(float2 p) {
                float y = (luma.eval(p).r - range.x) * range.y;
                float2 at = float2(p.x * 0.5 + 0.25, p.y * 0.5);
                float2 c = ($read - 128.0 / 255.0) * range.z;
                return half4(saturate(float3(y + colors.x * c.y, y - colors.y * c.x - colors.z * c.y, y + colors.w * c.x)), 1);
            }
            """.trimIndent(),
        )

        val twoPlanes by lazy { effect(PAIR_READER, "smoothPair(at)") }
        /** Smooths between the four nearest pairs, as the graphics card would if it knew the layout. */
        const val PAIR_READER = """
            uniform shader chroma;
            uniform float2 last;
            float2 pair(float2 i) {
                i = clamp(i, float2(0), last);
                float4 two = chroma.eval(float2(floor(i.x * 0.5) + 0.5, i.y + 0.5));
                return mod(i.x, 2.0) < 0.5 ? two.rg : two.ba;
            }
            float2 smoothPair(float2 p) {
                float2 i = floor(p - 0.5);
                float2 f = p - 0.5 - i;
                return mix(mix(pair(i), pair(i + float2(1, 0)), f.x), mix(pair(i + float2(0, 1)), pair(i + float2(1, 1)), f.x), f.y);
            }
        """
        val threePlanes by lazy { effect("uniform shader chroma; uniform shader chroma2;", "float2(chroma.eval(at).r, chroma2.eval(at).r)") }
    }
}
