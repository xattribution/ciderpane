package app.ciderpane.link

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Optional
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A device that may view this one. */
@Serializable
data class Guest(val key: String, val name: String)

/** Who may view this device, kept in one file. */
class GuestBook(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    // With a file that can't be read, nobody gets in.
    private val _guests = MutableStateFlow(runCatching { json.decodeFromString<List<Guest>>(file.readText()) }.getOrDefault(emptyList()))
    val guests: StateFlow<List<Guest>> = _guests.asStateFlow()

    operator fun contains(key: String) = _guests.value.any { it.key == key }

    fun add(guest: Guest) = store { all -> all.filterNot { it.key == guest.key } + guest }

    fun remove(key: String) = store { all -> all.filterNot { it.key == key } }

    @Synchronized
    private fun store(change: (List<Guest>) -> List<Guest>) {
        val guests = change(_guests.value)
        file.absoluteFile.parentFile.mkdirs()
        val next = File(file.path + ".new")
        next.writeText(json.encodeToString(guests))
        Files.move(next.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        _guests.value = guests
    }
}

/** A screen that is being shown. What arrives here has been checked: it is from the one paired viewer, and meant for the picture it now sees. */
interface Screen : Closeable {
    fun touch(touch: Message.Touch)

    /** Only for those that say they have the ability `pointer`. */
    fun pointer(pointer: Message.Pointer) = Unit
    fun scroll(scroll: Message.Scroll)
    fun key(key: Message.Key)
    fun text(text: String)
    fun action(action: String)
    fun clipboard(text: String)

    /** Asks for a whole picture. */
    fun keyframe()

    /** Pictures are being left out: the network can't carry this many bits. */
    fun fallingBehind()
}

/** Where a [Screen] puts what it shows. */
interface Outlet {
    /** Whether a picture still waits for the network. One made now would only wait behind it. */
    val isBehind: Boolean get() = false

    /** The pictures from here on have this size. Gives the stream's number. */
    fun stream(codec: String, width: Int, height: Int): Int
    fun picture(timeUs: Long, isKeyframe: Boolean, data: ByteArray)
    fun sound(timeUs: Long, data: ByteArray)
    fun send(message: Message)

    /** The screen has ended on its own. */
    fun ended(why: String)
}

/** What this device has to show. */
interface Stage {
    fun hello(): Message.Hello
    fun displays(): List<Message.Display>

    /** Starts showing. Blocks until it does, and throws, with words for the person, when it can't. */
    fun open(request: Message.Open, outlet: Outlet): Screen

    /** A place for files from the viewer. Throws [FilesFailed] when there is none. */
    fun receive(files: Message.Files): FileSink = throw FilesFailed("Files can't be sent there.")
}

/** The sharing end of the link: lets paired viewers in, one at a time, and others only ask to pair. */
class Host(
    private val identity: Identity,
    private val port: Int,
    private val guests: GuestBook,
    private val stage: Stage,
    /** The PIN that lets another device in without anyone here. */
    private val pin: PinBook? = null,
    /** What this device is, in words for the person. */
    private val what: String = "phone",
    /** Where to listen: everywhere, unless this is a test. */
    private val at: InetAddress? = null,
    private val log: (String) -> Unit,
) : Closeable {
    /** A device nearby that this one can be paired with from here. */
    data class Waiting(val key: String, val name: String, val kind: String, val hasPin: Boolean)

    private val _waiting = MutableStateFlow<List<Waiting>>(emptyList())
    val waiting: StateFlow<List<Waiting>> = _waiting.asStateFlow()
    private val waiters = ConcurrentHashMap<String, Visit>()

    /** A device that was paired from its side. With [byCode] someone was here, or it couldn't have been scanned. */
    data class LetIn(val guest: Guest, val byCode: Boolean)

    private val _letIn = MutableSharedFlow<LetIn>(extraBufferCapacity = 4)

    /** Devices that were paired with the PIN, when perhaps nobody was looking here, or with the code. */
    val letIn: SharedFlow<LetIn> = _letIn.asSharedFlow()

    /** Someone who wants to pair, and what both screens show. */
    class Request internal constructor(val name: String, val digits: String, private val answers: ArrayBlockingQueue<Boolean>) {
        fun allow() {
            answers.offer(true)
        }

        fun decline() {
            answers.offer(false)
        }
    }

    private val _viewer = MutableStateFlow<Guest?>(null)

    /** Who sees this screen now. */
    val viewer: StateFlow<Guest?> = _viewer.asStateFlow()
    private val _request = MutableStateFlow<Request?>(null)
    val request: StateFlow<Request?> = _request.asStateFlow()

    /** On only while the person has the page open that shows the digits. */
    @Volatile
    var takesRequests = false
        set(value) {
            field = value
            if (!value) _request.value?.decline()
        }

    /** The code on this screen, for as long as it is there. Whoever scans it is let in, and then it is used up. */
    @Volatile
    var code: String? = null

    private val server = ServerSocket()
    private val visits = CopyOnWriteArraySet<Visit>()
    private val visitors = AtomicInteger()
    private val lastAsked = AtomicLong(Long.MIN_VALUE)

    private val noViewer get() = "Open this $what in Ciderpane on the other device first, then send."

    /** Whose turn it is. Held while a screen starts or stops, so that there is never more than one. */
    private val turn = Any()
    private var showing: Visit? = null

    val boundPort: Int get() = server.localPort

    fun start() {
        server.reuseAddress = true
        server.bind(InetSocketAddress(at, port))
        thread(name = "link host", isDaemon = true) {
            while (!server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (failure: IOException) {
                    if (!server.isClosed) {
                        log("couldn't accept: $failure")
                        Thread.sleep(200)
                    }
                    continue
                }
                if (visitors.incrementAndGet() > MOST_VISITORS) {
                    visitors.decrementAndGet()
                    socket.close()
                    continue
                }
                thread(name = "link visit", isDaemon = true) {
                    try {
                        visit(socket)
                    } finally {
                        visitors.decrementAndGet()
                    }
                }
            }
        }
        thread(name = "link ping", isDaemon = true) {
            var turns = 0L
            while (!server.isClosed) {
                // Those that only wait hear less, so that they don't keep this device awake.
                val all = if (turns++ % WAITING_TURNS == 0L) visits + waiters.values else visits
                all.forEach { it.connection.send(Message.Ping(false, System.nanoTime() / 1000)) }
                Thread.sleep(PING_MS)
            }
        }
    }

    /**
     * Pairs with the device that is [Waiting] with this [key] and has [secret], which is its PIN or the code it shows.
     * Blocks, and throws [PairingFailed], or an [IOException] when the device is gone.
     */
    fun pair(key: String, method: Message.Pair.Method, secret: String): Guest =
        (waiters[key] ?: throw IOException("nobody waits with this key")).prove(method, secret)

    /**
     * Pairs with whichever device shows this [code], also when it is found only in a moment. Null when none does.
     * Trying it on the wrong device tells that one nothing.
     */
    suspend fun pairByCode(code: String, milliseconds: Long = 15_000): Guest? = withTimeoutOrNull(milliseconds) {
        coroutineScope {
            val paired = CompletableDeferred<Guest>()
            val tried = ConcurrentHashMap.newKeySet<String>()
            val trying = launch {
                waiting.collect { devices ->
                    for (device in devices) if (tried.add(device.key)) launch {
                        try {
                            paired.complete(blocking(Closeable {}) { pair(device.key, Message.Pair.Method.Code, code) })
                        } catch (_: PairingFailed) {
                            log("a waiting device doesn't show this code")
                        } catch (_: IOException) {
                            // It may come back.
                            tried -= device.key
                        }
                    }
                }
            }
            paired.await().also { trying.cancel() }
        }
    }

    /** Takes a viewer off the list, and off this screen. */
    fun remove(key: String) {
        guests.remove(key)
        visits.filter { it.connection.peer == key }.forEach { it.connection.end(Message.Notice(Message.Notice.REMOVED)) }
    }

    /** Ends what is being shown now. The viewer stays paired. */
    fun disconnect() = visits.forEach { it.connection.end(Message.Notice(Message.Notice.STOPPED)) }

    /** Sends files to the device that sees this screen now. See [FileMover.send]. */
    fun send(files: List<FileToSend>, use: Message.Files.Use, progress: (Long) -> Unit = {}) {
        val visit = synchronized(turn) { showing } ?: throw FilesFailed(noViewer)
        if ("files" !in visit.abilities) throw FilesFailed("Update Ciderpane on ${visit.name} to send files to it.")
        visit.files.send(files, use, progress)
    }

    /** Puts [text] on the clipboard of the device that sees this screen now. */
    fun copy(text: String) {
        val visit = synchronized(turn) { showing } ?: throw FilesFailed(noViewer)
        visit.connection.send(Message.Clipboard(text))
    }

    override fun close() {
        server.close()
        takesRequests = false
        disconnect()
        waiters.values.forEach { it.connection.end() }
    }

    private fun visit(socket: Socket) {
        val connection = try {
            Connection.accept(socket, identity)
        } catch (failure: Exception) {
            log("a connection didn't get as far as its key: $failure")
            return
        }
        val visit = Visit(connection)
        try {
            visit.run()
        } catch (failure: Exception) {
            log("a viewer is gone: $failure")
        } finally {
            visits -= visit
            visit.stopWaiting()
            visit.stopShowing()
            visit.files.close()
            connection.end()
        }
    }

    private inner class Visit(val connection: Connection) : Outlet {
        var name = ""
            private set
        var abilities = emptyList<String>()
            private set
        val files = FileMover(connection, stage::receive)
        private var screen: Screen? = null
        private var hello: Message.Hello? = null

        /** What the other side says while this one is pairing with it. An empty place means that it is gone. */
        private val answers = LinkedBlockingQueue<Optional<Message.Pair>>()
        private fun answer(milliseconds: Long): Message.Pair =
            (answers.poll(milliseconds, TimeUnit.MILLISECONDS) ?: Optional.empty()).orElseThrow { IOException("no answer while pairing") }

        @Volatile
        private var stream = 0
        private val sequence = AtomicInteger()

        fun run() {
            val hello = connection.receive() as? Message.Hello ?: throw BadMessage("no hello")
            name = hello.name.filterNot(Char::isISOControl).trim().take(60).ifEmpty { "A device" }
            abilities = hello.abilities
            this.hello = hello
            val isKnown = connection.peer in guests
            connection.send(stage.hello().copy(pin = pin?.state?.value == PinBook.State.On).let { if (isKnown) it.copy(paired = true) else it.copy(paired = false, addresses = emptyList()) })
            if (!isKnown) {
                connection.setPatience(PAIRING_MS)
                // Again after a wrong PIN.
                while (!pair(connection.receive())) Unit
                return
            }
            connection.setPatience(SILENCE_MS)
            visits += this
            if (connection.peer !in guests) return
            connection.send(Message.Displays(stage.displays()))
            connection.onFallingBehind = {
                screen?.keyframe()
                screen?.fallingBehind()
            }
            while (true) receive(connection.receive())
        }

        private fun receive(message: Message) {
            val screen = screen
            when (message) {
                is Message.Open -> show(message)
                Message.Close -> stopShowing()
                // It is known here, but the other side has forgotten this device.
                is Message.Pair -> {
                    var next: Message = message
                    while (!pair(next)) next = connection.receive()
                    throw BadMessage("paired again")
                }
                Message.Keyframe -> screen?.keyframe()
                is Message.Touch -> if (message.stream == stream) screen?.touch(message)
                is Message.Pointer -> if (message.stream == stream) screen?.pointer(message)
                is Message.Scroll -> if (message.stream == stream) screen?.scroll(message)
                is Message.Key -> screen?.key(message)
                is Message.Text -> screen?.text(message.text)
                is Message.Action -> screen?.action(message.action)
                is Message.Clipboard -> screen?.clipboard(message.text)
                is Message.Ping -> if (!message.isAnswer) connection.send(message.copy(isAnswer = true))
                else -> files.receive(message)
            }
        }

        private fun show(request: Message.Open) = synchronized(turn) {
            showing?.let { other ->
                other.stopShowing()
                if (other != this) other.connection.end(Message.Notice(Message.Notice.TAKEN_OVER, name))
            }
            showing = this
            try {
                screen = stage.open(request, this)
                _viewer.value = guests.guests.value.find { it.key == connection.peer } ?: Guest(connection.peer, name)
                log("showing this screen to $name, ${connection.protection}")
            } catch (failure: Exception) {
                log("couldn't show this screen: $failure")
                stopShowing()
                connection.end(Message.Notice(Message.Notice.CANNOT_SHARE, failure.message))
            }
        }

        fun stopShowing() = synchronized(turn) {
            val old = screen
            screen = null
            old?.close()
            if (showing == this) {
                showing = null
                _viewer.value = null
            }
        }

        /** Afterwards the viewer connects again, as one that is known. False when it may try once more. */
        private fun pair(first: Message): Boolean {
            when ((first as? Message.Pair)?.step) {
                Message.Pair.Step.Prove -> return hold(first)
                Message.Pair.Step.Wait -> waitHere()
                else -> compare(first)
            }
            return true
        }

        private fun saveGuest() = Guest(connection.peer, name).also(guests::add)

        private fun hold(first: Message.Pair): Boolean {
            // A PIN is short. It is only for people who are already on the same network.
            val isNear = connection.address.reach != Reach.Remote
            val isScan = first.method == Message.Pair.Method.Code
            val pairing = SecretPairing(identity.id, connection.peer, connection::send) { connection.receive() as? Message.Pair ?: throw BadMessage("expected an answer") }
            val isRight = pairing.hold(first, pin.takeIf { isNear }, code) {
                if (isScan) code = null
                saveGuest()
            }
            log("$name ${if (isRight) "was paired with" else "didn't know"} ${if (isScan) "the code" else "the PIN"}")
            if (isRight) _letIn.tryEmit(LetIn(Guest(connection.peer, name), isScan))
            return isRight
        }

        /** Until someone here pairs with it, or it goes. */
        private fun waitHere() {
            connection.setPatience(WAITING_MS)
            if (waiters.size >= MOST_WAITING && !waiters.containsKey(connection.peer)) {
                connection.send(Message.Pair(Message.Pair.Step.Busy))
                return
            }
            // Here again, before its last visit was found to be over.
            waiters.put(connection.peer, this)?.connection?.end()
            showWaiting()
            while (true) {
                when (val message = connection.receive()) {
                    is Message.Pair -> answers.offer(Optional.of(message))
                    is Message.Ping -> if (!message.isAnswer) connection.send(message.copy(isAnswer = true))
                    else -> Unit
                }
            }
        }

        fun stopWaiting() {
            answers.offer(Optional.empty())
            if (waiters.remove(connection.peer, this)) showWaiting()
        }

        private fun showWaiting() = synchronized(waiters) {
            _waiting.value = waiters.values.map { Waiting(it.connection.peer, it.name, it.hello?.kind.orEmpty(), it.hello?.pin == true) }.sortedBy { it.name.lowercase() }
        }

        @Synchronized
        fun prove(method: Message.Pair.Method, secret: String): Guest {
            answers.clear()
            SecretPairing(identity.id, connection.peer, connection::send) { answer(ANSWER_MS) }.prove(method, secret)
            val guest = saveGuest()
            // Only now it may connect again.
            connection.end(Message.Pair(Message.Pair.Step.Allowed))
            log("paired with $name")
            return guest
        }

        /** Both screens show digits, and the person says here that they are the same. */
        private fun compare(first: Message) {
            connection.setPatience(PAIRING_MS)
            val ask = numberIn(first, Message.Pair.Step.Ask)
            fun answer(step: Message.Pair.Step) = connection.send(Message.Pair(step))
            if (!takesRequests) {
                answer(Message.Pair.Step.Closed)
                return
            }
            val now = System.nanoTime()
            val before = lastAsked.getAndSet(now)
            if (before != Long.MIN_VALUE && now - before < BETWEEN_REQUESTS_NS || _request.value != null) {
                answer(Message.Pair.Step.Busy)
                return
            }
            val mine = Pairing.number()
            connection.send(Message.Pair(Message.Pair.Step.Number, mine.toHex()))
            val theirs = numberIn(connection.receive(), Message.Pair.Step.Reveal)
            if (theirs.size != 32 || !Pairing.commitment(theirs).contentEquals(ask)) {
                log("$name changed its number while pairing")
                answer(Message.Pair.Step.Declined)
                return
            }
            val answers = ArrayBlockingQueue<Boolean>(1)
            val request = Request(name, Pairing.digits(viewer = connection.peer, host = identity.id, viewerNumber = theirs, hostNumber = mine), answers)
            if (!_request.compareAndSet(null, request)) {
                answer(Message.Pair.Step.Busy)
                return
            }
            // Someone who gives up on the other side takes the question away here.
            thread(name = "link pairing", isDaemon = true) {
                runCatching { while (_request.value == request) connection.receive() }.onFailure { answers.offer(false) }
            }
            val isAllowed = try {
                answers.poll(PAIRING_MS.toLong(), TimeUnit.MILLISECONDS) == true
            } finally {
                _request.value = null
            }
            if (isAllowed) guests.add(Guest(connection.peer, name))
            answer(if (isAllowed) Message.Pair.Step.Allowed else Message.Pair.Step.Declined)
        }

        private fun numberIn(message: Message, step: Message.Pair.Step): ByteArray {
            if (message !is Message.Pair || message.step != step) throw BadMessage("expected $step")
            return runCatching { message.number!!.fromHex() }.getOrElse { throw BadMessage("$step without its number") }
        }

        override fun stream(codec: String, width: Int, height: Int): Int {
            connection.send(Message.Stream(stream + 1, codec, width, height))
            return ++stream
        }

        override val isBehind get() = connection.isBehind

        override fun picture(timeUs: Long, isKeyframe: Boolean, data: ByteArray) =
            connection.send(Message.Picture(stream, sequence.incrementAndGet(), timeUs, isKeyframe, data))

        override fun sound(timeUs: Long, data: ByteArray) = connection.send(Message.Sound(timeUs, data))

        override fun send(message: Message) = connection.send(message)

        override fun ended(why: String) = connection.end(Message.Notice(Message.Notice.CANNOT_SHARE, why))
    }

    private companion object {
        const val MOST_VISITORS = 8
        const val PAIRING_MS = 120_000
        const val MOST_WAITING = 4
        const val WAITING_TURNS = 10L
        const val WAITING_MS = 70_000
        const val ANSWER_MS = 8_000L
        const val BETWEEN_REQUESTS_NS = 1_000_000_000L
    }
}
