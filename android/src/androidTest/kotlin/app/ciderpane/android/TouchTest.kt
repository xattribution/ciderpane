package app.ciderpane.android

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import app.ciderpane.android.ui.TouchActions
import app.ciderpane.android.ui.touchComputer
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton.Primary
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton.Secondary
import java.util.Collections
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Real touches on the real screen, and what each asks of the Mac. */
class TouchTest {
    private val asked: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private var moved = Offset.Zero
    private var scrolled = Offset.Zero
    private var zoomed = 1f

    @Volatile
    private var isDirect = false
    private lateinit var scenario: ActivityScenario<MainActivity>

    private val actions = object : TouchActions {
        override fun nudge(delta: Offset) { moved += delta }
        override fun glide(delta: Offset) { moved += delta }
        override fun step(delta: Offset) { moved += delta }
        override fun moveTo(position: Offset) { asked += "at" }
        override fun click(button: PointerButton) { asked += "click $button" }
        override fun press(button: PointerButton, down: Boolean) { asked += if (down) "down $button" else "up $button" }
        override fun scroll(delta: Offset) { scrolled += delta }
        override fun zoom(factor: Float, focus: Offset, moved: Offset) { zoomed *= factor }
        override fun feel() { asked += "feel" }
    }

    @Before
    fun open() {
        scenario = ActivityScenario.launch(MainActivity::class.java)
        scenario.onActivity { activity ->
            activity.setContent {
                val scope = rememberCoroutineScope()
                Box(Modifier.fillMaxSize().pointerInput(Unit) { touchComputer(actions, { isDirect }, scope) })
            }
        }
        Thread.sleep(600)
    }

    @After
    fun close() = scenario.close()

    private class Finger(val from: Offset, val to: Offset = from)

    private fun gesture(vararg fingers: Finger, takes: Long = 80, holds: Long = 0, steps: Int = 8) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        val start = SystemClock.uptimeMillis()
        val ids = Array(fingers.size) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
        fun send(action: Int, count: Int, along: Float) {
            val at = Array(count) { MotionEvent.PointerCoords().apply { val p = fingers[it].from + (fingers[it].to - fingers[it].from) * along; x = p.x; y = p.y; pressure = 1f; size = 1f } }
            val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, count, ids, at, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            ui.injectInputEvent(event, true)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 1, 0f)
        for (i in 1 until fingers.size) send(MotionEvent.ACTION_POINTER_DOWN or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), i + 1, 0f)
        if (holds > 0) Thread.sleep(holds)
        if (fingers.any { it.from != it.to }) for (step in 1..steps) {
            Thread.sleep(takes / steps)
            send(MotionEvent.ACTION_MOVE, fingers.size, step / steps.toFloat())
        }
        for (i in fingers.size - 1 downTo 1) send(MotionEvent.ACTION_POINTER_UP or (i shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), i + 1, 1f)
        send(MotionEvent.ACTION_UP, 1, 1f)
    }

    private val a = Offset(400f, 900f)
    private val b = Offset(600f, 900f)
    private val down = Offset(0f, 300f)

    @Test
    fun aTapClicks() {
        gesture(Finger(a))
        assertEquals(listOf("click $Primary"), asked)
    }

    @Test
    fun twoTapsClickTwice() {
        gesture(Finger(a))
        Thread.sleep(80)
        gesture(Finger(a))
        assertEquals(listOf("click $Primary", "click $Primary"), asked)
    }

    @Test
    fun oneFingerMovesThePointer() {
        gesture(Finger(a, a + down))
        assertEquals(emptyList<String>(), asked)
        // Android guesses a little ahead between two readings of the screen.
        assertTrue("$moved", moved.y in 200f..315f)
    }

    @Test
    fun aTwoFingerTapClicksTheOtherButton() {
        gesture(Finger(a), Finger(b))
        assertEquals(listOf("click $Secondary"), asked)
    }

    @Test
    fun twoFingersScroll() {
        gesture(Finger(a, a + down), Finger(b, b + down), takes = 600)
        assertEquals(emptyList<String>(), asked)
        assertTrue("$scrolled", scrolled.y > 200f)
        assertEquals(1f, zoomed)
        assertEquals(Offset.Zero, moved)
    }

    @Test
    fun aPinchZooms() {
        gesture(Finger(a, a - Offset(150f, 0f)), Finger(b, b + Offset(150f, 0f)), takes = 400)
        assertTrue("$zoomed", zoomed > 1.6f)
        assertEquals(Offset.Zero, scrolled)
        assertEquals(emptyList<String>(), asked)
    }

    @Test
    fun holdingDrags() {
        gesture(Finger(a, a + down), holds = 700)
        assertEquals(listOf("feel", "down $Primary", "up $Primary"), asked)
        assertTrue("$moved", moved.y > 200f)
    }

    @Test
    fun tappingAndMovingDrags() {
        gesture(Finger(a))
        Thread.sleep(80)
        gesture(Finger(a, a + down))
        assertEquals(listOf("click $Primary", "down $Primary", "up $Primary"), asked)
    }

    @Test
    fun aDirectTapClicksWhereItIs() {
        isDirect = true
        gesture(Finger(a))
        assertEquals(listOf("at", "click $Primary"), asked)
    }

    @Test
    fun aDirectSwipeScrolls() {
        isDirect = true
        gesture(Finger(a, a + down), takes = 600)
        assertEquals(listOf("at"), asked)
        assertTrue("$scrolled", scrolled.y > 200f)
    }

    @Test
    fun aDirectHoldOpensTheMenuOrDrags() {
        isDirect = true
        gesture(Finger(a), holds = 700)
        assertEquals(listOf("at", "feel", "click $Secondary"), asked)
        asked.clear()
        gesture(Finger(a, a + down), holds = 700)
        assertEquals(listOf("at", "feel", "down $Primary"), asked.take(3))
        assertEquals("up $Primary", asked.last())
    }
}
