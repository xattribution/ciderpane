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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.isBackPressed
import androidx.compose.ui.input.pointer.isForwardPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Kind
import app.ciderpane.desktop.LinkSession
import app.ciderpane.desktop.windows.FreeMouse
import app.ciderpane.link.Message.Pointer
import org.jetbrains.skia.Rect
import app.ciderpane.link.Message.Action

/** What the other device has buttons for, and this PC's mouse and keyboard don't. */
@Composable
internal fun LinkButtons(session: LinkSession) {
    when (session.device.kind) {
        Kind.Phone -> PhoneButtons(session)
        Kind.Tv -> {
            IconButton(Icon.Back, "Back (right click)", { session.action(Action.BACK) })
            IconButton(Icon.Home, "Home (middle click)", { session.action(Action.HOME) })
        }
        Kind.Pc -> {
            val displays by session.displays.collectAsState()
            session.display.collectAsState().value
            if (displays.size > 1) {
                val at = session.shownDisplay(displays)
                IconButton(Icon.Screen, "Screen ${at + 1} of ${displays.size}. Show the next one.", session::nextDisplay)
            }
        }
        Kind.Mac -> Unit
    }
}

/** The phone's own three buttons, in the order Samsung has them, and its screen's switch. */
@Composable
private fun PhoneButtons(session: LinkSession) {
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

/** A phone's or TV's screen, with the mouse as a finger on it. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PhonePicture(session: LinkSession, isLive: Boolean, bar: FullScreenBarState?) {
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

private fun PointerButtons.mask() = (if (isPrimaryPressed) Pointer.LEFT else 0) or (if (isSecondaryPressed) Pointer.RIGHT else 0) or (if (isTertiaryPressed) Pointer.MIDDLE else 0) or
    (if (isBackPressed) Pointer.BACK else 0) or (if (isForwardPressed) Pointer.FORWARD else 0)

/**
 * Another PC's screen. This PC's pointer looks like the other one's and moves at once. While a game or a film hides that
 * one in full screen, only how far the mouse moves counts, so that looking around never ends at an edge.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun PcPicture(session: LinkSession, isLive: Boolean, bar: FullScreenBarState?) {
    val focus = remember { FocusRequester() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var hasFocus by remember { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val isFullScreen = bar != null
    val pointer by session.pointer.collectAsState()
    val stream by session.stream.collectAsState()
    var buttons by remember { mutableIntStateOf(0) }
    var isOver by remember { mutableStateOf(false) }

    LaunchedEffect(isLive, isWindowFocused, hasFocus, isFullScreen) {
        session.takeSwitching(isFullScreen)
        session.setCapturing(isLive && isWindowFocused && hasFocus)
        if (isLive && isWindowFocused && !hasFocus) focus.requestFocus()
    }

    fun picture(): Rect? = session.surface.size?.let { (width, height) -> fitInside(area, width, height) }

    val scale = stream?.let { shape -> fitInside(area, shape.width, shape.height)?.let { it.width / shape.width } } ?: 1f
    val icon = remember(pointer?.shape, pointer?.isVisible, scale, isLive) { if (isLive) MacCursor.icon(pointer, scale) else PointerIcon.Default }
    val isFree = isLive && isFullScreen && isWindowFocused && pointer?.isVisible == false
    LaunchedEffect(isFree) {
        if (!isFree) return@LaunchedEffect
        val before = session.pointer.value?.moves
        try {
            FreeMouse.follow { dx, dy -> session.movePointerBy(dx / scale, dy / scale, buttons) }
        } finally {
            // It shows again: this pointer goes to where the other one is.
            val now = session.pointer.value
            val shown = picture()
            if (now != null && now.isVisible && now.moves != before && shown != null) FreeMouse.put(shown.left + now.x * shown.width, shown.top + now.y * shown.height)
        }
    }

    fun there(position: Offset): Offset? {
        val shown = picture() ?: return null
        return Offset(((position.x - shown.left) / shown.width).coerceIn(0f, 1f), ((position.y - shown.top) / shown.height).coerceIn(0f, 1f))
    }

    fun move(event: PointerEvent) {
        buttons = event.buttons.mask()
        if (isFree) return session.movePointerBy(0f, 0f, buttons)
        there(event.changes.first().position)?.let { session.movePointer(it.x, it.y, buttons) }
    }

    Canvas(
        Modifier.fillMaxSize().takesFiles(session, isLive, ::picture) { isOver = it }
            .onSizeChanged { area = it }
            .focusRequester(focus).onFocusChanged { hasFocus = it.isFocused }.focusable()
            // The keyboard hook has the keys. Whatever still gets here must not move the focus.
            .onPreviewKeyEvent { isLive }
            .pointerHoverIcon(icon, overrideDescendants = true)
            .onPointerEvent(PointerEventType.Move) { event ->
                if (!isFree) move(event)
                val position = event.changes.first().position
                // Something dragged to the top there isn't a call for the bar.
                bar?.isAtEdge = !isFree && position.y < 2 && !event.buttons.areAnyPressed && bar.covers(position.x, area.width)
            }
            .onPointerEvent(PointerEventType.Exit) { bar?.isAtEdge = false }
            .onPointerEvent(PointerEventType.Press) { event ->
                focus.requestFocus()
                move(event)
            }
            .onPointerEvent(PointerEventType.Release) { event -> move(event) }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                val change = event.changes.first()
                there(change.position)?.let { session.scroll(it.x, it.y, change.scrollDelta.x, change.scrollDelta.y) }
            },
    ) {
        session.pictureCount
        val target = session.surface.size?.let { (width, height) -> fitInside(IntSize(size.width.toInt(), size.height.toInt()), width, height) } ?: return@Canvas
        drawIntoCanvas { session.surface.draw(it.nativeCanvas, target) }
        if (!isLive) drawRect(Color.Black, Offset.Zero, Size(size.width, size.height), alpha = 0.45f)
    }
    val blocked by session.blocked.collectAsState()
    Box(Modifier.fillMaxSize()) {
        if (isOver) DropStrip("Drop to copy to ${session.device.name}", true, Modifier.align(Alignment.TopCenter))
        val why = blocked
        if (isLive && why != null) {
            Box(Modifier.align(Alignment.BottomCenter).padding(16.dp).widthIn(max = 520.dp).clip(RoundedCornerShape(Radius.region)).background(LocalColors.current.surface).padding(horizontal = 20.dp, vertical = 14.dp)) { Text(why) }
        }
    }
}
