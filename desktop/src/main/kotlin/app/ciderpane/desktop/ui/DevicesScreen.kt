package app.ciderpane.desktop.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import app.ciderpane.core.FramerateChoices
import app.ciderpane.core.Device
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.core.DevicePlace
import app.ciderpane.desktop.AppModel
import app.ciderpane.desktop.windows.DeviceFinder
import app.ciderpane.desktop.windows.FoundDevice
import app.ciderpane.link.Address
import app.ciderpane.link.PairingCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private sealed interface Form {
    data object Add : Form

    data object Share : Form

    data class Edit(val mac: Device) : Form

    data class Password(val mac: Device) : Form
}

/** Every saved device as the screen it last showed. With none saved, the form to add one. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DevicesScreen(
    model: AppModel,
    find: suspend (Kind) -> List<FoundDevice> = DeviceFinder::find,
    adds: Kind = Kind.Mac,
    onOpenPhone: (Device) -> Unit = {},
    onConnect: (Device, String) -> Unit,
) {
    val colors = LocalColors.current
    val macs by model.book.devices.collectAsState()
    var form by remember { mutableStateOf<Form?>(null) }
    var kind by remember { mutableStateOf(adds) }

    Box(Modifier.fillMaxSize().background(colors.page).onPreviewKeyEvent { event ->
        (event.key == Key.Escape && event.type == KeyEventType.KeyDown && form != null).also { if (it) form = null }
    }) {
        val shown = form ?: if (macs.isEmpty()) Form.Add else null
        val isAddingPhone = shown is Form.Add && kind.isLinked
        val phones by produceState<List<FoundDevice>?>(null, isAddingPhone) {
            while (true) {
                value = find(Kind.Phone).filter { it.id == null || it.id != model.ownId() }
                // Sharing is often turned on only once this page is open.
                delay(if (isAddingPhone) 1500 else 15_000)
            }
        }
        val code = remember(isAddingPhone) { PairingCode.create() }
        LaunchedEffect(isAddingPhone) {
            fun places() = phones.orEmpty().filter { phone -> isAddingPhone || phone.id == null || model.book.devices.value.none { it.key == phone.id } }
                .map { phone -> DevicePlace(phone.hosts.mapNotNull { Address.parse(it, Kind.Phone.usualPort) }, phone.id) }
            model.waitForPhones(::places, { code.takeIf { isAddingPhone } }) { phone ->
                val saved = model.book.addPaired(phone)
                if (isAddingPhone) launch(Dispatchers.Main) { onOpenPhone(saved) }
            }
        }
        if (shown == null) {
            // Centered while there is room, and scrolled when there isn't.
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val width = if (macs.size == 1) minOf(maxWidth - 64.dp, (maxHeight - 140.dp) * 1.6f, 960.dp).coerceAtLeast(280.dp) else 380.dp
                FlowRow(
                    Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 32.dp, vertical = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(28.dp),
                ) {
                    macs.forEach { mac ->
                        MacTile(
                            mac, model, Modifier.width(width),
                            onOpen = { if (mac.kind.isLinked) onOpenPhone(mac) else model.book.password(mac)?.let { onConnect(mac, it) } ?: run { form = Form.Password(mac) } },
                            onEdit = { form = Form.Edit(mac) },
                            onRemove = {
                                model.book.remove(mac.id)
                                model.pictures.remove(mac.id)
                            },
                        )
                    }
                }
            }
        } else if (shown is Form.Share) {
            ShareScreen(model) { form = null }
        } else if (isAddingPhone) {
            AddDevice(model, phones, PairingCode.text(code), canCancel = macs.isNotEmpty(), onCancel = { form = null }, onKind = { kind = it }, onOpenPhone)
        } else {
            MacForm(shown, model, { find(Kind.Mac) }, canCancel = macs.isNotEmpty(), onCancel = { form = null }, onKind = { kind = it }, onConnect)
        }
        if (shown == null || shown is Form.Add) {
            Row(Modifier.align(Alignment.TopEnd).padding(8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(Icon.Share, if (model.settings.sharesPc) "This PC is shared" else "Share this PC", { form = Form.Share }, isOn = model.settings.sharesPc)
                if (shown == null) IconButton(Icon.Plus, "Add a device", { form = Form.Add })
            }
        }
    }
}

@Composable
private fun MacTile(mac: Device, model: AppModel, modifier: Modifier, onOpen: () -> Unit, onEdit: () -> Unit, onRemove: () -> Unit) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    val picture = remember(mac.id) { model.pictures.load(mac.id) }
    var isMenuOpen by remember { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 10).clip(RoundedCornerShape(Radius.region)).background(if (isHovered) colors.fillPressed else colors.surface)
                .focusRing(source, RoundedCornerShape(Radius.region))
                .clickable(source, null, role = Role.Button, onClick = onOpen)
                .semantics { contentDescription = "Connect to ${mac.name}" },
            contentAlignment = Alignment.Center,
        ) {
            if (picture != null) {
                if (mac.kind == Kind.Phone) Image(picture, null, Modifier.fillMaxSize().padding(vertical = 16.dp), contentScale = ContentScale.Fit)
                else Image(picture, null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
            } else {
                IconImage(icon(mac.kind), colors.ink2, Modifier.size(56.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(mac.name, Type.strong, maxLines = 1, modifier = Modifier.weight(1f))
            Box {
                IconButton(Icon.More, "Options for ${mac.name}", { isMenuOpen = true })
                if (isMenuOpen) Popup(Alignment.TopEnd, onDismissRequest = { isMenuOpen = false }, properties = PopupProperties(focusable = true)) {
                    Column(Modifier.width(180.dp).clip(RoundedCornerShape(Radius.region)).background(colors.surface).padding(6.dp)) {
                        MenuItem("Edit") { isMenuOpen = false; onEdit() }
                        MenuItem("Remove", colors.bad) { isMenuOpen = false; onRemove() }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(label: String, color: androidx.compose.ui.graphics.Color = LocalColors.current.ink, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.control)).background(if (isHovered) LocalColors.current.fillPressed else LocalColors.current.surface)
            .clickable(source, null, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
    ) { Text(label, color = color) }
}

@Composable
private fun MacForm(
    form: Form,
    model: AppModel,
    find: suspend () -> List<FoundDevice>,
    canCancel: Boolean,
    onCancel: () -> Unit,
    onKind: (Kind) -> Unit,
    onConnect: (Device, String) -> Unit,
) {
    val colors = LocalColors.current
    val editing = (form as? Form.Edit)?.mac ?: (form as? Form.Password)?.mac
    val savedPassword = remember(editing) { editing?.let(model.book::password) }
    val onlyPassword = form is Form.Password
    val isPhone = editing?.kind?.isLinked == true
    val usualPort = (editing?.kind ?: Kind.Mac).usualPort
    var name by remember { mutableStateOf(editing?.name.orEmpty()) }
    val hosts = remember { (editing?.addresses?.map { it.text(usualPort) } ?: listOf("")).toMutableStateList() }
    var username by remember { mutableStateOf(editing?.username.orEmpty()) }
    var mostFps by remember { mutableStateOf(editing?.mostFps) }
    var password by remember { mutableStateOf(savedPassword.orEmpty()) }
    var remembers by remember { mutableStateOf(editing == null || savedPassword != null) }
    val found by produceState<List<FoundDevice>?>(null, form) { value = if (form is Form.Add) find() else emptyList() }
    val first = remember { FocusRequester() }
    val isComplete = hosts.any(String::isNotBlank) && (isPhone || username.isNotBlank() && password.isNotEmpty())

    fun choose(mac: FoundDevice) {
        hosts.clear()
        hosts += mac.hosts
        name = mac.name
    }

    fun connect() {
        if (!isComplete) return
        val mac = (editing ?: Device(name = "", addresses = emptyList())).filledIn(name, hosts, username).copy(mostFps = mostFps)
        if (isPhone) {
            model.book.save(mac, null)
            return onCancel()
        }
        model.book.save(mac, password.takeIf { remembers })
        onConnect(mac, password)
    }

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), contentAlignment = Alignment.Center) {
        Column(
            Modifier.widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(Radius.region)).background(colors.surface).padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (editing != null) Text(editing.name, Type.title) else KindChoice(Kind.Mac, onKind)
            if (form is Form.Add && !found.isNullOrEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    found!!.forEach { mac ->
                        FoundRow(mac, isSelected = hosts.toList() == mac.hosts) { choose(mac) }
                    }
                }
            }
            if (!onlyPassword) {
                Addresses(hosts, usualPort, first, onChange = { if (editing == null) name = "" }, onEnter = ::connect)
                if (editing != null) Field("Name", name, { name = it }, onEnter = ::connect)
                if (!isPhone) Field("User name on the Mac", username, { username = it }, onEnter = ::connect)
            }
            if (isPhone) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Framerate", Type.small, colors.ink2)
                Choice(FramerateChoices, mostFps) { mostFps = it }
            }
            if (!isPhone) Field("Password", password, { password = it }, isPassword = true, focus = first.takeIf { onlyPassword }, onEnter = ::connect)
            if (!isPhone) Checkbox("Remember password", remembers) { remembers = it }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Spacer(Modifier.weight(1f))
                if (canCancel) Button("Cancel", onCancel)
                Button(if (isPhone) "Save" else "Connect", ::connect, isPrimary = true, isEnabled = isComplete)
            }
        }
    }
    LaunchedEffect(form) { first.requestFocus() }
    // With a single Mac around, that is the one.
    LaunchedEffect(found) {
        val only = found?.singleOrNull() ?: return@LaunchedEffect
        if (hosts.all(String::isEmpty)) choose(only)
    }
}

@Composable
internal fun FoundRow(mac: FoundDevice, isSelected: Boolean, onClick: () -> Unit) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.control))
            .background(if (isSelected) colors.accent else if (isHovered) colors.fillPressed else colors.fill)
            .focusRing(source).clickable(source, null, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(mac.name, Type.strong, if (isSelected) colors.onAccent else colors.ink, Modifier.weight(1f), maxLines = 1)
        Text(mac.hosts.joinToString(", "), color = if (isSelected) colors.onAccent else colors.ink2, maxLines = 1)
    }
}

/** Every address of one device, each with how near it is. */
@Composable
private fun Addresses(hosts: SnapshotStateList<String>, usualPort: Int, first: FocusRequester, onChange: () -> Unit, onEnter: () -> Unit) {
    val colors = LocalColors.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        hosts.forEachIndexed { index, host ->
            val reach = Address.parse(host, usualPort)?.reach
            Field(
                if (index == 0) "Address" else "Address ${index + 1}", host,
                { hosts[index] = it; onChange() },
                hint = "Name or IP address", focus = first.takeIf { index == 0 }, onEnter = onEnter,
                end = {
                    if (reach != null) Text(reach.name, Type.small, colors.ink2, Modifier.padding(end = if (index == 0) 9.dp else 4.dp))
                    if (index > 0) IconButton(Icon.Close, "Remove this address", { hosts.removeAt(index) })
                },
            )
        }
        Button("Add another address", { hosts += "" }, isEnabled = hosts.last().isNotBlank())
    }
}
