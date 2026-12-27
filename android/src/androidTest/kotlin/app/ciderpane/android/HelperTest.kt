package app.ciderpane.android

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ciderpane.android.helper.Helper
import app.ciderpane.android.helper.HelperProvider
import app.ciderpane.android.helper.IHelper
import java.io.DataInputStream
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs [command] as Android's shell. */
fun shell(command: String): String {
    val automation: UiAutomation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val (output, input) = automation.executeShellCommandRwe("sh")
    ParcelFileDescriptor.AutoCloseOutputStream(input).use { it.write("$command\n".encodeToByteArray()) }
    return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().decodeToString() }
}

fun helper(): IHelper {
    val app = InstrumentationRegistry.getInstrumentation().targetContext
    // One that is running already takes a moment to find the app again.
    runBlocking { withTimeoutOrNull(3_000) { HelperProvider.helper.filterNotNull().first() } }?.let { return it }
    shell(Helper.command(app.applicationInfo.sourceDir, app.packageName, app.applicationInfo.uid))
    return runBlocking { withTimeout(10_000) { HelperProvider.helper.filterNotNull().first() } }
}

@RunWith(AndroidJUnit4::class)
class HelperTest {
    @Test
    fun theHelperGivesTheAppTheScreen() {
        val helper = helper()
        assertEquals(InstrumentationRegistry.getInstrumentation().targetContext.applicationInfo.sourceDir, helper.apk())
        val (video, audio, control) = helper.open(arrayOf("video_codec=h265", "max_size=1280", "send_device_meta=false", "audio=true", "cleanup=true"))
        DataInputStream(ParcelFileDescriptor.AutoCloseInputStream(video)).use { picture ->
            assertEquals("h265", ByteArray(4).also(picture::readFully).decodeToString())
            assertTrue("a session first", picture.readInt() < 0)
            Log.i("HelperTest", "picture ${picture.readInt()} x ${picture.readInt()}")
            repeat(3) {
                val flags = picture.readLong()
                val size = picture.readInt()
                picture.skipBytes(size)
                Log.i("HelperTest", "packet ${flags.toULong().toString(16)} $size bytes")
            }
        }
        audio.close()
        control.close()
    }
}
