package app.ciderpane.core

import kotlin.test.Test
import kotlin.test.assertEquals

class DisplayFitTest {
    @Test
    fun `an ordinary window gets a Retina display of its own size`() =
        assertEquals(DisplayRequest(1600, 1000, 2), fitDisplay(1600, 1000, 1.0))

    @Test
    fun `full HD at Retina is exactly the largest picture`() =
        assertEquals(DisplayRequest(1920, 1080, 2), fitDisplay(1920, 1080, 1.0))

    @Test
    fun `a scaled monitor counts in points`() =
        assertEquals(DisplayRequest(1920, 1080, 2), fitDisplay(3840, 2160, 2.0))

    @Test
    fun `an ultrawide keeps its shape within the limit`() =
        assertEquals(DisplayRequest(3840, 1620, 1), fitDisplay(5120, 2160, 1.0))

    @Test
    fun `a small window keeps its shape and stays usable`() =
        assertEquals(DisplayRequest(1200, 600, 2), fitDisplay(400, 200, 1.0))

    @Test
    fun `an upright window gets an upright display`() =
        assertEquals(DisplayRequest(900, 1600, 2), fitDisplay(900, 1600, 1.0))
}
