package app.ciderpane.desktop.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Every color in the app. Accent is for the main action and for what is on; bad is for errors. Nothing else has color. */
class Colors(
    val isDark: Boolean,
    val page: Color,
    val surface: Color,
    val fill: Color,
    val fillPressed: Color,
    val ink: Color,
    val ink2: Color,
    val accent: Color,
    val accentPressed: Color,
    val onAccent: Color,
    val bad: Color,
)

private val light = Colors(
    isDark = false,
    page = Color(0xFFECECEF), surface = Color(0xFFFFFFFF), fill = Color(0xFFEFEFF2), fillPressed = Color(0xFFDEDEE3),
    ink = Color(0xFF17171A), ink2 = Color(0xFF5C5C64),
    accent = Color(0xFF0066DB), accentPressed = Color(0xFF0054B5), onAccent = Color.White,
    bad = Color(0xFFC92A1E),
)

private val dark = Colors(
    isDark = true,
    page = Color(0xFF161618), surface = Color(0xFF242427), fill = Color(0xFF333338), fillPressed = Color(0xFF424248),
    ink = Color(0xFFF3F3F5), ink2 = Color(0xFFA6A6AF),
    accent = Color(0xFF1A6FE0), accentPressed = Color(0xFF155CBC), onAccent = Color.White,
    bad = Color(0xFFFF7A6E),
)

val LocalColors = staticCompositionLocalOf { light }

object Type {
    // Windows' own interface font.
    private val family = FontFamily("Segoe UI Variable Text")
    val small = TextStyle(fontFamily = family, fontSize = 13.sp, lineHeight = 18.sp)
    val body = TextStyle(fontFamily = family, fontSize = 15.sp, lineHeight = 21.sp)
    val strong = body.copy(fontWeight = FontWeight.SemiBold)
    val title = TextStyle(fontFamily = family, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold)
}

object Radius {
    val region = 16.dp
    val control = 10.dp
}

@Composable
fun CiderpaneTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalColors provides if (isDark) dark else light, content = content)
}
