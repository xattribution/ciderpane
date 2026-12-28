package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.firstToAnswer
import app.ciderpane.link.nearestFirst
import dev.sebastiano.geppetto.session.engine.DecodeStallDetector
import dev.sebastiano.geppetto.session.engine.EndReason
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.State
import dev.sebastiano.geppetto.session.transport.Endpoint
import dev.sebastiano.geppetto.session.transport.TransportException
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Decodes the Mac's HEVC pictures and shows them. One for each platform. */
interface PictureDecoder : AutoCloseable {
    /**
     * Takes one Annex B access unit and returns at once. False when it can't be used because the
     * decoder waits for a keyframe.
     */
    fun decode(annexB: ByteArray, rtpTimestamp: Long, isKeyframe: Boolean, width: Int, height: Int): Boolean

    /** Throws away the decoder and what it holds. The next picture it takes is a keyframe. */
    fun restart()
}

/** What a [PictureDecoder] reports, from any thread. */
interface DecoderEvents {
    fun decoded(rtpTimestamp: Long)

    /** The decoder failed and starts again at the next keyframe. */
    fun failed(error: Throwable)
}

/** Plays the Mac's sound. */
interface Speaker : AutoCloseable {
    fun play(packet: ByteArray, timestamp: UInt)
}

sealed interface LinkState {
    data object Connecting : LinkState

    data object SigningIn : LinkState

    data object StartingPicture : LinkState

    /** Someone else is at the Mac. [MacLink.useOwnSession] goes on beside them. */
    data class SomeoneElseSignedIn(val name: String) : LinkState

    data class Live(val width: Int, val height: Int) : LinkState

    /** The connection dropped and is being opened again. The last picture stays on screen. */
    data class Reconnecting(val because: EndReason?) : LinkState

    /** [because] is what a Mac's session said, and null for a phone's. [words] are for the user. */
    data class Ended(val because: EndReason?, val needsPassword: Boolean, val words: String = because?.message().orEmpty()) : LinkState
}

/**
 * A connection to one Mac that lasts until the user closes it: when a session is lost, it opens the
 * next one by itself, at the window's current size.
 *
 * Input goes to whichever session is live, and nowhere while there is none.
 */
class MacLink(
    private val mac: Device,
    private val password: String,
    display: DisplayRequest,
    private val viewerName: String,
    decoder: (DecoderEvents) -> PictureDecoder,
    private val speaker: Speaker,
    private val connector: HighPerformanceSession.Connector = HighPerformanceSession.Connector.direct,
    private val onProved: () -> Unit = {},
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _session = MutableStateFlow<HighPerformanceSession?>(null)

    /** The live session, for input, the clipboard and the cursor. Null between sessions. */
    val session: StateFlow<HighPerformanceSession?> = _session.asStateFlow()

    private val display = MutableStateFlow(display)
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var ownSessionChosen = false

    @Volatile
    private var current: HighPerformanceSession? = null

    private val lock = Any()
    private val stall = DecodeStallDetector(firstThreshold = 5.seconds)

    /** The stream each picture in the decoder came in, by RTP timestamp. Under [lock]. */
    private val inFlight = LinkedHashMap<Long, UInt>()
    private var pictureSize = 0 to 0

    private val decoder: PictureDecoder = decoder(object : DecoderEvents {
        override fun decoded(rtpTimestamp: Long) {
            val ssrc = synchronized(lock) {
                stall.noteDelivered()
                inFlight.remove(rtpTimestamp)
            }
            if (ssrc != null) current?.acknowledge(ssrc, rtpTimestamp.toUInt())
        }

        override fun failed(error: Throwable) {
            log("the decoder failed: $error")
            forgetInFlight()
            current?.requestKeyframe()
        }
    })

    /** Where the current session's Mac was found. */
    @Volatile
    private var foundAt: Address? = null

    private val running: Job = scope.launch { run() }

    init {
        scope.launch {
            // Dragging a window edge gives many sizes a second. The Mac takes about two seconds for each.
            this@MacLink.display.collectLatest { size ->
                delay(RESIZE_SETTLE_MS)
                _session.value?.requestDisplaySize(size.widthPoints, size.heightPoints, size.scale)
            }
        }
    }

    fun resize(size: DisplayRequest) {
        display.value = size
    }

    /** Goes on beside the person who is using the Mac, now and after every reconnect. */
    fun useOwnSession() {
        ownSessionChosen = true
        current?.chooseOwnSession()
    }

    /** Tries again at once, as when the network came back. */
    fun retryNow() {
        wake.trySend(Unit)
    }

    override fun close() {
        if (!running.isActive) {
            finish()
            return
        }
        running.invokeOnCompletion { finish() }
        running.cancel()
    }

    /** Closes, and waits until the Mac has been told. */
    suspend fun closeAndWait() {
        close()
        running.join()
    }

    private fun finish() {
        decoder.close()
        speaker.close()
        scope.cancel()
    }

    private suspend fun run() {
        val retries = RetryPolicy()
        // On another network a home address can belong to a different computer, so one that fails is not the last word.
        val wrong = LinkedHashMap<Address, State.Ended>()
        while (true) {
            val started = TimeSource.Monotonic.markNow()
            var liveSince: TimeMark? = null
            foundAt = null
            var end = attempt(mac.addresses.nearestFirst() - wrong.keys, isFirst = _state.value !is LinkState.Reconnecting) { liveSince = TimeSource.Monotonic.markNow() }
            val at = foundAt
            if (liveSince == null && at != null && end.reason.canBeAnotherComputer) {
                wrong[at] = end
                if (wrong.size < mac.addresses.distinct().size) {
                    log("${at.reach} address: ${end.reason.log}; trying the others")
                    continue
                }
            }
            // What the nearest one said counts, unless one of them knew the user name and only the password was wrong.
            if (liveSince == null) end = wrong.values.find { it.credentialsRejected } ?: wrong.values.firstOrNull() ?: end
            wrong.clear()
            val pause = retries.next(end.canRetry, liveSince?.elapsedNow(), started.elapsedNow())
            log("session ended: ${end.reason.log}; ${pause?.let { "trying again in $it" } ?: "not trying again"}")
            if (pause == null) {
                _state.value = LinkState.Ended(end.reason, needsPassword = end.credentialsRejected)
                return
            }
            _state.value = LinkState.Reconnecting(end.reason)
            withTimeoutOrNull(pause) { wake.receive() }
        }
    }

    /** One session, from its connection to its end. */
    private suspend fun attempt(addresses: List<Address>, isFirst: Boolean, onLive: () -> Unit): State.Ended {
        val size = display.value
        val session = HighPerformanceSession(
            endpoint = addresses.first().endpoint,
            username = mac.username,
            password = password,
            options = HighPerformanceSession.Options(
                pointWidth = size.widthPoints,
                pointHeight = size.heightPoints,
                scale = size.scale,
                viewerName = viewerName,
                requiresProof = mac.hasProvedItself,
                requiresEncryption = true,
            ),
            connector = { _ -> find(addresses) },
            diagnostics = log,
            onSound = speaker::play,
            onPicture = ::show,
        )
        forgetInFlight()
        decoder.restart()
        current = session
        try {
            session.start()
            var isLive = false
            val end = session.state.first { state ->
                when (state) {
                    // While reconnecting, the screen keeps saying so until there is a picture again.
                    State.Connecting -> if (isFirst) _state.value = LinkState.Connecting
                    State.SigningIn -> if (isFirst) _state.value = LinkState.SigningIn
                    State.StartingVideo -> if (isFirst) _state.value = LinkState.StartingPicture
                    is State.SomeoneElseSignedIn ->
                        if (ownSessionChosen) session.chooseOwnSession() else _state.value = LinkState.SomeoneElseSignedIn(state.consoleUser)
                    is State.Streaming -> {
                        if (!isLive) {
                            isLive = true
                            onLive()
                            if (session.macProvedItself) onProved()
                            _session.value = session
                            // The window may have changed while the session was opening.
                            display.value.takeIf { it != size }?.let { session.requestDisplaySize(it.widthPoints, it.heightPoints, it.scale) }
                        }
                        _state.value = LinkState.Live(state.width, state.height)
                    }
                    is State.Ended -> Unit
                }
                state is State.Ended
            }
            return end as State.Ended
        } finally {
            _session.value = null
            // The next session needs the same ports, so this one has to be gone first.
            withContext(NonCancellable) {
                session.close()
                session.awaitClosed()
            }
            current = null
        }
    }

    private suspend fun find(addresses: List<Address>): HighPerformanceSession.Connected {
        val (address, connected) = firstToAnswer(
            addresses,
            isTelling = { it !is TransportException.TimedOut && it !is TransportException.Unreachable },
            discard = { (_, late) -> late.stream.close() },
        ) { it to connector.connect(it.endpoint) }
        foundAt = address
        if (mac.addresses.size > 1) log("found at its ${address.reach} address")
        return connected
    }

    private val Address.endpoint get() = Endpoint(host, port.toUShort())

    /** Whether something else than this Mac may have answered. */
    private val EndReason.canBeAnotherComputer
        get() = when (this) {
            is EndReason.SomeoneElseAtTheMac, EndReason.OwnSessionDeclined, EndReason.HeldByAnotherViewer, EndReason.PortsInUseHere,
            EndReason.CredentialsTooLong, EndReason.Disconnected -> false
            else -> true
        }

    /** One picture, on the engine's own picture thread. */
    private fun show(picture: HighPerformanceSession.Picture) {
        val session = current ?: return
        val timestamp = picture.rtpTimestamp.toLong()
        synchronized(lock) {
            val size = picture.width to picture.height
            if (size != pictureSize) {
                // A new size makes a new decoder, and what was in the old one never comes out.
                pictureSize = size
                inFlight.clear()
                stall.forgetPending()
            }
            inFlight[timestamp] = picture.ssrc
            while (inFlight.size > MAX_IN_FLIGHT) inFlight.remove(inFlight.keys.first())
            // Counted first, because a fast decoder can answer before decode returns.
            stall.noteSubmitted()
        }
        if (!decoder.decode(picture.annexB, timestamp, picture.isKeyframe, picture.width, picture.height)) {
            synchronized(lock) {
                inFlight.remove(timestamp)
                stall.noteRefused()
            }
            session.requestKeyframe()
            return
        }
        val isStalled = synchronized(lock) { stall.isStalled(TimeSource.Monotonic.markNow()) }
        if (isStalled) {
            log("the decoder stalled; starting it again")
            forgetInFlight()
            decoder.restart()
            session.requestKeyframe()
        }
    }

    private fun forgetInFlight() = synchronized(lock) {
        inFlight.clear()
        stall.forgetPending()
    }

    private companion object {
        const val RESIZE_SETTLE_MS = 350L
        const val MAX_IN_FLIGHT = 64
    }
}
