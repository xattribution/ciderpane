package app.ciderpane.desktop.share

import app.ciderpane.core.DecoderEvents
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.VideoSurface
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

/** This PC's own screen, captured, encoded and decoded again. Nothing of it is kept. */
class CaptureTest {
    private fun through(kind: EncoderKind, size: Int, fullColor: Boolean = false, isFast: Boolean = false) {
        val display = PcDisplay.all().first()
        assumeTrue(kind != EncoderKind.Nvidia || display.isNvidia)
        val decoded = AtomicInteger()
        val failures = ArrayList<Throwable>()
        val surface = VideoSurface { }
        val events = object : DecoderEvents {
            override fun decoded(rtpTimestamp: Long) { decoded.incrementAndGet() }
            override fun failed(error: Throwable) { synchronized(failures) { failures += error } }
        }
        awake {
            ScreenCapture(display, 60, size, kind.takesNv12).use { capture ->
                assertEquals(ScreenCapture.scaled(display.area.width, display.area.height, size), capture.width to capture.height)
                HevcDecoder(events, surface).use { decoder ->
                    ScreenEncoder.open(kind, capture.frame, 60, 20, fullColor, isFast).use { encoder ->
                        var worst = 0L
                        var bytes = 0
                        for (turn in 0 until 40) {
                            val start = System.nanoTime()
                            encoder.encode(capture.frame, turn * 16_667L, turn == 0 || turn == 20) { data, isKeyframe ->
                                if (turn != 26) assertEquals(turn == 0 || turn == 20, isKeyframe, "picture $turn")
                                bytes += data.size
                                if (!fullColor) decoder.decode(data, turn.toLong(), isKeyframe, capture.width, capture.height)
                            }
                            if (turn > 2) worst = maxOf(worst, System.nanoTime() - start)
                            if (turn == 25) assertTrue(encoder.limit(5) || kind != EncoderKind.Nvidia)
                            capture.next(17)
                        }
                        println("$kind at ${capture.width}x${capture.height}: worst ${worst / 1_000_000} ms, ${bytes / 1024} KB")
                    }
                    val end = System.nanoTime() + 3_000_000_000
                    while (!fullColor && decoded.get() < 40 && System.nanoTime() < end) Thread.sleep(10)
                }
            }
        }
        assertEquals(emptyList(), failures)
        if (!fullColor) assertEquals(40, decoded.get())
    }

    @Test fun `NVIDIA's encoder gives pictures that decode`() = through(EncoderKind.Nvidia, 0)
    @Test fun `also smaller ones`() = through(EncoderKind.Nvidia, 1920)
    @Test fun `also the faster way`() = through(EncoderKind.Nvidia, 0, isFast = true)
    @Test fun `also in full color`() = through(EncoderKind.Nvidia, 1920, fullColor = true)
    @Test fun `Windows' encoder gives pictures that decode`() = through(EncoderKind.Windows, 1920)
    @Test fun `also through memory`() = through(EncoderKind.WindowsByMemory, 1280)

    @Test
    fun `a screen keeps its shape when it is made smaller`() {
        assertEquals(1920 to 810, ScreenCapture.scaled(5120, 2160, 1920))
        assertEquals(1080 to 1920, ScreenCapture.scaled(1440, 2560, 1920))
        assertEquals(1366 to 768, ScreenCapture.scaled(1366, 768, 1920))
        assertEquals(1366 to 768, ScreenCapture.scaled(1367, 769, 0))
    }

    @Test
    fun `the screens are known with their places`() {
        val all = PcDisplay.all()
        assertTrue(all.first().isMain)
        assertEquals(all.size, all.map { it.id }.distinct().size)
        assertTrue(all.all { it.area.width > 0 && it.dotsPerInch >= 96 })
        assertEquals(false, isSecureDesktop() && !isLocked())
    }
}
