package app.ciderpane.android

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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

    val framesPerSecond: Int
        get() = display()?.supportedModes?.maxOfOrNull { it.refreshRate.roundToInt() }?.coerceIn(60, 120) ?: 60

    private fun display() = context.getSystemService(android.hardware.display.DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
}
