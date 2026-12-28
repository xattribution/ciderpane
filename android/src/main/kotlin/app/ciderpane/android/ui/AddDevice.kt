package app.ciderpane.android.ui

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.style.TextAlign
import app.ciderpane.android.FoundDevice
import app.ciderpane.android.PhoneModel
import app.ciderpane.core.Device
import app.ciderpane.core.DevicePairing
import app.ciderpane.core.Kind
import app.ciderpane.link.Address
import kotlin.math.floor
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.ciderpane.core.CodePicture
import app.ciderpane.core.Icon
import app.ciderpane.link.Host
import app.ciderpane.link.Message
import app.ciderpane.link.PairingCode
import app.ciderpane.link.PairingFailed
import app.ciderpane.link.PinBook
import java.io.IOException
import java.util.concurrent.Executors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adds a device to see from here: a phone, PC or TV with Ciderpane, or a Mac. */
@Composable
fun AddDevice(model: PhoneModel, onBack: (() -> Unit)?, onShare: () -> Unit, onOpen: (Device, String?) -> Unit) {
    var isMac by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val found by produceState(emptyList<FoundDevice>()) { model.findDevices().collect { value = it } }
    val devices by model.book.devices.collectAsState()
    var pairing by remember { mutableStateOf<DevicePairing?>(null) }
    val exchange = rememberCodeExchange(model)
    // Whoever scans the code here, or types this one's PIN, is added too.
    val scope = rememberCoroutineScope()
    val nearby by rememberUpdatedState(found)
    LaunchedEffect(exchange) {
        model.waitForDevices({ nearby }, { exchange.code }) { device -> scope.launch { onOpen(device, null) } }
    }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(exchange.scanned) {
        val code = exchange.scanned ?: return@LaunchedEffect
        if (exchange.problem == null) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        when (val what = model.scanned(code, nearby)) {
            is PhoneModel.Scanned.Added -> onOpen(what.device, null)
            is PhoneModel.Scanned.LetIn -> {
                Toast.makeText(context, "${what.name} can see this ${model.here.noun} now", Toast.LENGTH_LONG).show()
                onBack?.invoke()
            }
            null -> exchange.failed(model)
        }
    }

    Pages(
        "Add a device", onBack,
        header = { Choice(listOf(false to "Phone, PC or TV", true to "Mac"), isMac, startsFocused = true) { isMac = it } },
        first = {
            if (isMac) MacFields(model, null, false, onOpen)
            else CodeExchange(exchange, asksAtOnce = onBack != null, isBusy = pairing != null)
        },
        second = {
            if (!isMac) {
                val new = found.filter { one -> devices.none { it.key == one.key } }
                if (new.isNotEmpty()) Section("Or choose it here") {
                    new.forEach { device ->
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 56.dp).rowClickable { pairing = model.pair(listOf(device.address)) }.padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            IconImage(iconOf(device.kind))
                            Text(device.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                ByAddress { pairing = model.pair(listOf(it)) }
                ThisPin(model)
            }
            // On the first start there is no list to find it in.
            if (onBack == null) ShareRow(model, onShare)
        },
    )
    pairing?.let { current ->
        DisposableEffect(current) { onDispose { current.close() } }
        PairingSheet(current, onClose = { pairing = null }) { device -> onOpen(model.book.addPaired(device), null) }
    }
}

/** Lets another device see this one, from here. */
@Composable
fun AddViewer(model: PhoneModel, host: Host, onDone: () -> Unit) {
    val waiting by host.waiting.collectAsState()
    var asked by remember { mutableStateOf<Host.Waiting?>(null) }
    val found by produceState(emptyList<FoundDevice>()) { model.findDevices().collect { value = it } }
    val exchange = rememberCodeExchange(model)
    val haptics = LocalHapticFeedback.current
    DisposableEffect(host, exchange.code) {
        host.code = exchange.code
        onDispose { host.code = null }
    }
    LaunchedEffect(host) { host.letIn.collect { onDone() } }
    LaunchedEffect(exchange.scanned) {
        val code = exchange.scanned ?: return@LaunchedEffect
        if (exchange.problem == null) haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        if (model.scanned(code, found) != null) onDone() else exchange.failed(model)
    }
    Pages(
        "Add a device", onDone,
        first = { CodeExchange(exchange, asksAtOnce = true) },
        second = {
            if (waiting.isNotEmpty()) Section("Or use its PIN") {
                waiting.forEach { device ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).rowClickable(isEnabled = device.hasPin) { asked = device }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconImage(iconOf(Kind.of(device.kind)))
                        Text(device.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!device.hasPin) Text("No PIN set", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            ThisPin(model)
        },
    )
    asked?.let { device -> TheirPin(host, device, onClose = { asked = null }, onPaired = onDone) }
}

/** Two halves: beside each other where there is room, as on an open Fold or a TV. */
@Composable
internal fun Pages(title: String, onBack: (() -> Unit)?, header: @Composable ColumnScope.() -> Unit = {}, first: @Composable ColumnScope.() -> Unit, second: @Composable ColumnScope.() -> Unit) {
    val isWide = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } >= 800.dp
    Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = if (isWide) 920.dp else 520.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            PageTitle(title, onBack)
            header()
            if (isWide) Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = first)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp), content = second)
            } else {
                first()
                second()
            }
        }
    }
}

/** One of a few, side by side. */
@Composable
internal fun <T> Choice(of: List<Pair<T, String>>, chosen: T, startsFocused: Boolean = false, onChoose: (T) -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHighest, CircleShape).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        of.forEach { (choice, name) ->
            val isOn = choice == chosen
            Box(
                Modifier.weight(1f).height(44.dp).then(if (isOn && startsFocused) Modifier.startsFocused() else Modifier).ring().clip(CircleShape)
                    .background(if (isOn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                    .selectable(isOn, role = Role.Tab) { onChoose(choice) },
                contentAlignment = Alignment.Center,
            ) { Text(name, color = if (isOn) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold) }
        }
    }
}

@Composable
private fun ByAddress(onPair: (Address) -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val address = Address.parse(typed, Kind.Phone.usualPort)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.weight(1f)) { Field("Address", typed, { typed = it }, KeyboardType.Uri, onDone = { address?.let(onPair) }) }
        FilledTonalButton({ address?.let(onPair) }, Modifier.padding(top = 8.dp).ring(), enabled = address != null) { Text("Pair") }
    }
}

// Codes

/** One device shows a code and the other scans it, whichever way around suits. */
@Stable
class Exchange(val hasCamera: Boolean) {
    /** Whether this one shows the code. */
    var isShowing by mutableStateOf(!hasCamera)
    private var secret by mutableStateOf(PairingCode.create())

    /** What this screen shows, for the other end. */
    val code: String? get() = secret.takeIf { isShowing }
    val picture: String get() = PairingCode.text(secret)

    /** What the camera found, while it is looked up. */
    var scanned by mutableStateOf<String?>(null)
    var problem by mutableStateOf<String?>(null)
        private set

    fun scan(text: String) {
        if (scanned != null) return
        scanned = PairingCode.read(text) ?: return
    }

    fun failed(model: PhoneModel) {
        problem = "The device with this code wasn't found. Both have to be on the same network" +
            if (model.sharing.host.value == null) ". If it should see this ${model.here.noun}, turn on “Share this ${model.here.noun}” first." else ", or on Tailscale."
        scanned = null
    }
}

@Composable
private fun rememberCodeExchange(model: PhoneModel) = remember { Exchange(model.here.hasCamera && !model.here.isTv) }

@Composable
private fun CodeExchange(exchange: Exchange, asksAtOnce: Boolean, isBusy: Boolean = false) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (exchange.isShowing) {
            Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(20.dp), contentAlignment = Alignment.Center) { Code(exchange.picture) }
        } else {
            Scanner(isOn = exchange.scanned == null && !isBusy, asksAtOnce, exchange::scan)
        }
        val problem = exchange.problem
        Text(
            problem ?: if (exchange.isShowing) "Scan this in Ciderpane on the other device." else "Scan the code in Ciderpane on the other device.",
            color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center,
        )
        if (exchange.hasCamera) FilledTonalButton({ exchange.isShowing = !exchange.isShowing }, Modifier.ring()) { Text(if (exchange.isShowing) "Scan a code instead" else "Show a code instead") }
    }
}

/** Always dark on white, as cameras expect it. */
@Composable
internal fun Code(text: String) {
    val rows = remember(text) { CodePicture.of(text) }
    Canvas(Modifier.size(224.dp).clip(RoundedCornerShape(12.dp)).background(Color.White).semantics { contentDescription = "Code to scan with the other device" }) {
        // Whole pixels, so that no hairlines show between the squares.
        val square = floor(size.width / (rows.size + 6))
        val start = floor((size.width - square * rows.size) / 2)
        rows.forEachIndexed { y, row ->
            row.forEachIndexed { x, isDark -> if (isDark) drawRect(Color.Black, Offset(start + x * square, start + y * square), androidx.compose.ui.geometry.Size(square, square)) }
        }
    }
}

/** From here to a device that shares its screen: with its PIN, or with the same digits on both screens. */
@Composable
private fun PairingSheet(pairing: DevicePairing, onClose: () -> Unit, onPaired: (Device) -> Unit) {
    val state by pairing.state.collectAsState()
    var typed by remember { mutableStateOf("") }
    val now = state
    fun enter() {
        if (PinBook.isPin(typed)) pairing.enter(typed)
    }
    LaunchedEffect(now) { if (now is DevicePairing.State.Paired) onPaired(now.device) }
    Sheet(onClose) {
        when (now) {
            DevicePairing.State.Connecting, is DevicePairing.State.Paired -> {
                SheetTitle("Connecting")
                CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            }
            is DevicePairing.State.NeedsPin -> {
                LaunchedEffect(now.problem) { typed = "" }
                SheetTitle(now.name)
                Box(Modifier.startsFocused(always = true)) { Field("PIN of this ${now.kind.noun}", typed, { typed = it.onlyPin() }, KeyboardType.NumberPassword, isAll = true, onDone = ::enter) }
                now.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                Button(::enter, Modifier.fillMaxWidth().ring(), enabled = PinBook.isPin(typed) && !now.isChecking) { Text(if (now.isChecking) "Checking" else "Pair", fontWeight = FontWeight.SemiBold) }
            }
            is DevicePairing.State.Compare -> {
                SheetTitle(if (now.isConfirmed) "Choose Allow on ${now.name}" else "Does ${now.name} show this number?")
                Digits(now.digits)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilledTonalButton(onClose, Modifier.weight(1f).ring()) { Text(if (now.isConfirmed) "Cancel" else "No") }
                    if (!now.isConfirmed) Button(pairing::confirm, Modifier.weight(1f).startsFocused().ring()) { Text("Yes", fontWeight = FontWeight.SemiBold) }
                }
            }
            is DevicePairing.State.Failed -> {
                SheetTitle("That didn't work")
                Text(now.words)
                Button(onClose, Modifier.fillMaxWidth().startsFocused().ring()) { Text("Close", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}

@Composable
internal fun SheetTitle(text: String) = Text(text, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)

/** Six digits that two screens show. */
@Composable
internal fun Digits(digits: String) = Text(
    "${digits.take(3)} ${digits.drop(3)}", Modifier.fillMaxWidth().semantics { contentDescription = digits.toList().joinToString(" ") },
    fontSize = 56.sp, lineHeight = 64.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, style = MaterialTheme.typography.displayLarge.copy(fontFeatureSettings = "tnum"),
)

/** The camera, looking for codes. */
@Composable
private fun Scanner(isOn: Boolean, asksAtOnce: Boolean, onFound: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var isAllowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var wasAsked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        isAllowed = it
        wasAsked = true
    }
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(Unit) { if (!isAllowed && asksAtOnce) ask.launch(Manifest.permission.CAMERA) }
    LaunchedEffect(isAllowed, owner) {
        if (!isAllowed) return@LaunchedEffect
        val worker = Executors.newSingleThreadExecutor()
        val camera = ProcessCameraProvider.awaitInstance(context)
        try {
            val preview = Preview.Builder().build().apply { setSurfaceProvider { request = it } }
            val size = ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
            val analysis = ImageAnalysis.Builder().setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(size).build()).build()
            analysis.setAnalyzer(worker) { image ->
                // The first plane is the picture in gray.
                val text = image.use {
                    val plane = it.planes[0]
                    val gray = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
                    CodePicture.read(gray, it.width, it.height, plane.rowStride)
                }
                if (text != null) context.mainExecutor.execute { onFound(text) }
            }
            camera.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            awaitCancellation()
        } catch (failure: IllegalArgumentException) {
            android.util.Log.i("Ciderpane", "no camera to scan with: $failure")
        } finally {
            camera.unbindAll()
            worker.shutdown()
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1.2f).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
        val shown = request
        if (isAllowed && isOn && shown != null) CameraXViewfinder(shown, Modifier.fillMaxSize().semantics { contentDescription = "Camera" })
        if (!isOn) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text("Pairing", fontWeight = FontWeight.SemiBold)
        }
        if (!isAllowed && (wasAsked || !asksAtOnce)) Button({
            // After two refusals Android doesn't ask anymore.
            if (wasAsked) context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))) else ask.launch(Manifest.permission.CAMERA)
        }, Modifier.ring()) { Text(if (wasAsked) "Allow the camera" else "Scan a code", fontWeight = FontWeight.SemiBold) }
    }
    // Back from Android's settings.
    LaunchedEffect(owner) {
        owner.lifecycle.currentStateFlow.collect { isAllowed = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    }
}

private fun String.onlyPin() = filter { it in '0'..'9' }.take(PinBook.LENGTH.last)

@Composable
private fun TheirPin(host: Host, device: Host.Waiting, onClose: () -> Unit, onPaired: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var isChecking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun pair() {
        if (isChecking || !PinBook.isPin(typed)) return
        isChecking = true
        scope.launch {
            problem = try {
                withContext(Dispatchers.IO) { host.pair(device.key, Message.Pair.Method.Pin, typed) }
                return@launch onPaired()
            } catch (failure: PairingFailed) {
                when (failure.why) {
                    PairingFailed.Why.Wrong if failure.left > 0 -> "That isn't the PIN of ${device.name}. ${failure.left} more ${if (failure.left == 1) "try" else "tries"}."
                    PairingFailed.Why.Wrong, PairingFailed.Why.Locked -> "There were too many wrong PINs. Set the PIN again on ${device.name}, or scan its code."
                    else -> "${device.name} didn't accept the PIN."
                }
            } catch (_: IOException) {
                "${device.name} isn't there anymore. Keep Ciderpane open on it."
            }
            isChecking = false
            typed = ""
        }
    }
    Sheet(onClose) {
        SheetTitle(device.name)
        Box(Modifier.startsFocused(always = true)) { Field("PIN of this ${Kind.of(device.kind).noun}", typed, { typed = it.onlyPin() }, KeyboardType.NumberPassword, isAll = true, onDone = ::pair) }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Button(::pair, Modifier.fillMaxWidth().ring(), enabled = PinBook.isPin(typed) && !isChecking) { Text(if (isChecking) "Checking" else "Pair", fontWeight = FontWeight.SemiBold) }
    }
}

/** This device's own PIN. */
@Composable
fun ThisPin(model: PhoneModel) {
    val pin = model.sharing.pin
    val noun = model.here.noun
    val state by pin.state.collectAsState()
    var isOpen by remember { mutableStateOf(false) }
    Section {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).rowClickable { isOpen = true }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("PIN of this $noun", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            when (state) {
                PinBook.State.Off -> Text("Not set", color = MaterialTheme.colorScheme.onSurfaceVariant)
                PinBook.State.On -> Text("Set", color = MaterialTheme.colorScheme.onSurfaceVariant)
                PinBook.State.Locked -> Text("Too many wrong tries", color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (!isOpen) return
    var typed by remember { mutableStateOf("") }
    val isPin = PinBook.isPin(typed)
    val scope = rememberCoroutineScope()
    fun save(new: String?) {
        isOpen = false
        scope.launch(Dispatchers.IO) { pin.set(new) }
    }
    Sheet({ isOpen = false }) {
        SheetTitle("PIN of this $noun")
        Text("Type it on another device to pair it with this $noun.")
        Box(Modifier.startsFocused(always = true)) { Field("${PinBook.LENGTH.first} to ${PinBook.LENGTH.last} digits", typed, { typed = it.onlyPin() }, KeyboardType.Number, isAll = true, onDone = { if (isPin) save(typed) }) }
        if (isPin && PinBook.isObvious(typed)) Text("This is one of the first that anyone would try.", color = MaterialTheme.colorScheme.error)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state != PinBook.State.Off) FilledTonalButton({ save(null) }, Modifier.weight(1f).ring()) { Text("Remove") }
            Button({ save(typed) }, Modifier.weight(1f).ring(), enabled = isPin) { Text("Save", fontWeight = FontWeight.SemiBold) }
        }
    }
}
