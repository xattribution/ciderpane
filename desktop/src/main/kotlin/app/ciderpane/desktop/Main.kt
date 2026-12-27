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
import androidx.compose.ui.window.Window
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
import app.ciderpane.desktop.windows.WindowsSecrets
import app.ciderpane.desktop.windows.paintTitleBar
import java.awt.Dimension
import java.io.File
import org.jetbrains.skia.Image
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

const val APP_NAME = "Ciderpane"

fun main() = runApp(AppModel(File(System.getenv("APPDATA") ?: System.getProperty("user.home"), APP_NAME), WindowsSecrets))

fun runApp(model: AppModel, find: suspend (Kind) -> List<FoundDevice> = DeviceFinder::find, isDark: Boolean? = null) = application {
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

    PhoneShape(session as? PhoneSession, window)

    Window(
        onCloseRequest = {
            scope.launch {
                // The Mac gets its own screen back at once when it is told, and only after a while when it isn't.
                withTimeoutOrNull(2000) { model.quit() }
                exitApplication()
            }
        },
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
