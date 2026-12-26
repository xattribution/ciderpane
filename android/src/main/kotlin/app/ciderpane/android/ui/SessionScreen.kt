package app.ciderpane.android.ui

import android.app.Activity
import android.graphics.Bitmap
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.ciderpane.android.PhoneModel
import app.ciderpane.android.PhoneSession
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.Icon
import app.ciderpane.core.LinkState
import app.ciderpane.core.Viewport
import app.ciderpane.core.fitDisplay
import app.ciderpane.core.message
import dev.sebastiano.geppetto.ard.core.CursorImage
import dev.sebastiano.geppetto.ard.core.CursorState
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import java.nio.ByteBuffer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

val BAR = 48.dp

/** What the bar leaves of an area for the Mac's picture. An on-screen keyboard doesn't change it. */
private fun roomForMac(area: IntSize, density: Float): IntSize {
    val bar = (BAR.value * density).roundToInt()
    return if (area.width > area.height) IntSize(area.width - bar, area.height) else IntSize(area.width, area.height - bar)
}

/** A phone is small, so the Mac's screen is larger than it, in the same shape. An unfolded one still gets a Retina screen. */
private fun displayFor(room: IntSize, density: Float): DisplayRequest =
    fitDisplay(maxOf(room.width, 1), maxOf(room.height, 1), density.toDouble(), smallestLong = 1080, smallestShort = 800)

/** The display to ask for before the session's own screen shows. */
@Composable
fun rememberPhoneDisplay(): DisplayRequest {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val cutout = WindowInsets.displayCutout
    val area = IntSize(
        window.width - cutout.getLeft(density, LayoutDirection.Ltr) - cutout.getRight(density, LayoutDirection.Ltr),
        window.height - cutout.getTop(density) - cutout.getBottom(density),
    )
    return displayFor(roomForMac(area, density.density), density.density)
}

@Composable
fun SessionScreen(model: PhoneModel, session: PhoneSession) {
    val state by session.state.collectAsState()
    val typist = remember(session) { Typist(session::key) }
    val view = LocalView.current
    val keys = remember { KeyCatcher(view.context) }
    keys.typist = typist
    val density = LocalDensity.current
    val isKeyboardOpen = WindowInsets.ime.getBottom(density) > 0

    WholeScreen()
    // A swipe from the edge is too easily made by a finger that moves the pointer. While the Mac is on, only the button leaves.
    BackHandler { if (state !is LinkState.Live) model.leave() }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.displayCutout)) {
        val area = IntSize(constraints.maxWidth, constraints.maxHeight)
        val isWide = area.width > area.height
        val whole = roomForMac(area, density.density)
        val buttons = @Composable {
            BarButton(Icon.Close, "Disconnect") { model.leave() }
            BarButton(Icon.Keyboard, if (isKeyboardOpen) "Close the keyboard" else "Open the keyboard") { if (isKeyboardOpen) keys.close() else keys.open() }
            BarButton(if (model.isTouchDirect) Icon.Finger else Icon.Trackpad, if (model.isTouchDirect) "Touch works directly" else "Touch works as a trackpad") { model.isTouchDirect = !model.isTouchDirect }
            BarButton(if (model.isMuted) Icon.Muted else Icon.Sound, if (model.isMuted) "Unmute" else "Mute") { model.isMuted = !model.isMuted }
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            val picture = @Composable { modifier: Modifier ->
                Box(modifier) {
                    Picture(model, session, state is LinkState.Live, whole, Modifier.fillMaxSize())
                    // Under everything and too small to see, but the keyboard needs it on screen.
                    AndroidView({ keys }, Modifier.size(1.dp))
                    Status(model, session, state)
                }
            }
            Column(Modifier.fillMaxSize().imePadding()) {
                if (isWide) {
                    Row(Modifier.weight(1f)) {
                        picture(Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.width(BAR).fillMaxHeight(), Arrangement.SpaceBetween) { buttons() }
                    }
                } else {
                    picture(Modifier.weight(1f).fillMaxWidth())
                    if (!isKeyboardOpen) Row(Modifier.fillMaxWidth().height(BAR), Arrangement.SpaceAround) { buttons() }
                }
                if (isKeyboardOpen) MacKeysRow(typist)
            }
        }
    }
    LaunchedEffect(state is LinkState.Live) { if (state is LinkState.Live) keys.requestFocus() }
}

@Composable
private fun BarButton(icon: Icon, name: String, onClick: () -> Unit) = IconButton(onClick, Modifier.semantics { contentDescription = name }) { IconImage(icon, color = Color.White) }

/** The keys a Mac has and a phone's keyboard hasn't. A modifier stays down for one key. */
@Composable
private fun MacKeysRow(typist: Typist) {
    Row(
        Modifier.fillMaxWidth().height(BAR).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        for ((label, name, keysym) in listOf(Triple("⌘", "Command", Keys.COMMAND), Triple("⌥", "Option", Keys.OPTION), Triple("⌃", "Control", Keys.CONTROL), Triple("⇧", "Shift", Keys.SHIFT))) {
            MacKey(label, name, keysym in typist.armed) { typist.toggle(keysym) }
        }
        for ((label, name, keysym) in listOf(
            Triple("esc", "Escape", Keys.ESCAPE), Triple("tab", "Tab", Keys.TAB), Triple("←", "Left", Keys.LEFT),
            Triple("↑", "Up", Keys.UP), Triple("↓", "Down", Keys.DOWN), Triple("→", "Right", Keys.RIGHT),
        )) {
            MacKey(label, name, false) { typist.press(keysym) }
        }
    }
}

@Composable
private fun RowScope.MacKey(label: String, name: String, isDown: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).weight(1f, fill = false).width(72.dp).clip(RoundedCornerShape(8.dp))
            .background(if (isDown) MaterialTheme.colorScheme.primary else Color(0xFF333338))
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { Text(label, fontSize = 16.sp, fontWeight = FontWeight.Medium) }
}

@Composable
private fun Picture(model: PhoneModel, session: PhoneSession, isLive: Boolean, whole: IntSize, modifier: Modifier) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val state by session.state.collectAsState()
    var size by remember(session) { mutableStateOf(IntSize(1280, 800)) }
    (state as? LinkState.Live)?.let { size = IntSize(it.width, it.height) }

    /** The room there is now. With the keyboard open that is less than [whole], which the Mac's screen keeps filling. */
    var visible by remember { mutableStateOf(IntSize(1, 1)) }
    var viewport by remember(session) { mutableStateOf(Viewport(1f, 1f, 1f, 1280f, 800f)) }
    // In the picture's own pixels.
    var pointer by remember(session) { mutableStateOf(Offset(200f, 200f)) }
    val margin = with(density) { 40.dp.toPx() }

    LaunchedEffect(whole, visible, size) {
        val old = viewport
        viewport = Viewport(whole.width.toFloat(), whole.height.toFloat(), visible.height.toFloat(), size.width.toFloat(), size.height.toFloat(), old.zoom)
            .movedBy(old.left, old.top)
            .let { if (old.pictureWidth == size.width.toFloat()) it.copy() else it.copy(zoom = 1f) }
            .revealing(pointer.x, pointer.y, margin)
        pointer = Offset(pointer.x.coerceIn(0f, size.width - 1f), pointer.y.coerceIn(0f, size.height - 1f))
    }

    val cursor by produceState(CursorState(), session) { session.live.collectLatest { live -> live?.cursor?.collect { value = it } } }
    // Something on the Mac moved it, such as a program.
    LaunchedEffect(cursor.remoteMoves) { cursor.position?.let { pointer = Offset(it.x.toFloat(), it.y.toFloat()) } }

    val actions = remember(session) {
        object : TouchActions {
            private var lastMove = 0L

            private fun put(at: Offset) {
                pointer = Offset(at.x.coerceIn(0f, viewport.pictureWidth - 1), at.y.coerceIn(0f, viewport.pictureHeight - 1))
                session.movePointer(pointer.x, pointer.y)
            }

            override fun nudge(delta: Offset) {
                // Slow fingers are exact, and fast ones cross the screen in one go.
                val now = android.os.SystemClock.uptimeMillis()
                val speed = delta.getDistance() / density.density / (now - lastMove).coerceIn(4, 40)
                lastMove = now
                val gain = 1f + (speed * 1.1f).coerceAtMost(2.5f)
                put(pointer + delta * (gain / viewport.scale))
                viewport = viewport.revealing(pointer.x, pointer.y, margin)
            }

            override fun moveTo(position: Offset) = put(Offset(viewport.toPictureX(position.x), viewport.toPictureY(position.y)))

            override fun click(button: PointerButton) = session.click(button, pointer.x, pointer.y)

            override fun press(button: PointerButton, down: Boolean) = session.button(button, down, pointer.x, pointer.y)

            override fun scroll(delta: Offset) {
                val points = delta / (viewport.scale * session.pixelsPerPoint(size.width))
                session.scroll(points.x, points.y)
            }

            override fun zoom(factor: Float, focus: Offset, moved: Offset) {
                viewport = viewport.zoomedBy(factor, focus.x, focus.y).movedBy(moved.x, moved.y)
            }

            override fun feel() = haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        }
    }

    Box(
        modifier.clipToBounds()
            .onSizeChanged { visible = it }
            .systemGestureExclusion()
            .pointerInput(session) { pointAtTheMac(actions) }
            .pointerInput(session) { touchTheMac(actions, { model.isTouchDirect }, scope) },
    ) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) = session.setSurface(holder.surface)
                        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
                        override fun surfaceDestroyed(holder: SurfaceHolder) = session.setSurface(null)
                    })
                }
            },
            modifier = Modifier.layout { measurable, constraints ->
                val shown = viewport
                val placeable = measurable.measure(Constraints.fixed(shown.width.roundToInt().coerceAtLeast(1), shown.height.roundToInt().coerceAtLeast(1)))
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(IntOffset(shown.left.roundToInt(), shown.top.roundToInt())) }
            },
        )
        val image = remember(cursor.image) { cursor.image?.let(::bitmap) }
        val arrow = remember { PathParser().parsePathString("M0 0 V16.5 L4 12.8 L6.6 18.6 L9.2 17.5 L6.7 11.8 H12 Z").toPath() }
        Canvas(Modifier.fillMaxSize()) {
            if (!isLive) {
                drawRect(Color.Black, alpha = 0.55f)
            } else if (!model.isTouchDirect && cursor.isVisible && !cursor.isCompositedInFrames) {
                val x = viewport.toScreenX(pointer.x)
                val y = viewport.toScreenY(pointer.y)
                val shape = cursor.image
                // As large as on the Mac, but never too small to find.
                val point = maxOf(viewport.scale * session.pixelsPerPoint(size.width), 1.1f * density.density)
                if (image != null && shape != null) {
                    val factor = point / shape.scale.toFloat()
                    drawImage(
                        image, dstOffset = IntOffset((x - shape.hotspot.x * factor).roundToInt(), (y - shape.hotspot.y * factor).roundToInt()),
                        dstSize = IntSize((image.width * factor).roundToInt().coerceAtLeast(1), (image.height * factor).roundToInt().coerceAtLeast(1)),
                    )
                } else {
                    translate(x, y) {
                        drawContext.transform.scale(point, point, Offset.Zero)
                        drawPath(arrow, Color.White, style = Stroke(2f))
                        drawPath(arrow, Color.Black)
                    }
                }
            }
        }
    }

    LaunchedEffect(whole) {
        // Folding and turning pass through sizes that last a moment.
        delay(250)
        session.resize(displayFor(whole, density.density))
    }
}

private fun bitmap(image: CursorImage): ImageBitmap {
    val rgba = image.bgraPixels.copyOf()
    for (i in rgba.indices step 4) {
        val blue = rgba[i]
        rgba[i] = rgba[i + 2]
        rgba[i + 2] = blue
    }
    return Bitmap.createBitmap(image.pixelSize.width, image.pixelSize.height, Bitmap.Config.ARGB_8888).apply { copyPixelsFromBuffer(ByteBuffer.wrap(rgba)) }.asImageBitmap()
}

/** The Mac has the whole screen, which stays on, for as long as this is shown. */
@Composable
private fun WholeScreen() {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as Activity).window
        val bars = WindowCompat.getInsetsController(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

@Composable
private fun Status(model: PhoneModel, session: PhoneSession, state: LinkState) {
    val name = session.mac.name
    if (session.cannotDecode) return Panel("This phone can't show the Mac's picture. It has no decoder for HEVC video at this size.") { Button(model::leave) { Text("Close") } }
    when (state) {
        is LinkState.Live -> Unit
        LinkState.Connecting -> Waiting("Connecting to $name", model::leave)
        LinkState.SigningIn -> Waiting("Signing in to $name", model::leave)
        LinkState.StartingPicture -> Waiting("Starting the picture", model::leave)
        is LinkState.Reconnecting -> Waiting("Reconnecting to $name", model::leave)
        is LinkState.SomeoneElseSignedIn -> Panel("${state.name} is using $name") {
            TextButton(model::leave) { Text("Cancel", color = MaterialTheme.colorScheme.onSurface) }
            Button(session::useOwnSession) { Text("Use my own session") }
        }
        is LinkState.Ended -> {
            var password by remember { mutableStateOf("") }
            Panel(
                state.because.message(),
                field = if (!state.needsPassword) null else ({ Field("Password", password, { password = it }, KeyboardType.Password) { if (password.isNotEmpty()) model.retry(password) } }),
            ) {
                TextButton(model::leave) { Text("Close", color = MaterialTheme.colorScheme.onSurface) }
                Button({ model.retry(password.takeIf { state.needsPassword }) }, enabled = !state.needsPassword || password.isNotEmpty()) { Text("Try again") }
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
    if (isSlow) Panel(text) { TextButton(onCancel) { Text("Cancel", color = MaterialTheme.colorScheme.onSurface) } }
}

@Composable
private fun Panel(text: String, field: (@Composable () -> Unit)? = null, buttons: @Composable () -> Unit) {
    // It takes the touches, so none reach the Mac behind it.
    Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitPointerEvent().changes.forEach { it.consume() } } }, contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            Column(
                Modifier.padding(24.dp).widthIn(min = 260.dp, max = 400.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(text, fontSize = 16.sp, lineHeight = 22.sp)
                field?.invoke()
                Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons() }
            }
        }
    }
}
