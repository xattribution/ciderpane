package app.ciderpane.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon
import app.ciderpane.desktop.MacSession
import app.ciderpane.desktop.Settings
import java.awt.Cursor
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** What the bar and the picture below it both have to know: where the bar is, and whether the pointer waits above it. */
class FullScreenBarState(private val settings: Settings) {
    var isAtEdge by mutableStateOf(false)
    internal var width by mutableIntStateOf(0)

    /** How far it can move. */
    internal var room = 0
    internal var place by mutableFloatStateOf(settings.barPlace)

    internal fun left(area: Int) = ((area - width).coerceAtLeast(0) * place).roundToInt()

    /** Whether [x] on the top edge of an [area] this wide is where the bar is, or was. */
    fun covers(x: Float, area: Int) = left(area).let { x >= it && x <= it + width }

    internal fun keepPlace() {
        settings.barPlace = place
    }
}

/**
 * The bar over a Mac in full screen, as Remote Desktop has it. It shows at first, slides away, and comes back where it
 * was when the pointer rests on the top edge there. Its name moves it along the edge; its pin keeps it.
 */
@Composable
fun FullScreenBar(session: MacSession, settings: Settings, bar: FullScreenBarState, isNeeded: Boolean, onFullScreen: () -> Unit, onMinimize: () -> Unit, onLeave: () -> Unit) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    var isDragged by remember { mutableStateOf(false) }
    var isShown by remember(bar) { mutableStateOf(true) }
    var lingers by remember(bar) { mutableStateOf(3000L) }
    val stays = settings.isBarPinned || isNeeded || isHovered || isDragged

    LaunchedEffect(bar, stays, bar.isAtEdge) {
        if (stays) {
            isShown = true
            lingers = 700
        } else if (bar.isAtEdge) {
            // A pointer that only passes the edge on its way to the Mac's menu bar shouldn't bring it up.
            delay(250)
            isShown = true
        } else if (isShown) {
            delay(lingers)
            lingers = 700
            isShown = false
        }
    }

    AnimatedVisibility(isShown, enter = slideInVertically(tween(150)) { -it }, exit = slideOutVertically(tween(150)) { -it }) {
        Row(
            Modifier
                .layout { measurable, constraints ->
                    val row = measurable.measure(constraints.copy(minWidth = 0))
                    bar.room = constraints.maxWidth - row.width
                    layout(constraints.maxWidth, row.height) { row.place(bar.left(constraints.maxWidth), 0) }
                }
                .onSizeChanged { bar.width = it.width }
                .clip(RoundedCornerShape(bottomStart = Radius.region, bottomEnd = Radius.region))
                .background(colors.surface).hoverable(source).height(40.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(Icon.Pin, if (settings.isBarPinned) "Unpin" else "Pin", { settings.isBarPinned = !settings.isBarPinned }, isOn = settings.isBarPinned)
            var reached by remember { mutableFloatStateOf(0f) }
            Box(
                Modifier.fillMaxHeight()
                    .pointerHoverIcon(PointerIcon(Cursor(Cursor.MOVE_CURSOR)))
                    .draggable(
                        rememberDraggableState { moved ->
                            // Counted past the ends too, so that the pointer keeps its spot on the bar.
                            reached += moved
                            if (bar.room > 0) bar.place = (reached / bar.room).coerceIn(0f, 1f)
                        },
                        Orientation.Horizontal,
                        onDragStarted = {
                            isDragged = true
                            reached = bar.place * bar.room
                        },
                        onDragStopped = {
                            isDragged = false
                            bar.keepPlace()
                        },
                    )
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) { Text(session.mac.name, Type.small, maxLines = 1, modifier = Modifier.widthIn(max = 220.dp)) }
            Choices(session, settings)
            IconButton(Icon.Minimize, "Minimize", onMinimize)
            IconButton(Icon.Window, "Leave full screen (Ctrl+Alt+Enter)", onFullScreen)
            IconButton(Icon.Close, "Disconnect", onLeave)
        }
    }
}
