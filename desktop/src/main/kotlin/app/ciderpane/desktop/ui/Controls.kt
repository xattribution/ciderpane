package app.ciderpane.desktop.ui

import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Popup
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon

@Composable
fun Text(text: String, style: TextStyle = Type.body, color: Color = LocalColors.current.ink, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) =
    BasicText(text, modifier, style.copy(color = color), maxLines = maxLines, overflow = TextOverflow.Ellipsis)

/** The ring that shows where the keyboard is. */
@Composable
fun Modifier.focusRing(source: MutableInteractionSource, radius: RoundedCornerShape = RoundedCornerShape(Radius.control)): Modifier {
    val isFocused by source.collectIsFocusedAsState()
    return if (isFocused) border(2.dp, LocalColors.current.ink, radius) else this
}

@Composable
fun Button(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, isPrimary: Boolean = false, isEnabled: Boolean = true) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isPressed by source.collectIsPressedAsState()
    val isHovered by source.collectIsHoveredAsState()
    val isActive = isPressed || isHovered
    val background = when {
        !isEnabled -> colors.fill
        isPrimary -> if (isActive) colors.accentPressed else colors.accent
        else -> if (isActive) colors.fillPressed else colors.fill
    }
    Box(
        modifier.height(36.dp).clip(RoundedCornerShape(Radius.control)).background(background)
            .focusRing(source)
            .clickable(source, null, enabled = isEnabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Type.strong, if (!isEnabled) colors.ink2 else if (isPrimary) colors.onAccent else colors.ink, maxLines = 1)
    }
}

/** An icon that does something. Its name shows on hover. What stays on until pressed again is filled while it is. */
@Composable
fun IconButton(icon: Icon, name: String, onClick: () -> Unit, modifier: Modifier = Modifier, isOn: Boolean = false) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    Tooltip(name, modifier) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(Radius.control))
                .background(
                    when {
                        isOn -> if (isHovered) colors.accentPressed else colors.accent
                        isHovered -> colors.fillPressed
                        else -> Color.Transparent
                    },
                )
                .focusRing(source)
                .clickable(source, null, role = Role.Button, onClick = onClick)
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) { IconImage(icon, if (isOn) colors.onAccent else colors.ink) }
    }
}

@Composable
fun Tooltip(text: String, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val colors = LocalColors.current
    TooltipArea(
        tooltip = {
            Box(Modifier.clip(RoundedCornerShape(8.dp)).background(colors.ink).padding(horizontal = 10.dp, vertical = 5.dp)) {
                Text(text, Type.small, colors.surface)
            }
        },
        modifier = modifier,
        delayMillis = 400,
        content = content,
    )
}

/** Help that shows where the pointer or the keyboard is. */
@Composable
fun Info(text: String) {
    val colors = LocalColors.current
    var isShown by remember { mutableStateOf(false) }
    val source = remember { MutableInteractionSource() }
    val isHovered by source.collectIsHoveredAsState()
    val isFocused by source.collectIsFocusedAsState()
    LaunchedEffect(isHovered, isFocused) { isShown = isHovered || isFocused }
    Box {
        Box(
            Modifier.size(24.dp).clip(RoundedCornerShape(12.dp)).background(colors.fill).hoverable(source).focusable(interactionSource = source).focusRing(source, RoundedCornerShape(12.dp))
                .semantics { contentDescription = text },
            contentAlignment = Alignment.Center,
        ) { Text("i", Type.small.copy(fontWeight = FontWeight.SemiBold)) }
        if (isShown) Popup(Alignment.TopEnd, androidx.compose.ui.unit.IntOffset(0, with(LocalDensity.current) { 30.dp.roundToPx() })) {
            Box(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(8.dp)).background(colors.ink).padding(horizontal = 12.dp, vertical = 8.dp)) { Text(text, Type.small, colors.surface) }
        }
    }
}

@Composable
fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    hint: String = "",
    isPassword: Boolean = false,
    focus: FocusRequester? = null,
    /** What follows the text inside the field. */
    end: (@Composable () -> Unit)? = null,
    onEnter: () -> Unit = {},
) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    val isFocused by source.collectIsFocusedAsState()
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, Type.small, colors.ink2)
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().semantics { contentDescription = label }
                .then(if (focus != null) Modifier.focusRequester(focus) else Modifier)
                .onPreviewKeyEvent { event ->
                    (event.key == Key.Enter && event.type == KeyEventType.KeyDown).also { if (it) onEnter() }
                },
            textStyle = Type.body.copy(color = colors.ink),
            singleLine = true,
            cursorBrush = SolidColor(colors.accent),
            visualTransformation = if (isPassword) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(),
            interactionSource = source,
            decorationBox = { inner ->
                Row(
                    Modifier.height(38.dp).clip(RoundedCornerShape(Radius.control)).background(colors.fill)
                        .then(if (isFocused) Modifier.border(2.dp, colors.ink, RoundedCornerShape(Radius.control)) else Modifier)
                        .padding(start = 12.dp, end = if (end == null) 12.dp else 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty() && hint.isNotEmpty()) Text(hint, color = colors.ink2)
                        inner()
                    }
                    end?.invoke()
                }
            },
        )
    }
}

@Composable
fun Checkbox(label: String, isOn: Boolean, onChange: (Boolean) -> Unit) {
    val colors = LocalColors.current
    val source = remember { MutableInteractionSource() }
    Row(
        Modifier.toggleable(isOn, source, null, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)).background(if (isOn) colors.accent else colors.fillPressed).focusRing(source, RoundedCornerShape(6.dp)),
            contentAlignment = Alignment.Center,
        ) { if (isOn) IconImage(Icon.Check, colors.onAccent, Modifier.size(14.dp)) }
        Text(label)
    }
}
