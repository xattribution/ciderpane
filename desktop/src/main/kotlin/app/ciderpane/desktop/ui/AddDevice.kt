package app.ciderpane.desktop.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.ciderpane.core.CodePicture
import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.DevicePairing
import app.ciderpane.desktop.AppModel
import app.ciderpane.desktop.windows.FoundDevice
import app.ciderpane.link.Address
import app.ciderpane.link.PinBook
import kotlin.math.floor

/** What the form adds: a Mac, or a device with Ciderpane on it, which tells itself what it is. */
@Composable
internal fun KindChoice(kind: Kind, onKind: (Kind) -> Unit) = Choice(listOf(Kind.Mac to "Mac", Kind.Phone to "Phone, PC or TV"), if (kind.isLinked) Kind.Phone else Kind.Mac, onKind)

/** One of a few, side by side. */
@Composable
internal fun <T> Choice(of: List<Pair<T, String>>, chosen: T, onChoose: (T) -> Unit) {
    val colors = LocalColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.control)).background(colors.fill).padding(3.dp)) {
        of.forEach { (choice, name) ->
            val isOn = choice == chosen
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).height(32.dp).clip(RoundedCornerShape(Radius.control)).background(if (isOn) colors.accent else colors.fill)
                    .focusRing(source).selectable(isOn, source, null, role = Role.Tab) { onChoose(choice) },
                contentAlignment = Alignment.Center,
            ) { Text(name, Type.strong, if (isOn) colors.onAccent else colors.ink) }
        }
    }
}

/** Pairs with a device that shares its screen: it scans the code, or its PIN is typed here. */
@Composable
internal fun AddDevice(
    model: AppModel,
    found: List<FoundDevice>?,
    code: String,
    canCancel: Boolean,
    onCancel: () -> Unit,
    onKind: (Kind) -> Unit,
    onOpen: (Device) -> Unit,
) {
    var pairing by remember { mutableStateOf<DevicePairing?>(null) }
    var isSettingPin by remember { mutableStateOf(false) }
    DisposableEffect(pairing) {
        val current = pairing
        onDispose { current?.close() }
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(Radius.region)).background(LocalColors.current.surface).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val current = pairing
            if (current != null) {
                Pairing(current, onAgain = { pairing = null }) { device -> onOpen(model.book.addPaired(device)) }
            } else if (isSettingPin) {
                SetPin(model.pin) { isSettingPin = false }
            } else {
                KindChoice(Kind.Phone, onKind)
                Code(code, Modifier.align(Alignment.CenterHorizontally))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("To add a phone, scan this with it.", modifier = Modifier.weight(1f))
                    Info("On the phone, open “Share this phone” in Ciderpane and tap “Add a device”. For a PC or TV, turn on sharing there and choose it below.")
                }
                Choose(found, canCancel, onCancel) { pairing = model.pair(it) }
                ThisPin(model.pin) { isSettingPin = true }
            }
        }
    }
}

/** Always dark on white, as cameras expect it. */
@Composable
internal fun Code(text: String, modifier: Modifier, description: String = "Code to scan with the phone") {
    val rows = remember(text) { CodePicture.of(text) }
    Canvas(modifier.size(232.dp).clip(RoundedCornerShape(Radius.control)).background(Color.White).semantics { contentDescription = description }) {
        // Whole pixels, so that no hairlines show between the squares.
        val square = floor(size.width / (rows.size + 8))
        val start = floor((size.width - square * rows.size) / 2)
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, isDark -> if (isDark) drawRect(Color.Black, Offset(start + x * square, start + y * square), Size(square, square)) }
        }
    }
}

@Composable
private fun Choose(found: List<FoundDevice>?, canCancel: Boolean, onCancel: () -> Unit, onPair: (List<Address>) -> Unit) {
    var typed by remember { mutableStateOf("") }
    val address = Address.parse(typed, Kind.Phone.usualPort)
    if (!found.isNullOrEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Or choose it here", Type.strong, modifier = Modifier.padding(bottom = 4.dp))
            found.forEach { device ->
                FoundRow(device, isSelected = false) { onPair(device.hosts.mapNotNull { Address.parse(it, Kind.Phone.usualPort) }) }
            }
        }
    }
    Field("Address", typed, { typed = it }, hint = "Name or IP address", onEnter = { address?.let { onPair(listOf(it)) } })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.weight(1f))
        if (canCancel) Button("Cancel", onCancel)
        Button("Pair", { address?.let { onPair(listOf(it)) } }, isPrimary = true, isEnabled = address != null)
    }
}

@Composable
internal fun ThisPin(pin: PinBook, onSet: () -> Unit) {
    val state by pin.state.collectAsState()
    Box(Modifier.fillMaxWidth().height(1.dp).background(LocalColors.current.fill))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("PIN of this PC", Type.strong, modifier = Modifier.weight(1f))
        if (state == PinBook.State.Locked) Text("Too many wrong tries", color = LocalColors.current.bad, modifier = Modifier.padding(end = 10.dp))
        Button(if (state == PinBook.State.Off) "Set" else "Change", onSet)
    }
}

@Composable
internal fun SetPin(pin: PinBook, onDone: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    val isPin = PinBook.isPin(typed)
    val isSet = pin.state.collectAsState().value != PinBook.State.Off
    fun save() {
        if (!isPin) return
        pin.set(typed)
        onDone()
    }
    Text("PIN of this PC", Type.title)
    Text("Type it on another device to pair it with this PC.")
    Field("${PinBook.LENGTH.first} to ${PinBook.LENGTH.last} digits", typed, { typed = it.filter { digit -> digit in '0'..'9' }.take(PinBook.LENGTH.last) }, focus = focus, onEnter = ::save)
    if (isPin && PinBook.isObvious(typed)) Text("This is one of the first that anyone would try.", color = LocalColors.current.bad)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (isSet) Button("Remove", { pin.set(null); onDone() })
        Spacer(Modifier.weight(1f))
        Button("Cancel", onDone)
        Button("Save", ::save, isPrimary = true, isEnabled = isPin)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun ColumnScope.Pairing(pairing: DevicePairing, onAgain: () -> Unit, onPaired: (Device) -> Unit) {
    val state by pairing.state.collectAsState()
    val now = state
    var typed by remember { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun enter() {
        if (PinBook.isPin(typed)) pairing.enter(typed)
    }
    LaunchedEffect(now) { if (now is DevicePairing.State.Paired) onPaired(now.device) }
    when (now) {
        DevicePairing.State.Connecting -> Text("Connecting")
        is DevicePairing.State.NeedsPin -> {
            Text(now.name, Type.title)
            Field("PIN of ${now.name}", typed, { typed = it.filter { digit -> digit in '0'..'9' }.take(PinBook.LENGTH.last) }, isPassword = true, focus = focus, onEnter = ::enter)
            if (now.problem != null) Text(now.problem!!, color = LocalColors.current.bad)
            LaunchedEffect(now.problem) {
                typed = ""
                focus.requestFocus()
            }
        }
        is DevicePairing.State.Compare -> {
            Text(if (now.isConfirmed) "Choose Allow on ${now.name}" else "Does ${now.name} show this number?")
            Text(now.digits, Type.digits, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        is DevicePairing.State.Paired -> Text("Paired")
        is DevicePairing.State.Failed -> Text(now.words)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.weight(1f))
        when (now) {
            is DevicePairing.State.NeedsPin -> {
                Button("Cancel", onAgain)
                Button(if (now.isChecking) "Checking" else "Pair", ::enter, isPrimary = true, isEnabled = PinBook.isPin(typed) && !now.isChecking)
            }
            is DevicePairing.State.Compare -> {
                Button(if (now.isConfirmed) "Cancel" else "No, it's different", onAgain)
                if (!now.isConfirmed) Button("Yes, it's the same", pairing::confirm, isPrimary = true)
            }
            is DevicePairing.State.Failed -> Button("Back", onAgain, isPrimary = true)
            else -> Button("Cancel", onAgain)
        }
    }
}
