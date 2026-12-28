package app.ciderpane.link

import java.io.Closeable
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** The viewing end of the link, connected and past its first message. */
class Viewer private constructor(private val connection: Connection, private val own: String, val address: Address, val host: Message.Hello) : Closeable {
    /** Who the other device is. */
    val hostKey: String get() = connection.peer
    val protection: String get() = connection.protection

    val files = FileMover(connection)

    fun send(message: Message) = connection.send(message)

    /** The next message. Blocks, and throws when the connection is lost. */
    fun receive(): Message {
        while (true) {
            val message = connection.receive()
            if (message is Message.Ping) {
                if (!message.isAnswer) connection.send(message.copy(isAnswer = true))
                continue
            }
            if (files.receive(message)) continue
            return message
        }
    }

    /** Hands every message to [handle] until the connection is lost, which throws. Cancelling closes it. */
    suspend fun receiveEach(handle: (Message) -> Unit): Nothing =
        blocking<Nothing>(this) {
            try {
                while (true) handle(receive())
            } finally {
                files.close()
            }
            @Suppress("UNREACHABLE_CODE") error("never")
        }

    /**
     * Asks to be let in. [show] gets the digits, which the person compares with those on the other device and accepts there.
     * Returns the other device's key, to keep only once the person has said here too that the digits are the same.
     */
    suspend fun pair(show: (String) -> Unit): String = blocking(this) {
        val number = Pairing.number()
        var theirs: ByteArray? = null
        var isAllowed = false
        connection.setPatience(PAIRING_MS)
        connection.send(Message.Pair(Message.Pair.Step.Ask, Pairing.commitment(number).toHex()))
        while (!isAllowed) {
            val answer = receive() as? Message.Pair ?: continue
            when (answer.step) {
                Message.Pair.Step.Number -> {
                    val given = runCatching { answer.number!!.fromHex() }.getOrNull()
                    if (theirs != null || given?.size != 32) throw PairingFailed(PairingFailed.Why.Tampered)
                    theirs = given
                    connection.send(Message.Pair(Message.Pair.Step.Reveal, number.toHex()))
                    show(Pairing.digits(viewer = own, host = hostKey, viewerNumber = number, hostNumber = given))
                }
                Message.Pair.Step.Allowed -> {
                    if (theirs == null) throw PairingFailed(PairingFailed.Why.Tampered)
                    isAllowed = true
                }
                Message.Pair.Step.Declined -> throw PairingFailed(PairingFailed.Why.Declined)
                Message.Pair.Step.Closed -> throw PairingFailed(PairingFailed.Why.NotOpen)
                Message.Pair.Step.Busy -> throw PairingFailed(PairingFailed.Why.Busy)
                else -> throw PairingFailed(PairingFailed.Why.Tampered)
            }
        }
        hostKey
    }

    private fun answer(): Message.Pair {
        while (true) (receive() as? Message.Pair)?.let { return it }
    }

    /** Pairs with the [secret] of the other device: its PIN, or the code that it shows. Throws [PairingFailed]; after a wrong one, it may be tried again. */
    suspend fun pair(secret: String, method: Message.Pair.Method = Message.Pair.Method.Pin): Unit = blocking(this) {
        connection.setPatience(PAIRING_MS)
        SecretPairing(own, hostKey, connection::send, ::answer).prove(method, secret)
    }

    /** Waits until someone at the other device pairs with this one, by scanning the [code] or typing the PIN. */
    suspend fun waitToBePaired(pin: PinBook?, code: () -> String?): Unit = blocking(this) {
        connection.setPatience(WAITING_MS)
        connection.send(Message.Pair(Message.Pair.Step.Wait))
        while (true) {
            val first = answer()
            if (first.step == Message.Pair.Step.Busy) throw PairingFailed(PairingFailed.Why.Busy)
            if (first.step != Message.Pair.Step.Prove) throw PairingFailed(PairingFailed.Why.Tampered)
            if (!SecretPairing(own, hostKey, connection::send, ::answer).hold(first, pin, code()) {}) continue
            // The other device has saved this one.
            if (answer().step == Message.Pair.Step.Allowed) break
        }
    }

    override fun close() = connection.end(Message.Close)

    companion object {
        private const val PAIRING_MS = 120_000
        private const val WAITING_MS = 70_000

        /** Connects to the first of [addresses] where the device with this [key] answers. Without a [key], any device does. */
        suspend fun connect(addresses: List<Address>, identity: Identity, me: Message.Hello, key: String?): Viewer = firstToAnswer(
            addresses.nearestFirst(),
            isTelling = { it is WrongDevice },
            discard = { it.connection.close() },
        ) { address ->
            val socket = Socket()
            blocking(socket) {
                val connection = Connection.open(address, identity, key, socket)
                try {
                    connection.send(me)
                    val hello = connection.receive() as? Message.Hello ?: throw BadMessage("no hello")
                    connection.setPatience(SILENCE_MS)
                    Viewer(connection, identity.id, address, hello)
                } catch (failure: Throwable) {
                    connection.close()
                    throw failure
                }
            }
        }
    }
}

/** Both ends say something at least every [PING_MS], so this much silence means that the other end is gone. */
internal const val SILENCE_MS = 10_000
internal const val PING_MS = 2_000L

/** Runs [block], which blocks, on a thread of its own. Cancelling closes [what], which ends it. */
internal suspend fun <T> blocking(what: Closeable, block: () -> T): T = suspendCancellableCoroutine { waiting ->
    waiting.invokeOnCancellation { runCatching { what.close() } }
    thread(name = "link connect", isDaemon = true) {
        val result = runCatching(block)
        if (waiting.isActive) {
            result.onSuccess(waiting::resume).onFailure(waiting::resumeWithException)
        } else {
            runCatching { what.close() }
        }
    }
}
