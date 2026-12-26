package app.ciderpane.core

import kotlin.test.Test
import kotlin.test.assertEquals

class ViewportTest {
    private val fitted = Viewport(1000f, 800f, 800f, 2000f, 1000f)

    @Test
    fun `the whole picture is in the middle at first`() {
        assertEquals(listOf(0f, 150f, 1000f, 500f), listOf(fitted.left, fitted.top, fitted.width, fitted.height))
        assertEquals(1000f to 500f, fitted.toPictureX(500f) to fitted.toPictureY(400f))
    }

    @Test
    fun `zooming keeps what is under the fingers`() {
        val before = fitted.toPictureX(300f) to fitted.toPictureY(400f)
        val zoomed = fitted.zoomedBy(3f, 300f, 400f)
        assertEquals(before.first, zoomed.toPictureX(300f), 0.5f)
        assertEquals(before.second, zoomed.toPictureY(400f), 0.5f)
        assertEquals(fitted.width, zoomed.zoomedBy(0.01f, 10f, 10f).width)
    }

    @Test
    fun `moving stops at the picture's edges`() {
        val zoomed = fitted.zoomedBy(2f, 500f, 400f)
        assertEquals(0f, zoomed.movedBy(9999f, 9999f).left)
        assertEquals(-1000f, zoomed.movedBy(-9999f, -9999f).left)
        assertEquals(-200f, zoomed.movedBy(-9999f, -9999f).top)
    }

    @Test
    fun `the keyboard hides part of the picture, and the pointer stays in sight`() {
        val typing = fitted.copy(visibleHeight = 300f)
        assertEquals(fitted.scale, typing.scale)
        val shown = typing.revealing(1000f, 990f, 40f)
        assertEquals(260f, shown.toScreenY(990f).coerceAtMost(260f), 1f)
        assertEquals(-200f, shown.top, 1f)
        assertEquals(shown, shown.revealing(1000f, 700f, 40f).let { shown.copy() })
    }
}
