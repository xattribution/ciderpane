package app.ciderpane.android

import android.util.Base64
import app.ciderpane.android.adb.Adb
import app.ciderpane.android.adb.NotAllowed
import java.io.DataInputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The login of a TV's Network debugging, which is older than Wireless debugging. */
class NetworkDebuggingTest {
    private val auth = 0x48545541
    private val connect = 0x4e584e43

    /** Android's debugging, as far as the login goes: it lets in a key it knows, and else asks. */
    private inner class Debugging(val allows: Boolean) : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val port = server.localPort
        var known: BigInteger? = null
        var asked = 0
        private val running = thread(isDaemon = true) { runCatching { while (true) server.accept().use { runCatching { serve(it) } } } }

        private fun Socket.send(command: Int, first: Int, second: Int, data: ByteArray = ByteArray(0)) = getOutputStream().write(
            ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN).putInt(command).putInt(first).putInt(second).putInt(data.size)
                .putInt(data.sumOf { it.toInt() and 0xFF }).putInt(command.inv()).put(data).array(),
        )

        private fun DataInputStream.packet(): Triple<Int, Int, ByteArray> {
            val head = ByteBuffer.wrap(ByteArray(24).also(::readFully)).order(ByteOrder.LITTLE_ENDIAN)
            return Triple(head.getInt(0), head.getInt(4), ByteArray(head.getInt(12)).also(::readFully))
        }

        /** RSA by hand: what was signed, with PKCS #1 around it. */
        private fun isBy(modulus: BigInteger, signature: ByteArray, token: ByteArray): Boolean {
            val opened = BigInteger(1, signature).modPow(BigInteger.valueOf(65537), modulus).toString(16).padStart(512, '0')
            val hash = "3021300906052b0e03021a05000414" + token.joinToString("") { "%02x".format(it) }
            return opened == "0001" + "f".repeat(512 - 6 - hash.length) + "00" + hash
        }

        private fun serve(socket: Socket) {
            val input = DataInputStream(socket.getInputStream())
            assertEquals(connect, input.packet().first)
            val token = Random.nextBytes(20)
            socket.send(auth, 1, 0, token)
            val (command, type, signature) = input.packet()
            check(command == auth && type == 2)
            if (known?.let { isBy(it, signature, token) } != true) {
                socket.send(auth, 1, 0, Random.nextBytes(20))
                val (_, kind, text) = input.packet()
                check(kind == 3)
                asked++
                if (!allows) return
                val key = ByteBuffer.wrap(Base64.decode(text.decodeToString().substringBefore(' '), Base64.DEFAULT)).order(ByteOrder.LITTLE_ENDIAN)
                check(key.getInt(0) == 64 && key.getInt(8 + 512) == 65537)
                val modulus = BigInteger(1, ByteArray(256) { key.get(8 + 255 - it) })
                check(isBy(modulus, signature, token))
                known = modulus
            }
            socket.send(connect, 0x01000001, 4096, "device::".encodeToByteArray())
            val said = input.packet().third.decodeToString()
            socket.send(0x59414b4f, 7, 1)
            socket.send(0x45545257, 7, 1, said.encodeToByteArray())
            input.packet()
            socket.send(0x45534c43, 7, 1)
        }

        override fun close() {
            server.close()
            running.join(1000)
        }
    }

    @Test
    fun aTvAsksOnce(): Unit = Debugging(allows = true).use { tv ->
        val adb = Adb(Adb.newIdentity())
        // Never without being told to.
        assertThrows(java.io.IOException::class.java) { Debugging(allows = false).use { adb.shell(it.port, "id") } }
        assertEquals("shell:id\u0000", adb.shell(tv.port, "id", asks = true))
        assertEquals("shell:id\u0000", adb.shell(tv.port, "id"))
        assertEquals(1, tv.asked)
        assertThrows(NotAllowed::class.java) { Adb(Adb.newIdentity()).shell(tv.port, "id") }
        Unit
    }

    /** The emulator's own debugging is on the same port as a TV's. */
    @Test
    fun thisDevicesOwnDebuggingAnswers() {
        val adb = Adb(Adb.newIdentity())
        assumeTrue(adb.isOpen(5555))
        assertTrue("uid=2000(shell)" in adb.shell(5555, "id", asks = true))
    }
}
