package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.PairingFailed
import app.ciderpane.link.PairingFailed.Why
import app.ciderpane.link.PinBook
import app.ciderpane.link.Viewer
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val Viewer.phoneName get() = host.name.filterNot(Char::isISOControl).trim().take(60).ifEmpty { "Phone" }

private val Viewer.phone get() = Device(kind = Kind.Phone, name = phoneName, addresses = listOf(address), key = hostKey)

/**
 * Makes a phone and this device known to each other, from here. With the PIN that is set on the phone, nobody has to be
 * there. Without one, both screens show the same digits, and the user confirms them on both.
 */
class PhonePairing(
    private val addresses: List<Address>,
    private val identity: Identity,
    private val me: Message.Hello,
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    sealed interface State {
        data object Connecting : State

        /** [problem] is what was wrong with the last one. */
        data class NeedsPin(val name: String, val problem: String? = null, val isChecking: Boolean = false) : State

        data class Compare(val name: String, val digits: String, val isConfirmed: Boolean) : State

        data class Paired(val phone: Device) : State

        data class Failed(val words: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Connecting)
    val state: StateFlow<State> = _state.asStateFlow()
    private val confirmed = CompletableDeferred<Unit>()
    private val pins = Channel<String>(Channel.CONFLATED)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            _state.value = try {
                pair()
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: PairingFailed) {
                State.Failed(
                    when (failure.why) {
                        Why.NotOpen -> "Open “Share this phone” in Ciderpane on the phone, then try again."
                        Why.Busy -> "The phone is already pairing with a device. Try again in a moment."
                        Why.Declined -> "The phone declined."
                        Why.Tampered -> "Something between this computer and the phone changed the pairing. Try again on a network you trust."
                        Why.Wrong, Why.Locked -> "There were too many wrong PINs. Set the phone's PIN again on the phone, or scan the code."
                    },
                )
            } catch (failure: Exception) {
                log("pairing failed: $failure")
                State.Failed("The connection to the phone was lost.")
            }
        }
    }

    private suspend fun connect(): Viewer? = withTimeoutOrNull(8_000) {
        try {
            Viewer.connect(addresses, identity, me, key = null)
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Exception) {
            log("no phone to pair with: $failure")
            null
        }
    }

    private suspend fun pair(): State {
        val viewer = connect() ?: return State.Failed("No phone answered there. Check that “Share this phone” is turned on in Ciderpane on the phone.")
        try {
            if (viewer.host.pin) return pairByPin(viewer)
            viewer.pair { digits -> _state.value = State.Compare(viewer.phoneName, digits, confirmed.isCompleted) }
            // The phone has said yes. Only the user can say that it was this phone.
            confirmed.await()
            return State.Paired(viewer.phone)
        } finally {
            viewer.close()
        }
    }

    private suspend fun pairByPin(first: Viewer): State {
        var viewer = first
        val name = first.phoneName
        var problem: String? = null
        try {
            while (true) {
                _state.value = State.NeedsPin(name, problem)
                val pin = pins.receive()
                _state.value = State.NeedsPin(name, problem, isChecking = true)
                try {
                    try {
                        viewer.pair(pin)
                    } catch (failure: IOException) {
                        // The phone doesn't wait forever for someone to type.
                        log("connecting again for the PIN: $failure")
                        viewer.close()
                        viewer = connect() ?: throw failure
                        viewer.pair(pin)
                    }
                    return State.Paired(viewer.phone)
                } catch (failure: PairingFailed) {
                    if (failure.why != Why.Wrong || failure.left == 0) throw failure
                    problem = "That isn't the PIN of this phone. ${failure.left} more ${if (failure.left == 1) "try" else "tries"}."
                }
            }
        } finally {
            viewer.close()
        }
    }

    /** What the user typed as the phone's PIN. */
    fun enter(pin: String) {
        pins.trySend(pin)
    }

    /** The user says that both screens show the same digits. */
    fun confirm() {
        confirmed.complete(Unit)
        val now = _state.value
        if (now is State.Compare) _state.compareAndSet(now, now.copy(isConfirmed = true))
    }

    override fun close() = scope.cancel()
}

/** Where a phone may be. */
data class PhonePlace(val addresses: List<Address>, val key: String?)

/**
 * Lets phones pair with this computer from their side: it stays connected to each one nearby, so that scanning the code
 * here, or typing this computer's PIN on the phone, is answered at once. It listens nowhere, so no firewall has to be asked.
 */
class PhoneWaiting(
    private val identity: Identity,
    private val me: () -> Message.Hello,
    private val pin: PinBook,
    private val isKnown: (key: String) -> Boolean,
    private val log: (String) -> Unit = {},
) {
    /** Runs until it is canceled. [code] is what this screen shows. */
    suspend fun run(places: () -> List<PhonePlace>, code: () -> String?, onPaired: (Device) -> Unit): Nothing = coroutineScope {
        val visits = HashMap<PhonePlace, Job>()
        val pauses = ConcurrentHashMap<PhonePlace, TimeMark>()
        while (true) {
            for (place in places()) {
                if (visits[place]?.isActive == true || pauses[place]?.hasNotPassedNow() == true) continue
                visits[place] = launch(Dispatchers.Default) {
                    val pause = try {
                        val phone = visit(place, code)
                        if (phone != null) onPaired(phone)
                        if (phone == null) 10.minutes else 5.seconds
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        log("can't wait at a phone: $failure")
                        3.seconds
                    }
                    pauses[place] = TimeSource.Monotonic.markNow() + pause
                }
            }
            delay(300)
        }
        @Suppress("UNREACHABLE_CODE") error("never")
    }

    /** The phone, once it has paired. Null when there is nothing to pair, as both know each other. */
    private suspend fun visit(place: PhonePlace, code: () -> String?): Device? {
        val viewer = withTimeoutOrNull(8_000) { Viewer.connect(place.addresses, identity, me(), place.key) } ?: throw IOException("no answer")
        try {
            if (viewer.host.paired == true && isKnown(viewer.hostKey)) return null
            viewer.waitToBePaired(pin, code)
            return viewer.phone
        } finally {
            viewer.close()
        }
    }
}
