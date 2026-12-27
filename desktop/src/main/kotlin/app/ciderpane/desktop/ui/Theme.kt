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

/**
 * Every color in the app. Accent, cider red, only ever fills: it is for the main action and for what is on; bad is for removing. Nothing else has color:
 * a red outline would look like a mistake in the field, so what has the focus is outlined in ink.
 */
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
    page = Color(0xFFEFECEB), surface = Color(0xFFFFFFFF), fill = Color(0xFFF2EFEE), fillPressed = Color(0xFFE2DDDB),
    ink = Color(0xFF1B1716), ink2 = Color(0xFF635B59),
    accent = Color(0xFFA52A1D), accentPressed = Color(0xFF872016), onAccent = Color.White,
    bad = Color(0xFFC92A1E),
)

private val dark = Colors(
    isDark = true,
    page = Color(0xFF181514), surface = Color(0xFF272221), fill = Color(0xFF373130), fillPressed = Color(0xFF47403E),
    ink = Color(0xFFF5F2F1), ink2 = Color(0xFFADA4A1),
    accent = Color(0xFFC94232), accentPressed = Color(0xFFA83426), onAccent = Color.White,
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

    /** Digits to compare with another screen. */
    val digits = TextStyle(fontFamily = family, fontSize = 44.sp, lineHeight = 52.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
}

object Radius {
    val region = 16.dp
    val control = 10.dp
}

@Composable
fun CiderpaneTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalColors provides if (isDark) dark else light, content = content)
}
