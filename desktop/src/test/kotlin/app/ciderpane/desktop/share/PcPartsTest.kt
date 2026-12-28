package app.ciderpane.desktop.share

import app.ciderpane.desktop.media.SoundDecoder
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.windows.PhoneKeys
import app.ciderpane.link.Message
import com.sun.jna.Memory
import java.awt.Rectangle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What would be typed and clicked is only looked at: nothing here touches the PC it runs on. */
class PcPartsTest {
    private val got = ArrayList<Memory>()
    private val input = PcInput({ Rectangle(0, 0, 2000, 1000) }, { 2f }) { got += it }

    private fun mice() = got.filter { it.getInt(0) == 0 }.map { it.getInt(20) }.also { got.clear() }

    /** Scan codes, below zero when let go. */
    private fun keys() = got.filter { it.getInt(0) == 1 }.map { (it.getShort(10).toInt() and 0xFFFF) * if (it.getInt(12) and PcInput.KEY_UP != 0) -1 else 1 }.also { got.clear() }

    private val move = PcInput.MOVE or PcInput.ABSOLUTE or PcInput.ALL_SCREENS

    @Test
    fun `buttons go down and up once, however often they are told`() {
        fun held(buttons: Int) = input.pointer(Message.Pointer(1, false, buttons, 0.5f, 0.5f))
        held(0)
        assertEquals(listOf(move), mice())
        held(Message.Pointer.LEFT)
        held(Message.Pointer.LEFT)
        assertEquals(listOf(move, 2, move), mice())
        held(Message.Pointer.RIGHT)
        assertEquals(listOf(move, 4, 8), mice())
        assertEquals(1000 to 500, input.lastPlace)
        input.close()
        assertEquals(listOf(0x10), mice())
    }

    @Test
    fun `small moves of a game's mouse add up`() {
        repeat(4) { input.pointer(Message.Pointer(1, true, 0, 0.2f, -0.2f)) }
        assertEquals(listOf(1 to -1), got.map { it.getInt(8) to it.getInt(12) })
        assertNull(input.lastPlace)
    }

    @Test
    fun `the wheel turns the way the other device's does`() {
        input.scroll(Message.Scroll(1, 0f, 0f, 0.5f, 1f), moves = false)
        assertEquals(listOf(PcInput.WHEEL to 120, PcInput.SIDE_WHEEL to -60), got.map { it.getInt(20) to it.getInt(16) })
    }

    @Test
    fun `small turns of the wheel add up`() {
        // As a headset sends them: 1/200 of a step at a time, both ways of rounding.
        repeat(200) { input.scroll(Message.Scroll(1, 0f, 0f, 0f, 0.005f), moves = false) }
        assertEquals(120, got.sumOf { it.getInt(16) })
        got.clear()
        repeat(200) { input.scroll(Message.Scroll(1, 0f, 0f, 0f, -0.005f), moves = false) }
        assertEquals(-120, got.sumOf { it.getInt(16) })
        assertTrue(got.all { it.getInt(20) == PcInput.WHEEL && abs(it.getInt(16)) == 1 })
    }

    @Test
    fun `the middle button is held while the mouse moves`() {
        fun held(buttons: Int, x: Float) = input.pointer(Message.Pointer(1, false, buttons, x, 0.5f))
        held(Message.Pointer.MIDDLE, 0.5f)
        held(Message.Pointer.MIDDLE, 0.6f)
        held(0, 0.6f)
        assertEquals(listOf(move, 0x20, move, move, 0x40), mice())
    }

    @Test
    fun `sound is taken from where it is heard`() {
        val route = SoundRoute()
        fun out(id: String, card: String, peak: Float = 0f, vararg players: String) = SoundRoute.Output(id, card, id == "system", peak, players.toSet())
        // One mixer, whose own outputs play into the headphones. The browser has one to itself.
        val mixed = listOf(out("system", "Virtual"), out("browser", "Virtual", 0.5f, "chrome.exe"), out("mic", "Virtual", 0f, "elgato.wavelink.exe"), out("phones", "Headset", 0.3f, "elgato.wavelink.exe"))
        assertEquals("phones", route.choose(mixed, 0))
        assertEquals("phones", route.choose(mixed.map { it.copy(peak = 0f) }, 60_000))
        // Without one, whatever plays is followed, and a ding elsewhere doesn't cut it.
        val plain = SoundRoute()
        fun now(system: Float, tv: Float, at: Long) = plain.choose(listOf(out("system", "Speakers", system), out("tv", "Monitor", tv, "player.exe")), at)
        assertEquals("system", now(0f, 0f, 0))
        assertEquals("tv", now(0f, 0.2f, 250))
        assertEquals("tv", now(0.4f, 0.2f, 500))
        assertEquals("tv", now(0.4f, 0f, 750))
        assertEquals("system", now(0.4f, 0f, 4000))
        assertEquals("system", now(0f, 0f, 9000))
        assertNull(plain.choose(emptyList(), 9100))
    }

    @Test
    fun `a key brings its modifiers, and closing lets go of all`() {
        val leftCtrl = 1
        input.key(Message.Key(0x06, true, leftCtrl))
        assertEquals(listOf(0x1D, 0x2E), keys())
        input.key(Message.Key(0x06, false, 0))
        assertEquals(listOf(-0x1D, -0x2E), keys())
        input.key(Message.Key(0xE1, true, 2))
        input.key(Message.Key(0x04, true, 2))
        assertEquals(listOf(0x2A, 0x1E), keys())
        input.close()
        assertEquals(listOf(-0x2A, -0x1E), keys())
    }

    @Test
    fun `every key that a PC sends is one that a PC can press`() {
        val usages = (0x04..0x65).filter { it !in listOf(0x32, 0x46, 0x48) } + (0xE0..0xE7)
        for (usage in usages) {
            val code = assertNotNull(PhoneKeys.scanCode(usage), "0x${usage.toString(16)}")
            if (usage in 0x53..0x63) continue
            assertEquals(usage, PhoneKeys.key(0xFF, code and 0xFF, code and PhoneKeys.EXTENDED != 0, false, emptyList()), "0x${usage.toString(16)}")
        }
    }

    @Test
    fun `letters of any language are typed`() {
        input.text("é\n")
        assertEquals(listOf(0xE9 to PcInput.LETTER, 0xE9 to (PcInput.LETTER or PcInput.KEY_UP), 0x1C to PcInput.SCAN_CODE, 0x1C to (PcInput.SCAN_CODE or PcInput.KEY_UP)),
            got.map { (it.getShort(10).toInt() and 0xFFFF) to it.getInt(12) })
    }

    @Test
    fun `sound comes back as it was`() {
        fun wave(at: Int) = (sin(2 * PI * 440 * at / 48_000) * 12_000).toInt()
        var loudest = 0
        SoundEncoder().use { encoder ->
            SoundDecoder(SoundFormat.Opus).use { decoder ->
                for (packet in 0 until 20) {
                    val pcm = ByteArray(SoundEncoder.BYTES)
                    for (i in 0 until SoundEncoder.SAMPLES) for (channel in 0..1) {
                        val value = wave(packet * SoundEncoder.SAMPLES + i)
                        pcm[i * 4 + channel * 2] = value.toByte()
                        pcm[i * 4 + channel * 2 + 1] = (value shr 8).toByte()
                    }
                    val back = encoder.encode(pcm)?.let(decoder::decode) ?: continue
                    assertEquals(SoundEncoder.BYTES, back.size)
                    if (packet > 5) loudest = maxOf(loudest, (0 until back.size step 2).maxOf { abs((back[it].toInt() and 0xFF) or (back[it + 1].toInt() shl 8)) })
                }
            }
        }
        assertTrue(loudest in 11_000..13_500, "$loudest")
    }

    @Test
    fun `this PC's sound can be listened to`() {
        val problems = ArrayList<String>()
        PcSound({ problems += it }) { _, _ -> }.use { Thread.sleep(400) }
        assertEquals(emptyList(), problems.filter { it.startsWith("no sound") })
    }

    @Test
    fun `the pointer has a shape and a place`() {
        val display = PcDisplay.all()
        val cursor = PcCursor()
        val looks = display.mapNotNull { PcCursor().look(1, it.area, it.dotsPerInch, it.area.width, null, false) }
        assertEquals(display.size, looks.size)
        val seen = looks.singleOrNull { it.isVisible } ?: return
        assertTrue(seen.x!! in 0f..1f && seen.y!! in 0f..1f)
        val shape = assertNotNull(seen.shape)
        assertEquals(shape.width * shape.height * 4, shape.rgba.size)
        assertTrue((3 until shape.rgba.size step 4).any { shape.rgba[it] != 0.toByte() })
        cursor.look(1, display[0].area, 96, 100, null, false)
        assertNull(cursor.look(1, display[0].area, 96, 100, null, true))
    }

    @Test
    fun `the line in a text is seen on black and on white`() {
        // Three pixels: only the middle one is turned around.
        val shape = PcCursor.plain(intArrayOf(-1, -1, -1, 0, -1, 0), 3, 1)
        assertEquals(listOf(-1, -1, -1, -1, 0, 0, 0, -1, -1, -1, -1, -1), shape.map(Byte::toInt))
    }
}
