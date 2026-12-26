package app.ciderpane.android

import android.view.inputmethod.EditorInfo
import androidx.test.platform.app.InstrumentationRegistry
import app.ciderpane.android.media.SoundPlayer
import app.ciderpane.android.ui.KeyCatcher
import app.ciderpane.android.ui.Keys
import app.ciderpane.android.ui.Typist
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
        val player = SoundPlayer({ error, _ -> failure = error }) { buffer -> synchronized(pcm) { pcm.write(ByteArray(buffer.remaining()).also { buffer.get(it) }) } }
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
        catcher.typist = Typist { key, isDown ->
            if (isDown) when {
                key == Keys.BACKSPACE -> mac.setLength(maxOf(0, mac.offsetByCodePoints(mac.length, if (mac.isEmpty()) 0 else -1)))
                key == Keys.RETURN -> mac.append('\n')
                key and 0x0100_0000 != 0 -> mac.appendCodePoint(key and 0xffffff)
                else -> mac.append(key.toChar())
            }
        }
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
        val typist = Typist { key, isDown -> sent += key to isDown }
        typist.toggle(Keys.COMMAND)
        typist.type("cv")
        assertEquals(listOf(Keys.COMMAND to true, 99 to true, 99 to false, Keys.COMMAND to false, 118 to true, 118 to false), sent)
    }
}
