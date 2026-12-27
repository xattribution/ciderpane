// Copyright © 2026 Turing Software, LLC
// SPDX-License-Identifier: Apache-2.0
// Ported from Marionette Packages/AppleScreenSharing/Sources/AppleScreenSharing/ARDFileDrags.swift
// (main branch, December 2026), for Ciderpane.
// Changed: translated from Swift to Kotlin coroutines, for a session with one display.
package dev.sebastiano.geppetto.session.engine

import dev.sebastiano.geppetto.ard.protocol.DragContents
import dev.sebastiano.geppetto.ard.protocol.DragPasteboard
import dev.sebastiano.geppetto.ard.protocol.DropDestination
import java.net.URI
import kotlin.random.Random
import kotlin.random.nextUInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Drags of files across the edge of the Mac's picture, as Screen Sharing.app does them.
 *
 * A drag from this device: the pointer goes to where the drag enters with no button down, the drag
 * is announced by the names it carries, and the button goes down. The Mac starts a drag of its own
 * under the pointer, which follows the pointer events that come next and is dropped by the release.
 * If a folder, a Finder window or the desktop was under it, the Mac names that folder; anything else
 * takes nothing and the Mac says nothing.
 *
 * A drag on the Mac: the Mac announces the files as soon as one starts under this viewer's pointer,
 * and says so again, empty, when its button comes up.
 *
 * A drag only tells where. The files themselves go through [FileTransfers].
 */
class FileDrags(
    /** Moves the pointer to a place, with the left button down or not. */
    private val point: (x: Int, y: Int, pressed: Boolean) -> Unit,
    /** Sends a message in order with the pointer events. */
    private val send: (ByteArray) -> Unit,
    private val dropAnswerLimit: Duration = 3.seconds,
) {
    private val _remote = MutableStateFlow<DragContents?>(null)

    /** What is being dragged on the Mac now, under this viewer's pointer. */
    val remote: StateFlow<DragContents?> = _remote.asStateFlow()

    private val lock = Any()
    private var current: Drag? = null

    /** A drag from this device. */
    inner class Drag internal constructor(internal val token: UInt, private var x: Int, private var y: Int) {
        internal val folder = CompletableDeferred<String?>()

        fun move(x: Int, y: Int) {
            synchronized(lock) {
                if (current != this) return
                this.x = x
                this.y = y
            }
            point(x, y, true)
        }

        /** Lets go of it. Returns the folder it was dropped on, or null when nothing there takes files. */
        suspend fun drop(): String? {
            if (synchronized(lock) { current != this }) return null
            point(x, y, false)
            return try {
                withTimeoutOrNull(dropAnswerLimit) { folder.await() }
            } finally {
                forget(this)
            }
        }

        fun cancel() {
            if (synchronized(lock) { current != this }) return
            // Told that the drag is over, the Mac drops nothing when the button comes up.
            send(DragPasteboard.end.encoded())
            point(x, y, false)
            forget(this)
        }
    }

    /** Starts a drag of files with these [names], in the place of any other. */
    fun begin(names: List<String>, x: Int, y: Int): Drag {
        synchronized(lock) { current }?.cancel()
        val drag = Drag(Random.nextUInt(2u, UInt.MAX_VALUE), x, y)
        synchronized(lock) { current = drag }
        // Only the names matter to the Mac; the files follow once it has said where they go.
        val urls = names.map { URI("file", null, "/private/tmp/" + it.replace('/', ':'), null).toASCIIString() }
        point(x, y, false)
        send(DragPasteboard.files(urls, drag.token).encoded())
        point(x, y, true)
        return drag
    }

    /** Takes the drag over from the Mac, where nothing is dropped then. Before the button comes up. */
    fun takeRemote(): List<String> {
        val paths = _remote.value?.paths.orEmpty()
        send(DragPasteboard.end.encoded())
        _remote.value = null
        return paths
    }

    internal fun receive(drag: DragPasteboard) {
        _remote.value = if (drag.isEnd) null else drag.contents().takeIf { it.paths.isNotEmpty() }
    }

    internal fun receive(destination: DropDestination) {
        synchronized(lock) { current?.takeIf { it.token == destination.token } }?.folder?.complete(destination.path)
    }

    internal fun close() {
        synchronized(lock) { current.also { current = null } }?.folder?.complete(null)
        _remote.value = null
    }

    private fun forget(drag: Drag) = synchronized(lock) { if (current == drag) current = null }
}
