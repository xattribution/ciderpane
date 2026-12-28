package app.ciderpane.desktop.share

import app.ciderpane.desktop.windows.ClipboardBridge
import app.ciderpane.link.Message
import app.ciderpane.link.Outlet
import app.ciderpane.link.Screen
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/** This PC, for one viewer: its picture, sound and pointer go out, and mouse, keys, fingers and clipboard come in. */
internal class PcScreen(
    private val request: Message.Open,
    private val outlet: Outlet,
    clipboard: ClipboardBridge?,
    sendPicture: suspend (png: ByteArray) -> Unit,
    private val log: (String) -> Unit,
) : Screen {
    /** What is being sent now. */
    private class Showing(val display: PcDisplay, val stream: Int, val width: Int)

    @Volatile
    private var showing: Showing? = null

    @Volatile
    private var isClosed = false
    private val wantsKeyframe = AtomicBoolean(true)
    private val framesPerSecond = request.fps.coerceIn(10, MOST_FPS)
    private val wanted = request.mbps.coerceIn(LEAST_MBPS, MOST_MBPS)

    @Volatile
    private var mbps = wanted

    @Volatile
    private var lostAt = 0L

    /** What the network was found to carry the last time that it was too much. */
    @Volatile
    private var ceiling = Int.MAX_VALUE

    /** Whether the encoder has to be quick rather than thrifty to keep up with the screen. */
    private var isFast = false

    /** Encoders that didn't work on this PC. */
    private val useless = HashSet<EncoderKind>()
    private val started = CompletableFuture<Unit>()
    private val input = PcInput({ showing?.display?.area ?: PcDisplay.all().first().area }, { showing?.run { display.area.width.toFloat() / width } ?: 1f })
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val copied = MutableSharedFlow<String>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    private var blocked: String? = null
    private var displays = PcDisplay.all()
    private val pictures: Thread
    private val pointer: Thread
    private val sound: PcSound?

    init {
        pictures = thread(name = "pc screen", isDaemon = true, priority = Thread.MAX_PRIORITY) { awake(::run) }
        try {
            started.get(STARTING_SECONDS, TimeUnit.SECONDS)
        } catch (failure: Exception) {
            isClosed = true
            scope.cancel()
            log("the screen didn't start: ${(failure as? ExecutionException)?.cause ?: failure}")
            throw IOException(if (failure is TimeoutException) "This PC's screen didn't answer. It may be off." else whyNot(failure.cause))
        }
        pointer = thread(name = "pc pointer", isDaemon = true) { followPointer() }
        sound = if (request.sound) PcSound(log, outlet::sound) else null
        if (clipboard != null) scope.launch { clipboard.runPhone({ outlet.send(Message.Clipboard(it)) }, sendPicture, copied) }
    }

    private fun whyNot(failure: Throwable?) = when {
        isLocked() -> "The PC is locked. Unlock it there first."
        isSecureDesktop() -> ADMINISTRATOR
        failure is NoEncoder -> "This PC's graphics card can't make video for other devices."
        else -> "Windows doesn't let Ciderpane see this screen."
    }

    private class NoEncoder : IOException("no encoder works")

    // The picture

    private fun run() {
        var failures = 0
        while (!isClosed) {
            try {
                val now = PcDisplay.all()
                if (now != displays) {
                    displays = now
                    outlet.send(Message.Displays(now.described()))
                }
                val display = now.find { it.id == request.display } ?: now.firstOrNull() ?: throw IOException("no screen")
                show(display) { failures = 0 }
            } catch (failure: Exception) {
                if (isClosed) return
                if (!started.isDone) {
                    started.completeExceptionally(failure)
                    return
                }
                showing = null
                val isOff = isSecureDesktop()
                block(if (!isOff) null else if (isLocked()) LOCKED else ADMINISTRATOR)
                if (!isOff && ++failures > MOST_FAILURES) {
                    log("the screen can't be shown any more: $failure")
                    return outlet.ended(whyNot(failure))
                }
                Thread.sleep(if (failures > 3) 1000 else 150)
            }
        }
    }

    /** Until the screen changes, or this is closed. */
    private fun show(display: PcDisplay, then: () -> Unit) {
        val fullColor = display.isNvidia && FULL_COLOR in request.codecs
        val kinds = EncoderKind.entries.filter { (it != EncoderKind.Nvidia || display.isNvidia) && it !in useless }
        val kind = kinds.firstOrNull() ?: throw NoEncoder()
        ScreenCapture(display, framesPerSecond, request.size, kind.takesNv12).use { capture ->
            if (capture.width.toLong() * capture.height * framesPerSecond > FAST_FROM) isFast = true
            fun encoder(limit: Int) = ScreenEncoder.open(kind, capture.frame, framesPerSecond, limit, fullColor, isFast)
            var encoder = try {
                encoder(mbps)
            } catch (failure: Exception) {
                return cannot(kind, failure)
            }
            var limit = mbps
            try {
                var stream = 0
                // Pictures of a screen that stands still get better for a moment.
                var more = 0
                var checkAt = System.nanoTime() + CHECK_NS
                val settlingMs = maxOf(8, 1000 / framesPerSecond)
                val pace = Pace(1_000_000_000L / framesPerSecond)
                wantsKeyframe.set(true)
                while (!isClosed) {
                    if (limit != mbps) {
                        limit = mbps
                        if (!encoder.limit(limit)) {
                            encoder.close()
                            encoder = encoder(limit)
                            wantsKeyframe.set(true)
                        }
                    }
                    pace.change(System.nanoTime())?.let { isBetter ->  if (isBetter) speedUp() else slowDown(pace.mbps) }
                    if (outlet.isBehind) {
                        // Left out before it is made, so that what goes out next is the newest and needs nothing that was lost.
                        pace.holds(System.nanoTime())
                        if (capture.next(1)) more = SETTLING
                        continue
                    }
                    pace.goesOn(System.nanoTime())
                    val isWhole = wantsKeyframe.getAndSet(false)
                    if (isWhole) more = SETTLING
                    if (more > 0) {
                        more--
                        val first = stream == 0
                        val timeUs = System.nanoTime() / 1000
                        try {
                            encoder.encode(capture.frame, timeUs, isWhole) { data, isKeyframe ->
                                if (stream == 0) {
                                    stream = outlet.stream(if (fullColor) FULL_COLOR else "h265", capture.width, capture.height)
                                    showing = Showing(display, stream, capture.width)
                                }
                                pace.sent(data.size)
                                outlet.picture(timeUs, isKeyframe, data)
                            }
                        } catch (failure: Exception) {
                            if (first) return cannot(kind, failure) else throw failure
                        }
                        if (kind == EncoderKind.Nvidia && !isFast && pace.isEncoderLate(System.nanoTime() - timeUs * 1000)) {
                            log("the encoder can't keep up with $framesPerSecond pictures a second, so it takes the faster way")
                            isFast = true
                            encoder.close()
                            encoder = encoder(limit)
                            wantsKeyframe.set(true)
                        }
                        if (first && stream != 0) {
                            then()
                            started.complete(Unit)
                            if (blocked != null) block(null)
                        }
                    }
                    if (capture.next(if (more > 0) settlingMs else IDLE_MS)) more = SETTLING
                    val now = System.nanoTime()
                    if (now > checkAt) {
                        checkAt = now + CHECK_NS
                        if (PcDisplay.all() != displays) return
                    }
                }
            } finally {
                encoder.close()
            }
        }
    }

    /** The next one is tried right after. */
    private fun cannot(kind: EncoderKind, failure: Exception) {
        log("$kind can't encode this screen: $failure")
        useless += kind
    }

    override fun keyframe() = wantsKeyframe.set(true)

    override fun fallingBehind() = slowDown()

    private fun slowDown(/** What the network carries, if that is known. */ carries: Double = Double.MAX_VALUE) {
        val now = System.nanoTime()
        // Once for each time that it can't keep up: what is on its way was made before.
        if (now - lostAt < 1_000_000_000) return
        lostAt = now
        // A little less than that, so that what already waits gets through too.
        val less = maxOf(LEAST_MBPS, minOf(mbps * 7 / 10, (carries * 0.8).toInt()))
        if (less == mbps) return
        mbps = less
        ceiling = less * 9 / 8
        log("the network can't keep up: $mbps Mbps from now on")
    }

    private fun speedUp() {
        val since = System.nanoTime() - lostAt
        val more = minOf(wanted, mbps * 9 / 8 + 1)
        // Every try to go beyond what was too much costs a moment of delay, so that is rare.
        if (mbps < wanted && since > (if (more > ceiling) RETRY_NS else RECOVERY_NS)) mbps = more
    }

    // The pointer

    private fun followPointer() {
        val cursor = PcCursor()
        var round = 0
        while (!isClosed) {
            Thread.sleep(8)
            val now = showing ?: continue
            try {
                cursor.look(now.stream, now.display.area, now.display.dotsPerInch, now.width, input.lastPlace, System.nanoTime() - input.lastMoved < 100_000_000)?.let(outlet::send)
                if (++round % 60 == 0) block(if (isAdministratorInFront()) ADMINISTRATOR_APP else null)
            } catch (failure: Exception) {
                log("pointer: $failure")
                Thread.sleep(1000)
            }
        }
    }

    /** Tells the viewer once why something here doesn't answer, and once that it does again. */
    @Synchronized
    private fun block(why: String?) {
        if (why == blocked) return
        blocked = why
        outlet.send(Message.Notice(if (why != null) Message.Notice.BLOCKED else Message.Notice.UNBLOCKED, why))
    }

    // What the viewer does

    override fun pointer(pointer: Message.Pointer) = input.pointer(pointer)

    override fun touch(touch: Message.Touch) = input.touch(touch)

    override fun scroll(scroll: Message.Scroll) = input.scroll(scroll, moves = System.nanoTime() - input.lastMoved > 1_000_000_000 && input.lastPlace == null)

    override fun key(key: Message.Key) = input.key(key)

    override fun text(text: String) = input.text(text)

    override fun action(action: String) {
        input.tap(actions[action] ?: return)
    }

    override fun clipboard(text: String) {
        copied.tryEmit(text)
    }

    override fun close() {
        isClosed = true
        scope.cancel()
        input.close()
        sound?.close()
        if (Thread.currentThread() !== pictures) pictures.join(1500)
        if (Thread.currentThread() !== pointer) pointer.join(200)
    }

    companion object {
        /** H.265 where every pixel has its own color, so that small colored letters stay sharp. */
        const val FULL_COLOR = "h265-444"

        private val actions = mapOf(Message.Action.VOLUME_UP to 0xAF, Message.Action.VOLUME_DOWN to 0xAE, Message.Action.PLAY_PAUSE to 0xB3)

        val abilities = listOf("touch", "pointer", "scroll", "key", "text", "clipboard", "sound", "files") + actions.keys

        private const val LOCKED = "The PC is locked. It can only be unlocked there."
        private const val ADMINISTRATOR = "Windows is asking for an administrator's permission. That can only be answered at the PC."
        private const val ADMINISTRATOR_APP = "A program that runs as administrator is in front. Windows keeps it out of reach from other devices."
        private const val LEAST_MBPS = 2
        private const val MOST_MBPS = 300
        private const val MOST_FPS = 240

        /** So many pixels a second are too many for the encoder's thrifty way. */
        private const val FAST_FROM = 700_000_000L

        /** How long to wait for a change before looking whether anything else is asked for. */
        private const val IDLE_MS = 15
        private const val SETTLING = 10
        private const val MOST_FAILURES = 10
        private const val STARTING_SECONDS = 6L
        private const val CHECK_NS = 2_000_000_000L
        private const val RECOVERY_NS = 3_000_000_000L
        private const val RETRY_NS = 15_000_000_000L
    }
}
