package app.ciderpane.desktop.media

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `mac-sound.eld` was encoded on a Mac: 440 Hz on the left and 880 Hz on the right. */
class SoundDecoderTest {
    @Test
    fun `sound encoded on a Mac plays at its own pitch in each ear`() {
        val pcm = ByteArrayOutputStream()
        SoundDecoder().use { decoder -> macSoundPackets().forEach { packet -> decoder.decode(packet)?.let(pcm::writeBytes) } }
        val samples = ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        val frames = samples.remaining() / 2
        assertEquals(44 * 480, frames)
        // The first packets fade in.
        val from = 2400
        fun rises(channel: Int) = (from + 1 until frames).count { samples[(it - 1) * 2 + channel] < 0 && samples[it * 2 + channel] >= 0 }
        val seconds = (frames - from) / 48000.0
        assertTrue(abs(rises(0) / seconds - 440) < 5, "left: ${rises(0) / seconds} Hz")
        assertTrue(abs(rises(1) / seconds - 880) < 5, "right: ${rises(1) / seconds} Hz")
        val loudest = (from * 2 until frames * 2).maxOf { abs(samples[it].toInt()) }
        assertTrue(loudest in 11_000..13_000, "loudest: $loudest")
    }
}

/** Each packet is behind its length in two bytes. */
fun macSoundPackets(): List<ByteArray> {
    val data = ByteBuffer.wrap(SoundDecoderTest::class.java.getResourceAsStream("/mac-sound.eld")!!.readBytes())
    return buildList { while (data.hasRemaining()) add(ByteArray(data.short.toInt()).also { data.get(it) }) }
}
