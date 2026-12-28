package app.ciderpane.android.share

import io.github.jaredmdobson.concentus.OpusDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class OpusSoundTest {
    @Test
    fun `each ear hears its own tone, at its time`() {
        val tones = listOf(440.0, 1000.0)
        val seconds = 2
        val pcm = ByteArray(OpusSound.RATE * seconds * 4)
        for (at in 0 until OpusSound.RATE * seconds) for ((ear, tone) in tones.withIndex()) {
            val value = (12000 * sin(2 * PI * tone * at / OpusSound.RATE)).toInt()
            pcm[4 * at + 2 * ear] = value.toByte()
            pcm[4 * at + 2 * ear + 1] = (value shr 8).toByte()
        }
        val packets = ArrayList<Pair<Long, ByteArray>>()
        val sound = OpusSound { micros, data -> packets += micros to data }
        // It comes in parts that aren't a whole frame.
        val part = 4 * 1024
        for (from in pcm.indices step part) sound.take(5_000_000 + from / 4 * 1_000_000L / OpusSound.RATE, pcm.copyOfRange(from, minOf(from + part, pcm.size)))
        assertEquals(seconds * 50, packets.size)
        packets.forEachIndexed { at, (micros, _) -> assertTrue("$at: $micros", micros - (5_000_000 + at * 20_000L) in -30L..30L) }
        assertTrue(packets.sumOf { it.second.size } * 8 / seconds in 40_000..160_000)

        val decoder = OpusDecoder(OpusSound.RATE, 2)
        val heard = ShortArray(OpusSound.RATE * seconds * 2)
        packets.forEachIndexed { at, (_, data) -> assertEquals(OpusSound.FRAME, decoder.decode(data, 0, data.size, heard, at * OpusSound.FRAME * 2, OpusSound.FRAME, false)) }
        /** How loud [tone] is in one ear, in the second half. */
        fun loudness(ear: Int, tone: Double): Double {
            var a = 0.0
            var b = 0.0
            val times = OpusSound.RATE until OpusSound.RATE * 2
            for (at in times) {
                val value = heard[2 * at + ear]
                a += value * sin(2 * PI * tone * at / OpusSound.RATE)
                b += value * sin(2 * PI * tone * at / OpusSound.RATE + PI / 2)
            }
            return 2 * sqrt(a * a + b * b) / times.count()
        }
        for (ear in 0..1) {
            assertEquals(12000.0, loudness(ear, tones[ear]), 1200.0)
            assertTrue(loudness(ear, tones[1 - ear]) < 600)
        }
    }
}
