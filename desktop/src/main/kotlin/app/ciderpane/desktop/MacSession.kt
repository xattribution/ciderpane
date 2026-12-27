package app.ciderpane.desktop

import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.LinkState
import app.ciderpane.core.Device
import app.ciderpane.core.MacLink
import app.ciderpane.desktop.media.HevcDecoder
import app.ciderpane.desktop.media.SoundFormat
import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.desktop.windows.KeyboardCapture
import app.ciderpane.desktop.windows.MacKeyMap
import app.ciderpane.desktop.windows.MacKeys
import dev.sebastiano.geppetto.ard.protocol.DragContents
import dev.sebastiano.geppetto.session.engine.FileDrags
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.Connector
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import dev.sebastiano.geppetto.session.engine.TransferProgress
import dev.sebastiano.geppetto.session.engine.UploadFolder
import dev.sebastiano.geppetto.session.engine.UploadSource
import java.io.File
import java.nio.file.Files
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** One Mac on this PC's screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class MacSession(
    device: Device,
    val password: String,
    display: DisplayRequest,
    settings: Settings,
    pictures: LastPictures,
    connector: Connector,
    clipboard: ClipboardBridge,
    /** Off in tests, which must not take the keyboard of whoever runs them. */
    takesKeyboard: Boolean = true,
    log: (String) -> Unit,
    onProved: () -> Unit,
) : Session(device, settings, pictures, SoundFormat.MacEld, clipboard, log) {
    private val link = MacLink(
        device, password, display,
        viewerName = System.getenv("COMPUTERNAME") ?: "Windows PC",
        decoder = { events -> HevcDecoder(events, surface, log = log) },
        speaker = speaker,
        connector = connector,
        onProved = onProved,
        log = log,
    )

    override val state: StateFlow<LinkState> get() = link.state
    val live: StateFlow<HighPerformanceSession?> get() = link.session

    private val keys = MacKeyMap(settings.ctrlIsCommand)
    override val keyboard = if (!takesKeyboard) null else KeyboardCapture(
        keys,
        send = ::key,
        releaseAll = {
            isCommandDown = false
            live.value?.releaseAll()
        },
        onFullScreen = { onFullScreen() },
        log = log,
    )

    init {
        scope.launch {
            live.collectLatest { session ->
                drag = null
                session?.fileTransfers?.localName = Transfers::windowsName
                if (session != null) clipboard.run(session)
            }
        }
    }

    // Files. A Mac takes them only as a drag, or into a folder that is named to it, never from its clipboard.

    @Volatile
    private var drag: FileDrags.Drag? = null

    /** What is being dragged on the Mac, and could be let go on this PC. */
    val dragged: Flow<DragContents?> = live.flatMapLatest { it?.fileDrags?.remote ?: flowOf(null) }

    private fun onMac(x: Float, y: Float): Pair<Int, Int>? =
        surface.size?.let { (width, height) -> (x * width).toInt().coerceIn(0, width - 1) to (y * height).toInt().coerceIn(0, height - 1) }

    override fun dragOver(names: List<String>, x: Float, y: Float) {
        val session = live.value ?: return
        val (atX, atY) = onMac(x, y) ?: return
        val drag = drag
        if (drag == null) this.drag = session.fileDrags.begin(names, atX, atY) else drag.move(atX, atY)
    }

    override fun dragAway() {
        drag?.cancel()
        drag = null
    }

    override fun drop(files: List<File>) {
        val drag = drag
        this.drag = null
        send(files) { drag?.drop() }
    }

    /** The same as a drop where the pointer is, since that is all that a Mac can be told. */
    private fun paste(files: List<File>) {
        val session = live.value ?: return
        send(files) {
            session.releaseAll()
            val (x, y) = lastAt
            val drag = session.fileDrags.begin(files.map { it.name }, x, y)
            // The Mac has to have picked them up before they are let go.
            delay(150)
            drag.move(x, y)
            delay(150)
            drag.drop()
        }
    }

    private fun send(files: List<File>, folder: suspend () -> String?) {
        val session = live.value ?: return
        val what = Transfers.describe(files.map { it.name })
        // Right away, even while other files are still on their way: the mouse button is down on the Mac until then.
        val chosen = scope.async { folder() }
        transfers.start("Copying $what to ${device.name}") { progress ->
            // Nothing takes files there, such as an app that wants to open them itself.
            val place = chosen.await() ?: session.fileTransfers.defaultUploadDirectory
            val sizes = files.map { file -> file.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }.filter(File::isFile).sumOf(File::length) }
            var before = 0L
            files.forEachIndexed { at, file ->
                val step = { now: TransferProgress -> progress(before + now.transferred, sizes.sum()) }
                if (file.isDirectory) session.fileTransfers.upload(folder(file), place, step) else session.fileTransfers.upload(source(file), place, step)
                before += sizes[at]
            }
            Transfers.Outcome("${Transfers.isOrAre(what, files.size)} in ${place.trimEnd('/').substringAfterLast('/')} on ${device.name}")
        }
    }

    private fun source(file: File) = object : UploadSource {
        override val name = file.name
        override val size = file.length()
        override val modified = Instant.ofEpochMilli(file.lastModified())
        override fun open() = file.inputStream()
    }

    private fun folder(folder: File): UploadFolder {
        val inside = folder.listFiles().orEmpty().filterNot { Files.isSymbolicLink(it.toPath()) }
        return UploadFolder(
            folder.name, inside.filter(File::isFile).map { UploadFolder.File(source(it)) }, inside.filter(File::isDirectory).map(::folder),
            Instant.ofEpochMilli(folder.lastModified()),
        )
    }

    /** Takes over what is being dragged on the Mac, and copies it here. */
    fun takeDrag(x: Int, y: Int) {
        val session = live.value ?: return
        val paths = session.fileDrags.takeRemote()
        session.releasePointer(PointerButton.Primary, x, y)
        if (paths.isEmpty()) return
        transfers.start("Copying ${Transfers.describe(paths.map { it.trimEnd('/').substringAfterLast('/') })} from ${device.name}") { progress ->
            transfers.folder.mkdirs()
            var before = 0L
            transfers.arrived(paths.map { path ->
                var here = 0L
                session.fileTransfers.download(path, transfers.folder) { now ->
                    here = now.transferred
                    // How much the next one is, the Mac says only once it is its turn.
                    progress(before + here, now.total?.takeIf { paths.size == 1 })
                }.also { before += here }
            })
        }
    }

    // The keyboard

    private var isCommandDown = false
    private var isPasting = false

    internal fun key(keysym: Int, down: Boolean) {
        if (keysym == MacKeys.COMMAND) isCommandDown = down
        if (keysym == 'v'.code) {
            if (down && isCommandDown && pastes(::paste)) {
                isPasting = true
                return
            }
            if (!down && isPasting) {
                isPasting = false
                return
            }
        }
        live.value?.key(keysym, down)
    }

    fun toggleCtrlIsCommand() {
        settings.ctrlIsCommand = !settings.ctrlIsCommand
        keys.ctrlIsCommand = settings.ctrlIsCommand
    }

    fun resize(display: DisplayRequest) = link.resize(display)

    fun useOwnSession() = link.useOwnSession()

    @Volatile
    private var lastAt = 0 to 0

    fun movePointer(x: Int, y: Int) {
        lastAt = x to y
        live.value?.movePointer(x, y)
    }

    fun button(button: PointerButton, down: Boolean, x: Int, y: Int) {
        val session = live.value ?: return
        if (down) session.pressPointer(button, x, y) else session.releasePointer(button, x, y)
    }

    /** [dx] and [dy] in wheel steps, down and to the right positive, as Windows counts them. */
    fun scroll(dx: Float, dy: Float) {
        live.value?.scroll(-dx * POINTS_PER_STEP, -dy * POINTS_PER_STEP)
    }

    override fun closeLink() = link.close()

    override suspend fun awaitLink() = link.closeAndWait()

    private companion object {
        const val POINTS_PER_STEP = 40f
    }
}
