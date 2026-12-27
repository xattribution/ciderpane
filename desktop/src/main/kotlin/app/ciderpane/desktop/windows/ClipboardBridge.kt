package app.ciderpane.desktop.windows

import com.sun.jna.Library
import com.sun.jna.Native
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import java.awt.datatransfer.UnsupportedFlavorException
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private interface ClipboardCounter : Library {
    fun GetClipboardSequenceNumber(): Int
}

private val counter by lazy { Native.load("user32", ClipboardCounter::class.java) }

/**
 * Keeps the clipboard of Windows and the other device the same, in both directions: text and pictures.
 *
 * Files aren't sent when they are copied, only once they are pasted: see [files].
 */
class ClipboardBridge(
    private val clipboard: Clipboard = Toolkit.getDefaultToolkit().systemClipboard,
    /** A number that changes with every change of [clipboard]. */
    private val changes: () -> Int = { counter.GetClipboardSequenceNumber() },
    private val log: (String) -> Unit = {},
) {
    private data class Clip(val text: String?, val png: List<Byte>?)

    /** What both sides last agreed on. A Mac announces its clipboard again after clicks, unchanged. */
    private var shared: Clip? = null

    /** What the Mac had last. */
    private var lastOfMac = 0

    /** Something this PC can't show was copied on the Mac, after whatever is on the clipboard here. */
    @Volatile
    private var isOlder = false

    /** The last change here that was looked at. */
    @Volatile
    private var seen = 0

    /** The files that were copied last, unless something else was since, here or on the other device. */
    @Suppress("UNCHECKED_CAST")
    fun files(): List<File> {
        if (isOlder && changes() == seen) return emptyList()
        repeat(5) {
            try {
                if (!clipboard.isDataFlavorAvailable(DataFlavor.javaFileListFlavor)) return emptyList()
                return (clipboard.getData(DataFlavor.javaFileListFlavor) as? List<File>).orEmpty().filter(File::exists)
            } catch (_: IllegalStateException) {
                Thread.sleep(20)
            } catch (_: Exception) {
                return emptyList()
            }
        }
        return emptyList()
    }

    /** Something was just copied on the other device that it may not tell about. */
    fun copiedThere() {
        isOlder = true
    }

    /** Puts [files] on the clipboard of Windows, to be pasted in a folder or program. */
    fun offer(files: List<File>) {
        repeat(5) {
            try {
                return clipboard.setContents(Contents(null, null, files), null)
            } catch (_: IllegalStateException) {
                Thread.sleep(40)
            }
        }
    }

    /** Puts a picture that was copied on the other device on the clipboard of Windows. */
    suspend fun offerPicture(bytes: ByteArray) = guarded { take(Clip(null, withContext(Dispatchers.IO) { png(ImageIO.read(ByteArrayInputStream(bytes)) ?: throw java.io.IOException("not a picture")) }.asList())) }

    /** Runs until canceled, for as long as [session] is live. */
    suspend fun run(session: HighPerformanceSession) = run({ toMac(session, it) }) { session.pasteboardChanges.collect { guarded { fromMac(session) } } }

    /** The same with a phone, which gets pictures as PNG files. */
    suspend fun runPhone(send: (String) -> Unit, sendPicture: suspend (ByteArray) -> Unit, copied: Flow<String>) =
        run({ clip -> clip.text?.let(send) ?: clip.png?.let { sendPicture(it.toByteArray()) } }) {
            copied.collect { text -> guarded { if (text.isNotEmpty()) take(Clip(text, null)) } }
        }

    private suspend fun run(send: suspend (Clip) -> Unit, receive: suspend () -> Unit) = coroutineScope {
        launch {
            seen = 0
            while (true) {
                val now = changes()
                if (now != seen) {
                    seen = now
                    isOlder = false
                    guarded {
                        val clip = withContext(Dispatchers.IO) { read() }
                        if (clip != null && clip != shared) {
                            shared = clip
                            send(clip)
                        }
                    }
                }
                delay(300)
            }
        }
        launch { receive() }
    }

    private suspend fun toMac(session: HighPerformanceSession, clip: Clip) {
        val kinds = LinkedHashMap<String, ByteArray>()
        clip.text?.let { kinds[ClipboardItem.PLAIN_TEXT] = it.encodeToByteArray() }
        clip.png?.let { kinds[PNG] = it.toByteArray() }
        session.sendPasteboard(listOf(ClipboardItem(kinds)))
    }

    private suspend fun fromMac(session: HighPerformanceSession) {
        val items = session.fetchPasteboard()
        val content = items.map { item -> item.representations.mapValues { it.value.contentHashCode() } }.hashCode()
        val clip = Clip(
            text = items.firstNotNullOfOrNull { it.text }?.takeIf { it.isNotEmpty() },
            png = items.firstNotNullOfOrNull { it.representations[PNG] }?.asList(),
        )
        if (lastOfMac != 0 && content != lastOfMac && clip != shared) isOlder = true
        lastOfMac = content
        take(clip)
    }

    private suspend fun take(clip: Clip) {
        if (clip == shared || (clip.text == null && clip.png == null)) return
        shared = clip
        withContext(Dispatchers.IO) { retrying { clipboard.setContents(Contents(clip.text, clip.png?.let { ImageIO.read(ByteArrayInputStream(it.toByteArray())) }), null) } }
    }

    private suspend fun read(): Clip? = retrying {
        val contents = clipboard.getContents(null) ?: return@retrying null
        val text = if (contents.isDataFlavorSupported(DataFlavor.stringFlavor)) contents.getTransferData(DataFlavor.stringFlavor) as? String else null
        val image = if (text == null && contents.isDataFlavorSupported(DataFlavor.imageFlavor)) contents.getTransferData(DataFlavor.imageFlavor) as? java.awt.Image else null
        // Windows ends lines with two characters, the Mac with one.
        Clip(text?.replace("\r\n", "\n")?.takeIf { it.isNotEmpty() }, image?.let(::png)?.asList()).takeUnless { it.text == null && it.png == null }
    }

    /** Only one program at a time may open the clipboard of Windows. */
    private suspend fun <T> retrying(block: suspend () -> T): T {
        repeat(5) {
            try {
                return block()
            } catch (_: IllegalStateException) {
                delay(40)
            }
        }
        return block()
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            // A fetch that timed out is canceled too, while this job is still active.
            if (error !is kotlinx.coroutines.TimeoutCancellationException) throw error
        } catch (error: Exception) {
            log("clipboard: ${error.javaClass.simpleName}")
        }
    }

    private fun png(image: java.awt.Image): ByteArray {
        val copy = BufferedImage(image.getWidth(null), image.getHeight(null), BufferedImage.TYPE_INT_ARGB)
        copy.createGraphics().apply { drawImage(image, 0, 0, null); dispose() }
        return ByteArrayOutputStream().also { ImageIO.write(copy, "png", it) }.toByteArray()
    }

    private class Contents(private val text: String?, private val image: BufferedImage?, private val files: List<File>? = null) : Transferable {
        override fun getTransferDataFlavors() = listOfNotNull(
            DataFlavor.stringFlavor.takeIf { text != null }, DataFlavor.imageFlavor.takeIf { image != null }, DataFlavor.javaFileListFlavor.takeIf { files != null },
        ).toTypedArray()

        override fun isDataFlavorSupported(flavor: DataFlavor) = flavor in transferDataFlavors

        override fun getTransferData(flavor: DataFlavor): Any = when {
            flavor == DataFlavor.stringFlavor && text != null -> text
            flavor == DataFlavor.imageFlavor && image != null -> image
            flavor == DataFlavor.javaFileListFlavor && files != null -> files
            else -> throw UnsupportedFlavorException(flavor)
        }
    }

    private companion object {
        const val PNG = "public.png"
    }
}
