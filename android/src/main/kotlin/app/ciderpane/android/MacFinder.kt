package app.ciderpane.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class FoundMac(val name: String, val host: String)

/** Macs on this network that share their screen, for as long as someone collects. */
@Suppress("DEPRECATION") // The newer way to resolve needs Android 14.
fun findMacs(context: Context): Flow<List<FoundMac>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val found = LinkedHashMap<String, FoundMac>()
    // Android resolves one service at a time.
    val waiting = Channel<NsdServiceInfo>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(service: NsdServiceInfo) {
            waiting.trySend(service)
        }

        override fun onServiceLost(service: NsdServiceInfo) = Unit
        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
    }
    launch {
        for (service in waiting) {
            val host = withTimeoutOrNull(5000) {
                suspendCancellableCoroutine<String?> { result ->
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            if (result.isActive) result.resume((resolved.host as? Inet4Address)?.hostAddress)
                        }

                        override fun onResolveFailed(failed: NsdServiceInfo, error: Int) {
                            if (result.isActive) result.resume(null)
                        }
                    })
                }
            } ?: continue
            found[service.serviceName] = FoundMac(service.serviceName, host)
            trySend(found.values.toList())
        }
    }
    nsd.discoverServices("_rfb._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}
