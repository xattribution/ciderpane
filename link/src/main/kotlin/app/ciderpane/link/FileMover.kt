package app.ciderpane.link

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** One file to send. [name] may have folders in front, with `/` between them. */
class FileToSend(val name: String, val size: Long, val type: String? = null, val modified: Long? = null, val open: () -> InputStream)

/** Where files that arrive are put. One for each time that some do. */
interface FileSink {
    /** The next file. It is closed before the one after it is asked for. */
    fun next(file: Message.Files.File): OutputStream

    /** [bytes] of all files are here. */
    fun arrived(bytes: Long) = Unit

    /** All of them are complete. */
    fun done()

    /** They won't be. Leaves nothing half done behind. */
    fun undo(why: Message.FilesEnd)
}

/** Files didn't get there, and why, in words for the user. */
class FilesFailed(val words: String, val isStopped: Boolean = false) : IOException(words)

/** Sends and receives files on a connection, next to everything else on it. */
class FileMover internal constructor(
    private val connection: Connection,
    /** Takes files in, or throws, with words for the user. */
    @Volatile var receiver: (Message.Files) -> FileSink = { throw FilesFailed("Files can't be sent there.") },
) : Closeable {
    private val lastId = AtomicInteger()
    private val turn = Any()

    @Volatile
    private var sending: Pair<Int, CompletableFuture<Message.FilesEnd>>? = null
    private var incoming: Incoming? = null

    private inner class Incoming(val files: Message.Files, val sink: FileSink) {
        private val waiting = files.files.toMutableList()
        private var output: OutputStream? = null
        private var left = 0L
        private var total = 0L

        /** Writes [data] to the files it is for. True when that was all of it. */
        fun take(data: ByteArray): Boolean {
            var at = 0
            while (true) {
                if (left == 0L) {
                    output?.close()
                    output = null
                    val file = waiting.removeFirstOrNull() ?: break
                    output = sink.next(file)
                    left = file.size
                    if (left == 0L) continue
                }
                if (at == data.size) break
                val part = minOf(left, (data.size - at).toLong()).toInt()
                output!!.write(data, at, part)
                at += part
                left -= part
                total += part
            }
            if (at < data.size) throw FilesFailed("More arrived than was announced.")
            sink.arrived(total)
            return output == null && waiting.isEmpty()
        }

        fun undo(why: Message.FilesEnd) {
            runCatching { output?.close() }
            sink.undo(why)
        }
    }

    /** Takes every message that is about files, and says whether this was one. On the thread that reads the connection. */
    fun receive(message: Message): Boolean {
        when (message) {
            is Message.Files -> handle(message.id) {
                incoming?.undo(Message.FilesEnd(message.id, true, Message.FilesEnd.Result.Failed))
                incoming = null
                Incoming(message, receiver(message)).also { incoming = it }.take(ByteArray(0))
            }
            is Message.FilePart -> if (incoming?.files?.id == message.id) handle(message.id) { incoming!!.take(message.data) }
            is Message.FilesEnd -> if (message.isSender) {
                if (incoming?.files?.id == message.id) {
                    incoming?.undo(message)
                    incoming = null
                }
            } else {
                sending?.let { (id, end) -> if (id == message.id) end.complete(message) }
            }
            else -> return false
        }
        return true
    }

    private fun handle(id: Int, take: () -> Boolean) {
        val end = try {
            if (!take()) return
            incoming!!.sink.done()
            incoming = null
            Message.FilesEnd(id, false, Message.FilesEnd.Result.Done)
        } catch (failure: Exception) {
            Message.FilesEnd(id, false, Message.FilesEnd.Result.Failed, (failure as? FilesFailed)?.words ?: "They couldn't be saved. Check that there is enough space.")
                .also { why -> incoming?.undo(why) }
        }
        incoming = null
        connection.send(end)
    }

    /** Asks the other side to stop what it sends. The sink hears of it when it has. */
    fun stopReceiving(id: Int) = connection.send(Message.FilesEnd(id, false, Message.FilesEnd.Result.Stopped))

    /**
     * Sends [files], and returns once the other side has all of them. One call at a time; others wait.
     * Interrupting stops it. Throws [FilesFailed].
     */
    fun send(files: List<FileToSend>, use: Message.Files.Use, progress: (Long) -> Unit = {}): Unit = synchronized(turn) {
        val id = lastId.incrementAndGet()
        val end = CompletableFuture<Message.FilesEnd>()
        sending = id to end
        try {
            connection.sendWithFiles(Message.Files(id, use, files.map { Message.Files.File(it.name, it.size, it.type, it.modified) }))
            var sent = 0L
            for (file in files) {
                if (end.isDone) break
                file.open().use { input ->
                    var left = file.size
                    while (left > 0 && !end.isDone) {
                        if (Thread.interrupted()) throw InterruptedException()
                        val part = input.readUpTo(minOf(left, PART.toLong()).toInt())
                        if (part.isEmpty()) throw FilesFailed("“${file.name.substringAfterLast('/')}” changed while it was being sent.")
                        connection.sendWithFiles(Message.FilePart(id, part))
                        left -= part.size
                        sent += part.size
                        progress(sent)
                    }
                }
            }
            val answer = end.get(ANSWER_MS, TimeUnit.MILLISECONDS)
            when (answer.result) {
                Message.FilesEnd.Result.Done -> Unit
                Message.FilesEnd.Result.Stopped -> {
                    // Only now does the other side know that nothing more comes, and clears away what it has.
                    sayEnded(id, Message.FilesEnd.Result.Stopped)
                    throw FilesFailed("Stopped.", isStopped = true)
                }
                Message.FilesEnd.Result.Failed -> throw FilesFailed(answer.detail?.take(200) ?: "The other device couldn't save them.")
            }
        } catch (failure: InterruptedException) {
            sayEnded(id, Message.FilesEnd.Result.Stopped)
            throw FilesFailed("Stopped.", isStopped = true)
        } catch (failure: FilesFailed) {
            if (!end.isDone) sayEnded(id, Message.FilesEnd.Result.Failed)
            throw failure
        } catch (failure: TimeoutException) {
            sayEnded(id, Message.FilesEnd.Result.Failed)
            throw FilesFailed("The other device didn't answer.")
        } catch (_: ExecutionException) {
            throw FilesFailed("The connection was lost.")
        } catch (failure: IOException) {
            sayEnded(id, Message.FilesEnd.Result.Failed)
            throw FilesFailed(if (isClosed) "The connection was lost." else "A file couldn't be read.")
        } finally {
            sending = null
        }
    }

    private fun sayEnded(id: Int, result: Message.FilesEnd.Result) {
        runCatching { connection.sendWithFiles(Message.FilesEnd(id, true, result)) }
    }

    @Volatile
    private var isClosed = false

    /** The connection has ended. On the thread that read it. */
    override fun close() {
        isClosed = true
        incoming?.undo(Message.FilesEnd(incoming!!.files.id, true, Message.FilesEnd.Result.Failed, "The connection was lost."))
        incoming = null
        sending?.second?.completeExceptionally(IOException("the connection has ended"))
    }

    private companion object {
        const val PART = 32 shl 10
        const val ANSWER_MS = 60_000L
    }
}

/** The next [count] bytes, or fewer at the end. Android has its own readNBytes only since 13. */
private fun InputStream.readUpTo(count: Int): ByteArray {
    val bytes = ByteArray(count)
    var size = 0
    while (size < count) size += read(bytes, size, count - size).also { if (it < 0) return bytes.copyOf(size) }
    return bytes
}
