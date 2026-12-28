package app.ciderpane.desktop

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class EncryptionPlaceTest {
    private val folder = createTempDirectory("native").toFile()
    private val before: String? = System.getProperty(PLACE)

    @AfterTest
    fun restore() {
        if (before == null) System.clearProperty(PLACE) else System.setProperty(PLACE, before)
        folder.deleteRecursively()
    }

    @Test
    fun `what the last run unpacked goes away, and nothing else`() {
        File(folder, "conscrypt_openjdk_jni-windows-x86_641.dll").writeText("old")
        File(folder, "other.dll").writeText("mine")
        placeEncryption(folder)
        assertEquals(listOf("other.dll"), folder.list()!!.toList())
        assertEquals(folder.path, System.getProperty(PLACE))
        placeEncryption(File(folder, "not there yet"))
    }

    private companion object { const val PLACE = "org.conscrypt.native.workdir" }
}
