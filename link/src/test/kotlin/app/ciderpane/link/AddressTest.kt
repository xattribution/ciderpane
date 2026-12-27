package app.ciderpane.link

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

class AddressTest {
    private fun reach(host: String) = Address(host, 1).reach

    @Test
    fun `an address says how near it is`() {
        for (host in listOf("192.168.1.4", "10.0.0.2", "172.20.1.1", "studio.local", "Studio", "fe80::1%4", "fd00::7", "nas.lan")) assertEquals(Reach.Local, reach(host), host)
        for (host in listOf("100.64.0.7", "100.127.255.1", "mac.tail1234.ts.net", "fd7a:115c:a1e0::5")) assertEquals(Reach.Tailscale, reach(host), host)
        for (host in listOf("100.128.0.1", "172.32.0.1", "8.8.8.8", "mac.example.com", "2001:db8::1", "local.example.com")) assertEquals(Reach.Remote, reach(host), host)
    }

    @Test
    fun `an address is read as people type it`() {
        assertEquals(Address("studio.local", 5999), Address.parse(" studio.local:5999 ", 5900))
        assertEquals(Address("fd7a::1", 5900), Address.parse("fd7a::1", 5900))
        assertEquals(Address("fd7a::1", 7), Address.parse("[fd7a::1]:7", 5900))
        assertNull(Address.parse("  ", 5900))
        for (address in listOf(Address("a", 5900), Address("a", 7), Address("fd7a::1", 7), Address("fd7a::1", 5900))) assertEquals(address, Address.parse(address.text(5900), 5900))
    }

    private val near = Address("192.168.1.4", 1)
    private val far = Address("100.64.0.7", 1)
    private val discarded = CopyOnWriteArrayList<Address>()

    private fun race(connect: suspend (Address) -> Unit) = runBlocking {
        firstToAnswer(listOf(near, far), 50.milliseconds, { it.message == "refused" }, { discarded += it }) { connect(it); it }
    }

    @Test
    fun `the near one wins when it answers, and the other is never asked`() {
        val asked = CopyOnWriteArrayList<Address>()
        assertEquals(near, race { asked += it; delay(10) })
        assertEquals(listOf(near), asked.toList())
    }

    @Test
    fun `silence at one address costs only its head start`() {
        val took = measureTime { assertEquals(far, race { if (it == near) awaitCancellation() }) }
        assertTrue(took < 1000.milliseconds, "$took")
    }

    @Test
    fun `a slow answer still counts when the others fail`() {
        assertEquals(near, race { if (it == near) delay(300) else throw IOException("refused") })
    }

    @Test
    fun `two answers at once leave nothing open`() {
        repeat(20) {
            discarded.clear()
            val asked = CopyOnWriteArrayList<Address>()
            val won = race { asked += it; if (it == near) delay(51) }
            assertTrue(discarded.none { it == won })
            assertTrue(asked.size - discarded.size in 1..2)
        }
    }

    @Test
    fun `when all fail, the most telling failure is reported`() {
        assertEquals("refused", assertFailsWith<IOException> { race { throw IOException(if (it == near) "silent" else "refused") } }.message)
        assertEquals("silent", assertFailsWith<IOException> { race { throw IOException("silent") } }.message)
    }
}
