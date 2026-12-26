package app.ciderpane.desktop.media

import com.sun.management.OperatingSystemMXBean
import java.lang.management.ManagementFactory
import org.bytedeco.javacpp.BytePointer
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureMemoryTest {
    /** Native memory, which Java's own garbage collector neither counts nor hurries to free. */
    private fun megabytes() = (ManagementFactory.getOperatingSystemMXBean() as OperatingSystemMXBean).committedVirtualMemorySize / 1_000_000

    @Test
    fun `pictures that were drawn don't stay in memory`() {
        val width = 3840
        val height = 2160
        VideoSurface {}.use { surface ->
            BytePointer(width * height * 3L / 2).use { pixels ->
                Surface.makeRasterN32Premul(320, 180).use { screen ->
                    fun show() {
                        val luma = pixels.address()
                        surface.publish(width, height, false, Plane(luma, width), listOf(Plane(luma + width * height, width)))
                        assertTrue(surface.draw(screen.canvas, Rect.makeWH(320f, 180f)))
                    }
                    repeat(5) { show() }
                    val before = megabytes()
                    // A few seconds of the largest Mac screen: 1.9 GB if nothing is freed.
                    repeat(150) { show() }
                    val grown = megabytes() - before
                    println("grew by $grown MB over 150 pictures of 12 MB")
                    assertTrue("grew by $grown MB", grown < 150)
                }
            }
        }
    }
}
