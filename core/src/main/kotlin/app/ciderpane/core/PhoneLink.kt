package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.FileSink
import app.ciderpane.link.FileToSend
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.PairingFailed
import app.ciderpane.link.Reach
import app.ciderpane.link.Viewer
import app.ciderpane.link.WrongDevice
import dev.sebastiano.geppetto.session.engine.DecodeStallDetector
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A connection to one paired phone that lasts until the user closes it: when it is lost, it is opened again.
 *
 * Input goes to the phone while its screen is on this one, and nowhere otherwise.
 */
class PhoneLink(
    private val phone: Device,
    private val identity: Identity,
    private val me: Message.Hello,
    /** What to ask for, given how near the phone is. */
    private val request: (Reach) -> Message.Open,
    decoder: (DecoderEvents) -> PictureDecoder,
    private val speaker: Speaker,
    /** Looks for the phone with this key on the network, for when it is at none of its known addresses. */
    private val find: suspend (key: String) -> List<Address> = { emptyList() },
    private val onHello: (Message.Hello) -> Unit = {},
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    /** Why a connection ended, in words for the user. */
    private class End(val words: String, val canRetry: Boolean)

    private class EndedByPhone(val end: End) : Exception(end.words)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _stream = MutableStateFlow<Message.Stream?>(null)

    /** The shape of the picture. It changes when the phone is folded or turned, and stays while reconnecting. */
    val stream: StateFlow<Message.Stream?> = _stream.asStateFlow()

    private val _viewer = MutableStateFlow<Viewer?>(null)

    /** The live connection, or null between connections. */
    val viewer: StateFlow<Viewer?> = _viewer.asStateFlow()

    private val _clipboard = Channel<String>(Channel.CONFLATED)

    /** What is copied on the phone. */
    val clipboard = _clipboard.receiveAsFlow()

    /** Files that the phone sends. */
    class Incoming(val files: Message.Files, val stop: () -> Unit)

    /** Takes them in. See [app.ciderpane.link.FileMover]. */
    @Volatile
    var receiver: (Incoming) -> FileSink = { throw FilesFailed("Files can't be sent there.") }

    private val lock = Any()
    private val stall = DecodeStallDetector()
    private var lastAsked: TimeMark? = null

    @Volatile
    private var onPicture: () -> Unit = {}

    @Volatile
    private var connected: Viewer? = null

    private val decoder = decoder(object : DecoderEvents {
        override fun decoded(rtpTimestamp: Long) {
            synchronized(lock) { stall.noteDelivered() }
            onPicture()
        }

        override fun failed(error: Throwable) {
            log("the decoder failed: $error")
            synchronized(lock) { stall.forgetPending() }
            askForKeyframe()
        }
    })

    private val running = scope.launch { run() }

    override fun close() {
        running.invokeOnCompletion {
            decoder.close()
            speaker.close()
            scope.cancel()
        }
        running.cancel()
    }

    suspend fun closeAndWait() {
        close()
        running.join()
    }

    // Input

    fun touch(finger: Int, phase: Message.Touch.Phase, x: Float, y: Float) = send { Message.Touch(it, finger, phase, x, y) }

    fun scroll(x: Float, y: Float, dx: Float, dy: Float) = send { Message.Scroll(it, x, y, dx, dy) }

    fun key(usage: Int, isDown: Boolean, modifiers: Int) = send { Message.Key(usage, isDown, modifiers) }

    fun action(action: String) = send { Message.Action(action) }

    fun copy(text: String) = send { Message.Clipboard(text) }

    /** Sends files, and returns once the phone has them all. Throws [FilesFailed]. */
    suspend fun send(files: List<FileToSend>, use: Message.Files.Use, progress: (Long) -> Unit = {}) {
        val viewer = _viewer.value ?: throw FilesFailed("The phone isn't connected.")
        if ("files" !in viewer.host.abilities) throw FilesFailed("Update Ciderpane on the phone to send files to it.")
        runInterruptible(Dispatchers.IO) { viewer.files.send(files, use, progress) }
    }

    private fun send(message: (stream: Int) -> Message) {
        val viewer = _viewer.value ?: return
        viewer.send(message(_stream.value?.number ?: return))
    }

    // The connection

    private suspend fun run() {
        val retries = RetryPolicy()
        while (true) {
            val started = TimeSource.Monotonic.markNow()
            var liveSince: TimeMark? = null
            val end = attempt { liveSince = TimeSource.Monotonic.markNow() }
            val pause = retries.next(end.canRetry, liveSince?.elapsedNow(), started.elapsedNow())
            log("phone session ended: ${end.words} ${pause?.let { "trying again in $it" } ?: "not trying again"}")
            if (pause == null) {
                _state.value = LinkState.Ended(null, needsPassword = false, end.words)
                return
            }
            _state.value = LinkState.Reconnecting(null)
            delay(pause)
        }
    }

    private suspend fun attempt(onLive: () -> Unit): End {
        val viewer = try {
            connect() ?: return End(NO_ANSWER, canRetry = true)
        } catch (_: WrongDevice) {
            return End("Another device answered at this phone's address.", canRetry = true)
        }
        if (viewer.host.paired != true) {
            viewer.close()
            return End("This phone doesn't know this computer anymore. Add it again to pair them.", canRetry = false)
        }
        try {
            log("found the phone at its ${viewer.address.reach} address")
            onHello(viewer.host)
            if (_state.value !is LinkState.Reconnecting) _state.value = LinkState.StartingPicture
            decoder.restart()
            synchronized(lock) { stall.forgetPending() }
            var isLive = false
            onPicture = {
                val shape = _stream.value
                if (!isLive && shape != null) {
                    isLive = true
                    onLive()
                    _viewer.value = viewer
                }
                if (shape != null) _state.value = LinkState.Live(shape.width, shape.height)
            }
            connected = viewer
            viewer.files.receiver = { files -> receiver(Incoming(files) { viewer.files.stopReceiving(files.id) }) }
            viewer.send(request(viewer.address.reach))
            viewer.receiveEach(::receive)
        } catch (failure: CancellationException) {
            throw failure
        } catch (ended: EndedByPhone) {
            return ended.end
        } catch (failure: Exception) {
            log("lost the phone: $failure")
            return End("The connection to the phone was lost.", canRetry = true)
        } finally {
            onPicture = {}
            connected = null
            _viewer.value = null
            viewer.close()
        }
    }

    /** At the addresses it is known by, or else wherever the network says it is. */
    private suspend fun connect(): Viewer? {
        val key = checkNotNull(phone.key) { "a phone without its key" }
        var wrong: WrongDevice? = null
        suspend fun at(addresses: List<Address>): Viewer? = if (addresses.isEmpty()) null else withTimeoutOrNull(CONNECT_MS) {
            try {
                Viewer.connect(addresses, identity, me, key)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: WrongDevice) {
                wrong = failure
                null
            } catch (failure: Exception) {
                log("no phone there: $failure")
                null
            }
        }
        val known = (phone.addresses + phone.learned).distinct()
        return at(known) ?: at(find(key) - known.toSet()) ?: wrong?.let { throw it }
    }

    private fun receive(message: Message) {
        when (message) {
            is Message.Stream -> {
                // What was in the old decoder never comes out.
                synchronized(lock) { stall.forgetPending() }
                _stream.value = message
            }
            is Message.Picture -> show(message)
            is Message.Sound -> speaker.play(message.data, (message.timeUs * SAMPLES_PER_SECOND / 1_000_000).toUInt())
            is Message.Clipboard -> _clipboard.trySend(message.text)
            is Message.Notice -> throw EndedByPhone(
                when (message.notice) {
                    Message.Notice.TAKEN_OVER -> End("${message.detail ?: "Another device"} is viewing this phone now.", canRetry = false)
                    Message.Notice.STOPPED -> End("The phone ended the connection.", canRetry = false)
                    Message.Notice.REMOVED -> End("This computer was removed on the phone. Add the phone again to pair them.", canRetry = false)
                    Message.Notice.CANNOT_SHARE -> End(message.detail ?: "The phone can't share its screen now.", canRetry = true)
                    else -> return
                },
            )
            else -> {}
        }
    }

    private fun show(picture: Message.Picture) {
        val shape = _stream.value?.takeIf { it.number == picture.stream } ?: return
        // Counted first, because a fast decoder can answer before decode returns.
        synchronized(lock) { stall.noteSubmitted() }
        if (!decoder.decode(picture.data, picture.timeUs, picture.isKeyframe, shape.width, shape.height)) {
            synchronized(lock) { stall.noteRefused() }
            askForKeyframe()
        } else if (synchronized(lock) { stall.isStalled(TimeSource.Monotonic.markNow()) }) {
            log("the decoder stalled; starting it again")
            synchronized(lock) { stall.forgetPending() }
            decoder.restart()
            askForKeyframe()
        }
    }

    /** At most twice a second: each one is large, and the first is already on its way. */
    private fun askForKeyframe() {
        synchronized(lock) {
            if (lastAsked?.let { it.elapsedNow().inWholeMilliseconds < 500 } == true) return
            lastAsked = TimeSource.Monotonic.markNow()
        }
        // Also before the first picture is out: opening a decoder can take longer than its queue lasts.
        connected?.send(Message.Keyframe)
    }

    private companion object {
        const val CONNECT_MS = 8_000L
        const val SAMPLES_PER_SECOND = 48_000
        const val NO_ANSWER = "The phone didn't answer. Check that it's on and that “Share this phone” is turned on in Ciderpane there."
    }
}

/** Makes a phone and this device known to each other. Both screens show the same digits, and the user confirms them on both. */
class PhonePairing(
    private val addresses: List<Address>,
    private val identity: Identity,
    private val me: Message.Hello,
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    sealed interface State {
        data object Connecting : State

        data class Compare(val name: String, val digits: String, val isConfirmed: Boolean) : State

        data class Paired(val phone: Device) : State

        data class Failed(val words: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Connecting)
    val state: StateFlow<State> = _state.asStateFlow()
    private val confirmed = CompletableDeferred<Unit>()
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
                        PairingFailed.Why.NotOpen -> "Open “Share this phone” in Ciderpane on the phone, then try again."
                        PairingFailed.Why.Busy -> "The phone is already pairing with a device. Try again in a moment."
                        PairingFailed.Why.Declined -> "The phone declined."
                        PairingFailed.Why.Tampered -> "Something between this computer and the phone changed the pairing. Try again on a network you trust."
                        PairingFailed.Why.Wrong, PairingFailed.Why.Locked -> "That isn't the phone's PIN."
                    },
                )
            } catch (failure: Exception) {
                log("pairing failed: $failure")
                State.Failed("The connection to the phone was lost.")
            }
        }
    }

    private suspend fun pair(): State {
        val viewer = withTimeoutOrNull(8_000) {
            try {
                Viewer.connect(addresses, identity, me, key = null)
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                log("no phone to pair with: $failure")
                null
            }
        } ?: return State.Failed("No phone answered there. Check that “Share this phone” is turned on in Ciderpane on the phone.")
        try {
            val name = viewer.host.name.filterNot(Char::isISOControl).trim().take(60).ifEmpty { "Phone" }
            val key = viewer.pair { digits -> _state.value = State.Compare(name, digits, confirmed.isCompleted) }
            // The phone has said yes. Only the user can say that it was this phone.
            confirmed.await()
            return State.Paired(Device(kind = Kind.Phone, name = name, addresses = listOf(viewer.address), key = key))
        } finally {
            viewer.close()
        }
    }

    /** The user says that both screens show the same digits. */
    fun confirm() {
        confirmed.complete(Unit)
        val now = _state.value
        if (now is State.Compare) _state.compareAndSet(now, now.copy(isConfirmed = true))
    }

    override fun close() = scope.cancel()
}
