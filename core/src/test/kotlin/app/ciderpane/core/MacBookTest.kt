package app.ciderpane.core

import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MacBookTest {
    private val folder = kotlin.io.path.createTempDirectory("macbook").toFile()
    private val file = File(folder, "macs.json")
    private val flip = object : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }
    private val mac = Mac(name = "Studio", host = "studio.local", username = "tester")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `a saved Mac is there after a restart`() {
        MacBook(file, flip).save(mac, "s3cret")
        val again = MacBook(file, flip)
        assertEquals("studio.local", again.macs.value.single().host)
        assertEquals("s3cret", again.password(again.macs.value.single()))
    }

    @Test
    fun `the password is never in the file`() {
        MacBook(file, flip).save(mac, "s3cret")
        assertFalse("s3cret" in file.readText())
    }

    @Test
    fun `a password that is not saved is not kept`() {
        val book = MacBook(file, flip)
        book.save(mac, "s3cret")
        book.save(mac, null)
        assertNull(book.password(book.macs.value.single()))
    }

    @Test
    fun `a damaged file is kept aside`() {
        file.writeText("not json")
        assertTrue(MacBook(file, flip).macs.value.isEmpty())
        assertEquals("not json", File(folder, "macs.json.damaged").readText())
    }

    @Test
    fun `an edited Mac keeps its port and its proof, and a different address has none`() {
        val mac = Mac(name = "", host = "", username = "").filledIn("", " studio.local:5999 ", "sam ").copy(hasProvedItself = true)
        assertEquals(listOf("studio.local", 5999, "studio.local", "sam", "studio.local:5999"), listOf(mac.host, mac.port, mac.name, mac.username, mac.address))
        assertEquals(mac.copy(name = "Studio"), mac.filledIn("Studio", mac.address, mac.username))
        assertEquals(false, mac.filledIn("Studio", "studio.local", "sam").hasProvedItself)
        assertEquals("fd7a::1" to 5900, mac.filledIn("", "fd7a::1", "sam").let { it.host to it.port })
    }
}
