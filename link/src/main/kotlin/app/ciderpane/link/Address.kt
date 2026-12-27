package app.ciderpane.link

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** How far away an address is, nearest first. */
enum class Reach { Local, Tailscale, Remote }

/** One place to look for a device. A device can have several. */
@Serializable
data class Address(val host: String, val port: Int) {
    val reach: Reach
        get() {
            val name = host.lowercase().trimEnd('.').substringBefore('%')
            val v4 = name.split('.').mapNotNull { it.toIntOrNull()?.takeIf { n -> n in 0..255 } }.takeIf { it.size == 4 && name.count { c -> c == '.' } == 3 }
            return when {
                v4 != null -> {
                    val (a, b) = v4
                    when {
                        a == 100 && b in 64..127 -> Reach.Tailscale
                        a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) -> Reach.Local
                        else -> Reach.Remote
                    }
                }
                ':' in name -> when {
                    name.startsWith("fd7a:115c:a1e0") -> Reach.Tailscale
                    name == "::1" || name.startsWith("fc") || name.startsWith("fd") || Regex("^fe[89ab]").containsMatchIn(name) -> Reach.Local
                    else -> Reach.Remote
                }
                name.endsWith(".ts.net") -> Reach.Tailscale
                '.' !in name || LOCAL_ENDINGS.any(name::endsWith) -> Reach.Local
                else -> Reach.Remote
            }
        }

    /** As people type it: with the port only when it isn't the [usualPort]. */
    fun text(usualPort: Int): String = when {
        port == usualPort -> host
        ':' in host -> "[$host]:$port"
        else -> "$host:$port"
    }

    companion object {
        private val LOCAL_ENDINGS = listOf(".local", ".lan", ".home", ".internal", ".home.arpa", ".localdomain")

        /** Reads what someone typed, or null when there is nothing. */
        fun parse(text: String, usualPort: Int): Address? {
            val typed = text.trim()
            fun port(of: String) = of.toIntOrNull()?.takeIf { it in 1..65535 }
            Regex("""\[([^]]+)](?::(\d+))?""").matchEntire(typed)?.let { return Address(it.groupValues[1], port(it.groupValues[2]) ?: usualPort) }
            // Two or more colons are an IPv6 address, not a port.
            val given = if (typed.count { it == ':' } == 1) port(typed.substringAfterLast(':')) else null
            val host = if (given != null) typed.substringBeforeLast(':') else typed
            return if (host.isEmpty()) null else Address(host, given ?: usualPort)
        }
    }
}

/** Nearest first, and otherwise in the order given. */
fun List<Address>.nearestFirst(): List<Address> = distinct().sortedBy { it.reach }

/**
 * Tries each address in turn, and takes the first where [connect] succeeds. The next one starts after
 * [headStart], or at once when one fails, while those before it go on: something asleep can take ten seconds to answer.
 *
 * When all fail, throws the most telling failure: the first that [isTelling], or else the first of all.
 */
suspend fun <T : Any> firstToAnswer(
    addresses: List<Address>,
    headStart: Duration = 250.milliseconds,
    isTelling: (Throwable) -> Boolean = { false },
    discard: suspend (T) -> Unit,
    connect: suspend (Address) -> T,
): T {
    require(addresses.isNotEmpty()) { "no address" }
    val results = Channel<Result<T>>(Channel.UNLIMITED)
    var winner: T? = null
    try {
        return coroutineScope {
            val attempts = ArrayList<Job>()
            val failures = ArrayList<Throwable>()
            fun CoroutineScope.start(address: Address) {
                attempts += launch {
                    val result = try {
                        Result.success(connect(address))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Throwable) {
                        Result.failure(failure)
                    }
                    results.trySend(result)
                }
            }
            while (winner == null) {
                if (attempts.size < addresses.size) start(addresses[attempts.size])
                val result = if (attempts.size < addresses.size) withTimeoutOrNull(headStart) { results.receive() } ?: continue else results.receive()
                result.onSuccess { winner = it }.onFailure { failures += it }
                if (failures.size == addresses.size) throw failures.find(isTelling) ?: failures.first()
            }
            attempts.forEach { it.cancel() }
            winner!!
        }
    } catch (failure: Throwable) {
        winner?.let { withContext(NonCancellable) { discard(it) } }
        throw failure
    } finally {
        // Another may have answered in the same moment.
        results.close()
        withContext(NonCancellable) {
            for (late in results) late.getOrNull()?.let { discard(it) }
        }
    }
}
