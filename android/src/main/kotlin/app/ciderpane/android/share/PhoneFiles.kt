package app.ciderpane.android.share

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import app.ciderpane.link.FileSink
import app.ciderpane.link.FilesFailed
import app.ciderpane.link.Message
import app.ciderpane.link.Message.Files.Use
import java.io.File
import java.io.IOException
import java.io.OutputStream

/** Puts files from the computer where this phone's apps find them: in Downloads, or on the clipboard, or both. */
class PhoneFiles(private val context: Context) {
    private val resolver get() = context.contentResolver

    fun receive(files: Message.Files): FileSink {
        if (files.size > StatFs(Environment.getDataDirectory().path).availableBytes - SPARE) throw FilesFailed("There isn't enough space on the phone.")
        return if (files.use == Use.Clipboard) Copied(files) else Saved(files)
    }

    private inner class Saved(private val files: Message.Files) : FileSink {
        private val made = ArrayList<Pair<Uri, Message.Files.File>>()

        override fun next(file: Message.Files.File): OutputStream {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, file.path.last())
                // Android adds an ending when the type and the name don't go together.
                put(MediaStore.MediaColumns.MIME_TYPE, typeOf(file.name) ?: "application/octet-stream")
                put(MediaStore.MediaColumns.RELATIVE_PATH, (listOf(Environment.DIRECTORY_DOWNLOADS) + file.path.dropLast(1)).joinToString("/"))
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("no place for a file")
            made += uri to file
            return (resolver.openOutputStream(uri) ?: throw IOException("a file can't be written")).buffered(256 shl 10)
        }

        override fun done() {
            for ((uri, _) in made) resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (files.use == Use.Paste) copy(made.map { it.first })
        }

        override fun undo(why: Message.FilesEnd) = made.forEach { (uri, _) -> runCatching { resolver.delete(uri, null, null) } }
    }

    /** Only to be pasted, so it isn't kept once something else is copied. */
    private inner class Copied(files: Message.Files) : FileSink {
        private val all = File(context.cacheDir, "clipboard")
        private val folder = File(all, "${System.currentTimeMillis()}-${files.id}")
        private val made = ArrayList<File>()

        override fun next(file: Message.Files.File): OutputStream {
            folder.mkdirs()
            return File(folder, file.path.last()).also { made += it }.outputStream().buffered(256 shl 10)
        }

        override fun done() {
            copy(made.map { FileProvider.getUriForFile(context, "${context.packageName}.files", it) })
            all.listFiles()?.forEach { if (it != folder) it.deleteRecursively() }
        }

        override fun undo(why: Message.FilesEnd) {
            folder.deleteRecursively()
        }
    }

    /** Whoever pastes them gets the right to read them from Android. */
    private fun copy(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val types = uris.map { resolver.getType(it) ?: "application/octet-stream" }.distinct().toTypedArray()
        val clip = ClipData(ClipDescription("Ciderpane", types), ClipData.Item(uris.first()))
        uris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(clip)
    }

    private companion object {
        /** Android gets slow and odd on a full phone. */
        const val SPARE = 500L shl 20

        fun typeOf(name: String) = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('/').substringAfterLast('.', "").lowercase())
    }
}
