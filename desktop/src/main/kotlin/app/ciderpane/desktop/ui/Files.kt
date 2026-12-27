package app.ciderpane.desktop.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.ciderpane.core.Icon
import app.ciderpane.desktop.Session
import app.ciderpane.desktop.Transfers
import app.ciderpane.desktop.windows.Explorer
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.io.File
import kotlin.math.roundToInt

/** What is being copied and how far it is, and then where it went. */
@Composable
internal fun TransferPanel(items: List<Transfers.Item>, onForget: (Long) -> Unit, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    Column(modifier.padding(16.dp).widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.takeLast(4).forEach { item ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.region)).background(colors.surface).padding(start = 16.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(item.text, modifier = Modifier.weight(1f), maxLines = 4)
                    item.shows?.let { file -> Button("Show", { Explorer.show(file) }) }
                    IconButton(Icon.Close, if (item.isMoving) "Stop copying" else "Close", if (item.isMoving) item.stop else ({ onForget(item.id) }))
                }
                if (item.isMoving) {
                    val part = item.total?.takeIf { it > 0 }?.let { (item.bytes.toFloat() / it).coerceIn(0f, 1f) }
                    Row(Modifier.padding(end = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (part != null) {
                            Box(
                                Modifier.weight(1f).height(6.dp).clip(RoundedCornerShape(3.dp)).background(colors.fillPressed)
                                    .semantics { progressBarRangeInfo = ProgressBarRangeInfo(part, 0f..1f) },
                            ) { Box(Modifier.fillMaxWidth(part).fillMaxHeight().background(colors.accent)) }
                        }
                        Text(amount(item.bytes, item.total), Type.small.copy(fontFeatureSettings = "tnum"), colors.ink2)
                    }
                }
            }
        }
    }
}

/** "12 of 340 MB", in the unit that suits the larger number. */
internal fun amount(bytes: Long, total: Long?): String {
    val (unit, name) = when (total ?: bytes) {
        in 0 until 1_000_000 -> 1_000.0 to "KB"
        in 1_000_000 until 1_000_000_000 -> 1_000_000.0 to "MB"
        else -> 1_000_000_000.0 to "GB"
    }
    fun number(value: Long) = if (name == "GB") "%.1f".format(value / unit) else (value / unit).roundToInt().toString()
    return if (total == null) "${number(bytes)} $name" else "${number(bytes)} of ${number(total)} $name"
}

/** Where to let go of what is being dragged. It is solid while letting go would copy. */
@Composable
internal fun DropStrip(text: String, isOver: Boolean, modifier: Modifier = Modifier) {
    val colors = LocalColors.current
    Box(
        modifier.padding(16.dp).height(64.dp).widthIn(min = 280.dp).clip(RoundedCornerShape(Radius.region)).background(if (isOver) colors.accent else colors.surface).padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, Type.strong, if (isOver) colors.onAccent else colors.ink, maxLines = 1) }
}

/** Lets files from this PC be dropped on [session], where [picture] is within this element. */
@OptIn(ExperimentalFoundationApi::class, ExperimentalComposeUiApi::class)
internal fun Modifier.takesFiles(session: Session, isLive: Boolean, picture: () -> org.jetbrains.skia.Rect?, onOver: (Boolean) -> Unit): Modifier = composed {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val density = LocalDensity.current.density
    val target = remember(session, density) {
        object : DragAndDropTarget {
            private fun move(event: DragAndDropEvent) {
                val shown = picture() ?: return
                val location = when (val native = event.nativeEvent) {
                    is DropTargetDragEvent -> native.location
                    is DropTargetDropEvent -> native.location
                    else -> return
                }
                val at = Offset(location.x * density, location.y * density) - bounds.topLeft
                session.dragOver(names(event), ((at.x - shown.left) / shown.width).coerceIn(0f, 1f), ((at.y - shown.top) / shown.height).coerceIn(0f, 1f))
            }

            override fun onEntered(event: DragAndDropEvent) {
                onOver(true)
                move(event)
            }

            override fun onMoved(event: DragAndDropEvent) = move(event)

            override fun onExited(event: DragAndDropEvent) {
                onOver(false)
                session.dragAway()
            }

            override fun onEnded(event: DragAndDropEvent) {
                onOver(false)
                session.dragAway()
            }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = files(event)
                if (files.isEmpty()) return false
                move(event)
                session.drop(files)
                return true
            }
        }
    }
    onGloballyPositioned { bounds = it.boundsInRoot() }.dragAndDropTarget({ event -> isLive && event.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }, target)
}

@OptIn(ExperimentalComposeUiApi::class)
@Suppress("UNCHECKED_CAST")
private fun files(event: DragAndDropEvent) = runCatching { event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File> }.getOrDefault(emptyList())

/** Not every program tells what it is dragging before it is let go. */
private fun names(event: DragAndDropEvent) = files(event).map { it.name.ifEmpty { "Drive" } }.ifEmpty { listOf("File") }
