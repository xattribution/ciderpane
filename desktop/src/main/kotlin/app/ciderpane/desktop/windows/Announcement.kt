package app.ciderpane.desktop.windows

import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString

/** Tells the network that this PC offers a service, for as long as it is open. Windows itself does the talking. */
class Announcement(service: String, name: String, port: Int, properties: Map<String, String>, private val log: (String) -> Unit) : AutoCloseable {
    private fun interface Registered : Callback {
        fun invoke(status: Int, context: Pointer?, instance: Pointer?)
    }

    private interface DnsApi : Library {
        fun DnsServiceConstructInstance(
            name: WString, host: WString, ip4: Pointer?, ip6: Pointer?, port: Short, priority: Short, weight: Short, count: Int, keys: Pointer, values: Pointer,
        ): Pointer?

        fun DnsServiceRegister(request: Pointer, cancel: Pointer?): Int
        fun DnsServiceDeRegister(request: Pointer, cancel: Pointer?): Int
        fun DnsServiceFreeInstance(instance: Pointer)
    }

    // Kept for as long as Windows may use them.
    private val callback = Registered { status, _, instance ->
        if (status != 0) log("can't be found on the network: $status")
        instance?.let(api::DnsServiceFreeInstance)
    }
    private val texts = properties.flatMap { listOf(it.key, it.value) }.map { text -> Memory((text.length + 1) * 2L).apply { setWideString(0, text) } }
    private val instance: Pointer?
    private val request = Memory(48).apply { clear() }

    init {
        fun list(first: Int) = Memory(8L * maxOf(1, properties.size)).apply { clear(); for (at in 0 until properties.size) setPointer(at * 8L, texts[at * 2 + first]) }
        val host = (System.getenv("COMPUTERNAME") ?: "windows-pc") + ".local"
        // A dot would end the name.
        instance = api.DnsServiceConstructInstance(WString("${name.replace('.', ' ')}.$service.local"), WString(host), null, null, port.toShort(), 0, 0, properties.size, list(0), list(1))
        if (instance != null) {
            request.setInt(0, 1)
            request.setPointer(8, instance)
            request.setPointer(16, com.sun.jna.CallbackReference.getFunctionPointer(callback))
            val started = api.DnsServiceRegister(request, null)
            if (started != PENDING) log("can't be found on the network: $started")
        } else {
            log("can't be found on the network: no name")
        }
    }

    override fun close() {
        if (instance == null) return
        api.DnsServiceDeRegister(request, null)
        // Windows answers on a thread of its own, which needs all of this a little longer.
        kept += this
        java.util.concurrent.CompletableFuture.delayedExecutor(10, java.util.concurrent.TimeUnit.SECONDS).execute { kept -= this }
    }

    private companion object {
        val api: DnsApi by lazy { Native.load("dnsapi", DnsApi::class.java) }
        val kept: MutableSet<Any> = java.util.concurrent.ConcurrentHashMap.newKeySet()
        const val PENDING = 9506
    }
}
