package app.ciderpane.android.share

import app.ciderpane.android.LinkSession
import kotlinx.coroutines.runBlocking
import android.app.Activity
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import android.widget.Toast
import androidx.core.content.IntentCompat
import app.ciderpane.android.CiderpaneApp
import app.ciderpane.link.FileToSend
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.Message
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** In the share menu of every app: files, pictures, links and text go to the device that is seen from here, or else to the one that sees this one. */
class SendActivity : Activity() {
    private class Opened(val name: String, val type: String?, val source: ParcelFileDescriptor)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val app = application as CiderpaneApp
        val uris = uris(intent)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        thread(name = "send to PC") {
            // The right to read them ends with this activity, but not for what is open by then.
            val opened = try {
                uris.map { open(it) }
            } catch (failure: Exception) {
                Log.i("Ciderpane", "a shared file can't be read: ${failure.javaClass.simpleName}")
                null
            }
            runOnUiThread(::finish)
            when {
                opened == null -> app.say("This can't be read from the app it is in. Save it first, then send it.")
                opened.isNotEmpty() -> send(app, opened)
                text.isNullOrEmpty() -> app.say("There is nothing here to send.")
                else -> app.trying {
                    app.seen()?.copy(text) ?: app.host().copy(text)
                    app.say("Copied to ${app.other()}. Paste it there.")
                }
            }
        }
    }

    private fun uris(intent: Intent): List<Uri> =
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))

    private fun open(uri: Uri): Opened {
        // Another app must not have this one hand over its own keys.
        if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority.orEmpty().substringAfter('@').startsWith(packageName)) throw IOException("not a shared file")
        var name: String? = null
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) name = it.getString(0) }
        val safe = (name ?: uri.lastPathSegment ?: "File").replace(Regex("[/\\\\\\p{Cc}]"), "_").take(200).takeUnless { it.isBlank() || it == "." || it == ".." } ?: "File"
        return Opened(safe, contentResolver.getType(uri), contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("it doesn't open"))
    }

    private fun send(app: CiderpaneApp, opened: List<Opened>) = app.trying {
        val folder = File(cacheDir, "sending-${System.nanoTime()}")
        try {
            val seen = app.seen()
            val host = if (seen == null) app.host() else null
            app.say("Sending to ${app.other()}")
            val files = opened.mapIndexed { at, one ->
                val size = one.source.statSize
                if (size >= 0) return@mapIndexed FileToSend(one.name, size, one.type) { ParcelFileDescriptor.AutoCloseInputStream(one.source) }
                // Made while it is read, so its size is known only afterwards.
                folder.mkdirs()
                val copy = File(folder, "$at")
                ParcelFileDescriptor.AutoCloseInputStream(one.source).use { from -> copy.outputStream().use(from::copyTo) }
                FileToSend(one.name, copy.length(), one.type, open = copy::inputStream)
            }
            if (seen != null) runBlocking { seen.send(unique(files), Message.Files.Use.Save) } else host!!.send(unique(files), Message.Files.Use.Save)
            app.say(if (files.size == 1) "Sent to ${app.other()}" else "Sent ${files.size} files to ${app.other()}")
        } finally {
            opened.forEach { runCatching { it.source.close() } }
            folder.deleteRecursively()
        }
    }

    /** Two pictures from different albums can have the same name. */
    private fun unique(files: List<FileToSend>): List<FileToSend> {
        val taken = HashSet<String>()
        return files.map { file ->
            val dot = file.name.lastIndexOf('.').takeIf { it > 0 } ?: file.name.length
            var name = file.name
            var number = 2
            while (!taken.add(name.lowercase())) name = "${file.name.take(dot)} (${number++})${file.name.drop(dot)}"
            FileToSend(name, file.size, file.type, file.modified, file.open)
        }
    }

    private fun CiderpaneApp.host() = sharing.host.value ?: throw FilesFailed("Open the other device in Ciderpane first, then send.")

    /** The one on this screen just now, behind the app that shares. */
    private fun CiderpaneApp.seen() = (model.session as? LinkSession)?.takeIf { it.canSend }

    private fun CiderpaneApp.other() = seen()?.device?.name ?: sharing.host.value?.viewer?.value?.name ?: "the other device"

    private fun CiderpaneApp.trying(what: () -> Unit) = try {
        what()
    } catch (failure: FilesFailed) {
        if (failure.isStopped) say("Stopped on the other device") else say(failure.words)
    } catch (failure: Exception) {
        Log.i("Ciderpane", "sending failed: ${failure.javaClass.simpleName}")
        say("It couldn't be sent.")
    }

    private fun CiderpaneApp.say(text: String) = mainExecutor.execute { Toast.makeText(this, text, Toast.LENGTH_LONG).show() }
}