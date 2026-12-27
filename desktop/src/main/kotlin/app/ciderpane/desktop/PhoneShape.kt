package app.ciderpane.desktop

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.WindowState
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest

private const val BAR = 40f

/** What a window has around its content: the title bar and the thin edges. */
private const val FRAME_WIDTH = 16f
private const val FRAME_HEIGHT = 39f

/**
 * The size of a window whose content is a [phoneWidth] by [phoneHeight] picture below the bar. The picture gets [scale]
 * points for each of the phone's pixels, so that the window grows and turns as the phone does, or less if it wouldn't fit.
 */
internal fun phoneWindow(phoneWidth: Int, phoneHeight: Int, scale: Float, roomWidth: Float, roomHeight: Float): Pair<Float, Float> {
    val fits = minOf(scale, (roomWidth - FRAME_WIDTH) / phoneWidth, (roomHeight - FRAME_HEIGHT - BAR) / phoneHeight)
    return phoneWidth * fits + FRAME_WIDTH to phoneHeight * fits + FRAME_HEIGHT + BAR
}

/** Gives the window the shape of the phone while one is on it, and its own shape back afterwards. */
@Composable
@OptIn(ExperimentalCoroutinesApi::class)
internal fun PhoneShape(session: PhoneSession?, window: WindowState) {
    // Trying again makes a new session with the same phone.
    val current by rememberUpdatedState(session)
    LaunchedEffect(session?.device?.id) {
        if (session == null) return@LaunchedEffect
        val before = window.size
        val place = window.position
        var last: Pair<Int, Int>? = null
        try {
            snapshotFlow { current }.filterNotNull().flatMapLatest { it.stream }.filterNotNull().collect { stream ->
                val shape = stream.width to stream.height
                if (shape == last) return@collect
                val old = last
                last = shape
                if (window.placement != WindowPlacement.Floating) return@collect
                val room = room(window)
                // The user may have made the window larger or smaller since.
                val scale = if (old == null) (before.height.value - FRAME_HEIGHT - BAR) / maxOf(stream.width, stream.height)
                else minOf((window.size.width.value - FRAME_WIDTH) / old.first, (window.size.height.value - FRAME_HEIGHT - BAR) / old.second)
                val (width, height) = phoneWindow(stream.width, stream.height, scale, room.width.toFloat(), room.height.toFloat())
                window.size = DpSize(width.dp, height.dp)
                val at = window.position
                if (at is WindowPosition.Absolute) {
                    window.position = WindowPosition(
                        at.x.value.coerceIn(room.x.toFloat(), maxOf(room.x.toFloat(), room.x + room.width - width)).dp,
                        at.y.value.coerceIn(room.y.toFloat(), maxOf(room.y.toFloat(), room.y + room.height - height)).dp,
                    )
                }
            }
        } finally {
            if (window.placement == WindowPlacement.Floating && last != null) {
                window.size = before
                window.position = place
            }
        }
    }
}

/** The screen that the window is on, without the taskbar. */
private fun room(window: WindowState): Rectangle {
    val screens = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration }
    val at = window.position
    val screen = screens.find { at is WindowPosition.Absolute && it.bounds.contains(at.x.value.toInt() + 40, at.y.value.toInt() + 40) } ?: screens.first()
    val edges = java.awt.Toolkit.getDefaultToolkit().getScreenInsets(screen)
    val all = screen.bounds
    return Rectangle(all.x + edges.left, all.y + edges.top, all.width - edges.left - edges.right, all.height - edges.top - edges.bottom)
}
