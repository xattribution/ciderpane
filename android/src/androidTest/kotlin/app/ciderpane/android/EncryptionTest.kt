package app.ciderpane.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.ciderpane.link.Address
import app.ciderpane.link.Connection
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.Provider
import java.security.Security
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.conscrypt.Conscrypt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** The connection between devices, with Android's own network and processor. */
@RunWith(AndroidJUnit4::class)
class EncryptionTest {
    private val host = Identity.create()
    private val viewer = Identity.create()

    private fun connected(near: Provider, far: Provider, block: (Connection, Connection) -> Unit) =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            val accepted = CompletableFuture<Connection>()
            thread { runCatching { Connection.accept(server.accept(), host, far) }.fold(accepted::complete, accepted::completeExceptionally) }
            Connection.open(Address("127.0.0.1", server.localPort), viewer, host.id, tls = near).use { a ->
                accepted.get(10, TimeUnit.SECONDS).use { b -> block(a, b) }
            }
        }

    @Test
    fun keysHoldAgainstAQuantumComputer() = connected(Conscrypt.newProvider(), Conscrypt.newProvider()) { near, far ->
        Log.i("EncryptionTest", near.protection)
        assertEquals("X25519MLKEM768", near.keyExchange)
        assertEquals("X25519MLKEM768", far.keyExchange)
        assertEquals(host.id to viewer.id, near.peer to far.peer)
        near.send(Message.Text("hello"))
        assertEquals(Message.Text("hello"), far.receive())
    }

    /** What Ciderpane used before: the encryption that Android itself has. */
    @Test
    fun anOlderCiderpaneStillConnects() {
        val older = Security.getProvider("AndroidOpenSSL")!!
        connected(Conscrypt.newProvider(), older) { near, _ -> assertEquals("X25519", near.keyExchange) }
        connected(older, Conscrypt.newProvider()) { _, far -> assertEquals("X25519", far.keyExchange) }
    }

    /** Someone turns sharing off while the other thread waits for the next message. */
    @Test
    fun closingEndsAWaitingRead() = connected(Conscrypt.newProvider(), Conscrypt.newProvider()) { near, _ ->
        thread { Thread.sleep(300); near.close() }
        assertThrows(IOException::class.java) { near.receive() }
    }
}
