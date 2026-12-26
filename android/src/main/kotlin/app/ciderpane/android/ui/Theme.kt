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

// Neutral surfaces and one accent, the same as on Windows. Red is for errors and for removing.
private val light = lightColorScheme(
    primary = Color(0xFF0066DB), onPrimary = Color.White,
    background = Color(0xFFECECEF), onBackground = Color(0xFF17171A),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF17171A), onSurfaceVariant = Color(0xFF5C5C64),
    surfaceVariant = Color(0xFFEFEFF2), surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEFEFF2), surfaceContainerHighest = Color(0xFFDEDEE3),
    secondaryContainer = Color(0xFFDEDEE3), onSecondaryContainer = Color(0xFF17171A),
    error = Color(0xFFC92A1E), outline = Color(0xFF7A7A83),
)

private val dark = darkColorScheme(
    primary = Color(0xFF1A6FE0), onPrimary = Color.White,
    background = Color(0xFF161618), onBackground = Color(0xFFF3F3F5),
    surface = Color(0xFF242427), onSurface = Color(0xFFF3F3F5), onSurfaceVariant = Color(0xFFA6A6AF),
    surfaceVariant = Color(0xFF333338), surfaceContainer = Color(0xFF2C2C30),
    surfaceContainerHigh = Color(0xFF333338), surfaceContainerHighest = Color(0xFF424248),
    secondaryContainer = Color(0xFF424248), onSecondaryContainer = Color(0xFFF3F3F5),
    error = Color(0xFFFF7A6E), outline = Color(0xFF8A8A93),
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
