package app.ciderpane.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.areAnyPressed
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.core.LinkState
import app.ciderpane.core.fitDisplay
import app.ciderpane.desktop.MacSession
import app.ciderpane.desktop.LinkSession
import app.ciderpane.desktop.Session
import app.ciderpane.desktop.Settings
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton as MacButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.skia.Rect

/** The other device fills the window. A slim bar above it holds the few controls; in full screen it lies over the picture and hides. */
@Composable
fun SessionScreen(
    session: Session,
    settings: Settings,
    isFullScreen: Boolean,
    onFullScreen: () -> Unit,
    onMinimize: () -> Unit,
    onLeave: () -> Unit,
    onRetry: (password: String?) -> Unit,
) {
    val state by session.state.collectAsState()
    val bar = remember(session, isFullScreen) { FullScreenBarState(settings) }
    DisposableEffect(session, onFullScreen) {
        session.onFullScreen = onFullScreen
        onDispose { session.setCapturing(false) }
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        if (!isFullScreen) Bar(session, settings, onFullScreen, onLeave)
        Box(Modifier.fillMaxSize()) {
            val isLive = state is LinkState.Live
            when (session) {
                is MacSession -> Picture(session, isLive, bar.takeIf { isFullScreen })
                is LinkSession -> if (session.device.kind == Kind.Pc) PcPicture(session, isLive, bar.takeIf { isFullScreen }) else PhonePicture(session, isLive, bar.takeIf { isFullScreen })
            }
            if (isFullScreen) FullScreenBar(session, settings, bar, isNeeded = state is LinkState.Ended, onFullScreen, onMinimize, onLeave)
            val transfers by session.transfers.items.collectAsState()
            TransferPanel(transfers, session.transfers::forget, Modifier.align(Alignment.BottomEnd))
            Status(session, state, onLeave, onRetry)
        }
    }
}

@Composable
private fun Bar(session: Session, settings: Settings, onFullScreen: () -> Unit, onLeave: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(LocalColors.current.page).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // A phone's or TV's own Back is on this bar too.
        IconButton(if (session is LinkSession && session.device.kind != Kind.Pc) Icon.Close else Icon.Back, "Disconnect", onLeave)
        Spacer(Modifier.weight(1f))
        Choices(session, settings)
        IconButton(Icon.FullScreen, "Full screen (Ctrl+Alt+Enter)", onFullScreen)
    }
}

@Composable
internal fun Choices(session: Session, settings: Settings) {
    if (session is LinkSession) LinkButtons(session)
    if (session is MacSession) IconButton(if (settings.ctrlIsCommand) Icon.Command else Icon.Control, if (settings.ctrlIsCommand) "Ctrl is Command" else "Ctrl is Control", session::toggleCtrlIsCommand)
    IconButton(if (settings.playsSound) Icon.Sound else Icon.Muted, if (settings.playsSound) "Mute" else "Unmute", session::toggleSound)
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Picture(session: MacSession, isLive: Boolean, bar: FullScreenBarState?) {
    val density = LocalDensity.current.density
    val focus = remember { FocusRequester() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var hasFocus by remember { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val cursor by produceState(CursorState(), session) {
        session.live.collectLatest { live -> live?.cursor?.collect { value = it } }
    }
    val pointer = remember(cursor.image, cursor.isVisible, density, isLive) { if (isLive) MacCursor.icon(cursor, density) else PointerIcon.Default }

    LaunchedEffect(isLive, isWindowFocused, hasFocus) {
        session.setCapturing(isLive && isWindowFocused && hasFocus)
        if (isLive && isWindowFocused && !hasFocus) focus.requestFocus()
    }

    // What is being dragged on the Mac can be let go on the strip, or outside of the window.
    val dragged by session.dragged.collectAsState(null)
    var strip by remember { mutableStateOf(androidx.compose.ui.geometry.Rect.Zero) }
    var isOverStrip by remember { mutableStateOf(false) }

    fun leavesMac(position: Offset) =
        dragged != null && (position in strip || position.x < 0 || position.y < 0 || position.x >= area.width || position.y >= area.height)

    fun picture(): Rect? = session.surface.size?.let { (width, height) -> fitInside(area, width, height) }

    fun onMac(position: Offset): Pair<Int, Int>? {
        val (width, height) = session.surface.size ?: return null
        val shown = picture() ?: return null
        return ((position.x - shown.left) / shown.width * width).toInt().coerceIn(0, width - 1) to
            ((position.y - shown.top) / shown.height * height).toInt().coerceIn(0, height - 1)
    }

    Canvas(
        Modifier.fillMaxSize().takesFiles(session, isLive, ::picture) {}
            .onSizeChanged {
                area = it
                if (it.width > 0 && it.height > 0) session.resize(fitDisplay(it.width, it.height, density.toDouble()))
            }
            .focusRequester(focus).onFocusChanged { hasFocus = it.isFocused }.focusable()
            // The keyboard hook has the keys. Whatever still gets here must not move the focus.
            .onPreviewKeyEvent { isLive }
            .pointerHoverIcon(pointer, overrideDescendants = true)
            .onPointerEvent(PointerEventType.Move) { event ->
                val position = event.changes.first().position
                onMac(position)?.let { (x, y) -> session.movePointer(x, y) }
                isOverStrip = leavesMac(position)
                // Something dragged to the top of the Mac isn't a call for the bar.
                bar?.isAtEdge = position.y < 2 && !event.buttons.areAnyPressed && bar.covers(position.x, area.width)
            }
            .onPointerEvent(PointerEventType.Exit) { bar?.isAtEdge = false }
            .onPointerEvent(PointerEventType.Press) { event ->
                focus.requestFocus()
                press(event.button, true, onMac(event.changes.first().position), session)
            }
            .onPointerEvent(PointerEventType.Release) { event ->
                val position = event.changes.first().position
                val at = onMac(position)
                if (event.button == PointerButton.Primary && at != null && leavesMac(position)) session.takeDrag(at.first, at.second) else press(event.button, false, at, session)
            }
            .onPointerEvent(PointerEventType.Scroll) { event ->
                val delta = event.changes.first().scrollDelta
                session.scroll(delta.x, delta.y)
            },
    ) {
        session.pictureCount
        val target = session.surface.size?.let { (width, height) -> fitInside(IntSize(size.width.toInt(), size.height.toInt()), width, height) } ?: return@Canvas
        drawIntoCanvas { session.surface.draw(it.nativeCanvas, target) }
        if (!isLive) drawRect(Color.Black, Offset.Zero, Size(size.width, size.height), alpha = 0.45f)
    }
    if (dragged != null) {
        Box(Modifier.fillMaxSize()) {
            DropStrip(
                "Drop here to copy to this PC", isOverStrip,
                Modifier.align(Alignment.TopCenter).onGloballyPositioned { strip = it.boundsInParent() },
            )
        }
    }
}

private fun press(button: PointerButton?, down: Boolean, at: Pair<Int, Int>?, session: MacSession) {
    val macButton = when (button) {
        PointerButton.Primary -> MacButton.Primary
        PointerButton.Secondary -> MacButton.Secondary
        PointerButton.Tertiary -> MacButton.Middle
        else -> return
    }
    if (at != null) session.button(macButton, down, at.first, at.second)
}

/** Where a picture goes in [area]: as large as fits, in the middle, on whole pixels. */
internal fun fitInside(area: IntSize, width: Int, height: Int): Rect? {
    if (area.width <= 0 || area.height <= 0) return null
    val scale = minOf(area.width.toFloat() / width, area.height.toFloat() / height)
    // The Mac's sides are even, so a window with an odd side is a pixel larger. Fill it.
    val shownWidth = (width * scale).let { if (area.width - it < 2.5f) area.width.toFloat() else kotlin.math.round(it) }
    val shownHeight = (height * scale).let { if (area.height - it < 2.5f) area.height.toFloat() else kotlin.math.round(it) }
    return Rect.makeXYWH(kotlin.math.floor((area.width - shownWidth) / 2), kotlin.math.floor((area.height - shownHeight) / 2), shownWidth, shownHeight)
}

@Composable
private fun Status(session: Session, state: LinkState, onLeave: () -> Unit, onRetry: (String?) -> Unit) {
    val name = session.device.name
    when (state) {
        is LinkState.Live -> Unit
        LinkState.Connecting -> Waiting("Connecting to $name", onLeave)
        LinkState.SigningIn -> Waiting("Signing in to $name", onLeave)
        LinkState.StartingPicture -> Waiting("Starting the picture", onLeave)
        is LinkState.Reconnecting -> Waiting("Reconnecting to $name", onLeave)
        is LinkState.SomeoneElseSignedIn -> Panel("${state.name} is using $name") {
            Button("Cancel", onLeave)
            Button("Use my own session", { (session as MacSession).useOwnSession() }, isPrimary = true)
        }
        is LinkState.Ended -> {
            var password by remember { mutableStateOf("") }
            val focus = remember { FocusRequester() }
            Panel(
                state.words,
                field = if (!state.needsPassword) null else ({
                    Field("Password", password, { password = it }, isPassword = true, focus = focus, onEnter = { if (password.isNotEmpty()) onRetry(password) })
                    LaunchedEffect(Unit) { focus.requestFocus() }
                }),
            ) {
                Button("Close", onLeave)
                Button("Try again", { onRetry(password.takeIf { state.needsPassword }) }, isPrimary = true, isEnabled = !state.needsPassword || password.isNotEmpty())
            }
        }
    }
}

/** Shown only once waiting takes a moment, so a quick connection doesn't flash. */
@Composable
private fun Waiting(text: String, onCancel: () -> Unit) {
    val isSlow by produceState(false) {
        delay(300)
        value = true
    }
    if (isSlow) Panel(text) { Button("Cancel", onCancel) }
}

@Composable
private fun Panel(text: String, field: (@Composable () -> Unit)? = null, buttons: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            Modifier.padding(24.dp).widthIn(min = 280.dp, max = 420.dp).clip(RoundedCornerShape(Radius.region)).background(LocalColors.current.surface).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text(text)
            field?.invoke()
            Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons() }
        }
    }
}
