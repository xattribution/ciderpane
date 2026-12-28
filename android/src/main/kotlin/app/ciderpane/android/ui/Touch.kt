package app.ciderpane.android.ui

import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.isTertiaryPressed
import androidx.compose.ui.input.pointer.positionChangeIgnoreConsumed
import androidx.compose.ui.input.pointer.util.VelocityTracker
import app.ciderpane.link.Message.Touch.Phase
import androidx.compose.ui.input.pointer.PointerId
import dev.sebastiano.geppetto.session.engine.HighPerformanceSession.PointerButton
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What fingers do to a computer. All positions are on this screen. */
interface TouchActions {
    /** Moves the pointer by this much of the screen, as on a trackpad. */
    fun nudge(delta: Offset)

    /** Moves the pointer by exactly this much of the screen. */
    fun glide(delta: Offset)

    /** Moves the pointer by exactly this many points of the other device's screen, however large it is shown. */
    fun step(delta: Offset)

    /** Puts the pointer at this place. */
    fun moveTo(position: Offset)

    fun click(button: PointerButton)

    fun press(button: PointerButton, down: Boolean)

    fun scroll(delta: Offset)

    fun zoom(factor: Float, focus: Offset, moved: Offset)

    /** Something is now held, which the finger should feel. */
    fun feel()
}

private enum class Doing { Nothing, Moving, Dragging, Holding, Scrolling, Zooming }

/**
 * One finger moves the pointer and taps click. Two fingers scroll, pinch to zoom, and tap for the
 * other button. Holding, or tapping and then moving, drags.
 *
 * When [isDirect], the screen itself is touched instead: a tap clicks right there, one finger
 * scrolls, and holding opens the menu or drags.
 */
suspend fun PointerInputScope.touchComputer(actions: TouchActions, isDirect: () -> Boolean, scope: CoroutineScope) {
    var lastTapEnd = 0L
    var lastTapAt = Offset.Zero
    var fling: Job? = null
    awaitEachGesture {
        val first = awaitPointerEvent().changes.first()
        if (first.type == PointerType.Mouse || !first.pressed) return@awaitEachGesture
        fling?.cancel()
        val slop = viewConfiguration.touchSlop
        val direct = isDirect()
        val isSecondTap = first.uptimeMillis - lastTapEnd < viewConfiguration.doubleTapTimeoutMillis && (first.position - lastTapAt).getDistance() < slop * 6
        val velocity = VelocityTracker()
        var doing = Doing.Nothing
        var fingers = 1
        var most = 1
        var travel = Offset.Zero
        var startSpan = 0f
        var lastSpan = 0f
        var wasDraggingButton = false
        var end = first.uptimeMillis
        try {
            while (true) {
                val event: PointerEvent? = if (doing == Doing.Nothing && most == 1) {
                    val left = viewConfiguration.longPressTimeoutMillis - (end - first.uptimeMillis)
                    if (left <= 0) null else withTimeoutOrNull(left) { awaitPointerEvent() }
                } else {
                    awaitPointerEvent()
                }
                if (event == null) {
                    // Held still.
                    if (direct) actions.moveTo(first.position)
                    actions.feel()
                    doing = if (direct) Doing.Holding else Doing.Dragging
                    if (doing == Doing.Dragging) {
                        wasDraggingButton = true
                        actions.press(PointerButton.Primary, true)
                    }
                    continue
                }
                val down = event.changes.filter { it.pressed }
                end = event.changes.first().uptimeMillis
                event.changes.forEach { it.consume() }
                if (down.isEmpty()) break
                val center = down.fold(Offset.Zero) { sum, change -> sum + change.position } / down.size.toFloat()
                val moved = down.fold(Offset.Zero) { sum, change -> sum + change.positionChangeIgnoreConsumed() } / down.size.toFloat()
                val span = if (down.size < 2) 0f else (down[0].position - down[1].position).getDistance()
                if (down.size != fingers) {
                    fingers = down.size
                    most = maxOf(most, fingers)
                    if (doing == Doing.Nothing) travel = Offset.Zero
                    startSpan = span
                    lastSpan = span
                    velocity.resetTracking()
                    continue
                }
                travel += moved
                if (doing == Doing.Nothing) {
                    val isPinch = fingers >= 2 && abs(span - startSpan) > slop * 1.5f && abs(span - startSpan) > travel.getDistance()
                    if (isPinch) {
                        doing = Doing.Zooming
                    } else if (travel.getDistance() > slop && fingers == most) {
                        doing = when {
                            fingers >= 2 -> Doing.Scrolling
                            isSecondTap && !direct -> Doing.Dragging
                            direct -> Doing.Scrolling
                            else -> Doing.Moving
                        }
                        if (doing == Doing.Scrolling && direct) actions.moveTo(first.position)
                        if (doing == Doing.Dragging) {
                            wasDraggingButton = true
                            actions.press(PointerButton.Primary, true)
                        }
                    }
                }
                when (doing) {
                    Doing.Nothing -> Unit
                    Doing.Moving -> if (fingers == 1) actions.nudge(moved)
                    Doing.Dragging -> if (direct) actions.moveTo(center) else actions.nudge(moved)
                    Doing.Holding -> if (travel.getDistance() > slop) {
                        wasDraggingButton = true
                        actions.press(PointerButton.Primary, true)
                        doing = Doing.Dragging
                    }
                    Doing.Scrolling -> if (fingers == most) {
                        velocity.addPosition(end, travel)
                        actions.scroll(moved)
                    }
                    Doing.Zooming -> if (fingers >= 2) {
                        if (lastSpan > 0) actions.zoom(span / lastSpan, center, moved)
                        lastSpan = span
                    }
                }
            }
        } finally {
            // Also when the gesture is taken away, as by a call or a fold.
            if (wasDraggingButton) actions.press(PointerButton.Primary, false)
        }
        when (doing) {
            Doing.Nothing -> if (end - first.uptimeMillis < viewConfiguration.longPressTimeoutMillis) {
                if (direct) actions.moveTo(first.position)
                actions.click(if (most == 1) PointerButton.Primary else PointerButton.Secondary)
                if (most == 1) {
                    lastTapEnd = end
                    lastTapAt = first.position
                }
            }
            Doing.Holding -> actions.click(PointerButton.Secondary)
            Doing.Scrolling -> {
                val speed = velocity.calculateVelocity()
                fling = scope.launch {
                    // It rolls on along the way the fingers went, as everything on a phone does.
                    val start = Offset(speed.x, speed.y)
                    val length = start.getDistance()
                    if (length < 200 * density) return@launch
                    var last = 0f
                    AnimationState(0f, length).animateDecay(exponentialDecay(1.6f)) {
                        actions.scroll(start / length * (value - last))
                        last = value
                    }
                }
            }
            else -> Unit
        }
    }
}

/** A real mouse, or a trackpad on a tablet's keyboard, points as it does on a computer. */
suspend fun PointerInputScope.pointWithMouse(actions: TouchActions) = awaitPointerEventScope {
    val held = HashSet<PointerButton>()
    while (true) {
        val event = awaitPointerEvent(PointerEventPass.Initial)
        val change = event.changes.first()
        if (change.type != PointerType.Mouse) continue
        change.consume()
        if (event.type == PointerEventType.Scroll) {
            actions.scroll(change.scrollDelta * -48f * density)
            continue
        }
        actions.moveTo(change.position)
        val pressed = buildSet {
            if (event.buttons.isPrimaryPressed) add(PointerButton.Primary)
            if (event.buttons.isSecondaryPressed) add(PointerButton.Secondary)
            if (event.buttons.isTertiaryPressed) add(PointerButton.Middle)
        }
        (pressed - held).forEach { actions.press(it, true) }
        (held - pressed).forEach { actions.press(it, false) }
        held.clear()
        held += pressed
    }
}

/**
 * Every finger here is a finger there. [send] gets places from 0 to 1, as [place] finds them. A finger that comes down
 * beside the picture does nothing.
 */
suspend fun PointerInputScope.touchThrough(place: (Offset) -> Offset, send: (finger: Int, phase: Phase, x: Float, y: Float) -> Unit) = awaitPointerEventScope {
    val fingers = HashMap<PointerId, Int>()
    val last = HashMap<Int, Offset>()
    try {
        while (true) {
            for (change in awaitPointerEvent().changes) {
                if (change.type == PointerType.Mouse) continue
                val at = place(change.position)
                val finger = fingers[change.id]
                if (finger == null) {
                    if (!change.pressed || change.isConsumed || at.x !in 0f..1f || at.y !in 0f..1f) continue
                    val free = (0..9).firstOrNull { it !in fingers.values } ?: continue
                    fingers[change.id] = free
                    last[free] = at
                    send(free, Phase.Down, at.x, at.y)
                } else if (!change.pressed) {
                    fingers -= change.id
                    last -= finger
                    send(finger, Phase.Up, at.x, at.y)
                } else if (at != last[finger]) {
                    last[finger] = at
                    send(finger, Phase.Move, at.x, at.y)
                }
                change.consume()
            }
        }
    } finally {
        // None may stay down over there, as when a call takes this screen.
        last.forEach { (finger, at) -> send(finger, Phase.Up, at.x, at.y) }
    }
}
