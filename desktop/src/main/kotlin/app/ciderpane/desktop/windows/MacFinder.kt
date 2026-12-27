package app.ciderpane.desktop.windows

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.Memory
import java.io.File
import java.net.Inet4Address
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** A Mac, and every host it answers at, nearest first. [address] is where it is on this network, if that is known. */
data class FoundMac(val name: String, val hosts: List<String>, val address: String? = null) {
    constructor(name: String, host: String, address: String? = null) : this(name, listOf(host), address)
}

/** Finds Macs that share their screen: on this network, and among the user's own Tailscale devices. */
object MacFinder {
    suspend fun find(): List<FoundMac> = coroutineScope {
        val nearby = async { runCatching { nearby() }.getOrDefault(emptyList()) }
        val tailscale = async { runCatching { tailscale() }.getOrDefault(emptyList()) }
        merge(tailscale.await(), nearby.await())
    }

    /** A Mac found both ways is one Mac: with its own name and both addresses, as the Tailscale one also works away from home. */
    internal fun merge(tailscale: List<FoundMac>, nearby: List<FoundMac>): List<FoundMac> {
        fun FoundMac.key() = name.lowercase().filter(Char::isLetterOrDigit)
        fun same(a: FoundMac, b: FoundMac) = a.key() == b.key() || (a.address != null && a.address == b.address)
        val named = tailscale.map { mac -> nearby.find { same(it, mac) }?.let { mac.copy(name = it.name, hosts = it.hosts + mac.hosts) } ?: mac }
        return named + nearby.filter { mac -> tailscale.none { same(it, mac) } }
    }

    private suspend fun tailscale(): List<FoundMac> = withContext(Dispatchers.IO) {
        val program = File(System.getenv("ProgramFiles") ?: "C:/Program Files", "Tailscale/tailscale.exe")
        if (!program.exists()) return@withContext emptyList()
        val process = ProcessBuilder(program.path, "status", "--json").redirectErrorStream(false).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor(3, TimeUnit.SECONDS)
        parseTailscale(text)
    }

    internal fun parseTailscale(text: String): List<FoundMac> {
        val peers = Json.parseToJsonElement(text).jsonObject["Peer"] as? JsonObject ?: return emptyList()
        return peers.values.map { it.jsonObject }
            .filter { it["OS"]?.jsonPrimitive?.content == "macOS" && it["Online"]?.jsonPrimitive?.booleanOrNull == true }
            .mapNotNull { peer ->
                val address = peer["TailscaleIPs"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content ?: return@mapNotNull null
                val direct = peer["CurAddr"]?.jsonPrimitive?.content?.substringBeforeLast(':')?.takeIf { it.isNotEmpty() }
                FoundMac(peer["HostName"]?.jsonPrimitive?.content ?: address, address, direct)
            }
    }

    // Windows' own service discovery. It needs no firewall exception, because Windows does the listening.

    @Structure.FieldOrder("version", "interfaceIndex", "queryName", "callback", "context")
    class BrowseRequest : Structure() {
        @JvmField var version = 1
        @JvmField var interfaceIndex = 0
        @JvmField var queryName: WString? = null
        @JvmField var callback: BrowseCallback? = null
        @JvmField var context: Pointer? = null
    }

    fun interface BrowseCallback : Callback {
        fun invoke(status: Int, context: Pointer?, record: Pointer?)
    }

    private interface DnsApi : Library {
        fun DnsServiceBrowse(request: BrowseRequest, cancel: Pointer): Int
        fun DnsServiceBrowseCancel(cancel: Pointer): Int
        fun DnsFree(data: Pointer, type: Int)
    }

    private suspend fun nearby(): List<FoundMac> = withContext(Dispatchers.IO) {
        val api = Native.load("dnsapi", DnsApi::class.java)
        val found = java.util.concurrent.ConcurrentHashMap<String, FoundMac>()
        val callback = BrowseCallback { status, _, first ->
            if (first != null) {
                if (status == 0) readRecords(first).forEach { found[it.name] = it }
                api.DnsFree(first, 1)
            }
        }
        val request = BrowseRequest().apply {
            queryName = WString("_rfb._tcp.local")
            this.callback = callback
        }
        val cancel = Memory(16).apply { clear() }
        if (api.DnsServiceBrowse(request, cancel) != DNS_REQUEST_PENDING) return@withContext emptyList()
        try {
            delay(1500)
        } finally {
            api.DnsServiceBrowseCancel(cancel)
        }
        found.values.map { mac -> async { mac.copy(address = runCatching { runInterruptible { Inet4Address.getByName(mac.hosts.first()).hostAddress } }.getOrNull()) } }.awaitAll()
    }

    /** Walks a list of DNS_RECORDW: next, name, type, length, flags, lifetime, reserved, then the data. */
    private fun readRecords(first: Pointer): List<FoundMac> {
        val names = ArrayList<String>()
        var target: String? = null
        var record: Pointer? = first
        while (record != null) {
            when (record.getShort(16).toInt()) {
                DNS_TYPE_PTR -> record.getPointer(32)?.getWideString(0)?.let(names::add)
                DNS_TYPE_SRV -> target = record.getPointer(32)?.getWideString(0)
            }
            record = record.getPointer(0)
        }
        return names.map { full ->
            val name = full.substringBefore("._rfb.")
            // A Mac's name on the network is its own name with dashes, unless the answer says otherwise.
            FoundMac(name, target ?: (name.replace(Regex("[^A-Za-z0-9-]+"), "-") + ".local"))
        }
    }

    private const val DNS_REQUEST_PENDING = 9506
    private const val DNS_TYPE_PTR = 12
    private const val DNS_TYPE_SRV = 33
}
