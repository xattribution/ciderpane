package app.ciderpane.desktop.media

import app.ciderpane.core.DecoderEvents
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface

class HevcDecoderTest {
    private val colors = listOf(0xE02020, 0x20C040, 0x2050E0, 0xF0F0F0, 0x101010, 0x808080)

    private fun checkColors(useGraphicsCard: Boolean, width: Int = 1280, height: Int = 720, pictures: Int = 3) {
        val done = LinkedBlockingQueue<Any>()
        val events = object : DecoderEvents {
            override fun decoded(rtpTimestamp: Long) { done += rtpTimestamp }
            override fun failed(error: Throwable) { done += error }
        }
        VideoSurface {}.use { surface ->
            HevcDecoder(events, surface, useGraphicsCard).use { decoder ->
                TestVideo(width, height).use { video ->
                    val band = width / colors.size + 1
                    repeat(pictures) { index ->
                        val unit = video.encode { x, _ -> colors[x / band] }
                        assertTrue(decoder.decode(unit.bytes, 1000L + index, unit.isKeyframe, width, height))
                        assertEquals<Any?>(1000L + index, done.poll(5, TimeUnit.SECONDS))
                    }
                    println("graphics card: ${decoder.isHardware}")
                    val target = Surface.makeRasterN32Premul(width / 2, height / 2)
                    assertTrue(surface.draw(target.canvas, Rect.makeWH(width / 2f, height / 2f)))
                    val bitmap = Bitmap.makeFromImage(target.makeImageSnapshot())
                    colors.forEachIndexed { index, expected ->
                        val seen = bitmap.getColor((index * band + band / 2) / 2, height / 4)
                        for (shift in listOf(16, 8, 0)) {
                            val off = abs((seen shr shift and 255) - (expected shr shift and 255))
                            assertTrue(off <= 4, "band $index: expected ${expected.toString(16)}, saw ${seen.toUInt().toString(16)}")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `colors are right from the graphics card`() = checkColors(true)

    /** What is written behind the end of a picture's memory brings the whole app down, but only sooner or later. */
    @Test
    fun `also when the rows don't end where memory likes them to`() {
        for ((width, height) in listOf(1000 to 700, 1206 to 542, 642 to 358, 1920 to 1082)) checkColors(true, width, height, 60)
    }

    @Test
    fun `colors are right from the processor`() = checkColors(false)

    @Test
    fun `it waits for a keyframe, and again after a restart`() {
        val done = LinkedBlockingQueue<Any>()
        val events = object : DecoderEvents {
            override fun decoded(rtpTimestamp: Long) { done += rtpTimestamp }
            override fun failed(error: Throwable) { done += error }
        }
        VideoSurface {}.use { surface ->
            HevcDecoder(events, surface).use { decoder ->
                TestVideo(640, 480).use { video ->
                    val key = video.encode { _, _ -> 0x336699 }
                    val next = video.encode { _, _ -> 0x996633 }
                    assertFalse(decoder.decode(next.bytes, 1, next.isKeyframe, 640, 480))
                    assertTrue(decoder.decode(key.bytes, 2, key.isKeyframe, 640, 480))
                    assertNotNull(done.poll(5, TimeUnit.SECONDS))
                    decoder.restart()
                    assertFalse(decoder.decode(next.bytes, 3, next.isKeyframe, 640, 480))
                    val again = video.encode(keyframe = true) { _, _ -> 0x336699 }
                    assertTrue(again.isKeyframe)
                    assertTrue(decoder.decode(again.bytes, 4, true, 640, 480))
                    assertEquals<Any?>(4L, done.poll(5, TimeUnit.SECONDS))
                }
            }
        }
    }

    @Test
    fun `the largest Mac display keeps up with 60 pictures a second`() {
        val done = LinkedBlockingQueue<Any>()
        val events = object : DecoderEvents {
            override fun decoded(rtpTimestamp: Long) { done += rtpTimestamp }
            override fun failed(error: Throwable) { done += error }
        }
        VideoSurface {}.use { surface ->
            HevcDecoder(events, surface).use { decoder ->
                TestVideo(3840, 2160).use { video ->
                    val units = List(12) { index -> video.encode { x, y -> if ((x / 40 + y / 40 + index) % 2 == 0) 0xF5F5F5 else 0x223344 } }
                    val times = (0 until 8).flatMap { round ->
                        units.mapIndexed { index, unit ->
                            val start = System.nanoTime()
                            assertTrue(decoder.decode(unit.bytes, round * 100L + index, unit.isKeyframe, 3840, 2160))
                            assertEquals<Any?>(round * 100L + index, done.poll(5, TimeUnit.SECONDS))
                            (System.nanoTime() - start) / 1e6
                        }
                    }.drop(12).sorted()
                    println("4K picture: median ${"%.1f".format(times[times.size / 2])} ms, slowest ${"%.1f".format(times.last())} ms, graphics card: ${decoder.isHardware}")
                    assertTrue(times[times.size / 2] < 16)
                }
            }
        }
    }
}
