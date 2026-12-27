package app.ciderpane.android.ui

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

/** Pairs this phone with a computer from here: by scanning the code on its screen, or by the computer's PIN. */
@Composable
fun AddComputer(host: Host, onDone: () -> Unit) {
    val waiting by host.waiting.collectAsState()
    var scanned by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var asked by remember { mutableStateOf<Host.Waiting?>(null) }
    val haptics = LocalHapticFeedback.current
    LaunchedEffect(scanned) {
        val code = scanned ?: return@LaunchedEffect
        haptics.performHapticFeedback(HapticFeedbackType.Confirm)
        problem = null
        if (host.pairByCode(code) != null) return@LaunchedEffect onDone()
        problem = "The computer with this code wasn't found. Both have to be on the same network, or on Tailscale."
        scanned = null
    }
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 520.dp).fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Add a computer", Modifier.weight(1f).padding(start = 4.dp), fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
                IconButton(onDone) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Close" }) }
            }
            Text(
                problem ?: "In Ciderpane on the computer, add a phone. Then scan the code there.",
                Modifier.padding(horizontal = 4.dp), color = if (problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onBackground,
            )
            Scanner(isOn = scanned == null) { text -> PairingCode.read(text)?.let { if (scanned == null) scanned = it } }
            if (waiting.isNotEmpty()) Section("Or use its PIN") {
                waiting.forEach { computer ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = computer.hasPin, role = Role.Button) { asked = computer }.padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        IconImage(Icon.Screen)
                        Text(computer.name, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (!computer.hasPin) Text("No PIN set", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
    asked?.let { computer -> TheirPin(host, computer, onClose = { asked = null }, onPaired = onDone) }
}

/** The camera, looking for codes. */
@Composable
private fun Scanner(isOn: Boolean, onFound: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var isAllowed by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var wasAsked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        isAllowed = it
        wasAsked = true
    }
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    LaunchedEffect(Unit) { if (!isAllowed) ask.launch(Manifest.permission.CAMERA) }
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
        if (!isAllowed && wasAsked) Button({
            // After two refusals Android doesn't ask anymore.
            context.open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }) { Text("Allow the camera", fontWeight = FontWeight.SemiBold) }
    }
    // Back from Android's settings.
    LaunchedEffect(owner) {
        owner.lifecycle.currentStateFlow.collect { isAllowed = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED }
    }
}

private fun String.onlyPin() = filter { it in '0'..'9' }.take(PinBook.LENGTH.last)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TheirPin(host: Host, computer: Host.Waiting, onClose: () -> Unit, onPaired: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var isChecking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun pair() {
        if (isChecking || !PinBook.isPin(typed)) return
        isChecking = true
        scope.launch {
            problem = try {
                withContext(Dispatchers.IO) { host.pair(computer.key, Message.Pair.Method.Pin, typed) }
                return@launch onPaired()
            } catch (failure: PairingFailed) {
                when (failure.why) {
                    PairingFailed.Why.Wrong if failure.left > 0 -> "That isn't the PIN of ${computer.name}. ${failure.left} more ${if (failure.left == 1) "try" else "tries"}."
                    PairingFailed.Why.Wrong, PairingFailed.Why.Locked -> "There were too many wrong PINs. Set the PIN again on ${computer.name}, or scan its code."
                    else -> "${computer.name} didn't accept the PIN."
                }
            } catch (_: IOException) {
                "${computer.name} isn't there anymore. Keep Ciderpane open on it."
            }
            isChecking = false
            typed = ""
        }
    }
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(computer.name, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            Field("PIN of this computer", typed, { typed = it.onlyPin() }, KeyboardType.NumberPassword, onDone = ::pair)
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(::pair, Modifier.fillMaxWidth(), enabled = PinBook.isPin(typed) && !isChecking) { Text(if (isChecking) "Checking" else "Pair", fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** This phone's own PIN. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ThisPin(pin: PinBook) {
    val state by pin.state.collectAsState()
    var isOpen by remember { mutableStateOf(false) }
    Section {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { isOpen = true }.padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("PIN of this phone", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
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
    ModalBottomSheet({ isOpen = false }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("PIN of this phone", fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold)
            Text("Whoever types it on a computer nearby can see and control this phone.")
            Field("${PinBook.LENGTH.first} to ${PinBook.LENGTH.last} digits", typed, { typed = it.onlyPin() }, KeyboardType.Number, onDone = { if (isPin) save(typed) })
            if (isPin && PinBook.isObvious(typed)) Text("This is one of the first that anyone would try.", color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (state != PinBook.State.Off) FilledTonalButton({ save(null) }, Modifier.weight(1f)) { Text("Remove") }
                Button({ save(typed) }, Modifier.weight(1f), enabled = isPin) { Text("Save", fontWeight = FontWeight.SemiBold) }
            }
        }
    }
}
