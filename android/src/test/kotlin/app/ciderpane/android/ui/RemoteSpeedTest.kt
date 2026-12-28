package app.ciderpane.android.ui

import app.ciderpane.android.PointerSpeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteSpeedTest {
    /** How far a key takes it that is held for so long, a frame at a time. */
    private fun distance(seconds: Float, speed: (Float) -> Float) = (0 until (seconds * 60).toInt()).sumOf { speed(it / 60f) / 60.0 }

    @Test
    fun aPressIsOnlyItsStep() {
        // Remotes take up to a fifth of a second between down and up.
        assertEquals(0.0, distance(0.19f, Remote::glideSpeed), 0.0)
        assertEquals(0.0, distance(0.24f, Remote::scrollSpeed), 0.0)
    }

    @Test
    fun aHeldArrowIsSlowFirstAndCrossesTheScreenSoon() {
        val short = distance(0.6f, Remote::glideSpeed)
        assertTrue("$short", short in 15.0..40.0)
        // A TV is 960 dp wide.
        val long = distance(2.5f, Remote::glideSpeed)
        assertTrue("$long", long > 960)
        assertTrue((0..200).map { Remote.glideSpeed(it / 50f) }.zipWithNext().all { (a, b) -> b >= a })
    }

    @Test
    fun theSpeedsGoRound() = assertEquals(listOf(PointerSpeed.Fast, PointerSpeed.Slow, PointerSpeed.Standard), generateSequence(PointerSpeed.Standard.next) { it.next }.take(3).toList())
}
