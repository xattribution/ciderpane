package app.ciderpane.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Notification
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.ciderpane.core.DisplayRequest
import app.ciderpane.core.Device
import app.ciderpane.core.Kind
import app.ciderpane.core.fitDisplay
import app.ciderpane.desktop.ui.LocalColors
import app.ciderpane.desktop.ui.DevicesScreen
import app.ciderpane.desktop.ui.CiderpaneTheme
import app.ciderpane.desktop.ui.SessionScreen
import app.ciderpane.desktop.windows.FoundDevice
import app.ciderpane.desktop.windows.DeviceFinder
import app.ciderpane.desktop.windows.OnlyOne
import app.ciderpane.desktop.windows.StartsWithWindows
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.desktop.windows.paintTitleBar
import java.awt.Dimension
import java.io.File
import org.jetbrains.skia.Image
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val APP_NAME = "Ciderpane"

fun main(args: Array<String>) {
    val isQuiet = StartsWithWindows.QUIETLY in args
    val calls = Calls()
    if (!OnlyOne.claim(isQuiet, { calls.show.trySend(Unit) }, { calls.quit.trySend(Unit) })) return
    val folder = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), APP_NAME)
    placeEncryption(File(folder, "native"))
    val model = AppModel(folder, WindowsSecrets)
    // Sharing was turned off since: there is nothing to do without a window.
    if (isQuiet && !model.settings.sharesPc) return
    runApp(model, calls = calls, startsHidden = isQuiet)
}

/**
 * Has Conscrypt unpack its library into [folder]. Windows doesn't let go of it while the app runs, so what the last run
 * left there goes now. By itself Conscrypt leaves another 2 MB among the temporary files each time.
 */
internal fun placeEncryption(folder: File) {
    folder.listFiles { file -> file.name.startsWith("conscrypt") && file.extension == "dll" }?.forEach { it.delete() }
    System.setProperty("org.conscrypt.native.workdir", folder.path)
}

/** What others want from this app: another start of it, and its installer. */
class Calls {
    val show = Channel<Unit>(Channel.CONFLATED)
    val quit = Channel<Unit>(Channel.CONFLATED)
}

fun runApp(
    model: AppModel, find: suspend (Kind) -> List<FoundDevice> = DeviceFinder::find, isDark: Boolean? = null,
    calls: Calls = Calls(), startsHidden: Boolean = false,
) = application {
    var isHidden by remember { mutableStateOf(startsHidden) }
    val window = rememberWindowState(size = DpSize(1280.dp, 860.dp))
    val scope = rememberCoroutineScope()
    val icon = remember { BitmapPainter(Image.makeFromEncoded(AppModel::class.java.getResourceAsStream("/icon.png")!!.readBytes()).toComposeImageBitmap()) }
    var placement by remember { mutableStateOf(WindowPlacement.Floating) }
    val session = model.session

    fun leaveFullScreen() {
        if (window.placement == WindowPlacement.Fullscreen) window.placement = placement
    }

    fun toggleFullScreen() {
        if (window.placement == WindowPlacement.Fullscreen) {
            leaveFullScreen()
        } else {
            placement = window.placement
            window.placement = WindowPlacement.Fullscreen
        }
    }

    fun quit() {
        scope.launch {
            // The Mac gets its own screen back at once when it is told, and only after a while when it isn't.
            withTimeoutOrNull(2000) { model.quit() }
            exitApplication()
        }
    }

    val tray = rememberTrayState()
    if (model.settings.sharesPc || isHidden) {
        Tray(icon, tray, "$APP_NAME, sharing this PC", { isHidden = false }) {
            Item("Open $APP_NAME", onClick = { isHidden = false })
            Item("Stop sharing this PC", onClick = {
                model.sharePc(false)
                if (isHidden) quit()
            })
            Separator()
            Item("Quit", onClick = ::quit)
        }
    }
    LaunchedEffect(Unit) {
        // Whoever is at this PC is told who sees it.
        model.sharing.host.collectLatest { host ->
            if (host == null) return@collectLatest
            launch { host.letIn.collect { if (!it.byCode) tray.sendNotification(Notification("${it.guest.name} was added", "It can see and control this PC from now on.")) } }
            host.viewer.filterNotNull().collect { tray.sendNotification(Notification("${it.name} is viewing this PC", "")) }
        }
    }
    LaunchedEffect(Unit) { for (call in calls.quit) quit() }

    PhoneShape((session as? LinkSession)?.takeIf { it.device.kind == Kind.Phone }, window)

    Window(
        onCloseRequest = {
            if (!model.settings.sharesPc || isHidden) return@Window quit()
            leaveFullScreen()
            model.leave()
            isHidden = true
            if (!model.settings.knowsTray) {
                model.settings.knowsTray = true
                tray.sendNotification(Notification("This PC is still shared", "Ciderpane is next to the clock. Right-click it there to stop."))
            }
        },
        visible = !isHidden,
        state = window,
        title = session?.device?.name ?: APP_NAME,
        icon = icon,
    ) {
        val dark = isDark ?: isSystemInDarkTheme()
        CiderpaneTheme(dark) {
            val page = LocalColors.current.page
            LaunchedEffect(page) {
                this@Window.window.minimumSize = Dimension(320, 320)
                paintTitleBar(this@Window.window.windowHandle, page.toArgb(), dark)
            }
            LaunchedEffect(Unit) {
                for (call in calls.show) {
                    isHidden = false
                    window.isMinimized = false
                    this@Window.window.toFront()
                }
            }
            val density = LocalDensity.current.density

            /** What the Mac's picture has to fill, below the bar. */
            fun display(): DisplayRequest {
                val content = this@Window.window.contentPane.size
                val bar = if (window.placement == WindowPlacement.Fullscreen) 0f else 40f
                return fitDisplay((content.width * density).toInt(), ((content.height - bar) * density).toInt(), density.toDouble())
            }

            fun open(mac: Device, password: String) = model.open(mac, password, display())

            Box(Modifier.fillMaxSize()) {
                if (session == null) {
                    DevicesScreen(model, find, onOpenPhone = model::open, onConnect = ::open)
                } else {
                    SessionScreen(
                        session, model.settings,
                        isFullScreen = window.placement == WindowPlacement.Fullscreen,
                        onFullScreen = ::toggleFullScreen,
                        onMinimize = { window.isMinimized = true },
                        onLeave = {
                            leaveFullScreen()
                            model.leave()
                        },
                        onRetry = { password -> model.retry(password, display()) },
                    )
                }
            }
        }
    }
}
