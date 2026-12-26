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
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon
import app.ciderpane.core.LinkState
import app.ciderpane.core.fitDisplay
import app.ciderpane.core.message
import app.ciderpane.desktop.MacSession
import app.ciderpane.desktop.Settings
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton as MacButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import org.jetbrains.skia.Rect

/** The Mac fills the window. A slim bar above it holds the few controls; full screen hides the bar. */
@Composable
fun SessionScreen(
    session: MacSession,
    settings: Settings,
    isFullScreen: Boolean,
    onFullScreen: () -> Unit,
    onLeave: () -> Unit,
    onRetry: (password: String?) -> Unit,
) {
    val state by session.state.collectAsState()
    var isBarShown by remember { mutableStateOf(false) }
    DisposableEffect(session, onFullScreen) {
        session.onFullScreen = onFullScreen
        onDispose { session.setCapturing(false) }
    }
    Column(Modifier.fillMaxSize().background(Color.Black)) {
        if (!isFullScreen) Bar(session, settings, false, onFullScreen, onLeave, Modifier.fillMaxWidth())
        Box(Modifier.fillMaxSize()) {
            Picture(session, isLive = state is LinkState.Live, watchesTopEdge = isFullScreen, onTopEdge = { isBarShown = true }, onAway = { isBarShown = false })
            if (isFullScreen && (isBarShown || state is LinkState.Ended)) {
                Bar(session, settings, true, onFullScreen, onLeave, Modifier.align(Alignment.TopCenter).clip(RoundedCornerShape(bottomStart = Radius.region, bottomEnd = Radius.region)))
            }
            Status(session, state, onLeave, onRetry)
        }
    }
}

@Composable
private fun Bar(session: MacSession, settings: Settings, isFullScreen: Boolean, onFullScreen: () -> Unit, onLeave: () -> Unit, modifier: Modifier) {
    val colors = LocalColors.current
    Row(
        modifier.height(40.dp).background(colors.page).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(Icon.Back, "Disconnect", onLeave)
        if (!isFullScreen) Spacer(Modifier.weight(1f))
        IconButton(if (settings.ctrlIsCommand) Icon.Command else Icon.Control, if (settings.ctrlIsCommand) "Ctrl is Command" else "Ctrl is Control", session::toggleCtrlIsCommand)
        IconButton(if (settings.playsSound) Icon.Sound else Icon.Muted, if (settings.playsSound) "Mute" else "Unmute", session::toggleSound)
        IconButton(if (isFullScreen) Icon.Window else Icon.FullScreen, if (isFullScreen) "Leave full screen (Ctrl+Alt+Enter)" else "Full screen (Ctrl+Alt+Enter)", onFullScreen)
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun Picture(session: MacSession, isLive: Boolean, watchesTopEdge: Boolean, onTopEdge: () -> Unit, onAway: () -> Unit) {
    val density = LocalDensity.current.density
    val focus = remember { FocusRequester() }
    var area by remember { mutableStateOf(IntSize.Zero) }
    var hasFocus by remember { mutableStateOf(false) }
    val isWindowFocused = LocalWindowInfo.current.isWindowFocused
    val cursor by produceState(CursorState(), session) {
        session.live.collectLatest { live -> live?.cursor?.collect { value = it } }
    }
    val pointer = remember(cursor.image, cursor.isVisible, density, isLive) { if (isLive) MacCursor.icon(cursor, density) else PointerIcon.Default }
    var atEdge by remember { mutableStateOf(false) }

    LaunchedEffect(isLive, isWindowFocused, hasFocus) {
        session.setCapturing(isLive && isWindowFocused && hasFocus)
        if (isLive && isWindowFocused && !hasFocus) focus.requestFocus()
    }
    // A pointer that only passes the edge on its way to the Mac's menu bar shouldn't bring up the bar.
    LaunchedEffect(atEdge) {
        if (atEdge) {
            delay(500)
            onTopEdge()
        }
    }

    fun picture(): Rect? = session.surface.size?.let { (width, height) -> fitInside(area, width, height) }

    fun onMac(position: Offset): Pair<Int, Int>? {
        val (width, height) = session.surface.size ?: return null
        val shown = picture() ?: return null
        return ((position.x - shown.left) / shown.width * width).toInt().coerceIn(0, width - 1) to
            ((position.y - shown.top) / shown.height * height).toInt().coerceIn(0, height - 1)
    }

    Canvas(
        Modifier.fillMaxSize()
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
                if (watchesTopEdge) {
                    atEdge = position.y < 2 && position.x in area.width / 3f..area.width * 2 / 3f
                    if (position.y > 90 * density) onAway()
                }
            }
            .onPointerEvent(PointerEventType.Press) { event ->
                focus.requestFocus()
                press(event.button, true, onMac(event.changes.first().position), session)
            }
            .onPointerEvent(PointerEventType.Release) { event -> press(event.button, false, onMac(event.changes.first().position), session) }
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
private fun Status(session: MacSession, state: LinkState, onLeave: () -> Unit, onRetry: (String?) -> Unit) {
    val name = session.mac.name
    when (state) {
        is LinkState.Live -> Unit
        LinkState.Connecting -> Waiting("Connecting to $name", onLeave)
        LinkState.SigningIn -> Waiting("Signing in to $name", onLeave)
        LinkState.StartingPicture -> Waiting("Starting the picture", onLeave)
        is LinkState.Reconnecting -> Waiting("Reconnecting to $name", onLeave)
        is LinkState.SomeoneElseSignedIn -> Panel("${state.name} is using $name") {
            Button("Cancel", onLeave)
            Button("Use my own session", session::useOwnSession, isPrimary = true)
        }
        is LinkState.Ended -> {
            var password by remember { mutableStateOf("") }
            val focus = remember { FocusRequester() }
            Panel(
                state.because.message(),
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
