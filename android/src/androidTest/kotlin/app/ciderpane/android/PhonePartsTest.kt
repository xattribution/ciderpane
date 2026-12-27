package app.ciderpane.android

import android.media.MediaCodec
import android.media.MediaFormat
import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.ciderpane.android.media.SoundFormat
import app.ciderpane.android.media.SoundPlayer
import app.ciderpane.android.ui.KeyCatcher
import app.ciderpane.android.ui.MacKeys
import app.ciderpane.android.ui.Typist
import app.ciderpane.android.ui.UsbKeys
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePartsTest {
    @Test
    fun aPasswordComesBackAndIsNotReadable() {
        val secret = "correct horse".toByteArray()
        val sealed = KeystoreSecrets.seal(secret)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("horse"))
        assertArrayEquals(secret, KeystoreSecrets.open(sealed))
        sealed[sealed.size - 1] = (sealed.last() + 1).toByte()
        assertTrue(runCatching { KeystoreSecrets.open(sealed) }.isFailure)
    }

    /** `mac-sound.eld` was encoded on a Mac: 440 Hz on the left and 880 Hz on the right. */
    @Test
    fun soundFromAMacPlays() {
        val pcm = ByteArrayOutputStream()
        var failure: Exception? = null
        val player = SoundPlayer(onFailure = { error, _ -> failure = error }) { buffer -> synchronized(pcm) { pcm.write(ByteArray(buffer.remaining()).also { buffer.get(it) }) } }
        val data = ByteBuffer.wrap(javaClass.getResourceAsStream("/mac-sound.eld")!!.readBytes())
        var timestamp = 0u
        while (data.hasRemaining()) {
            player.play(ByteArray(data.short.toInt()).also { data.get(it) }, timestamp)
            timestamp += 480u
            Thread.sleep(10)
        }
        Thread.sleep(500)
        player.close()
        assertNull(failure)
        val samples = synchronized(pcm) { ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer() }
        val frames = samples.remaining() / 2
        assertTrue("$frames frames", frames > 40 * 480)
        fun hertz(channel: Int) = (2401 until frames).count { samples[(it - 1) * 2 + channel] < 0 && samples[it * 2 + channel] >= 0 } * 48000.0 / (frames - 2400)
        assertTrue("left ${hertz(0)}", abs(hertz(0) - 440) < 8)
        assertTrue("right ${hertz(1)}", abs(hertz(1) - 880) < 8)
    }

    /** Keyboards rewrite words as they are typed. The Mac must end up with the same text. */
    @Test
    fun whatAKeyboardTypesArrives() = InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val mac = StringBuilder()
        val catcher = KeyCatcher(InstrumentationRegistry.getInstrumentation().targetContext)
        catcher.typist = Typist(MacKeys, { key, isDown ->
            if (isDown) when {
                key == MacKeys.backspace -> mac.setLength(maxOf(0, mac.offsetByCodePoints(mac.length, if (mac.isEmpty()) 0 else -1)))
                key == MacKeys.enter -> mac.append('\n')
                key and 0x0100_0000 != 0 -> mac.appendCodePoint(key and 0xffffff)
                else -> mac.append(key.toChar())
            }
        })
        val keyboard = catcher.onCreateInputConnection(EditorInfo())
        keyboard.commitText("Hi ", 1)
        keyboard.setComposingText("teh", 1)
        keyboard.commitText("the ", 1)
        assertEquals("Hi the ", mac.toString())
        keyboard.deleteSurroundingText(4, 0)
        assertEquals("Hi ", mac.toString())
        keyboard.commitText("é 😀!", 1)
        assertEquals("Hi é 😀!", mac.toString())
        keyboard.deleteSurroundingText(1, 0)
        keyboard.commitText("\n", 1)
        assertEquals("Hi é 😀\n", mac.toString())
    }

    @Test
    fun aModifierHoldsForOneKey() {
        val sent = mutableListOf<Pair<Int, Boolean>>()
        val typist = Typist(MacKeys, { key, isDown -> sent += key to isDown })
        typist.toggle(MacKeys.COMMAND)
        typist.type("cv")
        assertEquals(listOf(MacKeys.COMMAND to true, 99 to true, 99 to false, MacKeys.COMMAND to false, 118 to true, 118 to false), sent)
    }

    /** Letters go as they are, and shortcuts as keys. */
    @Test
    fun aLinkedDeviceGetsLettersAsTextAndShortcutsAsKeys() {
        val sent = mutableListOf<Any>()
        val typist = Typist(UsbKeys.Pc, { key, isDown -> if (isDown) sent += key }, { sent += it; true })
        typist.type("Hé 😀\nok")
        typist.toggle(0xE0)
        typist.type("c")
        assertEquals(listOf<Any>("Hé 😀", 0x28, "ok", 0xE0, 0x06), sent)
    }

    /** What phones, PCs and TVs send. */
    @Test
    fun opusPlays() {
        val packets = opus()
        val pcm = ByteArrayOutputStream()
        var failure: Exception? = null
        val player = SoundPlayer(SoundFormat.Opus, onFailure = { error, _ -> failure = error }) { buffer -> synchronized(pcm) { pcm.write(ByteArray(buffer.remaining()).also { buffer.get(it) }) } }
        packets.forEachIndexed { index, packet ->
            player.play(packet, (index * 960).toUInt())
            Thread.sleep(20)
        }
        Thread.sleep(500)
        player.close()
        assertNull(failure)
        val samples = synchronized(pcm) { ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer() }
        val frames = samples.remaining() / 2
        assertTrue("$frames frames of ${packets.size} packets", frames > packets.size * 960 * 8 / 10)
        val hertz = (4801 until frames - 4800).count { samples[(it - 1) * 2] < 0 && samples[it * 2] >= 0 } * 48000.0 / (frames - 9600)
        assertTrue("$hertz Hz", abs(hertz - 440) < 8)
    }

    /** A second of 440 Hz. */
    private fun opus(): List<ByteArray> {
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
        encoder.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, 48000, 2).apply { setInteger(MediaFormat.KEY_BIT_RATE, 128_000) }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        encoder.start()
        val packets = ArrayList<ByteArray>()
        val info = MediaCodec.BufferInfo()
        var frame = 0
        var isOver = false
        while (!isOver) {
            val input = encoder.dequeueInputBuffer(if (frame <= 50) 10_000 else 0)
            if (input >= 0) {
                val buffer = encoder.getInputBuffer(input)!!.order(ByteOrder.LITTLE_ENDIAN)
                if (frame < 50) for (at in 0 until 960) {
                    val value = (kotlin.math.sin(2 * Math.PI * 440 * (frame * 960 + at) / 48000) * 12000).toInt().toShort()
                    buffer.putShort(value).putShort(value)
                }
                encoder.queueInputBuffer(input, 0, buffer.position(), frame * 20_000L, if (frame == 50) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                frame++
            }
            val output = encoder.dequeueOutputBuffer(info, 10_000)
            if (output >= 0) {
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) packets += ByteArray(info.size).also { encoder.getOutputBuffer(output)!!.get(it) }
                isOver = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                encoder.releaseOutputBuffer(output, false)
            }
        }
        encoder.release()
        return packets
    }
}
