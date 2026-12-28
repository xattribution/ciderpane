package app.ciderpane.core

import app.ciderpane.link.Address
import app.ciderpane.link.FileSink
import app.ciderpane.link.FileToSend
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.Identity
import app.ciderpane.link.Message
import app.ciderpane.link.Reach
import app.ciderpane.link.Viewer
import app.ciderpane.link.WrongDevice
import dev.sebastiano.geppetto.session.engine.DecodeStallDetector
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull

/** The other device's pointer, which this one draws. */
data class RemotePointer(
    val shape: Message.Cursor.Shape?,
    val isVisible: Boolean,
    /** Where something over there put it, from 0 to 1. */
    val x: Float,
    val y: Float,
    /** Goes up each time that happens. */
    val moves: Int,
)

/**
 * A connection to one paired phone, PC or TV that lasts until the user closes it: when it is lost, it is opened again.
 *
 * Input goes there while its screen is on this one, and nowhere otherwise.
 */
class DeviceLink(
    private val device: Device,
    private val identity: Identity,
    private val me: Message.Hello,
    /** What to ask for, given how near the device is. */
    private val request: (Reach) -> Message.Open,
    decoder: (DecoderEvents) -> PictureDecoder,
    private val speaker: Speaker,
    /** Looks for the device with this key on the network, for when it is at none of its known addresses. */
    private val find: suspend (key: String) -> List<Address> = { emptyList() },
    private val onHello: (Message.Hello) -> Unit = {},
    private val log: (String) -> Unit = {},
) : AutoCloseable {
    /** Why a connection ended, in words for the user. */
    private class End(val words: String, val canRetry: Boolean)

    private class EndedThere(val end: End) : Exception(end.words)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow<LinkState>(LinkState.Connecting)
    val state: StateFlow<LinkState> = _state.asStateFlow()

    private val _stream = MutableStateFlow<Message.Stream?>(null)

    /** The shape of the picture. It changes when a phone is folded or turned, and stays while reconnecting. */
    val stream: StateFlow<Message.Stream?> = _stream.asStateFlow()

    private val _viewer = MutableStateFlow<Viewer?>(null)

    /** The live connection, or null between connections. */
    val viewer: StateFlow<Viewer?> = _viewer.asStateFlow()

    private val _displays = MutableStateFlow<List<Message.Display>>(emptyList())

    /** The screens it has. */
    val displays: StateFlow<List<Message.Display>> = _displays.asStateFlow()
    private val _display = MutableStateFlow(0)

    /** The one that was asked for, or 0 for its main one. */
    val display: StateFlow<Int> = _display.asStateFlow()

    private val _pointer = MutableStateFlow<RemotePointer?>(null)

    /** Its pointer, if it has one. */
    val pointer: StateFlow<RemotePointer?> = _pointer.asStateFlow()

    private val _blocked = MutableStateFlow<String?>(null)

    /** Why something over there can't be seen or used for now, in words for the user. */
    val blocked: StateFlow<String?> = _blocked.asStateFlow()

    private val the = "the ${device.kind.noun}"
    @Suppress("PropertyName")
    private val The = "The ${device.kind.noun}"

    private val _clipboard = Channel<String>(Channel.CONFLATED)

    /** What is copied on the other device. */
    val clipboard = _clipboard.receiveAsFlow()

    /** Files that the other device sends. */
    class Incoming(val files: Message.Files, val stop: () -> Unit)

    /** Takes them in. See [app.ciderpane.link.FileMover]. */
    @Volatile
    var receiver: (Incoming) -> FileSink = { throw FilesFailed("Files can't be sent there.") }

    private val lock = Any()
    private val stall = DecodeStallDetector(firstThreshold = 5.seconds)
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

    /** Where the mouse is, from 0 to 1, with all [buttons] that are held: see [Message.Pointer]. */
    fun pointer(x: Float, y: Float, buttons: Int) = send { Message.Pointer(it, false, buttons, x, y) }

    /** How far the mouse went, in pixels of the picture. */
    fun pointerBy(dx: Float, dy: Float, buttons: Int) = send { Message.Pointer(it, true, buttons, dx, dy) }

    /** Letters that needn't be on a keyboard. */
    fun text(text: String) = send { Message.Text(text) }

    /** Shows another of its screens. */
    fun show(display: Int) {
        if (_display.value == display) return
        _display.value = display
        ask()
    }

    private val isPaused = MutableStateFlow(false)

    /** Asks for the picture again, for when what was asked for has changed. */
    fun ask() = synchronized(isPaused) {
        isPaused.value = false
        open()
    }

    private fun open() {
        connected?.let { it.send(request(it.address.reach).copy(display = _display.value)) }
    }

    /** Nothing is shown for now: the other device stops sending until [ask]. A connection that is lost meanwhile stays so until then. */
    fun pause() = synchronized(isPaused) {
        isPaused.value = true
        connected?.send(Message.Close) ?: Unit
    }

    /** A whole picture, for a screen that is empty. */
    fun askForPicture() {
        connected?.send(Message.Keyframe)
    }

    fun scroll(x: Float, y: Float, dx: Float, dy: Float) = send { Message.Scroll(it, x, y, dx, dy) }

    fun key(usage: Int, isDown: Boolean, modifiers: Int) = send { Message.Key(usage, isDown, modifiers) }

    fun action(action: String) = send { Message.Action(action) }

    fun copy(text: String) = send { Message.Clipboard(text) }

    /** Sends files, and returns once the other device has them all. Throws [FilesFailed]. */
    suspend fun send(files: List<FileToSend>, use: Message.Files.Use, progress: (Long) -> Unit = {}) {
        val viewer = _viewer.value ?: throw FilesFailed("$The isn't connected.")
        if ("files" !in viewer.host.abilities) throw FilesFailed("Update Ciderpane on $the to send files to it.")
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
            log("session ended: ${end.words} ${pause?.let { "trying again in $it" } ?: "not trying again"}")
            if (pause == null) {
                _state.value = LinkState.Ended(null, needsPassword = false, end.words)
                return
            }
            _state.value = LinkState.Reconnecting(null)
            delay(pause)
            // Nobody is looking. Coming back for a picture now would keep both devices busy for nothing.
            isPaused.first { !it }
        }
    }

    private suspend fun attempt(onLive: () -> Unit): End {
        val viewer = try {
            connect() ?: return End(noAnswer, canRetry = true)
        } catch (_: WrongDevice) {
            return End("Another device answered at this ${device.kind.noun}'s address.", canRetry = true)
        }
        if (viewer.host.paired != true) {
            viewer.close()
            return End("This ${device.kind.noun} doesn't know this device anymore. Add it again to pair them.", canRetry = false)
        }
        try {
            log("found it at its ${viewer.address.reach} address, ${viewer.protection}")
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
            _blocked.value = null
            synchronized(isPaused) { if (!isPaused.value) open() }
            viewer.receiveEach(::receive)
        } catch (failure: CancellationException) {
            throw failure
        } catch (ended: EndedThere) {
            return ended.end
        } catch (failure: Exception) {
            log("lost it: $failure")
            return End("The connection to $the was lost.", canRetry = true)
        } finally {
            onPicture = {}
            connected = null
            _viewer.value = null
            viewer.close()
        }
    }

    /** At the addresses it is known by, or else wherever the network says it is. */
    private suspend fun connect(): Viewer? {
        val key = checkNotNull(device.key) { "a device without its key" }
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
                log("nothing there: $failure")
                null
            }
        }
        val known = (device.addresses + device.learned).distinct()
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
            is Message.Displays -> _displays.value = message.displays
            is Message.Cursor -> if (message.stream == _stream.value?.number) _pointer.update { before ->
                val x = message.x
                val y = message.y
                RemotePointer(
                    message.shape ?: before?.shape, message.isVisible, x ?: before?.x ?: 0.5f, y ?: before?.y ?: 0.5f,
                    (before?.moves ?: 0) + if (x != null && y != null) 1 else 0,
                )
            }
            is Message.Notice -> if (message.notice == Message.Notice.BLOCKED) _blocked.value = message.detail else if (message.notice == Message.Notice.UNBLOCKED) _blocked.value = null else throw EndedThere(
                when (message.notice) {
                    Message.Notice.TAKEN_OVER -> End("${message.detail ?: "Another device"} is viewing this ${device.kind.noun} now.", canRetry = false)
                    Message.Notice.STOPPED -> End("$The ended the connection.", canRetry = false)
                    Message.Notice.REMOVED -> End("This device was removed on $the. Add $the again to pair them.", canRetry = false)
                    Message.Notice.CANNOT_SHARE -> End(message.detail ?: "$The can't share its screen now.", canRetry = true)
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

    private val noAnswer = "$The didn't answer. Check that it's on and that “Share this ${device.kind.noun}” is turned on in Ciderpane there."

    private companion object {
        const val CONNECT_MS = 8_000L
        const val SAMPLES_PER_SECOND = 48_000
    }
}
