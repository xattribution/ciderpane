package app.ciderpane.desktop

import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.FileSink
import app.ciderpane.link.FileToSend
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.Message
import dev.sebastiano.geppetto.session.engine.FileTransferFailure
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Files on their way between this PC and the other device, and what became of the last ones. */
class Transfers(
    private val scope: CoroutineScope,
    private val clipboard: ClipboardBridge,
    /** Where files that come here go. */
    val folder: File,
    private val log: (String) -> Unit,
) {
    /** One line for the user: files that are moving, or what happened to them. */
    data class Item(
        val id: Long,
        val text: String,
        val bytes: Long = 0,
        val total: Long? = null,
        val isMoving: Boolean = true,
        /** Something that is here now, to show in its folder. */
        val shows: File? = null,
        val stop: () -> Unit = {},
    )

    /** How it ended well. */
    class Outcome(val text: String, val files: List<File> = emptyList())

    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()
    private val lastId = AtomicLong()
    private val turn = Mutex()

    /** Runs [move], one at a time, and tells the user how it goes and ends. */
    fun start(text: String, move: suspend (progress: (bytes: Long, total: Long?) -> Unit) -> Outcome): Job {
        val id = lastId.incrementAndGet()
        val job = scope.launch(Dispatchers.IO) {
            turn.withLock {
                try {
                    end(id, move { bytes, total -> change(id) { it.copy(bytes = bytes, total = total) } })
                } catch (stopped: CancellationException) {
                    forget(id)
                    throw stopped
                } catch (failure: FilesFailed) {
                    if (failure.isStopped) forget(id) else fail(id, failure.words)
                } catch (failure: FileTransferFailure) {
                    fail(id, failure.message!!)
                } catch (failure: IOException) {
                    log("files: ${failure.javaClass.simpleName}")
                    fail(id, "The files couldn't be read or saved on this PC. Check that there is enough space.")
                }
            }
        }
        // Stopped before it had its turn, it never gets to say so itself.
        job.invokeOnCompletion { if (it is CancellationException) forget(id) }
        if (!job.isCompleted) _items.update { it + Item(id, text, stop = job::cancel) }
        return job
    }

    /** Something to tell the user about files. */
    fun say(text: String) {
        val id = lastId.incrementAndGet()
        _items.update { it + Item(id, text) }
        fail(id, text)
    }

    /** Takes in files that the other device sends by itself. */
    fun receive(from: String, files: Message.Files, stop: () -> Unit): FileSink {
        val id = lastId.incrementAndGet()
        val total = files.size
        if (total > folder.apply { mkdirs() }.usableSpace) throw FilesFailed("There isn't enough space on the PC.")
        _items.update { it + Item(id, "Copying ${describe(files.files.map { file -> file.name })} from $from", total = total, stop = stop) }
        return object : FileSink {
            private val staging = Files.createTempDirectory(folder.toPath(), ".ciderpane-").toFile()
            private var last: Pair<File, Message.Files.File>? = null

            override fun next(file: Message.Files.File): OutputStream {
                finish()
                val place = file.path.fold(staging) { at, name -> File(at, windowsName(name)) }
                place.parentFile.mkdirs()
                last = place to file
                return place.outputStream().buffered(256 shl 10)
            }

            private fun finish() {
                last?.let { (place, file) -> file.modified?.let(place::setLastModified) }
                last = null
            }

            override fun arrived(bytes: Long) = change(id) { it.copy(bytes = bytes) }

            override fun done() {
                finish()
                val here = staging.listFiles().orEmpty().sortedBy { it.name.lowercase() }.map { made ->
                    freeName(folder, made.name).also { target -> if (!made.renameTo(target)) throw FilesFailed("The PC couldn't save them.") }
                }
                staging.deleteRecursively()
                end(id, arrived(here))
            }

            override fun undo(why: Message.FilesEnd) {
                staging.deleteRecursively()
                if (why.result == Message.FilesEnd.Result.Stopped) forget(id) else fail(id, why.detail ?: "The files didn't arrive.")
            }
        }
    }

    /** What to say about files that are here now. They can be pasted right away. */
    fun arrived(files: List<File>): Outcome {
        clipboard.offer(files)
        return Outcome("${isOrAre(describe(files.map { it.name }), files.size)} in ${folder.name}", files)
    }

    fun forget(id: Long) = _items.update { all -> all.filterNot { it.id == id } }

    private fun change(id: Long, how: (Item) -> Item) = _items.update { all -> all.map { if (it.id == id) how(it) else it } }

    private fun end(id: Long, outcome: Outcome) = finish(id, 8_000) { it.copy(text = outcome.text, isMoving = false, shows = outcome.files.firstOrNull()) }

    private fun fail(id: Long, words: String) = finish(id, 15_000) { it.copy(text = words, isMoving = false) }

    private fun finish(id: Long, millis: Long, how: (Item) -> Item) {
        change(id, how)
        scope.launch {
            delay(millis)
            forget(id)
        }
    }

    companion object {
        /** "photo.jpg" or "3 files", by the names of the topmost files and folders. */
        fun describe(names: List<String>): String {
            val tops = names.map { it.substringBefore('/') }.distinct()
            return if (tops.size == 1) "“${tops.single()}”" else "${tops.size} files"
        }

        fun isOrAre(what: String, count: Int) = if (count == 1) "$what is" else "$what are"

        /** Everything in [tops], with the folders it is in. */
        fun toSend(tops: List<File>): List<FileToSend> {
            val files = ArrayList<FileToSend>()
            fun add(file: File, name: String) {
                when {
                    Files.isSymbolicLink(file.toPath()) -> Unit
                    file.isDirectory -> file.listFiles().orEmpty().sortedBy { it.name.lowercase() }.forEach { add(it, "$name/${it.name}") }
                    file.isFile -> files += FileToSend(name, file.length(), Files.probeContentType(file.toPath()), file.lastModified().takeIf { it > 0 }, file::inputStream)
                }
                if (files.size > MOST_FILES) throw FilesFailed("That's more than ${"%,d".format(MOST_FILES)} files. Put them in a zip file first.")
            }
            tops.forEach { add(it, it.name.ifEmpty { "Drive" }) }
            if (files.isEmpty()) throw FilesFailed(if (tops.size == 1) "“${tops[0].name}” is empty." else "These folders are empty.")
            return files
        }

        private const val MOST_FILES = 5_000
        private val forbidden = Regex("""[<>:"/\\|?*\x00-\x1F]""")
        private val reserved = Regex("""(?i)(con|prn|aux|nul|com[0-9¹²³]|lpt[0-9¹²³])(\..*)?""")

        /** [name] as Windows allows it. */
        fun windowsName(name: String): String {
            val plain = name.replace(forbidden, "_").trimEnd('.', ' ').ifEmpty { "_" }
            return if (reserved.matches(plain)) "_$plain" else plain
        }

        /** [name] in [folder], or "name (2).ext" and so on when it is taken. */
        fun freeName(folder: File, name: String): File {
            var file = File(folder, name)
            val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
            var number = 2
            while (file.exists()) file = File(folder, "${name.take(dot)} (${number++})${name.drop(dot)}")
            return file
        }
    }
}
