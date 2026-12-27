package app.ciderpane.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon

// Neutral surfaces and one accent, cider red, the same as on Windows. The brighter red is for removing.
private val light = lightColorScheme(
    primary = Color(0xFFA52A1D), onPrimary = Color.White,
    background = Color(0xFFEFECEB), onBackground = Color(0xFF1B1716),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF1B1716), onSurfaceVariant = Color(0xFF635B59),
    surfaceVariant = Color(0xFFF2EFEE), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFF2EFEE), surfaceContainerHighest = Color(0xFFE2DDDB),
    secondaryContainer = Color(0xFFE2DDDB), onSecondaryContainer = Color(0xFF1B1716),
    error = Color(0xFFC92A1E), outline = Color(0xFF817875),
)

private val dark = darkColorScheme(
    primary = Color(0xFFC94232), onPrimary = Color.White,
    background = Color(0xFF181514), onBackground = Color(0xFFF5F2F1),
    surface = Color(0xFF272221), onSurface = Color(0xFFF5F2F1), onSurfaceVariant = Color(0xFFADA4A1),
    surfaceVariant = Color(0xFF373130), surfaceContainer = Color(0xFF302A29), surfaceContainerLow = Color(0xFF272221),
    surfaceContainerHigh = Color(0xFF373130), surfaceContainerHighest = Color(0xFF47403E),
    secondaryContainer = Color(0xFF47403E), onSecondaryContainer = Color(0xFFF5F2F1),
    error = Color(0xFFFF7A6E), outline = Color(0xFF928986),
)

@Composable
fun PhoneTheme(isDark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) = MaterialTheme(if (isDark) dark else light, content = content)

@Composable
fun IconImage(icon: Icon, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(24.dp)) {
        scale(size.width / 24f, Offset.Zero) {
            drawPath(path, color, style = Stroke(if (icon == Icon.More) 3f else 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
