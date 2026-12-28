package app.ciderpane.desktop.share

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaceTest {
    private val ms = 1_000_000L
    private val pace = Pace(6 * ms)

    /** A second in which pictures wait [held] of every [step] milliseconds. */
    private fun second(from: Long, held: Long, step: Int = 10): Boolean? {
        for (at in 0L until 1000 step step.toLong()) {
            pace.change((from + at) * ms)?.let { return it }
            if (held > 0) pace.holds((from + at) * ms)
            pace.goesOn((from + at + held) * ms)
        }
        return pace.change((from + 1000) * ms)
    }

    @Test
    fun `a network with room may have more, and one that holds pictures up gets less`() {
        assertEquals(true, second(1000, 0))
        assertEquals(false, second(2000, 6))
        assertNull(second(3000, 1, 50))
        assertEquals(true, second(4000, 0))
    }

    @Test
    fun `one long wait counts in every second of it`() {
        pace.change(1000 * ms)
        pace.holds(1100 * ms)
        assertNull(pace.change(1500 * ms))
        assertEquals(false, pace.change(2000 * ms))
        assertEquals(false, pace.change(3000 * ms))
    }

    @Test
    fun `it knows what the network carries`() {
        pace.change(1000 * ms)
        repeat(10) { pace.sent(125_000) }
        pace.change(2000 * ms)
        assertEquals(10.0, pace.mbps)
        pace.change(3000 * ms)
        assertEquals(0.0, pace.mbps)
    }

    @Test
    fun `an encoder is late only when it stays so`() {
        assertTrue((1..60).none { pace.isEncoderLate(20 * ms) })
        assertTrue(pace.isEncoderLate(20 * ms))
        val other = Pace(6 * ms)
        assertFalse((1..200).any { other.isEncoderLate((if (it % 10 == 0) 9 else 3) * ms) })
    }
}
