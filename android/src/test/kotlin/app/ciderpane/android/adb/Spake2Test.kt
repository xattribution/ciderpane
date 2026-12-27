package app.ciderpane.android.adb

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test

class Spake2Test {
    private fun side(isAlice: Boolean, code: String) =
        Spake2(isAlice, (if (isAlice) "a" else "b").encodeToByteArray(), (if (isAlice) "b" else "a").encodeToByteArray(), code.encodeToByteArray())

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun `the fixed points are BoringSSL's`() {
        assertEquals("5ada7e4bf6ddd9adb6626d32131c6b5c51a1e347a3478f53cfcf441b88eed12e", hex(Spake2.M.encode()))
        assertEquals("10e3df0ae37d8e7a99b5fe74b44672103dbddcbd06af680d71329a11693bc778", hex(Spake2.N.encode()))
    }

    @Test
    fun `the same code gives the same key, and another code another`() {
        repeat(5) {
            val alice = side(true, "123456")
            val bob = side(false, "123456")
            assertArrayEquals(alice.key(bob.message), bob.key(alice.message))
            val wrong = side(false, "123457")
            assertFalse(alice.key(wrong.message).contentEquals(wrong.key(alice.message)))
        }
    }

    @Test
    fun `what isn't a point is refused`() {
        assertThrows(IllegalArgumentException::class.java) { side(true, "1").key(ByteArray(31)) }
        assertThrows(IllegalArgumentException::class.java) { side(true, "1").key(ByteArray(32) { -1 }) }
    }
}
