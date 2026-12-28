package app.ciderpane.android.ui

import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ciderpane.android.LinkSession
import app.ciderpane.android.PointerSpeed
import app.ciderpane.android.Session
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.link.Message.Action
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the arrows of a TV's remote do. */
enum class ArrowUse { Pointer, Arrows, Scroll }

/**
 * Uses another device with a TV's remote. Its arrows move a pointer, and faster the longer they are held. OK clicks, holding
 * it opens the menu, and holding it while moving drags. Or the arrows are the other device's own arrows, which suits a TV.
 *
 * Many remotes have only arrows, OK and Back, so everything can also be reached from the bar that Back opens.
 */
class Remote(private val session: Session, private val speed: () -> PointerSpeed, private val onKey: () -> Unit, private val onBack: () -> Unit) {
    private val kind = session.device.kind
    var use by mutableStateOf(if (kind == Kind.Tv) ArrowUse.Arrows else ArrowUse.Pointer)
    val isPointing get() = use != ArrowUse.Arrows

    /** How much larger than usual the picture is, around the pointer. */
    var zoom by mutableStateOf(1f)
        private set

    fun zoomFurther() {
        zoom = ZOOMS[(ZOOMS.indexOf(zoom) + 1) % ZOOMS.size]
    }

    /** The button stays down, for dragging without holding OK, until [hold] or OK lets it go. */
    var isHolding by mutableStateOf(false)
        private set

    /** Also ends whatever the bar began before. */
    fun useFor(next: ArrowUse) {
        hold(false)
        use = next
    }

    fun hold(isDown: Boolean) {
        if (isDown == isHolding) return
        isHolding = isDown
        actions?.press(PointerButton.Primary, isDown)
    }

    fun rightClick() {
        hold(false)
        actions?.click(PointerButton.Secondary)
    }

    /** Which way the pointer goes for as long as an arrow is held. */
    private var direction by mutableStateOf(Offset.Zero)

    /** Which way it scrolls for as long as a key is held: up is more than zero. */
    private var scrolling by mutableStateOf(Offset.Zero)
    private val arrows = LinkedHashSet<Int>()
    private var actions: TouchActions? = null
    private var density = 1f

    /** The keys that went down in here. Their ends belong here too. */
    private val mine = HashMap<Int, () -> Unit>()

    private enum class Ok { Up, Down, Dragging, Done }

    private var ok = Ok.Up

    /** Moves the pointer with [actions]. */
    @Composable
    fun Drive(actions: TouchActions) {
        this.actions = actions
        density = LocalDensity.current.density
        LaunchedEffect(direction) {
            // The key can go up before this ends, so it keeps the way it began with.
            val way = direction
            if (way == Offset.Zero) {
                heldSince = 0
                return@LaunchedEffect
            }
            var last = withFrameNanos { it }
            if (heldSince == 0L) heldSince = last
            while (true) {
                val now = withFrameNanos { it }
                actions.glide(way / way.getDistance() * (glideSpeed((now - heldSince) / 1e9f) * speed().factor * density * (now - last) / 1e9f))
                last = now
            }
        }
        LaunchedEffect(scrolling) {
            val way = scrolling
            if (way == Offset.Zero) return@LaunchedEffect
            var last = withFrameNanos { it }
            val start = last
            while (true) {
                val now = withFrameNanos { it }
                val points = scrollSpeed((now - start) / 1e9f) * (now - last) / 1e9f
                if (points > 0) session.scroll(way.x * points, way.y * points)
                last = now
            }
        }
    }

    private var heldSince = 0L

    private fun scroll(key: Int, way: Offset) {
        session.scroll(way.x * SCROLL_STEP, way.y * SCROLL_STEP)
        scrolling = way
        mine[key] = { if (scrolling == way) scrolling = Offset.Zero }
    }

    /** Nothing stays pressed, as when the bar opens. */
    fun letGo() {
        val ends = mine.values.toList()
        mine.clear()
        ends.forEach { it() }
    }

    fun take(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_UP) {
            val end = mine.remove(event.keyCode) ?: return event.keyCode in SWITCHES && isRemote(event)
            end()
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        if (event.repeatCount == 0) onKey()
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.repeatCount == 0) mine[event.keyCode] = onBack
            return true
        }
        if (!isRemote(event)) return false
        val isFirst = event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT ->
                when (use) {
                    ArrowUse.Pointer -> if (isFirst) steer(event.keyCode)
                    ArrowUse.Arrows -> arrow(event.keyCode, isFirst)
                    ArrowUse.Scroll -> if (isFirst) scroll(event.keyCode, way(event.keyCode))
                }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (isHolding || use == ArrowUse.Scroll) {
                    // OK ends what the bar began, and does nothing else.
                    if (isFirst) {
                        if (isHolding) hold(false) else use = ArrowUse.Pointer
                        mine[event.keyCode] = {}
                    }
                } else if (!isPointing) arrow(event.keyCode, isFirst) else if (session.hasPointer) click(event, isFirst) else if (isFirst) {
                    // A finger, so that holding it is the other device's own long press.
                    actions?.press(PointerButton.Primary, true)
                    mine[event.keyCode] = { actions?.press(PointerButton.Primary, false) }
                }
            KeyEvent.KEYCODE_MENU -> if (isFirst && isPointing) rightClick()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN -> if (isFirst) scroll(event.keyCode, Offset(0f, -1f))
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP -> if (isFirst) scroll(event.keyCode, Offset(0f, 1f))
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE ->
                if (isFirst) { if (kind == Kind.Tv) (session as LinkSession).action(Action.PLAY_PAUSE) else use = if (isPointing) ArrowUse.Arrows else ArrowUse.Pointer }
            else -> return false
        }
        return true
    }

    private fun steer(key: Int) {
        arrows += key
        if (ok == Ok.Down) {
            ok = Ok.Dragging
            actions?.press(PointerButton.Primary, true)
        }
        aim()
        // One press is one small step, the same each time. Only a key that is held glides.
        if (direction != Offset.Zero) actions?.step(direction / direction.getDistance() * (STEP * speed().factor))
        mine[key] = {
            arrows -= key
            aim()
        }
    }

    private fun aim() {
        fun way(minus: Int, plus: Int) = (if (plus in arrows) 1f else 0f) - (if (minus in arrows) 1f else 0f)
        direction = Offset(way(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT), way(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN))
    }

    /** Which way the arrow scrolls. Down shows what is below, as a wheel does. */
    private fun way(key: Int) = when (key) {
        KeyEvent.KEYCODE_DPAD_UP -> Offset(0f, 1f)
        KeyEvent.KEYCODE_DPAD_DOWN -> Offset(0f, -1f)
        KeyEvent.KEYCODE_DPAD_LEFT -> Offset(1f, 0f)
        else -> Offset(-1f, 0f)
    }

    private fun click(event: KeyEvent, isFirst: Boolean) {
        if (isFirst) {
            ok = Ok.Down
            // An arrow that is already held goes on, and now drags.
            if (arrows.isNotEmpty()) {
                ok = Ok.Dragging
                actions?.press(PointerButton.Primary, true)
            }
            mine[event.keyCode] = {
                if (ok == Ok.Dragging) actions?.press(PointerButton.Primary, false) else if (ok == Ok.Down) actions?.click(PointerButton.Primary)
                ok = Ok.Up
            }
        } else if (ok == Ok.Down && event.eventTime - event.downTime >= LONG_MS) {
            ok = Ok.Done
            actions?.click(PointerButton.Secondary)
        }
    }

    /** The other device's own arrow. */
    private fun arrow(key: Int, isFirst: Boolean) {
        val link = session as? LinkSession
        if (link != null && !session.hasPointer) {
            link.action(
                when (key) {
                    KeyEvent.KEYCODE_DPAD_UP -> Action.UP
                    KeyEvent.KEYCODE_DPAD_DOWN -> Action.DOWN
                    KeyEvent.KEYCODE_DPAD_LEFT -> Action.LEFT
                    KeyEvent.KEYCODE_DPAD_RIGHT -> Action.RIGHT
                    else -> if (isFirst) Action.SELECT else return
                },
            )
            return
        }
        val there = with(session.keys) {
            when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> up
                KeyEvent.KEYCODE_DPAD_DOWN -> down
                KeyEvent.KEYCODE_DPAD_LEFT -> left
                KeyEvent.KEYCODE_DPAD_RIGHT -> right
                else -> enter
            }
        }
        if (isFirst || session.keys.repeats) session.key(there, true)
        if (isFirst) mine[key] = { session.key(there, false) }
    }

    private val typed = HashSet<Int>()

    /** Some remotes say they are keyboards. One that never typed a letter isn't. */
    private fun isRemote(event: KeyEvent): Boolean {
        if (event.keyCode in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z) typed += event.deviceId
        val device = event.device ?: return true
        val isKeyboard = !device.isVirtual && event.deviceId != KeyCharacterMap.VIRTUAL_KEYBOARD && device.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        return !isKeyboard || ("remote" in device.name.lowercase() && event.deviceId !in typed)
    }

    internal companion object {
        /** In dp for each second. */
        const val SLOWEST = 70f
        const val FASTEST = 950f

        /** For each press, in points of the other device's own screen. */
        const val STEP = 3f
        const val LONG_MS = 500L

        /** In points, for each press. A wheel's step is 100. */
        const val SCROLL_STEP = 50f
        val ZOOMS = listOf(1f, 1.5f, 2f, 3f)

        /** How fast the pointer goes after the arrow was held for so many seconds: not at all, then slowly, then ever faster. */
        fun glideSpeed(held: Float) = if (held < 0.2f) 0f else SLOWEST + (FASTEST - SLOWEST) * ((held - 0.6f) / 1.2f).coerceIn(0f, 1f).let { it * it }

        /** The same for scrolling, in points for each second. */
        fun scrollSpeed(held: Float) = if (held < 0.25f) 0f else 500f + 1500f * ((held - 0.8f) / 1.5f).coerceIn(0f, 1f)

        /** What only a remote has, and nothing else here should get. */
        val SWITCHES = setOf(KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN)
    }
}

internal val PAD_WIDTH = 224.dp
internal val PAD_HEIGHT = 300.dp

/** A TV's remote on a phone's screen. */
@Composable
internal fun RemotePad(session: LinkSession, modifier: Modifier) {
    Column(modifier, Arrangement.spacedBy(24.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Box(Modifier.size(208.dp).clip(CircleShape).background(KEY), contentAlignment = Alignment.Center) {
            PadKey("Up", Modifier.offset(y = (-72).dp), repeats = true, { session.action(Action.UP) }) { IconImage(Icon.Back, Modifier.rotate(90f), Color.White) }
            PadKey("Down", Modifier.offset(y = 72.dp), repeats = true, { session.action(Action.DOWN) }) { IconImage(Icon.Back, Modifier.rotate(-90f), Color.White) }
            PadKey("Left", Modifier.offset(x = (-72).dp), repeats = true, { session.action(Action.LEFT) }) { IconImage(Icon.Back, color = Color.White) }
            PadKey("Right", Modifier.offset(x = 72.dp), repeats = true, { session.action(Action.RIGHT) }) { IconImage(Icon.Back, Modifier.rotate(180f), Color.White) }
            PadKey("OK", Modifier.clip(CircleShape).background(Color(0xFF574E4C)), repeats = false, { session.action(Action.SELECT) }, 80) {
                Text("OK", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            for ((icon, name, action) in listOf(
                Triple(Icon.Back, "Back", Action.BACK), Triple(Icon.Home, "Home", Action.HOME), Triple(Icon.PlayPause, "Play or pause", Action.PLAY_PAUSE),
            )) PadKey(name, Modifier.clip(CircleShape).background(KEY), repeats = false, { session.action(action) }, 56) { IconImage(icon, color = Color.White) }
        }
    }
}

/** Works as it goes down, as a remote's key does, and again and again while it is held if it [repeats]. */
@Composable
private fun PadKey(name: String, modifier: Modifier, repeats: Boolean, press: () -> Unit, size: Int = 64, content: @Composable () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    Box(
        modifier.size(size.dp).pointerInput(name) {
            awaitEachGesture {
                awaitFirstDown().consume()
                haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
                press()
                val again = if (!repeats) null else scope.launch {
                    delay(400)
                    while (true) {
                        press()
                        delay(110)
                    }
                }
                try {
                    do {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                } finally {
                    again?.cancel()
                }
            }
        }.semantics {
            contentDescription = name
            role = Role.Button
            onClick {
                press()
                true
            }
        },
        contentAlignment = Alignment.Center,
    ) { content() }
}
