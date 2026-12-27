package app.ciderpane.desktop

import app.ciderpane.desktop.windows.PhoneKeys
import app.ciderpane.link.FilesFailed
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class PhonePartsTest {
    private val folder = kotlin.io.path.createTempDirectory("parts").toFile()

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `names from other devices are allowed on Windows`() {
        assertEquals("a_b_c_.txt", Transfers.windowsName("a:b?c*.txt"))
        assertEquals("_CON.txt", Transfers.windowsName("CON.txt"))
        assertEquals("_nul", Transfers.windowsName("nul"))
        assertEquals("console.txt", Transfers.windowsName("console.txt"))
        assertEquals("dots", Transfers.windowsName("dots.. "))
        assertEquals("_", Transfers.windowsName("."))
        assertEquals("_", Transfers.windowsName(".."))
        assertEquals(".._up", Transfers.windowsName("../up"))
        assertEquals("caf\u00e9.jpg", Transfers.windowsName("caf\u00e9.jpg"))
    }

    @Test
    fun `nothing that is there already is replaced`() {
        fun make(name: String) = File(folder, name).writeText("x")
        assertEquals("a.tar.gz", Transfers.freeName(folder, "a.tar.gz").name)
        make("a.txt"); make("a (2).txt"); make(".hidden"); make("plain")
        assertEquals("a (3).txt", Transfers.freeName(folder, "a.txt").name)
        assertEquals(".hidden (2)", Transfers.freeName(folder, ".hidden").name)
        assertEquals("plain (2)", Transfers.freeName(folder, "plain").name)
    }

    @Test
    fun `folders are sent with all that is in them`() {
        File(folder, "box/inner").mkdirs()
        File(folder, "box/b.txt").writeText("bb")
        File(folder, "box/inner/a.txt").writeText("a")
        File(folder, "one.txt").writeText("one")
        val sent = Transfers.toSend(listOf(File(folder, "one.txt"), File(folder, "box")))
        assertEquals(listOf("one.txt" to 3L, "box/b.txt" to 2L, "box/inner/a.txt" to 1L), sent.map { it.name to it.size })
        assertEquals("2 files", Transfers.describe(sent.map { it.name }))
        File(folder, "empty").mkdirs()
        assertFailsWith<FilesFailed> { Transfers.toSend(listOf(File(folder, "empty"))) }
    }

    @Test
    fun `keys go by their place, whatever they type`() {
        fun key(vk: Int, scan: Int, isExtended: Boolean = false) = PhoneKeys.key(vk, scan, isExtended, caps = false, held = emptyList())
        assertEquals(0x04, key(0x41, 0x1E)) // A
        assertEquals(0x28, key(0x0D, 0x1C)) // Enter
        assertEquals(0x58, key(0x0D, 0x1C, isExtended = true)) // Enter on the numpad
        assertEquals(0x64, key(0xE2, 0x56)) // beside the left Shift in Europe
        assertEquals(0x45, key(0x7B, 0x58)) // F12
        assertEquals(0xE6, key(0xA5, 0x38, isExtended = true)) // right Alt
        assertEquals(0x52, key(0x26, 0x48, isExtended = true)) // up
        assertEquals(0x52, key(0x26, 0x48)) // up on the numpad without Num Lock
        assertEquals(0x25, key(0x68, 0x48)) // 8 on the numpad
        assertEquals(0x27, key(0x60, 0x52)) // 0 on the numpad
        assertNull(key(0, 0x7F))
    }

    @Test
    fun `the window has the shape of the phone, and fits`() {
        val (width, height) = phoneWindow(1080, 2364, 0.4f, 1920f, 1040f)
        assertEquals(1080 * 0.4f, width - 16, 0.01f)
        assertEquals(2364 * 0.4f, height - 79, 0.01f)
        val (wide, high) = phoneWindow(2076, 2152, 1f, 1920f, 1040f)
        assertEquals(1040f, high, 0.01f)
        assertEquals(2076f / 2152, (wide - 16) / (high - 79), 0.001f)
    }
}
