package app.ciderpane.android.ui

import android.app.Activity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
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
import app.ciderpane.android.LinkSession
import app.ciderpane.android.MacSession
import app.ciderpane.android.Pointer
import app.ciderpane.android.Session
import app.ciderpane.android.ThisDevice
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.Icon
import app.ciderpane.core.LinkState
import app.ciderpane.core.Viewport
import app.ciderpane.core.fitDisplay
import app.ciderpane.core.Kind
import app.ciderpane.link.Message.Action
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

val BAR = 48.dp

/** A key or button on the black around the picture. */
internal val KEY = Color(0xFF373130)

/** What the bar leaves of an area for the picture. An on-screen keyboard doesn't change it, and a TV has no bar. */
private fun roomForPicture(area: IntSize, density: Float, isTv: Boolean): IntSize {
    val bar = if (isTv) 0 else (BAR.value * density).roundToInt()
    return if (area.width > area.height) IntSize(area.width - bar, area.height) else IntSize(area.width, area.height - bar)
}

/** A phone is small, so the Mac's screen is larger than it, in the same shape. An unfolded one still gets a Retina screen. */
private fun displayFor(room: IntSize, density: Float): DisplayRequest =
    fitDisplay(maxOf(room.width, 1), maxOf(room.height, 1), density.toDouble(), smallestLong = 1080, smallestShort = 800)

/** The display to ask a Mac for before the session's own screen shows. */
@Composable
fun rememberPhoneDisplay(): DisplayRequest {
    val window = LocalWindowInfo.current.containerSize
    val density = LocalDensity.current
    val cutout = WindowInsets.displayCutout
    val area = IntSize(
        window.width - cutout.getLeft(density, LayoutDirection.Ltr) - cutout.getRight(density, LayoutDirection.Ltr),
        window.height - cutout.getTop(density) - cutout.getBottom(density),
    )
    return displayFor(roomForPicture(area, density.density, LocalIsTv.current), density.density)
}

/** One thing that can be done with the other device. */
private class Deed(val icon: Icon, val name: String, val closesBar: Boolean = false, val run: () -> Unit)

@Composable
fun SessionScreen(model: PhoneModel, session: Session) {
    val state by session.state.collectAsState()
    val isTv = LocalIsTv.current
    val isLive = state is LinkState.Live
    val typist = remember(session) { Typist(session.keys, session::key, session::type) }
    val view = LocalView.current
    val keys = remember { KeyCatcher(view.context) }
    var isBarOpen by remember { mutableStateOf(false) }
    // What the keys do shows once by itself, and later when it is asked for.
    var isGuideOpen by remember(session) { mutableStateOf(isTv && session.hasPointer && !model.knowsRemote) }
    val remote = remember(session) {
        if (!isTv) return@remember null
        Remote(session, { model.pointerSpeed }, {
            if (isGuideOpen) {
                isGuideOpen = false
                model.knowsRemote = true
            }
        }) { isBarOpen = true }
    }
    // The bar has the keys while it is open.
    keys.typist = typist.takeIf { !isBarOpen }
    keys.remote = remote?.takeIf { !isBarOpen }?.let { it::take }
    val density = LocalDensity.current
    val isKeyboardOpen = WindowInsets.ime.getBottom(density) > 0
    val link = session as? LinkSession
    val displays = link?.displays?.collectAsState()?.value.orEmpty()

    WholeScreen(model.here)
    // While a computer is on, a swipe from the edge is too easily made by a finger that moves the pointer, so only the button leaves.
    // On a phone or TV it is that one's own Back.
    BackHandler {
        when {
            !isLive -> model.leave()
            isBarOpen -> isBarOpen = false
            isTv -> isBarOpen = true
            !session.hasPointer -> link?.action(Action.BACK)
        }
    }

    val close = Deed(Icon.Close, "Disconnect") { model.leave() }
    // A TV's are on its remote below the picture.
    val buttons = if (session.hasPointer || (!isTv && session.device.kind == Kind.Tv)) emptyList() else buildList {
        add(Deed(Icon.Back, "Back") { link?.action(Action.BACK) })
        add(Deed(Icon.Home, "Home") { link?.action(Action.HOME) })
        if (session.device.kind != Kind.Tv) add(Deed(Icon.Recents, "Recent apps") { link?.action(Action.RECENTS) })
    }
    val others = buildList {
        if (displays.size > 1) add(Deed(Icon.Displays, "Next screen") { link?.nextDisplay() })
        add(Deed(Icon.Keyboard, if (isKeyboardOpen) "Close the keyboard" else "Keyboard", closesBar = true) { if (isKeyboardOpen) keys.close() else keys.open() })
        if (remote != null) {
            if (session.hasPointer) add(Deed(Icon.Help, "Keys", closesBar = true) { isGuideOpen = true })
        } else if (session.hasPointer) {
            add(Deed(if (model.isTouchDirect) Icon.Finger else Icon.Trackpad, if (model.isTouchDirect) "Touch works directly" else "Touch works as a trackpad") { model.isTouchDirect = !model.isTouchDirect })
        }
        add(Deed(if (model.isMuted) Icon.Muted else Icon.Sound, if (model.isMuted) "Unmute" else "Mute") { model.isMuted = !model.isMuted })
    }

    // What a remote with only arrows, OK and Back can't do by itself.
    val moves = if (remote == null) emptyList() else buildList {
        if (session.hasPointer) add(Deed(Icon.RightClick, "Right-click", closesBar = true) { remote.rightClick() })
        if (remote.isPointing) add(Deed(Icon.Finger, if (remote.isHolding) "Let go" else "Hold", closesBar = true) { remote.hold(!remote.isHolding) })
        if (remote.use != ArrowUse.Scroll) add(Deed(Icon.Scroll, "Scroll", closesBar = true) { remote.useFor(ArrowUse.Scroll) })
        if (remote.use != ArrowUse.Pointer) add(Deed(Icon.Mouse, "Use pointer", closesBar = true) { remote.useFor(ArrowUse.Pointer) })
        if (remote.use != ArrowUse.Arrows) add(Deed(Icon.Arrows, "Use arrows", closesBar = true) { remote.useFor(ArrowUse.Arrows) })
        if (remote.isPointing) {
            add(Deed(Icon.Speed, "${model.pointerSpeed} speed") { model.pointerSpeed = model.pointerSpeed.next })
            add(Deed(Icon.Zoom, "Zoom ${remote.zoom.toString().removeSuffix(".0")}×") { remote.zoomFurther() })
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).windowInsetsPadding(WindowInsets.displayCutout)) {
        val area = IntSize(constraints.maxWidth, constraints.maxHeight)
        val isWide = area.width > area.height
        val room = roomForPicture(area, density.density, isTv)
        // A TV's own remote takes the space that its flat picture leaves.
        val hasPad = !isTv && session.device.kind == Kind.Tv
        val flat = room.width * 9 / 16
        val isPadBelow = hasPad && room.height - flat >= with(density) { PAD_HEIGHT.roundToPx() }
        val whole = when {
            isPadBelow -> IntSize(room.width, flat)
            hasPad -> IntSize(room.width - with(density) { PAD_WIDTH.roundToPx() }, room.height)
            else -> room
        }
        CompositionLocalProvider(LocalContentColor provides Color.White) {
            val picture = @Composable { modifier: Modifier ->
                Box(modifier) {
                    Picture(model, session, isLive, whole, remote, Modifier.fillMaxSize())
                    // Under everything and too small to see, but the keyboard needs it on screen.
                    AndroidView({ keys }, Modifier.size(1.dp))
                    link?.let { Blocked(it) }
                    Status(model, session, state)
                }
            }
            val content = @Composable { modifier: Modifier ->
                when {
                    isPadBelow -> Column(modifier) {
                        picture(Modifier.fillMaxWidth().height(with(density) { flat.toDp() }))
                        if (!isKeyboardOpen && isLive) RemotePad(link!!, Modifier.weight(1f).fillMaxWidth())
                    }
                    hasPad -> Row(modifier) {
                        picture(Modifier.weight(1f).fillMaxHeight())
                        Box(Modifier.width(PAD_WIDTH).fillMaxHeight()) { if (!isKeyboardOpen && isLive) RemotePad(link!!, Modifier.fillMaxSize()) }
                    }
                    else -> picture(modifier)
                }
            }
            Column(Modifier.fillMaxSize().imePadding()) {
                if (isTv) {
                    content(Modifier.weight(1f).fillMaxWidth())
                } else if (isWide) {
                    Row(Modifier.weight(1f)) {
                        content(Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.width(BAR).fillMaxHeight(), Arrangement.SpaceBetween) { (listOf(close) + buttons + others).forEach { BarButton(it) } }
                    }
                } else {
                    content(Modifier.weight(1f).fillMaxWidth())
                    if (!isKeyboardOpen) Row(Modifier.fillMaxWidth().height(BAR), Arrangement.SpaceAround) { (listOf(close) + buttons + others).forEach { BarButton(it) } }
                }
                if (isKeyboardOpen && !isTv) ExtraKeysRow(typist)
            }
            if (remote != null && isLive) {
                if (isBarOpen) TvBar(listOf(buttons + moves, others + close)) { isBarOpen = false }
                else if (isGuideOpen) KeyGuide()
                else if (remote.isHolding) Hint(Icon.Finger, "Holding. OK lets go")
                else if (remote.use == ArrowUse.Scroll) Hint(Icon.Scroll, "Scrolling. OK stops")
            }
        }
    }
    LaunchedEffect(isLive, isBarOpen) {
        remote?.letGo()
        if (!isLive) remote?.hold(false)
        if (isLive && !isBarOpen) keys.requestFocus()
    }
    LaunchedEffect(isLive) {
        // A TV's keyboard would stay from the page before, over the picture.
        if (isTv && isLive) keys.close()
    }
}

@Composable
private fun BarButton(deed: Deed) = IconButton(deed.run, Modifier.semantics { contentDescription = deed.name }) { IconImage(deed.icon, color = Color.White) }

/** What the remote's Back button brings up on a TV, and takes away again. */
@Composable
private fun TvBar(rows: List<List<Deed>>, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(bottom = 32.dp), contentAlignment = Alignment.BottomCenter) {
        Column(
            // Past its ends there is only the picture, which would take the remote.
            Modifier.focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
                .clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface).padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            rows.filter { it.isNotEmpty() }.forEachIndexed { row, deeds ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) { deeds.forEachIndexed { index, deed -> TvBarButton(deed, isFirst = row == 0 && index == 0, onClose) } }
            }
        }
    }
}

@Composable
private fun TvBarButton(deed: Deed, isFirst: Boolean, onClose: () -> Unit) {
    var isFocused by remember { mutableStateOf(false) }
    val ink = if (isFocused) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.width(108.dp).then(if (isFirst) Modifier.startsFocused() else Modifier).onFocusChanged { isFocused = it.isFocused }
            .clip(RoundedCornerShape(16.dp)).background(if (isFocused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
            .clickable(role = Role.Button) {
                if (deed.closesBar) onClose()
                deed.run()
            }.padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconImage(deed.icon, color = ink)
        Text(deed.name, color = ink, fontSize = 13.sp, maxLines = 1)
    }
}

/** What each key of the remote does to a computer. Any key takes it away. */
@Composable
private fun KeyGuide() {
    Box(Modifier.fillMaxSize().padding(bottom = 32.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface).padding(horizontal = 28.dp, vertical = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            for ((key, does) in listOf("Arrows" to "Move", "OK" to "Click", "Hold OK" to "Right-click", "OK + arrows" to "Drag", "Back" to "More controls")) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        key, Modifier.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest).padding(horizontal = 12.dp, vertical = 6.dp),
                        color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    )
                    Text(does, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, maxLines = 1)
                }
            }
        }
    }
}

/** What the arrows do now, while that isn't the usual. */
@Composable
private fun Hint(icon: Icon, text: String) {
    Box(Modifier.fillMaxSize().padding(bottom = 32.dp), contentAlignment = Alignment.BottomCenter) {
        Row(
            Modifier.clip(CircleShape).background(MaterialTheme.colorScheme.surface).padding(horizontal = 18.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            IconImage(icon, color = MaterialTheme.colorScheme.onSurface)
            Text(text, color = MaterialTheme.colorScheme.onSurface, fontSize = 15.sp, maxLines = 1)
        }
    }
}

/** Windows can't show or give away its own questions, such as whether a program may change the PC. */
@Composable
private fun BoxScope.Blocked(session: LinkSession) {
    val words by session.blocked.collectAsState()
    Text(
        words ?: return,
        Modifier.align(Alignment.TopCenter).padding(16.dp).widthIn(max = 440.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface).padding(16.dp),
        color = MaterialTheme.colorScheme.onSurface,
    )
}

/** The keys a computer has and a phone's keyboard hasn't. A modifier stays down for one key. */
@Composable
private fun ExtraKeysRow(typist: Typist) {
    Row(
        Modifier.fillMaxWidth().height(BAR).padding(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically,
    ) {
        for (key in typist.keys.modifiers) ExtraKeyButton(key, key.key in typist.armed) { typist.toggle(key.key) }
        for (key in typist.keys.extras) ExtraKeyButton(key, false) { typist.press(key.key) }
    }
}

@Composable
private fun RowScope.ExtraKeyButton(key: ExtraKey, isDown: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(40.dp).weight(1f, fill = false).width(72.dp).clip(RoundedCornerShape(8.dp))
            .background(if (isDown) MaterialTheme.colorScheme.primary else KEY)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = key.name },
        contentAlignment = Alignment.Center,
    ) { Text(key.label, fontSize = if (key.label.length > 3) 13.sp else 16.sp, fontWeight = FontWeight.Medium, maxLines = 1) }
}

@Composable
private fun Picture(model: PhoneModel, session: Session, isLive: Boolean, whole: IntSize, remote: Remote?, modifier: Modifier) {
    val density = LocalDensity.current
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val state by session.state.collectAsState()
    var size by remember(session) { mutableStateOf(IntSize(1280, 800)) }
    (state as? LinkState.Live)?.let { size = IntSize(it.width, it.height) }

    /** The room there is now. With the keyboard open that is less than [whole], which the picture keeps filling. */
    var visible by remember { mutableStateOf(IntSize(1, 1)) }
    var viewport by remember(session) { mutableStateOf(Viewport(1f, 1f, 1f, 1280f, 800f)) }
    // In the picture's own pixels.
    var pointer by remember(session) { mutableStateOf(Offset(200f, 200f)) }
    // Enlarged on a TV, there is always something to see around the pointer.
    val margin by rememberUpdatedState(if (remote != null && remote.zoom > 1f) minOf(whole.width, whole.height) * 0.3f else with(density) { 40.dp.toPx() })

    LaunchedEffect(whole, visible, size) {
        val old = viewport
        viewport = Viewport(whole.width.toFloat(), whole.height.toFloat(), visible.height.toFloat(), size.width.toFloat(), size.height.toFloat(), old.zoom)
            .movedBy(old.left, old.top)
            .let { if (old.pictureWidth == size.width.toFloat()) it.copy() else it.copy(zoom = 1f) }
            .revealing(pointer.x, pointer.y, margin)
        pointer = Offset(pointer.x.coerceIn(0f, size.width - 1f), pointer.y.coerceIn(0f, size.height - 1f))
    }

    if (remote != null) LaunchedEffect(remote.zoom, whole, visible, size) {
        // Into the pointer, so that what it points at stays in sight.
        viewport = viewport.zoomedBy(remote.zoom / viewport.zoom, viewport.toScreenX(pointer.x), viewport.toScreenY(pointer.y)).revealing(pointer.x, pointer.y, margin)
    }

    val cursor by produceState(Pointer(), session) { session.pointer.collect { value = it } }
    // Something over there moved it, such as a program.
    LaunchedEffect(cursor.moves) { if (cursor.moves > 0) pointer = Offset(cursor.x, cursor.y) }

    val actions = remember(session) {
        object : TouchActions {
            private var lastMove = 0L

            private fun put(at: Offset) {
                if (at.x.isNaN() || at.y.isNaN()) return
                pointer = Offset(at.x.coerceIn(0f, viewport.pictureWidth - 1), at.y.coerceIn(0f, viewport.pictureHeight - 1))
                session.movePointer(pointer.x, pointer.y)
            }

            override fun nudge(delta: Offset) {
                // Slow fingers are exact, and fast ones cross the screen in one go.
                val now = android.os.SystemClock.uptimeMillis()
                val speed = delta.getDistance() / density.density / (now - lastMove).coerceIn(4, 40)
                lastMove = now
                val gain = 1f + (speed * 1.1f).coerceAtMost(2.5f)
                glide(delta * gain)
            }

            override fun glide(delta: Offset) {
                put(pointer + delta / viewport.scale)
                viewport = viewport.revealing(pointer.x, pointer.y, margin)
            }

            override fun step(delta: Offset) {
                put(pointer + delta * session.pixelsPerPoint(size.width))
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

    remote?.Drive(actions)
    val isDrawn = isLive && if (session.hasPointer) cursor.isVisible && (remote != null || !model.isTouchDirect) else remote?.isPointing == true

    Box(
        modifier.clipToBounds()
            .onSizeChanged { visible = it }
            .systemGestureExclusion()
            // Two pointers would be one too many.
            .then(if (isDrawn) Modifier.pointerHoverIcon(PointerIcon(android.view.PointerIcon.TYPE_NULL)) else Modifier)
            .pointerInput(session) { pointWithMouse(actions) }
            .pointerInput(session) {
                if (session is LinkSession && !session.hasPointer) {
                    touchThrough({ Offset((it.x - viewport.left) / viewport.width, (it.y - viewport.top) / viewport.height) }, session::finger)
                } else {
                    touchComputer(actions, { model.isTouchDirect }, scope)
                }
            },
    ) {
        AndroidView(
            factory = { context ->
                SurfaceView(context).apply {
                    holder.addCallback(object : SurfaceHolder.Callback {
                        override fun surfaceCreated(holder: SurfaceHolder) {
                            if (!model.here.isTv) runCatching { holder.surface.setFrameRate(model.here.framesPerSecond.toFloat(), Surface.FRAME_RATE_COMPATIBILITY_DEFAULT) }
                            session.setSurface(holder.surface)
                        }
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
        val arrow = remember { PathParser().parsePathString("M0 0 V16.5 L4 12.8 L6.6 18.6 L9.2 17.5 L6.7 11.8 H12 Z").toPath() }
        Canvas(Modifier.fillMaxSize()) {
            if (!isLive) {
                drawRect(Color.Black, alpha = 0.55f)
            } else if (isDrawn) {
                val x = viewport.toScreenX(pointer.x)
                val y = viewport.toScreenY(pointer.y)
                val image = cursor.image
                if (image != null) {
                    // As large as over there, but never too small to find.
                    val factor = maxOf(viewport.scale * cursor.scale, cursor.least * density.density)
                    drawImage(
                        image, dstOffset = IntOffset((x - cursor.hotX * factor).roundToInt(), (y - cursor.hotY * factor).roundToInt()),
                        dstSize = IntSize((image.width * factor).roundToInt().coerceAtLeast(1), (image.height * factor).roundToInt().coerceAtLeast(1)),
                    )
                } else {
                    val point = maxOf(viewport.scale * session.pixelsPerPoint(size.width), 1.3f * density.density)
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

/** The other device has the whole screen, which stays on, for as long as this is shown. */
@Composable
private fun WholeScreen(here: ThisDevice) {
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as Activity).window
        val bars = WindowCompat.getInsetsController(window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Phones slow their screen down when nobody touches it, also while a picture moves on it.
        if (!here.isTv) window.attributes = window.attributes.apply { preferredDisplayModeId = here.fastest()?.modeId ?: 0 }
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            if (!here.isTv) window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
        }
    }
}

@Composable
private fun Status(model: PhoneModel, session: Session, state: LinkState) {
    val name = session.device.name
    if (session.cannotDecode) return Panel("This ${model.here.noun} can't show the picture. It has no decoder for HEVC video at this size.") { Button(model::leave, Modifier.startsFocused().ring()) { Text("Close") } }
    when (state) {
        is LinkState.Live -> Unit
        LinkState.Connecting -> Waiting("Connecting to $name", model::leave)
        LinkState.SigningIn -> Waiting("Signing in to $name", model::leave)
        LinkState.StartingPicture -> Waiting("Starting the picture", model::leave)
        is LinkState.Reconnecting -> Waiting("Reconnecting to $name", model::leave)
        is LinkState.SomeoneElseSignedIn -> Panel("${state.name} is using $name") {
            TextButton(model::leave, Modifier.ring()) { Text("Cancel", color = MaterialTheme.colorScheme.onSurface) }
            Button({ (session as? MacSession)?.useOwnSession() }, Modifier.startsFocused().ring()) { Text("Use my own session") }
        }
        is LinkState.Ended -> {
            var password by remember { mutableStateOf("") }
            Panel(
                state.words,
                field = if (!state.needsPassword) null else ({ Field("Password", password, { password = it }, KeyboardType.Password, onDone = { if (password.isNotEmpty()) model.retry(password) }) }),
            ) {
                TextButton(model::leave, Modifier.ring()) { Text("Close", color = MaterialTheme.colorScheme.onSurface) }
                Button({ model.retry(password.takeIf { state.needsPassword }) }, (if (state.needsPassword) Modifier else Modifier.startsFocused()).ring(), enabled = !state.needsPassword || password.isNotEmpty()) { Text("Try again") }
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
    if (isSlow) Panel(text) { TextButton(onCancel, Modifier.startsFocused().ring()) { Text("Cancel", color = MaterialTheme.colorScheme.onSurface) } }
}

@Composable
private fun Panel(text: String, field: (@Composable () -> Unit)? = null, buttons: @Composable () -> Unit) {
    // It takes the touches, so none reach the picture behind it.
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
