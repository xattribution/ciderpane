package app.ciderpane.desktop.windows

import com.sun.jna.Memory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.runBlocking

class WindowsPartsTest {
    @Test
    fun `Ctrl is Command until the user wants each key to be itself`() {
        assertEquals(MacKeys.COMMAND, MacKeys.keysym(0xA2, false, ctrlIsCommand = true))
        assertEquals(MacKeys.CONTROL, MacKeys.keysym(0x5B, false, ctrlIsCommand = true))
        assertEquals(MacKeys.CONTROL, MacKeys.keysym(0xA2, false, ctrlIsCommand = false))
        assertEquals(MacKeys.COMMAND, MacKeys.keysym(0x5B, false, ctrlIsCommand = false))
        assertEquals(MacKeys.OPTION, MacKeys.keysym(0xA4, false, ctrlIsCommand = true))
    }

    @Test
    fun `letters are characters and function keys are not`() {
        assertNull(MacKeys.keysym(0x41, false, true))
        assertEquals(0xffbe, MacKeys.keysym(0x70, false, true))
        assertEquals(0xffc9, MacKeys.keysym(0x7B, false, true))
        assertEquals(0x010020ac, MacKeys.ofCharacter('€'))
        assertNull(MacKeys.ofCharacter('\u0003'))
    }

    @Test
    fun `a sealed secret opens again and is not readable`() {
        val sealed = WindowsSecrets.seal("s3cret".encodeToByteArray())
        assertFalse("s3cret" in sealed.decodeToString())
        assertContentEquals("s3cret".encodeToByteArray(), WindowsSecrets.open(sealed))
    }

    @Test
    fun `only Macs that are online are taken from Tailscale`() {
        val text = """{"Peer":{"a":{"HostName":"studio","OS":"macOS","Online":true,"TailscaleIPs":["100.64.0.1","fd7a::1"]},
            "b":{"HostName":"laptop","OS":"macOS","Online":false,"TailscaleIPs":["100.64.0.2"]},
            "c":{"HostName":"server","OS":"linux","Online":true,"TailscaleIPs":["100.64.0.3"]}}}"""
        assertEquals(listOf(FoundDevice("studio", "100.64.0.1")), DeviceFinder.parseTailscale(text))
    }

    /** Laid out as Windows did for real devices: the address as it is on the network, the port as a number. */
    @Test
    fun `where a phone is comes out of what Windows says`() {
        fun text(value: String) = Memory(value.length * 2L + 2).apply { setWideString(0, value) }
        fun list(vararg values: Memory) = Memory(values.size * 8L).apply { values.forEachIndexed { at, value -> setPointer(at * 8L, value) } }
        val address = Memory(4).apply { write(0, byteArrayOf(192.toByte(), 168.toByte(), 1, 23), 0, 4) }
        val names = listOf(text("id"), text("name"))
        val values = listOf(text("abcd"), text("Fold"))
        val (nameList, valueList) = list(*names.toTypedArray()) to list(*values.toTypedArray())
        val instance = Memory(72).apply {
            clear()
            setPointer(16, address)
            setShort(32, 47665.toShort())
            setInt(40, 2)
            setPointer(48, nameList)
            setPointer(56, valueList)
        }
        val service = DeviceFinder.readService(instance)
        assertEquals("192.168.1.23", service.address)
        assertEquals(47665, service.port)
        assertEquals(mapOf("id" to "abcd", "name" to "Fold"), service.properties)
    }

    @Test
    fun `a Mac found both ways is shown once`() {
        val tailscale = listOf(FoundDevice("mac-mini", "100.64.0.1", "192.168.1.9"), FoundDevice("laptop", "100.64.0.2"))
        val nearby = listOf(FoundDevice("Ada's Mac mini", "Adas-Mac-mini.local", "192.168.1.9"), FoundDevice("Studio", "Studio.local", "192.168.1.8"))
        assertEquals(listOf("Ada's Mac mini" to listOf("Adas-Mac-mini.local", "100.64.0.1"), "laptop" to listOf("100.64.0.2"), "Studio" to listOf("Studio.local")), DeviceFinder.merge(tailscale, nearby).map { it.name to it.hosts })
    }

    @Test
    fun `keys go to the Mac as the keys they were pressed as, and Alt+Tab stays with Windows`() {
        val sent = java.util.concurrent.LinkedBlockingQueue<String>()
        val keyboard = KeyboardCapture(MacKeyMap(ctrlIsCommand = true), { keysym, down -> sent += "${if (down) "+" else "-"}${keysym.toString(16)}" }, { sent += "release all" }, { sent += "full screen" }, installsHook = false)
        fun next() = sent.poll(2, java.util.concurrent.TimeUnit.SECONDS)
        assertFalse(keyboard.handle(0x43, 0x2E, false, true), "nothing is taken before the picture has the focus")
        keyboard.isCapturing = true
        assertEquals("release all", next())

        // Ctrl+C, with C held long enough to repeat, and Ctrl let go first.
        for ((vk, scan, down) in listOf(Triple(0xA2, 0x1D, true), Triple(0x43, 0x2E, true), Triple(0x43, 0x2E, true), Triple(0xA2, 0x1D, false), Triple(0x43, 0x2E, false))) {
            assertEquals(true, keyboard.handle(vk, scan, false, down))
        }
        assertEquals(listOf("+ffeb", "+63", "-ffeb", "-63"), List(4) { next() })

        // Shift+A, with Shift let go first: the A that went down is the A that comes up.
        keyboard.handle(0xA0, 0x2A, false, true)
        keyboard.handle(0x41, 0x1E, false, true)
        keyboard.handle(0xA0, 0x2A, false, false)
        keyboard.handle(0x41, 0x1E, false, false)
        assertEquals(listOf("+ffe1", "+41", "-ffe1", "-41"), List(4) { next() })

        assertFalse(keyboard.handle(0xA4, 0x38, false, true), "Windows sees Alt")
        assertFalse(keyboard.handle(0x09, 0x0F, false, true), "Windows gets Alt+Tab")
        assertEquals(listOf("+ffe7", "release all"), List(2) { next() })
        keyboard.handle(0xA2, 0x1D, false, true)
        assertEquals(true, keyboard.handle(0x0D, 0x1C, false, true))
        assertEquals(setOf("+ffeb", "full screen"), setOf(next(), next()))
        keyboard.close()
    }

    @Test
    fun `looking for Macs ends by itself`() = runBlocking {
        println("found ${DeviceFinder.find(app.ciderpane.core.Kind.Mac).size} Mac(s)")
    }
}
