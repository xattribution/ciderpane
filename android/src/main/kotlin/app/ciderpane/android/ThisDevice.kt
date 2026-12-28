package app.ciderpane.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.view.Display
import app.ciderpane.link.Address
import app.ciderpane.core.Kind
import app.ciderpane.link.Reach
import java.net.Inet4Address
import java.net.NetworkInterface
import kotlin.math.roundToInt

/** What this app runs on: a phone, or a TV with a remote. */
class ThisDevice(private val context: Context) {
    val isTv = context.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        (BuildConfig.DEBUG && Settings.Global.getInt(context.contentResolver, "ciderpane_tv", 0) == 1)
    val kind = if (isTv) Kind.Tv else Kind.Phone
    val noun get() = kind.noun
    val hasCamera = context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    val name: String get() = Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf(String::isNotBlank) ?: Build.MODEL

    /** At home and over Tailscale. A mobile network's own addresses can't be reached from outside. */
    val addresses: List<Address>
        get() = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && (it.name.startsWith("wlan") || it.name.startsWith("eth") || it.name.startsWith("tun")) }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().filterNot { it.isLinkLocalAddress || it.isLoopbackAddress }
                .map { Address(it.hostAddress!!, kind.usualPort) }.filter { it.reach != Reach.Remote }.sortedBy { it.reach }
        }.getOrDefault(emptyList())

    /** The longest side of the screen, in its own pixels. A TV draws its menus smaller than that, but not video. */
    val longestSide: Int
        get() = display()?.supportedModes?.maxOfOrNull { maxOf(it.physicalWidth, it.physicalHeight) } ?: 1920

    /** The most this screen can show the way it is set. A phone goes that fast when it is asked to; a TV would go dark to change. */
    val framesPerSecond: Int
        get() {
            val now = display()?.mode ?: return 60
            return (if (isTv) now else fastest() ?: now).refreshRate.roundToInt().coerceIn(if (isTv) 24 else 60, 240)
        }

    /** The mode with the most pictures a second that has as many pixels as now. */
    fun fastest(): Display.Mode? {
        val display = display() ?: return null
        val now = display.mode
        return display.supportedModes.filter { it.physicalWidth == now.physicalWidth && it.physicalHeight == now.physicalHeight }.maxByOrNull { it.refreshRate } ?: now
    }

    private fun display() = context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
}
