package app.ciderpane.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ciderpane.android.FoundMac
import app.ciderpane.android.PhoneModel
import app.ciderpane.android.findMacs
import app.ciderpane.core.FramerateChoices
import app.ciderpane.core.Device
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.link.Address
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private sealed interface Page {
    data object Add : Page
    data object Share : Page

    /** A Mac's address and password, or only the latter. */
    data class Edit(val mac: Device, val onlyPassword: Boolean) : Page
    data class Rename(val device: Device) : Page
}

/** The devices that can be seen from here. */
@Composable
fun DevicesScreen(model: PhoneModel) {
    val devices by model.book.devices.collectAsState()
    var page by remember { mutableStateOf<Page?>(null) }
    val display = rememberPhoneDisplay()
    fun open(device: Device, password: String?) {
        page = null
        model.open(device, password, display)
    }
    val room = if (model.here.isTv) Modifier.padding(horizontal = 40.dp, vertical = 20.dp) else Modifier.safeDrawingPadding()

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).then(room)) {
            when (val shown = page ?: if (devices.isEmpty()) Page.Add else null) {
                null -> DeviceList(
                    devices, model, onAdd = { page = Page.Add }, onShare = { page = Page.Share },
                    onEdit = { page = if (it.kind.isLinked) Page.Rename(it) else Page.Edit(it, false) },
                ) { device ->
                    if (device.kind.isLinked) return@DeviceList open(device, null)
                    model.book.password(device)?.let { open(device, it) } ?: run { page = Page.Edit(device, true) }
                }
                Page.Share -> {
                    BackHandler { page = null }
                    ShareScreen(model, onBack = { page = null })
                }
                Page.Add -> {
                    BackHandler(devices.isNotEmpty()) { page = null }
                    AddDevice(model, onBack = { page = null }.takeIf { devices.isNotEmpty() }, onShare = { page = Page.Share }, onOpen = ::open)
                }
                is Page.Edit -> {
                    BackHandler { page = null }
                    Form(shown.mac.name, onBack = { page = null }) { MacFields(model, shown.mac, shown.onlyPassword, ::open) }
                }
                is Page.Rename -> {
                    BackHandler { page = null }
                    Form(shown.device.name, onBack = { page = null }) { LinkedFields(model, shown.device) { page = null } }
                }
            }
        }
    }
}

@Composable
private fun DeviceList(devices: List<Device>, model: PhoneModel, onAdd: () -> Unit, onShare: () -> Unit, onEdit: (Device) -> Unit, onOpen: (Device) -> Unit) {
    val isTv = model.here.isTv
    LazyVerticalGrid(
        GridCells.Adaptive(if (isTv) 240.dp else 320.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Devices", Modifier.weight(1f).padding(start = 4.dp), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                IconButton(onAdd, Modifier.ring()) { IconImage(Icon.Plus, Modifier.semantics { contentDescription = "Add a device" }) }
            }
        }
        items(devices, key = { it.id }) { device ->
            val picture = remember(device.id, model.pictureCount) { model.loadPicture(device.id) }
            var isMenuOpen by remember { mutableStateOf(false) }
            Column {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 10).then(if (device == devices.first()) Modifier.startsFocused() else Modifier)
                        .ring(RoundedCornerShape(20.dp)).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
                        .combinedClickable(role = Role.Button, onClickLabel = "Connect to ${device.name}", onLongClickLabel = "Options", onLongClick = { isMenuOpen = true }) { onOpen(device) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (picture != null) {
                        val isTall = picture.height > picture.width
                        Image(picture, null, Modifier.fillMaxSize(), alignment = if (isTall) Alignment.Center else Alignment.TopCenter, contentScale = if (isTall) ContentScale.Fit else ContentScale.Crop)
                    } else {
                        IconImage(iconOf(device.kind), Modifier.size(56.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(device.name, Modifier.weight(1f).padding(start = 4.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box {
                        IconButton({ isMenuOpen = true }, Modifier.ring()) { IconImage(Icon.More, Modifier.semantics { contentDescription = "Options for ${device.name}" }) }
                        DropdownMenu(isMenuOpen, { isMenuOpen = false }, shape = RoundedCornerShape(16.dp)) {
                            DropdownMenuItem({ Text("Edit") }, { isMenuOpen = false; onEdit(device) })
                            DropdownMenuItem({ Text("Remove", color = MaterialTheme.colorScheme.error) }, { isMenuOpen = false; model.remove(device) })
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { ShareRow(model, onShare) }
    }
}

/** A page to fill in. */
@Composable
internal fun Form(title: String, onBack: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            PageTitle(title, onBack)
            content()
        }
    }
}

/** What can be changed about a phone, PC or TV. */
@Composable
private fun LinkedFields(model: PhoneModel, device: Device, onDone: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(device.name) }
    val hosts = rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) { device.addresses.map { it.text(device.kind.usualPort) }.toMutableStateList() }
    var mostFps by rememberSaveable { mutableStateOf(device.mostFps) }
    Field("Name", name, { name = it })
    Addresses(hosts, device.kind) {}
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Framerate", fontWeight = FontWeight.SemiBold)
        Choice(FramerateChoices, mostFps) { mostFps = it }
    }
    Button({
        model.book.save(device.filledIn(name.ifBlank { device.name }, hosts, "").copy(mostFps = mostFps), null)
        onDone()
    }, Modifier.fillMaxWidth().ring(), contentPadding = PaddingValues(16.dp)) { Text("Save", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

@Composable
private fun Addresses(hosts: MutableList<String>, kind: Kind, onTyped: () -> Unit) {
    hosts.forEachIndexed { index, host ->
        Field(
            if (index == 0) "Address" else "Address ${index + 1}", host, { hosts[index] = it; onTyped() }, KeyboardType.Uri,
            note = Address.parse(host, kind.usualPort)?.reach?.name,
            onRemove = { hosts.removeAt(index); Unit }.takeIf { index > 0 },
        )
    }
    FilledTonalButton({ hosts += "" }, Modifier.ring(), enabled = hosts.lastOrNull()?.isNotBlank() ?: true) { Text("Add another address") }
}

/** A Mac's address and login. With [editing] it is one that is saved. */
@Composable
internal fun MacFields(model: PhoneModel, editing: Device?, onlyPassword: Boolean, onConnect: (Device, String) -> Unit) {
    val savedPassword = remember(editing) { editing?.let(model.book::password) }
    var name by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    val hosts = rememberSaveable(saver = listSaver({ it.toList() }, { it.toMutableStateList() })) {
        (editing?.addresses?.map { it.text(Kind.Mac.usualPort) } ?: listOf("")).toMutableStateList()
    }
    var username by rememberSaveable { mutableStateOf(editing?.username.orEmpty()) }
    var password by remember { mutableStateOf(savedPassword.orEmpty()) }
    var remembers by rememberSaveable { mutableStateOf(editing == null || savedPassword != null) }
    val context = LocalContext.current
    val found by produceState(emptyList<FoundMac>()) { if (editing == null) findMacs(context).collect { value = it } }
    val isComplete = hosts.any(String::isNotBlank) && username.isNotBlank() && password.isNotEmpty()

    fun connect() {
        if (!isComplete) return
        val mac = (editing ?: Device(name = "", addresses = emptyList())).filledIn(name, hosts, username)
        model.book.save(mac, password.takeIf { remembers })
        onConnect(mac, password)
    }

    if (found.isNotEmpty()) {
        Column(Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)) {
            found.forEach { mac ->
                val isSelected = hosts.singleOrNull() == mac.host
                val ink = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                Row(
                    Modifier.fillMaxWidth().background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                        .rowClickable(Role.RadioButton) { hosts.clear(); hosts += mac.host; name = mac.name }.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(mac.name, Modifier.weight(1f), color = ink, fontWeight = FontWeight.SemiBold)
                    Text(mac.host, color = ink)
                }
            }
        }
    }
    if (!onlyPassword) {
        Addresses(hosts, Kind.Mac) { if (editing == null) name = "" }
        if (editing != null) Field("Name", name, { name = it })
        Field("User name on the Mac", username, { username = it }, contentType = ContentType.Username)
    }
    Field("Password", password, { password = it }, KeyboardType.Password, ContentType.Password, ::connect)
    Row(
        Modifier.ring(RoundedCornerShape(12.dp)).toggleable(remembers, role = Role.Checkbox) { remembers = it }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Checkbox(remembers, null)
        Text("Remember password")
    }
    Button(::connect, Modifier.fillMaxWidth().ring(), enabled = isComplete, contentPadding = PaddingValues(16.dp)) { Text("Connect", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
}

/** A row of a list. The remote's choice fills it, as a ring would be cut off by the list's edge. */
@Composable
internal fun Modifier.rowClickable(role: Role = Role.Button, isEnabled: Boolean = true, onClick: () -> Unit): Modifier {
    var isFocused by remember { mutableStateOf(false) }
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    return onFocusChanged { isFocused = it.isFocused }.then(if (isFocused) Modifier.background(fill) else Modifier).clickable(isEnabled, role = role, onClick = onClick)
}

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text,
    contentType: ContentType? = null,
    onDone: (() -> Unit)? = null,
    note: String? = null,
    onRemove: (() -> Unit)? = null,
    /** Typing in it is all there is to do, so the keyboard comes with it on a TV too. */
    isAll: Boolean = false,
) = KeyboardWhenAsked(isAll) { asked ->
    OutlinedTextField(
        value, onChange,
        Modifier.fillMaxWidth().then(asked).semantics { if (contentType != null) this.contentType = contentType },
        label = { Text(label) },
        suffix = note?.let { { Text(it) } },
        trailingIcon = onRemove?.let { { IconButton(it, Modifier.ring()) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Remove $label" }) } } },
        singleLine = true,
        shape = RoundedCornerShape(12.dp),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = if (onDone != null) ImeAction.Go else ImeAction.Next, showKeyboardOnFocus = !LocalIsTv.current),
        keyboardActions = KeyboardActions(onGo = { onDone?.invoke() }),
        // A red outline would look like a mistake in the field.
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = MaterialTheme.colorScheme.onSurface, focusedLabelColor = MaterialTheme.colorScheme.onSurface),
    )
}

/**
 * A field for a remote: up and down go to the next one instead of moving in the text, and only the middle button or a tap
 * opens the keyboard. Android would open it for each field on the way, over half the screen.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun KeyboardWhenAsked(isAll: Boolean, field: @Composable (Modifier) -> Unit) {
    if (!LocalIsTv.current) return field(Modifier)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var hasFocus by remember { mutableStateOf(false) }
    var isAsked by remember { mutableStateOf(isAll) }
    LaunchedEffect(isAsked, hasFocus) {
        if (!isAsked || !hasFocus) return@LaunchedEffect
        // The field is only being connected to it now.
        delay(100)
        keyboard?.show()
    }
    val waits = remember {
        PlatformTextInputInterceptor { request, next ->
            snapshotFlow { isAsked }.first { it }
            next.startInputMethod(request)
        }
    }
    InterceptPlatformTextInput(waits) {
        field(
            Modifier
                .onFocusChanged {
                    if (hasFocus && !it.hasFocus) isAsked = false
                    hasFocus = it.hasFocus
                }
                .pointerInput(Unit) { awaitPointerEventScope { while (true) if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) isAsked = true } }
                .onPreviewKeyEvent { event ->
                    val direction = when (event.key) {
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionDown -> FocusDirection.Down
                        Key.DirectionCenter -> null
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyDown) if (direction != null) focus.moveFocus(direction) else if (isAsked) keyboard?.show() else isAsked = true
                    true
                },
        )
    }
}
