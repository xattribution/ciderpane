package app.ciderpane.link

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.Provider
import java.security.Security
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.conscrypt.Conscrypt

class SecrecyTest {
    private val own = Conscrypt.newProvider()

    /** What a Ciderpane before 1.4 encrypts with. */
    private val older: Provider = Security.getProvider("SunJSSE")
    private val phone = Identity.create()
    private val pc = Identity.create()

    /** Keeps what goes over the network. */
    private class Tapped(private val sent: ByteArrayOutputStream) : Socket() {
        override fun getOutputStream() = super.getOutputStream().let { real ->
            object : java.io.OutputStream() {
                override fun write(one: Int) = write(byteArrayOf(one.toByte()))
                override fun write(bytes: ByteArray, from: Int, count: Int) {
                    synchronized(sent) { sent.write(bytes, from, count) }
                    real.write(bytes, from, count)
                }
                override fun flush() = real.flush()
            }
        }

        override fun getInputStream(): InputStream = super.getInputStream()
    }

    private fun <T> connected(viewer: Provider, host: Provider, sent: ByteArrayOutputStream = ByteArrayOutputStream(), block: (Connection, Connection) -> T): T =
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val accepted = CompletableFuture<Connection>()
            thread { runCatching { Connection.accept(server.accept(), phone, host) }.fold(accepted::complete, accepted::completeExceptionally) }
            Connection.open(Address("127.0.0.1", server.localPort), pc, phone.id, Tapped(sent), viewer).use { near ->
                accepted.get(5, TimeUnit.SECONDS).use { far -> block(near, far) }
            }
        }

    @Test
    fun `a later quantum computer can't open what was recorded`() = connected(own, own) { near, far ->
        println("${near.protection} | ${far.protection}")
        assertEquals("X25519MLKEM768", near.keyExchange)
        assertEquals("X25519MLKEM768", far.keyExchange)
        assertEquals(phone.id to pc.id, near.peer to far.peer)
    }

    @Test
    fun `an older Ciderpane still connects, in both directions`() {
        connected(own, older) { near, far ->
            assertEquals("X25519", near.keyExchange)
            assertNull(far.keyExchange)
            assertEquals(phone.id to pc.id, near.peer to far.peer)
        }
        connected(older, own) { near, far ->
            assertEquals("X25519", far.keyExchange)
            assertEquals(phone.id to pc.id, near.peer to far.peer)
        }
    }

    @Test
    fun `nothing readable goes over the network, and never the same twice`() {
        val word = "a word that nobody else may read"
        val recordings = List(2) {
            val sent = ByteArrayOutputStream()
            connected(own, own, sent) { near, far ->
                near.send(Message.Text(word))
                assertEquals<Message>(Message.Text(word), far.receive())
            }
            synchronized(sent) { sent.toByteArray() }
        }
        for (bytes in recordings) assertFalse(bytes.decodeToString().contains(word))
        // The same message at the same place: only new keys make it look different.
        val ends = recordings.map { it.takeLast(32) }
        assertNotEquals(ends[0], ends[1])
    }

    @Test
    fun `each device makes its own key`() {
        val made = List(20) { Identity.create() }
        assertEquals(20, made.distinctBy { it.id }.size)
        assertEquals(20, made.distinctBy { it.key.encoded.toHex() }.size)
    }

    @Test
    fun `no key comes with the app`() {
        val root = File(System.getProperty("vectors")).parentFile.parentFile
        val public = Regex("[0-9a-f]{120,}").findAll(File(root, "protocol/vectors/identity.json").readText()).map { it.value }.toList()
        assertTrue(public.isNotEmpty())
        val shipped = root.listFiles()!!.map { File(it, "src/main") }.filter(File::isDirectory).flatMap { it.walk().filter(File::isFile) }
        assertTrue(shipped.size > 100)
        for (file in shipped) {
            assertFalse(file.extension in listOf("jks", "p12", "pfx", "pem", "key", "bks"), "$file")
            val text = file.readBytes().toString(Charsets.ISO_8859_1)
            assertFalse(text.contains("PRIVATE KEY-----"), "$file")
            for (key in public) assertFalse(text.contains(key) || text.contains(key.fromHex().toString(Charsets.ISO_8859_1)), "$file has the test key")
        }
    }
}
