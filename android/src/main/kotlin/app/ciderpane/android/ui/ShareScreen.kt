package app.ciderpane.android.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.ciderpane.android.share.Setup
import app.ciderpane.android.share.Sharing
import app.ciderpane.android.share.SharingService
import app.ciderpane.core.Icon
import app.ciderpane.core.Kind
import app.ciderpane.link.Host
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** The way to [ShareScreen], and whether sharing is on. */
@Composable
fun ShareRow(sharing: Sharing, onOpen: () -> Unit) {
    val state by sharing.state.collectAsState()
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).clickable(role = Role.Button, onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconImage(Icon.Phone)
        Text("Share this phone", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text(if (state == Sharing.State.Off) "Off" else "On", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What Android has allowed so far. Read again and again, because the person changes it in Android's own settings. */
private data class Progress(val developer: Boolean, val usb: Boolean, val notifications: Boolean, val done: Boolean)

private fun progress(context: Context, sharing: Sharing) =
    Progress(Setup.areDeveloperOptionsOn(context), Setup.isUsbDebuggingOn(context), SharingService.mayNotify(context), sharing.isSetUp())

@Composable
fun ShareScreen(sharing: Sharing, onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by sharing.state.collectAsState()
    val host by sharing.host.collectAsState()
    var progress by remember { mutableStateOf(progress(context, sharing)) }
    var isAdding by remember { mutableStateOf(false) }
    val open = host
    if (isAdding && open != null) {
        BackHandler { isAdding = false }
        return AddComputer(open) { isAdding = false }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                progress = progress(context, sharing)
                delay(700)
            }
        }
    }
    // A computer can ask to be paired only while the person looks at this page.
    LaunchedEffect(lifecycle, host) {
        val open = host ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            open.takesRequests = true
            try {
                awaitCancellation()
            } finally {
                open.takesRequests = false
            }
        }
    }

    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Share this phone", Modifier.weight(1f).padding(start = 4.dp), fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                IconButton(onBack) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Close" }) }
            }
            Section {
                val isOn = state != Sharing.State.Off
                Row(
                    Modifier.fillMaxWidth().toggleable(isOn, role = Role.Switch) { if (it) sharing.turnOn() else sharing.turnOff() }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(sharing.name(), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(words(state, progress.done), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(isOn, null)
                }
            }
            if (!progress.done) Steps(progress) else if (state != Sharing.State.Off) Computers(sharing, host) { isAdding = true }
        }
    }
    host?.let { PairingSheet(it) }
}

private fun words(state: Sharing.State, isSetUp: Boolean) = when (state) {
    Sharing.State.Off -> "Off"
    Sharing.State.NeedsSetup -> "Set up below"
    Sharing.State.Starting -> if (isSetUp) "Getting ready" else "Set up below"
    Sharing.State.Ready -> "Ready"
    Sharing.State.NeedsWifi -> "Connect to Wi-Fi once to get ready"
}

@Composable
internal fun Section(title: String? = null, content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    if (title != null) Text(title, Modifier.padding(start = 4.dp), fontWeight = FontWeight.SemiBold)
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface), content = content)
}

// Setting up

@Composable
private fun Steps(progress: Progress) {
    val context = LocalContext.current
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isAllowed ->
        // After two refusals Android doesn't ask anymore.
        if (!isAllowed) context.open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
    }
    val isSamsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)
    val steps = listOf(
        Step("Turn on Developer options", if (isSamsung) "In Software information, tap Build number 7 times." else "Tap Build number 7 times.", "About phone", progress.developer) {
            context.open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        },
        Step("Turn on USB debugging", if (isSamsung) "If it can't be turned on, turn off Auto Blocker in Security and privacy first." else null, "Developer options", progress.usb) {
            context.openDeveloperOptions("enable_adb")
        },
        Step("Allow notifications", "The next step shows one where you type a code.", "Allow", progress.notifications) {
            if (Build.VERSION.SDK_INT >= 33) askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        },
        Step(
            "Pair with Wireless debugging", "Turn on Wireless debugging and open it. Tap “Pair device with pairing code”, then type the code into Ciderpane’s notification.",
            "Wireless debugging", progress.done,
        ) {
            SharingService.startSetup(context)
            context.openDeveloperOptions("toggle_adb_wireless")
        },
    )
    val current = steps.indexOfFirst { !it.isDone }
    Section("Set up once") {
        steps.forEachIndexed { index, step ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Mark(index + 1, step.isDone, index == current)
                Column(Modifier.weight(1f).heightIn(min = 28.dp), verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                    val isLater = !step.isDone && index != current
                    Text(
                        step.name, fontWeight = if (index == current) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (isLater || step.isDone) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    )
                    if (index == current) {
                        if (step.how != null) Text(step.how)
                        Button(step.open) { Text(step.button, fontWeight = FontWeight.SemiBold) }
                    }
                }
            }
        }
    }
}

private class Step(val name: String, val how: String?, val button: String, val isDone: Boolean, val open: () -> Unit)

@Composable
private fun Mark(number: Int, isDone: Boolean, isCurrent: Boolean) {
    val fill = if (isCurrent) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant
    val ink = if (isCurrent) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurfaceVariant
    Box(Modifier.size(28.dp).background(fill, CircleShape).semantics { if (isDone) contentDescription = "Done" }, contentAlignment = Alignment.Center) {
        if (isDone) IconImage(Icon.Check, Modifier.size(18.dp), ink) else Text("$number", color = ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

private fun Context.openDeveloperOptions(setting: String) {
    // Settings scrolls to the setting and lights it up. It looks for the name in one of these places, depending on the maker.
    val key = ":settings:fragment_args_key"
    open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).putExtra(key, setting).putExtra(":settings:show_fragment_args", Bundle().apply { putString(key, setting) }))
}

internal fun Context.open(intent: Intent) {
    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

// Who may see this phone

@Composable
private fun Computers(sharing: Sharing, host: Host?, onAdd: () -> Unit) {
    val guests by sharing.guests.guests.collectAsState()
    val viewer by remember(host) { host?.viewer ?: MutableStateFlow(null) }.collectAsState()
    Section("Can see and control it") {
        guests.forEach { guest ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                IconImage(Icon.Screen)
                Text(guest.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (viewer?.key == guest.key) Text("Viewing now", color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ sharing.remove(guest.key) }) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Remove ${guest.name}" }) }
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button, onClick = onAdd).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconImage(Icon.Plus)
            Text("Add a computer", fontWeight = FontWeight.SemiBold)
        }
    }
    ThisPin(sharing.pin)
    var addresses by remember { mutableStateOf(sharing.addresses()) }
    LaunchedEffect(Unit) {
        while (true) {
            addresses = sharing.addresses()
            delay(3000)
        }
    }
    if (addresses.isNotEmpty()) Section("Addresses") {
        addresses.forEach { address ->
            Row(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(address.text(Kind.Phone.usualPort), Modifier.weight(1f))
                Text(address.reach.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Comes up when a computer asks. Both screens show the same digits, unless someone is in between. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PairingSheet(host: Host) {
    val asking by host.request.collectAsState()
    val request = asking ?: return
    DisposableEffect(request) { onDispose { request.decline() } }
    ModalBottomSheet({ request.decline() }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("Let ${request.name} see and control this phone?", fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            Text(
                "${request.digits.take(3)} ${request.digits.drop(3)}", Modifier.fillMaxWidth().semantics { contentDescription = request.digits.toList().joinToString(" ") },
                fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
            )
            Text("Allow it only if ${request.name} shows the same number.")
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FilledTonalButton({ request.decline() }, Modifier.weight(1f)) { Text("Decline") }
                Button({ request.allow() }, Modifier.weight(1f)) { Text("Allow", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}
