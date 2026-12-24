package app.pervestiga.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.PointerMatcher
import androidx.compose.foundation.TooltipArea
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.onClick
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

// Controls for a mouse and keys: smaller than a finger's, lit as the pointer comes over them, and named when it stays.

/** What a mouse is over, and what the shortcut for it is. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Named(name: String, content: @Composable () -> Unit) = TooltipArea(
    tooltip = {
        Box(Modifier.background(t.fg, CutSm).padding(horizontal = 8.dp, vertical = 4.dp)) { Text(name, style = Type.xs, color = t.bg) }
    },
    delayMillis = 500, content = content,
)

/** A button that is only its picture; its name comes up beside it. */
@Composable
fun IconBtn(icon: ImageVector, name: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Dp = 28.dp, tint: Color? = null, enabled: Boolean = true) = Named(name) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    Box(
        modifier.size(size).hoverable(source).background(if (over && enabled) t.line else Color.Transparent, CutSm)
            .alpha(if (enabled) 1f else 0.4f).plainClick(enabled, onClick = onClick).semantics { contentDescription = name.substringBefore("  ") },
        contentAlignment = Alignment.Center,
    ) { BjIcon(icon, tint = tint ?: if (over && enabled) t.fg else t.muted, size = 16.dp) }
}

/** What there is to do with something. */
@Composable
fun Menu(open: Boolean, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) =
    DropdownMenu(open, onClose, containerColor = t.raise, shape = CutMd, border = BorderStroke(1.dp, t.line), tonalElevation = 0.dp, shadowElevation = 6.dp, content = content)

@Composable
fun MenuRow(text: String, onClick: () -> Unit, key: String? = null, color: Color = t.fg, chosen: Boolean = false, enabled: Boolean = true) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    Row(
        Modifier.widthIn(min = 200.dp).fillMaxWidth().height(30.dp).hoverable(source).background(if (over && enabled) t.line else Color.Transparent)
            .alpha(if (enabled) 1f else 0.4f).plainClick(enabled, onClick = onClick).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        Text(text, Modifier.weight(1f), style = Type.sm, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (chosen) BjIcon(Icons.Check, tint = t.fg, size = 14.dp)
        if (key != null) Text(key, style = Type.xs, color = t.faint, maxLines = 1)
    }
}

/** The mouse's other button. */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.onMenu(open: () -> Unit): Modifier = onClick(matcher = PointerMatcher.mouse(PointerButton.Secondary), onClick = open)

/** The line between two panes, to be moved. [across]: left and right of it, else above and below. [onMove] in dp. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun Splitter(across: Boolean, onMove: (Float) -> Unit, onDone: () -> Unit) {
    val move by rememberUpdatedState(onMove)
    val done by rememberUpdatedState(onDone)
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    val icon = remember(across) { PointerIcon(Cursor(if (across) Cursor.E_RESIZE_CURSOR else Cursor.N_RESIZE_CURSOR)) }
    Box(
        (if (across) Modifier.width(5.dp).fillMaxHeight() else Modifier.height(5.dp).fillMaxWidth()).hoverable(source).pointerHoverIcon(icon)
            .pointerInput(across) { detectDragGestures(onDragEnd = { done() }, onDragCancel = { done() }) { change, by -> change.consume(); move((if (across) by.x else by.y) / density) } },
        contentAlignment = if (across) Alignment.CenterStart else Alignment.TopCenter,
    ) { Box((if (across) Modifier.width(if (over) 2.dp else 1.dp).fillMaxHeight() else Modifier.height(if (over) 2.dp else 1.dp).fillMaxWidth()).background(if (over) t.faint else t.line)) }
}
