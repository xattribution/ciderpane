package app.ciderpane.desktop.ui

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
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.PhonePairing
import app.ciderpane.desktop.AppModel
import app.ciderpane.desktop.windows.FoundDevice
import app.ciderpane.link.Address
import kotlinx.coroutines.delay

/** What the form adds. */
@Composable
internal fun KindChoice(kind: Kind, onKind: (Kind) -> Unit) {
    val colors = LocalColors.current
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.control)).background(colors.fill).padding(3.dp)) {
        Kind.entries.forEach { choice ->
            val isOn = choice == kind
            val source = remember { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).height(32.dp).clip(RoundedCornerShape(Radius.control)).background(if (isOn) colors.accent else colors.fill)
                    .focusRing(source).selectable(isOn, source, null, role = Role.Tab) { onKind(choice) },
                contentAlignment = Alignment.Center,
            ) { Text(choice.name, Type.strong, if (isOn) colors.onAccent else colors.ink) }
        }
    }
}

/** Finds a phone that shares its screen, and pairs with it. */
@Composable
internal fun AddPhone(
    model: AppModel,
    find: suspend () -> List<FoundDevice>,
    canCancel: Boolean,
    onCancel: () -> Unit,
    onKind: (Kind) -> Unit,
    onOpen: (Device) -> Unit,
) {
    var pairing by remember { mutableStateOf<PhonePairing?>(null) }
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
                Pairing(current, onAgain = { pairing = null }) { phone -> onOpen(model.book.addPaired(phone)) }
            } else {
                KindChoice(Kind.Phone, onKind)
                Choose(find, canCancel, onCancel) { pairing = model.pair(it) }
            }
        }
    }
}

@Composable
private fun Choose(find: suspend () -> List<FoundDevice>, canCancel: Boolean, onCancel: () -> Unit, onPair: (List<Address>) -> Unit) {
    // Sharing is often turned on only once this page is open.
    val found by produceState<List<FoundDevice>?>(null) {
        while (true) {
            value = find()
            delay(1500)
        }
    }
    var typed by remember { mutableStateOf("") }
    val address = Address.parse(typed, Kind.Phone.usualPort)
    if (found.isNullOrEmpty()) {
        Text(if (found == null) "Looking for phones" else "Turn on “Share this phone” in Ciderpane on the phone.")
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            found!!.forEach { phone ->
                FoundRow(phone, isSelected = false) { onPair(phone.hosts.mapNotNull { Address.parse(it, Kind.Phone.usualPort) }) }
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
private fun ColumnScope.Pairing(pairing: PhonePairing, onAgain: () -> Unit, onPaired: (Device) -> Unit) {
    val state by pairing.state.collectAsState()
    val now = state
    LaunchedEffect(now) { if (now is PhonePairing.State.Paired) onPaired(now.phone) }
    when (now) {
        PhonePairing.State.Connecting -> Text("Connecting to the phone")
        is PhonePairing.State.Compare -> {
            Text(if (now.isConfirmed) "Tap Allow on ${now.name}" else "Does ${now.name} show this number?")
            Text(now.digits, Type.digits, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
        is PhonePairing.State.Paired -> Text("Paired")
        is PhonePairing.State.Failed -> Text(now.words)
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Spacer(Modifier.weight(1f))
        when (now) {
            is PhonePairing.State.Compare -> {
                Button(if (now.isConfirmed) "Cancel" else "No, it's different", onAgain)
                if (!now.isConfirmed) Button("Yes, it's the same", pairing::confirm, isPrimary = true)
            }
            is PhonePairing.State.Failed -> Button("Back", onAgain, isPrimary = true)
            else -> Button("Cancel", onAgain)
        }
    }
}
