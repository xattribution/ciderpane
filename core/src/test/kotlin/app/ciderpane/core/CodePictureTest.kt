package app.ciderpane.core

import app.ciderpane.link.PairingCode
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CodePictureTest {
    /** The code as a camera sees it: small, turned, in uneven light and with noise. */
    private fun photo(code: List<BooleanArray>, width: Int, height: Int, square: Double, angle: Double): ByteArray {
        val random = Random(1)
        return ByteArray(width * height) { at ->
            val x = at % width - width / 2.0
            val y = at / width - height / 2.0
            val u = Math.floor((x * cos(angle) + y * sin(angle)) / square + code.size / 2.0).toInt()
            val v = Math.floor((y * cos(angle) - x * sin(angle)) / square + code.size / 2.0).toInt()
            val isInside = u in -4 until code.size + 4 && v in -4 until code.size + 4
            val light = 200 - 60.0 * (at % width) / width
            val gray = if (!isInside) 90.0 else if (code.getOrNull(v)?.getOrNull(u) == true) light * 0.2 else light
            (gray + random.nextInt(-12, 13)).toInt().coerceIn(0, 255).toByte()
        }
    }

    @Test
    fun `any pairing code is the smallest there is, and read from a camera's picture`() {
        repeat(40) {
            val text = PairingCode.text(PairingCode.create())
            val squares = CodePicture.of(text)
            assertEquals(21, squares.size)
            for ((angle, square) in listOf(0.0 to 4.0, 0.0 to 7.0, 0.0 to 9.5, 0.2 to 5.3, 0.8 to 12.0, 1.6 to 7.0, 3.3 to 3.6)) {
                assertEquals(text, CodePicture.read(photo(squares, 640, 480, square, angle), 640, 480), "$text $angle $square")
            }
        }
        assertNull(CodePicture.read(ByteArray(640 * 480), 640, 480))
    }
}
