package app.ciderpane.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import dev.sebastiano.geppetto.ard.protocol.ClipboardItem
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** Keeps the text on this device's clipboard and the other's the same. */
class PhoneClipboard(context: Context, private val log: (String) -> Unit) {
    private val manager = context.getSystemService(ClipboardManager::class.java)
    private val looks = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What both sides last agreed on. */
    private var shared: String? = null

    init {
        manager.addPrimaryClipChangedListener { look() }
    }

    /** Android shows the clipboard only to the app in front, so this is called when it comes there. */
    fun look() {
        looks.tryEmit(Unit)
    }

    suspend fun run(session: HighPerformanceSession) = coroutineScope {
        launch { looks.collect { guarded { toMac(session) } } }
        launch { session.pasteboardChanges.collect { guarded { fromMac(session) } } }
    }

    /** With a phone, PC or TV: [copy] puts text on its clipboard, and [copied] is what was copied there. */
    suspend fun run(copy: (String) -> Unit, copied: Flow<String>) = coroutineScope {
        launch { looks.collect { guarded { copiedHere()?.let(copy) } } }
        launch { copied.collect { guarded { put(it) } } }
    }

    private fun toMac(session: HighPerformanceSession) {
        val text = copiedHere() ?: return
        session.sendPasteboard(listOf(ClipboardItem(mapOf(ClipboardItem.PLAIN_TEXT to text.encodeToByteArray()))))
    }

    /** What is new on this clipboard. */
    private fun copiedHere(): String? {
        // The description can be read without Android telling the user that the clipboard was.
        val description = manager.primaryClipDescription ?: return null
        if (!description.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) && !description.hasMimeType(ClipDescription.MIMETYPE_TEXT_HTML)) return null
        if (description.label == LABEL) return null
        val text = manager.primaryClip?.getItemAt(0)?.text?.toString()
        if (text.isNullOrEmpty() || text == shared) return null
        shared = text
        return text
    }

    private suspend fun fromMac(session: HighPerformanceSession) {
        put(session.fetchPasteboard().firstNotNullOfOrNull { it.text })
    }

    private fun put(text: String?) {
        if (text.isNullOrEmpty() || text == shared) return
        shared = text
        manager.setPrimaryClip(ClipData.newPlainText(LABEL, text))
    }

    private suspend fun guarded(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            if (error !is TimeoutCancellationException) throw error
        } catch (error: Exception) {
            log("clipboard: ${error.javaClass.simpleName}")
        }
    }

    private companion object {
        const val LABEL = "Ciderpane text"
    }
}
