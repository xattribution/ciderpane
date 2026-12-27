package app.ciderpane.desktop.share

import app.ciderpane.desktop.windows.PhoneKeys
import app.ciderpane.link.Message
import com.sun.jna.Memory
import java.awt.Rectangle
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** Moves the mouse and presses the keys of this PC for the one who sees its screen. */
internal class PcInput(
    /** Which screen the places are on. */
    private val area: () -> Rectangle,
    /** How many of its pixels one of the picture's is. */
    private val scale: () -> Float,
    /** Told apart only for tests. */
    private val inject: (List<Memory>) -> Unit = ::sendInput,
) : AutoCloseable {
    private var buttons = 0
    private var modifiers = 0
    private val held = LinkedHashSet<Int>()

    /** Parts of a pixel and of a wheel step that are still to come. */
    private var restX = 0f
    private var restY = 0f
    private var wheel = 0f
    private var sideways = 0f

    /** Where the last mouse message put the pointer, and when. */
    @Volatile
    var lastPlace: Pair<Int, Int>? = null
        private set

    @Volatile
    var lastMoved = 0L
        private set

    private fun place(x: Float, y: Float): Pair<Int, Int> = area().let {
        (it.x + (x * it.width).toInt()).coerceIn(it.x, it.x + it.width - 1) to (it.y + (y * it.height).toInt()).coerceIn(it.y, it.y + it.height - 1)
    }

    private fun mouse(flags: Int, x: Int = 0, y: Int = 0, data: Int = 0) = Memory(INPUT_SIZE).apply {
        clear()
        setInt(8, x)
        setInt(12, y)
        setInt(16, data)
        setInt(20, flags)
    }

    private fun goTo(x: Float, y: Float): Memory = inRealPixels {
        val (left, top, width, height) = (76..79).map(user::GetSystemMetrics)
        val (px, py) = place(x, y).also { lastPlace = it }
        // All screens together are 65536 wide and high. The middle of the pixel, so that rounding can't miss it.
        fun part(at: Int, from: Int, size: Int) = (((at - from) * 65536L + 32768) / size).toInt()
        mouse(MOVE or ABSOLUTE or ALL_SCREENS, part(px, left, width), part(py, top, height))
    }

    @Synchronized
    fun pointer(pointer: Message.Pointer) {
        val inputs = ArrayList<Memory>()
        if (pointer.isRelative) {
            restX += pointer.x * scale()
            restY += pointer.y * scale()
            val x = restX.toInt()
            val y = restY.toInt()
            restX -= x
            restY -= y
            lastPlace = null
            if (x != 0 || y != 0) inputs += mouse(MOVE, x, y)
        } else {
            inputs += goTo(pointer.x, pointer.y)
        }
        lastMoved = System.nanoTime()
        inputs += press(pointer.buttons)
        inject(inputs)
    }

    private fun press(now: Int): List<Memory> {
        val changed = BUTTONS.filter { (bit) -> (now xor buttons) and bit != 0 }
        buttons = now
        return changed.map { (bit, down, up, data) -> mouse(if (now and bit != 0) down else up, data = data) }
    }

    @Synchronized
    fun scroll(scroll: Message.Scroll, moves: Boolean) {
        val inputs = ArrayList<Memory>()
        if (moves) inputs += goTo(scroll.x, scroll.y)
        wheel += scroll.dy * WHEEL_STEP
        // Windows counts sideways the other way around.
        sideways -= scroll.dx * WHEEL_STEP
        val down = wheel.roundToInt()
        val side = sideways.roundToInt()
        wheel -= down
        sideways -= side
        if (down != 0) inputs += mouse(WHEEL, data = down)
        if (side != 0) inputs += mouse(SIDE_WHEEL, data = side)
        if (inputs.isNotEmpty()) inject(inputs)
    }

    // Keys

    private fun key(code: Int, isDown: Boolean, flags: Int = SCAN_CODE) = Memory(INPUT_SIZE).apply {
        clear()
        setInt(0, 1)
        setShort(10, (code and 0xFFFF).toShort())
        setInt(12, flags or if (isDown) 0 else KEY_UP)
    }

    private fun press(usage: Int, isDown: Boolean): Memory? {
        val code = PhoneKeys.scanCode(usage) ?: return null
        if (isDown) held += usage else if (!held.remove(usage)) return null
        return key(code and 0xFF, isDown, if (code and PhoneKeys.EXTENDED != 0) SCAN_CODE or SECOND else SCAN_CODE)
    }

    @Synchronized
    fun key(key: Message.Key) {
        val inputs = ArrayList<Memory>()
        // The sender knows best: a modifier let go while its window wasn't in front goes unseen here.
        for (bit in 0..7) {
            val usage = 0xE0 + bit
            val shouldBeDown = key.modifiers and (1 shl bit) != 0
            if (usage != key.usage && shouldBeDown != (usage in held)) press(usage, shouldBeDown)?.let(inputs::add)
        }
        press(key.usage, key.isDown)?.let(inputs::add)
        if (inputs.isNotEmpty()) inject(inputs)
    }

    /** Types letters that needn't be on any keyboard. */
    @Synchronized
    fun text(text: String) {
        val inputs = text.replace("\r\n", "\n").flatMap { letter ->
            if (letter == '\n') listOf(key(ENTER, true), key(ENTER, false)) else listOf(key(letter.code, true, LETTER), key(letter.code, false, LETTER))
        }
        inputs.chunked(200).forEach(inject)
    }

    /** One of the keys that only have a number in Windows, such as those for the volume. */
    @Synchronized
    fun tap(virtualKey: Int) = inject(listOf(true, false).map { isDown -> key(0, isDown, 0).apply { setShort(8, virtualKey.toShort()) } })

    // Fingers

    private class Finger(var x: Int, var y: Int, var pressure: Float, var flags: Int)

    private val fingers = HashMap<Int, Finger>()
    private var canTouch: Boolean? = null
    private var holding: ScheduledFuture<*>? = null
    private val timer by lazy { Executors.newSingleThreadScheduledExecutor { Thread(it, "touch").apply { isDaemon = true } } }

    @Synchronized
    fun touch(touch: Message.Touch) {
        if (canTouch == null) canTouch = user.InitializeTouchInjection(MOST_FINGERS, 1)
        if (canTouch == false || touch.finger !in 0 until MOST_FINGERS) return
        val (x, y) = place(touch.x, touch.y)
        val known = fingers[touch.finger]
        when (touch.phase) {
            Message.Touch.Phase.Down -> if (known == null) fingers[touch.finger] = Finger(x, y, touch.pressure, TOUCH_DOWN)
            Message.Touch.Phase.Move -> known?.run { this.x = x; this.y = y; pressure = touch.pressure } ?: return
            Message.Touch.Phase.Up -> known?.run { this.x = x; this.y = y; flags = TOUCH_UP } ?: return
            // Wherever the finger was, nothing there gets clicked.
            Message.Touch.Phase.Cancel -> known?.run { flags = TOUCH_UP or TOUCH_CANCELED } ?: return
        }
        report()
        // Windows takes away fingers it hears nothing of for a tenth of a second.
        if (holding == null && fingers.isNotEmpty()) holding = timer.scheduleAtFixedRate({ synchronized(this) { if (fingers.isNotEmpty()) report() } }, 50, 50, TimeUnit.MILLISECONDS)
        if (fingers.isEmpty()) {
            holding?.cancel(false)
            holding = null
        }
    }

    /** Windows wants to hear of all fingers each time. */
    private fun report() {
        if (fingers.isEmpty()) return
        val all = Memory(TOUCH_SIZE * fingers.size).apply { clear() }
        fingers.entries.forEachIndexed { at, (id, finger) ->
            val start = at * TOUCH_SIZE
            all.setInt(start, 2)
            all.setInt(start + 4, id)
            all.setInt(start + 12, finger.flags)
            all.setInt(start + 32, finger.x)
            all.setInt(start + 36, finger.y)
            all.setInt(start + 100, 7)
            intArrayOf(finger.x - 2, finger.y - 2, finger.x + 2, finger.y + 2).forEachIndexed { side, value -> all.setInt(start + 104 + side * 4, value) }
            all.setInt(start + 136, 90)
            all.setInt(start + 140, (finger.pressure * 1024).toInt().coerceIn(1, 1024))
        }
        inRealPixels { user.InjectTouchInput(fingers.size, all) }
        fingers.values.removeIf { it.flags and TOUCH_UP != 0 }
        fingers.values.forEach { it.flags = TOUCH_MOVE }
    }

    /** Lets go of everything. */
    @Synchronized
    override fun close() {
        val inputs = press(0) + held.toList().mapNotNull { press(it, false) }
        if (inputs.isNotEmpty()) inject(inputs)
        fingers.values.forEach { it.flags = TOUCH_UP or TOUCH_CANCELED }
        report()
        if (holding != null) timer.shutdown()
    }

    private data class Button(val bit: Int, val down: Int, val up: Int, val data: Int = 0)

    internal companion object {
        const val INPUT_SIZE = 40L
        private const val TOUCH_SIZE = 144L
        private const val MOST_FINGERS = 10
        private const val WHEEL_STEP = 120
        const val MOVE = 0x0001
        const val WHEEL = 0x0800
        const val SIDE_WHEEL = 0x1000
        const val ALL_SCREENS = 0x4000
        const val ABSOLUTE = 0x8000
        const val SECOND = 0x0001
        const val KEY_UP = 0x0002
        const val LETTER = 0x0004
        const val SCAN_CODE = 0x0008
        private const val ENTER = 0x1C
        private const val TOUCH_DOWN = 0x10006
        private const val TOUCH_MOVE = 0x20006
        private const val TOUCH_UP = 0x40000
        private const val TOUCH_CANCELED = 0x8000
        private val BUTTONS = listOf(
            Button(Message.Pointer.LEFT, 0x0002, 0x0004), Button(Message.Pointer.RIGHT, 0x0008, 0x0010), Button(Message.Pointer.MIDDLE, 0x0020, 0x0040),
            Button(Message.Pointer.BACK, 0x0080, 0x0100, 1), Button(Message.Pointer.FORWARD, 0x0080, 0x0100, 2),
        )

        private fun sendInput(inputs: List<Memory>) {
            val all = Memory(INPUT_SIZE * inputs.size)
            inputs.forEachIndexed { at, input -> all.write(at * INPUT_SIZE, input.getByteArray(0, INPUT_SIZE.toInt()), 0, INPUT_SIZE.toInt()) }
            user.SendInput(inputs.size, all, INPUT_SIZE.toInt())
        }
    }
}
