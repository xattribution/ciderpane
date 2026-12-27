package app.ciderpane.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import app.ciderpane.core.Kind
import kotlinx.coroutines.delay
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

/** Whether this is a TV, which is used with a remote from across the room. */
val LocalIsTv = staticCompositionLocalOf { false }

@Composable
fun PhoneTheme(isTv: Boolean = false, isDark: Boolean = isTv || isSystemInDarkTheme(), content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalIsTv provides isTv) { MaterialTheme(if (isDark) dark else light, content = content) }

/** Shows what a remote or a keyboard has chosen. Fingers never see it. */
fun Modifier.ring(shape: Shape = CircleShape): Modifier = composed {
    var isFocused by remember { mutableStateOf(false) }
    val ink = MaterialTheme.colorScheme.onSurface
    // Above its neighbors, which would cover the outline.
    zIndex(if (isFocused) 1f else 0f).onFocusChanged { isFocused = it.hasFocus }.drawWithContent {
        drawContent()
        if (!isFocused) return@drawWithContent
        // Around the thing with a gap, so that it shows on every color.
        val gap = 5.dp.toPx()
        val outline = shape.createOutline(Size(size.width + 2 * gap, size.height + 2 * gap), layoutDirection, this)
        translate(-gap, -gap) { drawOutline(outline, ink, style = Stroke(3.dp.toPx())) }
    }
}

/** A large name for the page, and a way out of it. */
@Composable
fun PageTitle(text: String, onClose: (() -> Unit)?) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f).padding(start = 4.dp), fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.Bold)
    // A remote has a Back button.
    if (onClose != null && !LocalIsTv.current) IconButton(onClose, Modifier.ring()) { IconImage(Icon.Close, Modifier.semantics { contentDescription = "Close" }) }
}

/** Comes up over the page: from the bottom on a phone, in the middle on a TV. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    if (LocalIsTv.current) {
        BasicAlertDialog(onClose) {
            Column(
                Modifier.widthIn(max = 520.dp).fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surface).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) { CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { content() } }
        }
    } else {
        ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Column(Modifier.fillMaxWidth().imePadding().padding(start = 24.dp, end = 24.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), content = content)
        }
    }
}

/** Puts a remote on this one when it shows. With [always], also the keyboard of a phone. */
@Composable
fun Modifier.startsFocused(always: Boolean = false): Modifier {
    if (!always && !LocalIsTv.current) return this
    val focus = remember { FocusRequester() }
    LaunchedEffect(focus) {
        // It can be laid out a moment later than it is composed. And after a mouse was used, nothing can be chosen until the remote is.
        while (!runCatching { focus.requestFocus() }.getOrDefault(false)) delay(50)
    }
    return focusRequester(focus)
}

fun iconOf(kind: Kind) = when (kind) {
    Kind.Mac -> Icon.Screen
    Kind.Phone -> Icon.Phone
    Kind.Pc -> Icon.Pc
    Kind.Tv -> Icon.Tv
}

@Composable
fun IconImage(icon: Icon, modifier: Modifier = Modifier, color: Color = LocalContentColor.current) {
    val path = remember(icon) { PathParser().parsePathString(icon.path).toPath() }
    Canvas(modifier.size(24.dp)) {
        scale(size.width / 24f, Offset.Zero) {
            drawPath(path, color, style = Stroke(if (icon == Icon.More) 3f else 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
