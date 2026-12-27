package app.ciderpane.android.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.InetAddress
import java.net.NetworkInterface
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/** Where this phone's own Wireless debugging listens. The port is another one each time, and only announced on the network. */
object WirelessDebugging {
    /** While its page with the code is open. */
    fun pairingPorts(context: Context): Flow<Int> = ports(context, "_adb-tls-pairing._tcp")

    /** While Wireless debugging is on. */
    fun ports(context: Context): Flow<Int> = ports(context, "_adb-tls-connect._tcp")

    /** Every address this phone has now. */
    fun ownAddresses(): List<InetAddress> = NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp }.flatMap { it.inetAddresses.toList() }

    @Suppress("DEPRECATION") // What replaces it needs Android 14.
    private fun ports(context: Context, type: String): Flow<Int> = callbackFlow {
        val manager = context.getSystemService(NsdManager::class.java)
        val waiting = ArrayDeque<NsdServiceInfo>()
        var isResolving = false

        // Android resolves one at a time.
        fun resolveNext() {
            val service = synchronized(waiting) {
                if (isResolving) return
                waiting.removeFirstOrNull()?.also { isResolving = true } ?: return
            }
            fun done() {
                synchronized(waiting) { isResolving = false }
                resolveNext()
            }
            manager.resolveService(service, object : NsdManager.ResolveListener {
                override fun onServiceResolved(found: NsdServiceInfo) {
                    // Other phones on the network announce theirs too.
                    if (found.host in ownAddresses()) trySendBlocking(found.port)
                    done()
                }

                override fun onResolveFailed(failed: NsdServiceInfo, error: Int) = done()
            })
        }
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                synchronized(waiting) { waiting += service }
                resolveNext()
            }

            override fun onServiceLost(service: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                close()
            }

            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        manager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose { runCatching { manager.stopServiceDiscovery(listener) } }
    }
}
