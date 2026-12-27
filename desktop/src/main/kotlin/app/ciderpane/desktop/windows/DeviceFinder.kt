package app.ciderpane.desktop.windows

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.Memory
import app.ciderpane.core.Kind
import app.ciderpane.link.Address
import java.io.File
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Optional
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * A Mac, or a device with Ciderpane, and every host it answers at, nearest first. [address] is where it is on this network, if that is
 * known, and [id] what a device with Ciderpane says it is, which only pairing proves.
 */
data class FoundDevice(val name: String, val hosts: List<String>, val address: String? = null, val id: String? = null) {
    constructor(name: String, host: String, address: String? = null) : this(name, listOf(host), address)
}

/** Finds devices that share their screen: on this network, and among the user's own Tailscale devices. */
object DeviceFinder {
    suspend fun find(kind: Kind): List<FoundDevice> = if (kind.isLinked) findLinked() else findMacs()

    private suspend fun findLinked(): List<FoundDevice> = coroutineScope {
        val nearby = async { runCatching { nearbyLinked() }.getOrDefault(emptyList()) }
        val tailscale = async {
            runCatching { tailscale("android", "windows").map { async { it.takeIf { answers(it.hosts.first(), Kind.Phone.usualPort) } } }.awaitAll().filterNotNull() }.getOrDefault(emptyList())
        }
        merge(tailscale.await(), nearby.await())
    }

    /** Where the device with this [id] is on this network now. */
    suspend fun addressesOf(id: String): List<Address> =
        runCatching { nearbyLinked() }.getOrDefault(emptyList()).filter { it.id == id }.flatMap { it.hosts }.mapNotNull { Address.parse(it, Kind.Phone.usualPort) }

    private suspend fun answers(host: String, port: Int) = withContext(Dispatchers.IO) {
        runCatching { Socket().use { it.connect(InetSocketAddress(host, port), 800) } }.isSuccess
    }

    private suspend fun findMacs(): List<FoundDevice> = coroutineScope {
        val nearby = async { runCatching { nearby() }.getOrDefault(emptyList()) }
        val tailscale = async { runCatching { tailscale("macOS") }.getOrDefault(emptyList()) }
        merge(tailscale.await(), nearby.await())
    }

    /** A device found both ways is one device: with its own name and both addresses, as the Tailscale one also works away from home. */
    internal fun merge(tailscale: List<FoundDevice>, nearby: List<FoundDevice>): List<FoundDevice> {
        fun FoundDevice.key() = name.lowercase().filter(Char::isLetterOrDigit)
        fun same(a: FoundDevice, b: FoundDevice) = a.key() == b.key() || (a.address != null && a.address == b.address)
        val named = tailscale.map { mac -> nearby.find { same(it, mac) }?.let { mac.copy(name = it.name, hosts = it.hosts + mac.hosts, id = it.id) } ?: mac }
        return named + nearby.filter { mac -> tailscale.none { same(it, mac) } }
    }

    private suspend fun tailscale(vararg systems: String): List<FoundDevice> = withContext(Dispatchers.IO) {
        val program = File(System.getenv("ProgramFiles") ?: "C:/Program Files", "Tailscale/tailscale.exe")
        if (!program.exists()) return@withContext emptyList()
        val process = ProcessBuilder(program.path, "status", "--json").redirectErrorStream(false).start()
        val text = process.inputStream.bufferedReader().readText()
        process.waitFor(3, TimeUnit.SECONDS)
        systems.flatMap { parseTailscale(text, it) }
    }

    internal fun parseTailscale(text: String, system: String = "macOS"): List<FoundDevice> {
        val peers = Json.parseToJsonElement(text).jsonObject["Peer"] as? JsonObject ?: return emptyList()
        return peers.values.map { it.jsonObject }
            .filter { it["OS"]?.jsonPrimitive?.content == system && it["Online"]?.jsonPrimitive?.booleanOrNull == true }
            .mapNotNull { peer ->
                val address = peer["TailscaleIPs"]?.jsonArray?.firstOrNull()?.jsonPrimitive?.content ?: return@mapNotNull null
                val direct = peer["CurAddr"]?.jsonPrimitive?.content?.substringBeforeLast(':')?.takeIf { it.isNotEmpty() }
                FoundDevice(peer["HostName"]?.jsonPrimitive?.content ?: address, address, direct)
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
        fun DnsServiceResolve(request: ResolveRequest, cancel: Pointer): Int
        fun DnsServiceResolveCancel(cancel: Pointer): Int
        fun DnsServiceFreeInstance(instance: Pointer)
    }

    @Structure.FieldOrder("version", "interfaceIndex", "queryName", "callback", "context")
    class ResolveRequest : Structure() {
        @JvmField var version = 1
        @JvmField var interfaceIndex = 0
        @JvmField var queryName: WString? = null
        @JvmField var callback: ResolveCallback? = null
        @JvmField var context: Pointer? = null
    }

    fun interface ResolveCallback : Callback {
        fun invoke(status: Int, context: Pointer?, instance: Pointer?)
    }

    private val api by lazy { Native.load("dnsapi", DnsApi::class.java) }

    /** What a service says about itself. */
    internal class Service(val address: String?, val port: Int, val properties: Map<String, String>)

    private suspend fun nearbyLinked(): List<FoundDevice> = coroutineScope {
        browse(LINKED).keys.map { name -> async { name to withTimeoutOrNull(1500) { resolve("$name.$LINKED") } } }.awaitAll().mapNotNull { (name, service) ->
            val address = service?.address ?: return@mapNotNull null
            FoundDevice(service.properties["name"] ?: name, Address(address, service.port).text(Kind.Phone.usualPort), address).copy(id = service.properties["id"])
        }.distinctBy { it.id ?: it.name }
    }

    /** Asks the service called [fullName] where it is. */
    internal suspend fun resolve(fullName: String): Service = suspendCancellableCoroutine { waiting ->
        val cancel = Memory(16).apply { clear() }
        // Kept until it was called, or the garbage collector would take it from under Windows.
        var kept: Any? = null
        val callback = ResolveCallback { status, _, instance ->
            val service = instance?.takeIf { status == 0 }?.let(::readService)
            instance?.let(api::DnsServiceFreeInstance)
            if (waiting.isActive) if (service != null) waiting.resume(service) else waiting.resumeWithException(IOException("no answer: $status"))
            pending -= kept!!
        }
        val request = ResolveRequest().apply {
            queryName = WString(fullName)
            this.callback = callback
        }
        kept = Triple(callback, request, cancel).also { pending += it }
        val started = api.DnsServiceResolve(request, cancel)
        if (started != DNS_REQUEST_PENDING) {
            pending -= kept
            waiting.resumeWithException(IOException("can't ask: $started"))
        } else {
            waiting.invokeOnCancellation { api.DnsServiceResolveCancel(cancel) }
        }
    }

    private val pending: MutableSet<Any> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** A DNS_SERVICE_INSTANCE: name, host, IPv4, IPv6, port, priority, weight, then the count, names and values of its properties. */
    internal fun readService(instance: Pointer): Service {
        val bytes = instance.getPointer(16)?.getByteArray(0, 4)
        val count = instance.getInt(40)
        val names = if (count == 0) null else instance.getPointer(48)
        val values = if (count == 0) null else instance.getPointer(56)
        val properties = (0 until count).mapNotNull { at ->
            val name = names?.getPointer(at * 8L)?.getWideString(0) ?: return@mapNotNull null
            name to (values?.getPointer(at * 8L)?.getWideString(0) ?: "")
        }.toMap()
        return Service(bytes?.joinToString(".") { "${it.toInt() and 0xFF}" }, instance.getShort(32).toInt() and 0xFFFF, properties)
    }

    private suspend fun nearby(): List<FoundDevice> = coroutineScope {
        browse("_rfb._tcp.local").map { (name, target) ->
            async {
                // A Mac's name on the network is its own name with dashes, unless the answer says otherwise.
                val host = target ?: (name.replace(Regex("[^A-Za-z0-9-]+"), "-") + ".local")
                FoundDevice(name, host, runCatching { runInterruptible(Dispatchers.IO) { Inet4Address.getByName(host).hostAddress } }.getOrNull())
            }
        }.awaitAll()
    }

    /** The names of every such service around, each with its host if the answer had that. */
    internal suspend fun browse(service: String): Map<String, String?> = withContext(Dispatchers.IO) {
        val found = java.util.concurrent.ConcurrentHashMap<String, Optional<String>>()
        val callback = BrowseCallback { status, _, first ->
            if (first != null) {
                if (status == 0) readRecords(first, service).forEach { (name, target) -> found[name] = Optional.ofNullable(target) }
                api.DnsFree(first, 1)
            }
        }
        val request = BrowseRequest().apply {
            queryName = WString(service)
            this.callback = callback
        }
        val cancel = Memory(16).apply { clear() }
        if (api.DnsServiceBrowse(request, cancel) != DNS_REQUEST_PENDING) return@withContext emptyMap()
        try {
            delay(1500)
        } finally {
            api.DnsServiceBrowseCancel(cancel)
        }
        found.mapValues { it.value.orElse(null) }
    }

    /** Walks a list of DNS_RECORDW: next, name, type, length, flags, lifetime, reserved, then the data. */
    private fun readRecords(first: Pointer, service: String): List<Pair<String, String?>> {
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
        return names.map { it.substringBefore(".$service") to target }
    }

    private const val LINKED = "_ciderpane._tcp.local"
    private const val DNS_REQUEST_PENDING = 9506
    private const val DNS_TYPE_PTR = 12
    private const val DNS_TYPE_SRV = 33
}
