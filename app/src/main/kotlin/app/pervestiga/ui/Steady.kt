package app.pervestiga.ui

import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.PointerInputModifierNode
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.relocation.BringIntoViewModifierNode
import androidx.compose.ui.relocation.bringIntoView
import androidx.compose.ui.unit.IntSize

/**
 * What is pressed stays where it is. A text that gets the cursor by a press asks for the place its cursor had before,
 * which in a long text is a long way off: the page would jump there. What was pressed can be seen already.
 */
fun Modifier.steady(): Modifier = this then Steady

private data object Steady : ModifierNodeElement<SteadyNode>() {
    override fun create() = SteadyNode()
    override fun update(node: SteadyNode) = Unit
    override fun InspectorInfo.inspectableProperties() { name = "steady" }
}

private class SteadyNode : Modifier.Node(), PointerInputModifierNode, BringIntoViewModifierNode {
    private var pressed = 0L

    override fun onPointerEvent(pointerEvent: PointerEvent, pass: PointerEventPass, bounds: IntSize) {
        if (pass == PointerEventPass.Initial) when (pointerEvent.type) {
            PointerEventType.Press -> pressed = System.nanoTime()
            // Text that is selected past the edge moves the page along.
            PointerEventType.Move -> if (pointerEvent.changes.any { it.pressed }) pressed = 0
        }
    }
    override fun onCancelPointerInput() = Unit

    override suspend fun bringIntoView(childCoordinates: LayoutCoordinates, boundsProvider: () -> Rect?) {
        if (pressed != 0L && System.nanoTime() - pressed < SOON) return
        bringIntoView { boundsProvider()?.let { r -> this@SteadyNode.requireLayoutCoordinates().localBoundingBoxOf(childCoordinates, false).let { r.translate(it.topLeft) } } }
    }

    private companion object { const val SOON = 250_000_000L }
}
