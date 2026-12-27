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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.desktop.AppModel
import app.ciderpane.desktop.share.PcSharing
import app.ciderpane.desktop.windows.StartsWithWindows
import app.ciderpane.link.Host
import app.ciderpane.link.Message
import app.ciderpane.link.PairingCode
import app.ciderpane.link.PairingFailed
import app.ciderpane.link.PinBook
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Turns sharing of this PC on and off, and shows who may see it. */
@Composable
internal fun ShareScreen(model: AppModel, onBack: () -> Unit) {
    var isSettingPin by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<Host.Waiting?>(null) }
    val host by model.sharing.host.collectAsState()
    val request by remember(host) { host?.request ?: MutableStateFlow(null) }.collectAsState()
    // Someone can ask only while a person looks at this page.
    DisposableEffect(host) {
        host?.takesRequests = true
        onDispose { host?.takesRequests = false }
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(Radius.region)).background(LocalColors.current.surface).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            val open = host
            val asks = request
            val waiting = asked
            when {
                asks != null -> Asked(asks)
                open != null && waiting != null -> ItsPin(open, waiting) { asked = null }
                isSettingPin -> SetPin(model.pin) { isSettingPin = false }
                else -> Sharing(model, open, { isSettingPin = true }, { asked = it }, onBack)
            }
        }
    }
}

@Composable
private fun ColumnScope.Sharing(model: AppModel, host: Host?, onSetPin: () -> Unit, onPin: (Host.Waiting) -> Unit, onBack: () -> Unit) {
    val colors = LocalColors.current
    val isOn = model.settings.sharesPc
    Switch("Share this PC", isOn, model::sharePc)
    if (isOn) {
        val problem by model.sharing.problem.collectAsState()
        problem?.let { Text(it, color = colors.bad) }
        if (host != null) ScanToSee(host)
        ThisPin(model.pin, onSetPin)
        if (host != null) {
            val waiting by host.waiting.collectAsState()
            waiting.filter { it.hasPin }.forEach { device ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    IconImage(icon(Kind.of(device.kind)), colors.ink)
                    Text(device.name, maxLines = 1, modifier = Modifier.weight(1f))
                    Button("Use its PIN", { onPin(device) })
                }
            }
        }
        Guests(model.sharing, host)
        if (StartsWithWindows.isPossible) {
            var starts by remember { mutableStateOf(StartsWithWindows.isOn) }
            Checkbox("Start with Windows", starts) {
                StartsWithWindows.isOn = it
                starts = StartsWithWindows.isOn
            }
        }
    }
    Row(Modifier.fillMaxWidth()) {
        Spacer(Modifier.weight(1f))
        Button("Done", onBack, isPrimary = true)
    }
}

/** The code that lets whoever scans it see this PC. */
@Composable
private fun ColumnScope.ScanToSee(host: Host) {
    var code by remember(host) { mutableStateOf(PairingCode.create()) }
    DisposableEffect(host, code) {
        host.code = code
        onDispose { host.code = null }
    }
    LaunchedEffect(host) { host.letIn.collect { if (it.byCode) code = PairingCode.create() } }
    Code(PairingCode.text(code), Modifier.align(Alignment.CenterHorizontally), "Code to scan with the other device")
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Scan it in Ciderpane on the other device.", modifier = Modifier.weight(1f))
        Info("If the other device can't find this PC, allow Ciderpane on private networks in Windows Firewall. Windows asks about that the first time sharing is turned on.")
    }
}

@Composable
private fun Guests(sharing: PcSharing, host: Host?) {
    val colors = LocalColors.current
    val guests by sharing.guests.guests.collectAsState()
    val viewer by remember(host) { host?.viewer ?: MutableStateFlow(null) }.collectAsState()
    if (guests.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Can see and control it", Type.strong)
        guests.forEach { guest ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(guest.name, maxLines = 1, modifier = Modifier.weight(1f))
                if (viewer?.key == guest.key) {
                    Text("Viewing now", color = colors.ink2)
                    Button("Disconnect", { host?.disconnect() })
                }
                IconButton(Icon.Close, "Remove ${guest.name}", { sharing.remove(guest.key) })
            }
        }
    }
}

/** Both screens show the same digits, unless someone is in between. */
@Composable
private fun ColumnScope.Asked(request: Host.Request) {
    DisposableEffect(request) { onDispose { request.decline() } }
    Text("Let ${request.name} see and control this PC?", Type.title)
    Text("${request.digits.take(3)} ${request.digits.drop(3)}", Type.digits, modifier = Modifier.align(Alignment.CenterHorizontally))
    Text("Allow it only if ${request.name} shows the same number.")
    Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button("Decline", request::decline)
        Button("Allow", request::allow, isPrimary = true)
    }
}

/** Lets a device in with the PIN that is set on it. */
@Composable
private fun ColumnScope.ItsPin(host: Host, device: Host.Waiting, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var isChecking by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    fun pair() {
        if (!PinBook.isPin(typed) || isChecking) return
        isChecking = true
        scope.launch {
            problem = try {
                withContext(Dispatchers.IO) { host.pair(device.key, Message.Pair.Method.Pin, typed) }
                return@launch onDone()
            } catch (failure: PairingFailed) {
                when (failure.why) {
                    PairingFailed.Why.Wrong -> "That isn't its PIN. ${failure.left} more ${if (failure.left == 1) "try" else "tries"}."
                    PairingFailed.Why.Locked -> "There were too many wrong PINs. Set it again on ${device.name}."
                    else -> "${device.name} didn't agree. Try again."
                }
            } catch (_: IOException) {
                "The connection to ${device.name} was lost. Try again."
            }
            typed = ""
            isChecking = false
        }
    }
    Text("Let ${device.name} see and control this PC", Type.title)
    Field("PIN of ${device.name}", typed, { typed = it.filter { digit -> digit in '0'..'9' }.take(PinBook.LENGTH.last) }, isPassword = true, focus = focus, onEnter = ::pair)
    problem?.let { Text(it, color = LocalColors.current.bad) }
    Row(Modifier.align(Alignment.End), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button("Cancel", onDone)
        Button(if (isChecking) "Checking" else "Allow", ::pair, isPrimary = true, isEnabled = PinBook.isPin(typed) && !isChecking)
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
}

@Composable
private fun Switch(label: String, isOn: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.fillMaxWidth().toggleable(isOn, source, null, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Type.title, modifier = Modifier.weight(1f))
        Box(
            Modifier.size(46.dp, 26.dp).clip(CircleShape).background(if (isOn) colors.accent else colors.fillPressed).focusRing(source, CircleShape).padding(3.dp),
            contentAlignment = if (isOn) Alignment.CenterEnd else Alignment.CenterStart,
        ) { Box(Modifier.size(20.dp).clip(CircleShape).background(if (isOn) colors.onAccent else colors.surface)) }
    }
}

internal fun icon(kind: Kind) = when (kind) {
    Kind.Mac -> Icon.Screen
    Kind.Phone -> Icon.Phone
    Kind.Pc -> Icon.Pc
    Kind.Tv -> Icon.Tv
}
