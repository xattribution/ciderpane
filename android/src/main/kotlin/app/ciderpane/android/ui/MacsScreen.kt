package app.ciderpane.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import app.ciderpane.core.Icon
import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.link.Address

private sealed interface Page {
    data object Add : Page
    data object Share : Page

    data class Edit(val mac: Device, val onlyPassword: Boolean) : Page
}

@Composable
fun MacsScreen(model: PhoneModel) {
    val macs by model.book.devices.collectAsState()
    var page by remember { mutableStateOf<Page?>(null) }
    val display = rememberPhoneDisplay()
    fun open(mac: Device, password: String) = model.open(mac, password, display)

    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()) {
            when (val shown = page ?: if (macs.isEmpty()) Page.Add else null) {
                null -> MacList(macs, model, onAdd = { page = Page.Add }, onShare = { page = Page.Share }, onEdit = { page = Page.Edit(it, false) }) { mac ->
                    model.book.password(mac)?.let { open(mac, it) } ?: run { page = Page.Edit(mac, true) }
                }
                Page.Share -> {
                    BackHandler { page = null }
                    ShareScreen(model.sharing, onBack = { page = null })
                }
                else -> {
                    BackHandler(macs.isNotEmpty()) { page = null }
                    MacForm(shown, model, onBack = { page = null }.takeIf { macs.isNotEmpty() }, onShare = { page = Page.Share }) { mac, password ->
                        page = null
                        open(mac, password)
                    }
                }
            }
        }
    }
}

@Composable
private fun MacList(macs: List<Device>, model: PhoneModel, onAdd: () -> Unit, onShare: () -> Unit, onEdit: (Device) -> Unit, onOpen: (Device) -> Unit) {
    LazyVerticalGrid(
        GridCells.Adaptive(320.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Macs", Modifier.weight(1f).padding(start = 4.dp), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                IconButton(onAdd) { IconImage(Icon.Plus, Modifier.semantics { contentDescription = "Add a Mac" }) }
            }
        }
        items(macs, key = { it.id }) { mac ->
            val picture = remember(mac.id, model.pictureCount) { model.loadPicture(mac.id) }
            var isMenuOpen by remember { mutableStateOf(false) }
            Column {
                Box(
                    Modifier.fillMaxWidth().aspectRatio(16f / 10).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
                        .clickable(role = Role.Button, onClickLabel = "Connect to ${mac.name}") { onOpen(mac) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (picture != null) {
                        Image(picture, null, Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop)
                    } else {
                        IconImage(Icon.Screen, Modifier.size(56.dp), MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(mac.name, Modifier.weight(1f).padding(start = 4.dp), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box {
                        IconButton({ isMenuOpen = true }) { IconImage(Icon.More, Modifier.semantics { contentDescription = "Options for ${mac.name}" }) }
                        DropdownMenu(isMenuOpen, { isMenuOpen = false }, shape = RoundedCornerShape(16.dp)) {
                            DropdownMenuItem({ Text("Edit") }, { isMenuOpen = false; onEdit(mac) })
                            DropdownMenuItem({ Text("Remove", color = MaterialTheme.colorScheme.error) }, { isMenuOpen = false; model.remove(mac) })
                        }
                    }
                }
            }
        }
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) { ShareRow(model.sharing, onShare) }
    }
}

@Composable
private fun MacForm(page: Page, model: PhoneModel, onBack: (() -> Unit)?, onShare: () -> Unit, onConnect: (Device, String) -> Unit) {
    val editing = (page as? Page.Edit)?.mac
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

    Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(editing?.name ?: "Add a Mac", Modifier.weight(1f), fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                if (onBack != null) IconButton(onBack) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Cancel" }) }
            }
            if (found.isNotEmpty()) {
                Column(Modifier.clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)) {
                    found.forEach { mac ->
                        val isSelected = hosts.singleOrNull() == mac.host
                        val ink = if (isSelected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface
                        Row(
                            Modifier.fillMaxWidth().background(if (isSelected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface)
                                .clickable(role = Role.RadioButton) { hosts.clear(); hosts += mac.host; name = mac.name }.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(mac.name, Modifier.weight(1f), color = ink, fontWeight = FontWeight.SemiBold)
                            Text(mac.host, color = ink)
                        }
                    }
                }
            }
            if ((page as? Page.Edit)?.onlyPassword != true) {
                hosts.forEachIndexed { index, host ->
                    Field(
                        if (index == 0) "Address" else "Address ${index + 1}", host, { hosts[index] = it; if (editing == null) name = "" }, KeyboardType.Uri,
                        note = Address.parse(host, Kind.Mac.usualPort)?.reach?.name,
                        onRemove = { hosts.removeAt(index); Unit }.takeIf { index > 0 },
                    )
                }
                FilledTonalButton({ hosts += "" }, enabled = hosts.last().isNotBlank()) { Text("Add another address") }
                if (editing != null) Field("Name", name, { name = it })
                Field("User name on the Mac", username, { username = it }, contentType = ContentType.Username)
            }
            Field("Password", password, { password = it }, KeyboardType.Password, ContentType.Password, ::connect)
            Row(
                Modifier.toggleable(remembers, role = Role.Checkbox) { remembers = it }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Checkbox(remembers, null)
                Text("Remember password")
            }
            Button(::connect, Modifier.fillMaxWidth(), enabled = isComplete, contentPadding = PaddingValues(16.dp)) { Text("Connect", fontSize = 16.sp, fontWeight = FontWeight.SemiBold) }
            // On the first start there is no list to find it in.
            if (onBack == null) ShareRow(model.sharing, onShare)
        }
    }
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
) = OutlinedTextField(
    value, onChange,
    Modifier.fillMaxWidth().semantics { if (contentType != null) this.contentType = contentType },
    label = { Text(label) },
    suffix = note?.let { { Text(it) } },
    trailingIcon = onRemove?.let { { IconButton(it) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Remove $label" }) } } },
    singleLine = true,
    shape = RoundedCornerShape(12.dp),
    visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
    keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = type, imeAction = if (onDone != null) ImeAction.Go else ImeAction.Next),
    keyboardActions = KeyboardActions(onGo = { onDone?.invoke() }),
    // A red outline would look like a mistake in the field.
    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = MaterialTheme.colorScheme.onSurface, focusedLabelColor = MaterialTheme.colorScheme.onSurface),
)
