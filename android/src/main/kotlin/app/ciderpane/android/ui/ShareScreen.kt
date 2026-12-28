package app.ciderpane.android.ui

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.focus.onFocusChanged
import app.ciderpane.android.PhoneModel
import java.io.IOException
import kotlinx.coroutines.launch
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.ciderpane.android.share.Setup
import app.ciderpane.android.share.Sharing
import app.ciderpane.android.share.SharingService
import app.ciderpane.android.share.SoundActivity
import app.ciderpane.core.Icon
import app.ciderpane.link.Host
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/** The way to [ShareScreen], and whether sharing is on. */
@Composable
fun ShareRow(model: PhoneModel, onOpen: () -> Unit) {
    val state by model.sharing.state.collectAsState()
    Row(
        Modifier.fillMaxWidth().ring(RoundedCornerShape(20.dp)).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).clickable(role = Role.Button, onClick = onOpen).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        IconImage(iconOf(model.here.kind))
        Text("Share this ${model.here.noun}", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        Text(if (state == Sharing.State.Off) "Off" else "On", color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What Android has allowed so far. Read again and again, because the person changes it in Android's own settings. */
private data class Progress(val developer: Boolean, val usb: Boolean, val notifications: Boolean, val done: Boolean, /** Whether a TV's debugging can be reached. */ val network: Boolean)

private suspend fun progress(context: Context, model: PhoneModel) =
    Progress(Setup.areDeveloperOptionsOn(context), Setup.isUsbDebuggingOn(context), SharingService.mayNotify(context), model.sharing.isSetUp(), model.here.isTv && !model.sharing.isSetUp() && model.sharing.hasNetworkDebugging())

@Composable
fun ShareScreen(model: PhoneModel, onBack: () -> Unit) {
    val sharing = model.sharing
    val here = model.here
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val state by sharing.state.collectAsState()
    val host by sharing.host.collectAsState()
    var progress by remember { mutableStateOf(Progress(false, false, false, sharing.isSetUp(), false)) }
    var isAdding by remember { mutableStateOf(false) }
    val open = host
    if (isAdding && open != null) {
        BackHandler { isAdding = false }
        return AddViewer(model, open) { isAdding = false }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                progress = progress(context, model)
                delay(700)
            }
        }
    }
    // A device can ask to be paired only while the person looks at this page.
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

    val canShare = here.isTv || Build.VERSION.SDK_INT >= 31
    Pages(
        "Share this ${here.noun}", onBack,
        first = {
            Section {
                val isOn = state != Sharing.State.Off
                Row(
                    Modifier.startsFocused().rowToggle(isOn, canShare) { if (it) sharing.turnOn() else sharing.turnOff() }.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(here.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (canShare) words(state, progress.done) else "Needs Android 12", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(isOn, null)
                }
            }
            if (progress.done && state != Sharing.State.Off) {
                Viewers(sharing, host) { isAdding = true }
                if (here.isTv) SoundRow(sharing)
                ThisPin(model)
            }
        },
        second = {
            if (progress.done) {
                if (state != Sharing.State.Off) WhereItIs(model)
            } else if (here.isTv) TvSteps(model, progress) else if (canShare) Steps(progress)
        },
    )
    host?.let { RequestSheet(it, here.noun) }
}

/** Android asks before it lets a TV's sound be sent. */
@Composable
private fun SoundRow(sharing: Sharing) {
    val context = LocalContext.current
    val isOn by sharing.sound.isOn.collectAsState()
    Section {
        Row(
            Modifier.rowToggle(isOn, true) { if (it) context.startActivity(Intent(context, SoundActivity::class.java)) else sharing.turnSoundOff() }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Send this TV’s sound", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Switch(isOn, null)
        }
    }
}

/** The whole row turns it on or off. */
@Composable
private fun Modifier.rowToggle(isOn: Boolean, isEnabled: Boolean, onChange: (Boolean) -> Unit): Modifier {
    var isFocused by remember { mutableStateOf(false) }
    val fill = MaterialTheme.colorScheme.surfaceContainerHighest
    return fillMaxWidth().onFocusChanged { isFocused = it.isFocused }.then(if (isFocused) Modifier.background(fill) else Modifier).toggleable(isOn, enabled = isEnabled, role = Role.Switch, onValueChange = onChange)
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
    StepList(steps)
}

/** A TV has no page with a code. Instead it asks whether this app may use its debugging. */
@Composable
private fun TvSteps(model: PhoneModel, progress: Progress) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var isAsking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    StepList(
        listOf(
            Step("Turn on Developer options", "Open About, then choose Build 7 times.", "About", progress.developer) { context.open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) },
            Step("Turn on Network debugging", "In Developer options, turn on USB debugging first, then Network debugging.", "Developer options", progress.network) {
                context.open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            },
            Step("Let Ciderpane use it", problem ?: "The TV asks once. Choose “Always allow”.", if (isAsking) "Waiting" else "Ask", progress.done) {
                if (!isAsking) scope.launch {
                    isAsking = true
                    problem = null
                    try {
                        model.sharing.setUpTv()
                        model.sharing.turnOn()
                    } catch (failure: IOException) {
                        problem = failure.message
                    }
                    isAsking = false
                }
            },
        ),
    )
}

@Composable
private fun StepList(steps: List<Step>) {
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
                        Button(step.open, Modifier.ring()) { Text(step.button, fontWeight = FontWeight.SemiBold) }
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

// Who may see this device

@Composable
private fun Viewers(sharing: Sharing, host: Host?, onAdd: () -> Unit) {
    val guests by sharing.guests.guests.collectAsState()
    val viewer by remember(host) { host?.viewer ?: MutableStateFlow(null) }.collectAsState()
    Section("Can see and control it") {
        guests.forEach { guest ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(guest.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (viewer?.key == guest.key) Text("Viewing now", color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton({ sharing.remove(guest.key) }, Modifier.ring()) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Remove ${guest.name}" }) }
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).rowClickable(onClick = onAdd).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconImage(Icon.Plus)
            Text("Add a device", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun WhereItIs(model: PhoneModel) {
    val here = model.here
    var addresses by remember { mutableStateOf(here.addresses) }
    LaunchedEffect(Unit) {
        while (true) {
            addresses = here.addresses
            delay(3000)
        }
    }
    if (addresses.isNotEmpty()) Section("Addresses") {
        addresses.forEach { address ->
            Row(Modifier.fillMaxWidth().padding(16.dp)) {
                Text(address.text(here.kind.usualPort), Modifier.weight(1f))
                Text(address.reach.name, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** Comes up when a device asks. Both screens show the same digits, unless someone is in between. */
@Composable
private fun RequestSheet(host: Host, noun: String) {
    val asking by host.request.collectAsState()
    val request = asking ?: return
    DisposableEffect(request) { onDispose { request.decline() } }
    Sheet({ request.decline() }) {
        SheetTitle("Let ${request.name} see and control this $noun?")
        Digits(request.digits)
        Text("Allow it only if ${request.name} shows the same number.")
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilledTonalButton({ request.decline() }, Modifier.weight(1f).startsFocused().ring()) { Text("Decline") }
            Button({ request.allow() }, Modifier.weight(1f).ring()) { Text("Allow", fontWeight = FontWeight.SemiBold) }
        }
    }
}
