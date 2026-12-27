package app.ciderpane.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.areAnyPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import app.ciderpane.core.Icon
import app.ciderpane.desktop.PhoneSession
import app.ciderpane.link.Message.Action

/** The phone's own three buttons, in the order Samsung has them, and its screen's switch. */
@Composable
internal fun PhoneButtons(session: PhoneSession) {
    IconButton(Icon.Recents, "Recent apps", { session.action(Action.RECENTS) })
    IconButton(Icon.Home, "Home (middle click)", { session.action(Action.HOME) })
    IconButton(Icon.Back, "Back (right click)", { session.action(Action.BACK) })
    var isDark by remember(session) { mutableStateOf(false) }
    IconButton(
        Icon.Dark, if (isDark) "Turn the phone's own screen on" else "Turn the phone's own screen off",
        {
            isDark = !isDark
            session.action(if (isDark) Action.SCREEN_OFF else Action.SCREEN_ON)
        },
        isOn = isDark,
    )
}

/** The phone's screen, with the mouse as a finger on it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PhonePicture(session: PhoneSession, isLive: Boolean, bar: FullScreenBarState?) {
    val focus = remember { FocusRequester() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var hasFocus by remember { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused

    LaunchedEffect(isLive, isWindowFocused, hasFocus) {
        session.setCapturing(isLive && isWindowFocused && hasFocus)
        if (isLive && isWindowFocused && !hasFocus) focus.requestFocus()
    }

    var isOver by remember { mutableStateOf(false) }

    /** Where on the phone this is: 0 to 1 each way, and outside of that beside it. */
    fun onPhone(position: Offset): Offset? {
        val shown = session.surface.size?.let { (width, height) -> fitInside(area, width, height) } ?: return null
        return Offset((position.x - shown.left) / shown.width, (position.y - shown.top) / shown.height)
    }

    fun Offset.isOnPhone() = x in 0f..1f && y in 0f..1f

    Canvas(
        Modifier.fillMaxSize().takesFiles(session, isLive, { session.surface.size?.let { (width, height) -> fitInside(area, width, height) } }) { isOver = it }
            .onSizeChanged { area = it }
            .focusRequester(focus).onFocusChanged { hasFocus = it.isFocused }.focusable()
            // The keyboard hook has the keys. Whatever still gets here must not move the focus.
            .onPreviewKeyEvent { isLive }
            .onPointerEvent(PointerEventType.Move) { event ->
                val position = event.changes.first().position
                onPhone(position)?.let { session.drag(it.x, it.y) }
                bar?.isAtEdge = position.y < 2 && !event.buttons.areAnyPressed && bar.covers(position.x, area.width)
            }
            .onPointerEvent(PointerEventType.Exit) { bar?.isAtEdge = false }
            .onPointerEvent(PointerEventType.Press) { event ->
                focus.requestFocus()
                val at = onPhone(event.changes.first().position)?.takeIf { it.isOnPhone() } ?: return@onPointerEvent
                when (event.button) {
                    PointerButton.Primary -> session.press(at.x, at.y)
                    PointerButton.Secondary, PointerButton.Back -> session.action(Action.BACK)
                    PointerButton.Tertiary -> session.action(Action.HOME)
                    else -> {}
                }
            }
            .onPointerEvent(PointerEventType.Release) { event ->
                if (event.button == PointerButton.Primary) onPhone(event.changes.first().position)?.let { session.release(it.x, it.y) }
            }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                val change = event.changes.first()
                val at = onPhone(change.position)?.takeIf { it.isOnPhone() } ?: return@onPointerEvent
                session.scroll(at.x, at.y, change.scrollDelta.x, change.scrollDelta.y)
            },
    ) {
        session.pictureCount
        val target = session.surface.size?.let { (width, height) -> fitInside(IntSize(size.width.toInt(), size.height.toInt()), width, height) } ?: return@Canvas
        drawIntoCanvas { session.surface.draw(it.nativeCanvas, target) }
        if (!isLive) drawRect(Color.Black, Offset.Zero, Size(size.width, size.height), alpha = 0.45f)
    }
    if (isOver) Box(Modifier.fillMaxSize()) { DropStrip("Drop to copy to ${session.device.name}", true, Modifier.align(Alignment.TopCenter)) }
}
