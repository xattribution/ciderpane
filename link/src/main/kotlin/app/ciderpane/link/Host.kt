package app.ciderpane.link

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
    /** The pictures from here on have this size. */
    fun stream(codec: String, width: Int, height: Int)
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
    private val log: (String) -> Unit,
) : Closeable {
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

    private val server = ServerSocket()
    private val visits = CopyOnWriteArraySet<Visit>()
    private val visitors = AtomicInteger()
    private val lastAsked = AtomicLong(Long.MIN_VALUE)

    /** Whose turn it is. Held while a screen starts or stops, so that there is never more than one. */
    private val turn = Any()
    private var showing: Visit? = null

    val boundPort: Int get() = server.localPort

    fun start() {
        server.reuseAddress = true
        server.bind(InetSocketAddress(port))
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
            while (!server.isClosed) {
                visits.forEach { it.connection.send(Message.Ping(false, System.nanoTime() / 1000)) }
                Thread.sleep(PING_MS)
            }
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
        val visit = synchronized(turn) { showing } ?: throw FilesFailed(NO_VIEWER)
        if ("files" !in visit.abilities) throw FilesFailed("Update Ciderpane on ${visit.name} to send files to it.")
        visit.files.send(files, use, progress)
    }

    /** Puts [text] on the clipboard of the device that sees this screen now. */
    fun copy(text: String) {
        val visit = synchronized(turn) { showing } ?: throw FilesFailed(NO_VIEWER)
        visit.connection.send(Message.Clipboard(text))
    }

    override fun close() {
        server.close()
        takesRequests = false
        disconnect()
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

        @Volatile
        private var stream = 0
        private val sequence = AtomicInteger()

        fun run() {
            val hello = connection.receive() as? Message.Hello ?: throw BadMessage("no hello")
            name = hello.name.filterNot(Char::isISOControl).trim().take(60).ifEmpty { "A device" }
            abilities = hello.abilities
            val isKnown = connection.peer in guests
            connection.send(stage.hello().let { if (isKnown) it.copy(paired = true) else it.copy(paired = false, addresses = emptyList()) })
            if (!isKnown) {
                connection.setPatience(PAIRING_MS)
                return pair(connection.receive())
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
                    pair(message)
                    throw BadMessage("paired again")
                }
                Message.Keyframe -> screen?.keyframe()
                is Message.Touch -> if (message.stream == stream) screen?.touch(message)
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
                log("showing this screen to $name")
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

        /** Afterwards the viewer connects again, as one that is known. */
        private fun pair(first: Message) {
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

        override fun stream(codec: String, width: Int, height: Int) {
            connection.send(Message.Stream(stream + 1, codec, width, height))
            stream++
        }

        override fun picture(timeUs: Long, isKeyframe: Boolean, data: ByteArray) =
            connection.send(Message.Picture(stream, sequence.incrementAndGet(), timeUs, isKeyframe, data))

        override fun sound(timeUs: Long, data: ByteArray) = connection.send(Message.Sound(timeUs, data))

        override fun send(message: Message) = connection.send(message)

        override fun ended(why: String) = connection.end(Message.Notice(Message.Notice.CANNOT_SHARE, why))
    }

    private companion object {
        const val MOST_VISITORS = 8
        const val NO_VIEWER = "Open this phone in Ciderpane on the computer first, then send."
        const val PAIRING_MS = 120_000
        const val BETWEEN_REQUESTS_NS = 1_000_000_000L
    }
}
