package app.ciderpane.android

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import app.ciderpane.link.Address
import app.ciderpane.core.Kind
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class FoundMac(val name: String, val host: String)

/** A phone, PC or TV that shares its screen with Ciderpane. [key] is who it is. */
data class FoundDevice(val key: String, val name: String, val kind: Kind, val address: Address)

/** What devices with Ciderpane announce on the network. */
const val LINK_SERVICE = "_ciderpane._tcp"

/** Macs on this network that share their screen, for as long as someone collects. */
fun findMacs(context: Context): Flow<List<FoundMac>> = browse(context, "_rfb._tcp").map { all ->
    all.mapNotNull { service -> address(service)?.let { FoundMac(service.serviceName, it) } }
}

/** Phones, PCs and TVs on this network that share their screen. */
fun findDevices(context: Context, ownKey: String): Flow<List<FoundDevice>> = browse(context, LINK_SERVICE).map { all ->
    all.mapNotNull { service ->
        fun said(what: String) = service.attributes[what]?.decodeToString()
        val key = said("id")?.takeIf { it != ownKey } ?: return@mapNotNull null
        val host = address(service) ?: return@mapNotNull null
        val name = (said("name") ?: service.serviceName).filterNot(Char::isISOControl).take(60)
        FoundDevice(key, name, Kind.of(said("kind").orEmpty()), Address(host, service.port))
    }.distinctBy { it.key }.sortedBy { it.name.lowercase() }
}

/** Where the device with this [key] is now, for when it is at none of its known addresses. */
suspend fun addressesOf(context: Context, key: String): List<Address> =
    withTimeoutOrNull(4000) { findDevices(context, "").mapNotNull { all -> all.find { it.key == key } }.first() }?.let { listOf(it.address) }.orEmpty()

@Suppress("DEPRECATION") // The newer way needs Android 14.
private fun address(service: NsdServiceInfo) = (service.host as? Inet4Address)?.hostAddress

@Suppress("DEPRECATION")
private fun browse(context: Context, type: String): Flow<List<NsdServiceInfo>> = callbackFlow {
    val nsd = context.getSystemService(NsdManager::class.java)
    val found = LinkedHashMap<String, NsdServiceInfo>()
    // Android resolves one service at a time.
    val changes = Channel<Pair<NsdServiceInfo, Boolean>>(Channel.UNLIMITED)
    val listener = object : NsdManager.DiscoveryListener {
        override fun onServiceFound(service: NsdServiceInfo) {
            changes.trySend(service to true)
        }

        override fun onServiceLost(service: NsdServiceInfo) {
            changes.trySend(service to false)
        }

        override fun onDiscoveryStarted(type: String) = Unit
        override fun onDiscoveryStopped(type: String) = Unit
        override fun onStartDiscoveryFailed(type: String, error: Int) = Unit
        override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
    }
    trySend(emptyList())
    launch {
        for ((service, isHere) in changes) {
            if (!isHere) {
                if (found.remove(service.serviceName) != null) trySend(found.values.toList())
                continue
            }
            val resolved = resolve(nsd, service) ?: resolve(nsd, service) ?: continue
            found[service.serviceName] = resolved
            trySend(found.values.toList())
        }
    }
    nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
    awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
}

@Suppress("DEPRECATION")
private suspend fun resolve(nsd: NsdManager, service: NsdServiceInfo): NsdServiceInfo? = withTimeoutOrNull(5000) {
    suspendCancellableCoroutine { result ->
        nsd.resolveService(service, object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                if (result.isActive) result.resume(resolved)
            }

            override fun onResolveFailed(failed: NsdServiceInfo, error: Int) {
                if (result.isActive) result.resume(null)
            }
        })
    }
}
