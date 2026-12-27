package app.ciderpane.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.ciderpane.android.adb.Adb
import app.ciderpane.android.adb.WirelessDebugging
import app.ciderpane.android.adb.WrongCode
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Needs the page with the pairing code open, and that code as the argument `code`. */
@RunWith(AndroidJUnit4::class)
class WirelessDebuggingTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun thisPhonePairsWithItself() {
        val code = InstrumentationRegistry.getArguments().getString("code")
        assumeTrue(code != null)
        runBlocking {
            val connecting = withTimeout(10_000) { WirelessDebugging.ports(context).first() }
            val adb = Adb(Adb.newIdentity())
            // The emulator lets anyone in, a real phone doesn't.
            if (shell("getprop ro.adb.secure").trim() == "1") assertThrows(IOException::class.java) { adb.shell(connecting, "id") }
            val pairing = withTimeout(10_000) { WirelessDebugging.pairingPorts(context).first() }
            Log.i("WirelessDebuggingTest", "pairing at $pairing, connecting at $connecting")
            if (InstrumentationRegistry.getArguments().getString("wrong") != null) {
                assertThrows(WrongCode::class.java) { adb.pair(pairing, "000000") }
            } else {
                adb.pair(pairing, code!!)
                val said = adb.shell(connecting, "id; echo done")
                Log.i("WirelessDebuggingTest", said)
                assertTrue(said, "uid=2000(shell)" in said && "done" in said)
            }
        }
    }
}
