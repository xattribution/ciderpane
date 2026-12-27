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
    private fun photo(code: List<BooleanArray>, width: Int, height: Int, square: Double, angle: Double, around: Double = 90.0, noise: Int = 12, seams: Boolean = false): ByteArray {
        val random = Random(1)
        return ByteArray(width * height) { at ->
            val x = at % width - width / 2.0
            val y = at / width - height / 2.0
            val across = (x * cos(angle) + y * sin(angle)) / square + code.size / 2.0
            val down = (y * cos(angle) - x * sin(angle)) / square + code.size / 2.0
            val u = Math.floor(across).toInt()
            val v = Math.floor(down).toInt()
            val isSeam = seams && minOf(across - u, down - v) * square < 1
            val isInside = u in -4 until code.size + 4 && v in -4 until code.size + 4
            val light = 200 - 60.0 * (at % width) / width
            val gray = if (!isInside) around else if (code.getOrNull(v)?.getOrNull(u) == true) light * (if (isSeam) 0.35 else 0.2) else light
            (gray + random.nextInt(-noise, noise + 1)).toInt().coerceIn(0, 255).toByte()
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

    /** As the phone's camera sees a monitor from close by: big and sharp, with a dark window around the code. */
    @Test
    fun `a pairing code on a dark screen is read from close by`() {
        var longest = 0L
        repeat(12) {
            val text = PairingCode.text(PairingCode.create())
            val squares = CodePicture.of(text)
            for (square in listOf(9.0, 12.0, 17.0, 26.0, 34.0)) for (angle in listOf(0.0, 0.15, 1.7)) for (seams in listOf(false, true)) {
                val picture = photo(squares, 1280, 960, square, angle, around = 40.0, noise = 2, seams)
                val before = System.nanoTime()
                assertEquals(text, CodePicture.read(picture, 1280, 960), "$text $angle $square $seams")
                longest = maxOf(longest, System.nanoTime() - before)
            }
        }
        val nothing = Random(2).nextBytes(1280 * 960)
        val before = System.nanoTime()
        assertNull(CodePicture.read(nothing, 1280, 960))
        println("at most ${longest / 1_000_000} ms for a code, ${(System.nanoTime() - before) / 1_000_000} ms for noise")
    }
}
