package app.ciderpane.core

import app.ciderpane.link.Address
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceBookTest {
    private val folder = kotlin.io.path.createTempDirectory("devices").toFile()
    private val file = File(folder, "macs.json")
    private val flip = object : SecretBox {
        override fun seal(plain: ByteArray) = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun open(sealed: ByteArray) = seal(sealed)
    }
    private val mac = Device(name = "Studio", addresses = listOf(Address("studio.local", 5900)), username = "tester")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    @Test
    fun `a saved Mac is there after a restart`() {
        DeviceBook(file, flip).save(mac, "s3cret")
        val again = DeviceBook(file, flip)
        assertEquals("studio.local", again.devices.value.single().addresses.single().host)
        assertEquals("s3cret", again.password(again.devices.value.single()))
    }

    @Test
    fun `as many pictures as the screen can show, unless the user picks fewer`() {
        val book = DeviceBook(file, flip)
        book.save(mac, null)
        assertEquals(165, DeviceBook(file, flip).devices.value.single().fps(165))
        book.save(mac.copy(mostFps = 60), null)
        val picked = DeviceBook(file, flip).devices.value.single()
        assertEquals(60, picked.fps(165))
        assertEquals(50, picked.fps(50))
    }

    @Test
    fun `the password is never in the file`() {
        DeviceBook(file, flip).save(mac, "s3cret")
        assertFalse("s3cret" in file.readText())
    }

    @Test
    fun `a password that is not saved is not kept`() {
        val book = DeviceBook(file, flip)
        book.save(mac, "s3cret")
        book.save(mac, null)
        assertNull(book.password(book.devices.value.single()))
    }

    @Test
    fun `a damaged file is kept aside`() {
        file.writeText("not json")
        assertTrue(DeviceBook(file, flip).devices.value.isEmpty())
        assertEquals("not json", File(folder, "macs.json.damaged").readText())
    }

    @Test
    fun `addresses are read as typed, and the nearest comes first`() {
        val mac = Device(name = "", addresses = emptyList()).filledIn("", listOf("mac.example.com", " 100.64.0.7", "", "studio.local:5999 "), "sam ")
        assertEquals(listOf("studio.local:5999", "100.64.0.7", "mac.example.com"), mac.addresses.map { it.text(5900) })
        assertEquals(listOf("mac.example.com", "sam"), listOf(mac.name, mac.username))
        assertEquals(mac.copy(name = "Studio"), mac.filledIn("Studio", mac.addresses.map { it.text(5900) }, mac.username))
    }

    @Test
    fun `a Mac that proved itself has to at every address`() {
        val mac = mac.copy(hasProvedItself = true)
        assertTrue(mac.filledIn("Studio", listOf("elsewhere"), "tester").hasProvedItself)
    }

    @Test
    fun `a file from version 1_1 opens as it was`() {
        file.writeText("""[{"id":"a","name":"Studio","host":"studio.local","username":"tester","sealedPassword":"KWk5KD8u","hasProvedItself":true},
            {"id":"b","name":"Mini","host":"100.64.0.7","port":5999,"username":"tester"}]""")
        val book = DeviceBook(file, flip)
        val (studio, mini) = book.devices.value
        assertEquals(Device("a", Kind.Mac, "Studio", listOf(Address("studio.local", 5900)), "tester", "KWk5KD8u", true), studio)
        assertEquals("s3cret", book.password(studio))
        assertEquals(listOf(Address("100.64.0.7", 5999)), mini.addresses)
        book.remove("b")
        assertEquals(listOf(studio), DeviceBook(file, flip).devices.value)
    }

    @Test
    fun `a phone that is paired again keeps its name, and its new place comes along`() {
        val book = DeviceBook(file, flip)
        val phone = Device(kind = Kind.Phone, name = "Fold", addresses = listOf(Address("100.64.0.9", 47665)), key = "ab".repeat(32))
        book.addPaired(phone)
        book.save(phone.copy(name = "My Fold"), null)
        val again = book.addPaired(Device(kind = Kind.Phone, name = "Fold", addresses = listOf(Address("192.168.1.9", 47665)), key = phone.key))
        assertEquals(phone.id, again.id)
        assertEquals("My Fold", again.name)
        assertEquals(listOf("192.168.1.9", "100.64.0.9"), DeviceBook(file, flip).devices.value.single().addresses.map { it.host })
        book.learn(phone.id, listOf(Address("10.0.0.4", 47665)))
        assertEquals("10.0.0.4", DeviceBook(file, flip).devices.value.single().learned.single().host)
        book.learn(phone.id, emptyList())
        assertEquals(1, book.devices.value.single().learned.size)
    }
}
