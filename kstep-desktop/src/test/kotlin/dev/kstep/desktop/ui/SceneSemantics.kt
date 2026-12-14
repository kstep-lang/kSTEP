@file:OptIn(InternalComposeUiApi::class, ExperimentalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

/** All semantics nodes of the scene, the dialog layers included. */
internal fun SceneClock.nodes(): List<SemanticsNode> {
    fun walk(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::walk)
    return scene.semanticsOwners.flatMap { walk(it.rootSemanticsNode) }
}

/** The first node that shows [text], or null. */
internal fun SceneClock.nodeWithText(text: String): SemanticsNode? =
    nodes().firstOrNull { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true
    }

/** True if the node is laid out and not clipped. */
internal fun SemanticsNode.fullyVisible(): Boolean = size.height > 0 && boundsInWindow.height >= size.height - 0.5f

/** Clicks the middle of the node with [text] with real pointer events. */
internal fun SceneClock.click(text: String) {
    // the last one: a dialog title may carry the same word as the button below it
    val node =
        checkNotNull(
            nodes().lastOrNull { n -> n.config.getOrNull(SemanticsProperties.Text)?.any { it.text == text } == true },
        ) { "no node with text $text" }
    check(node.fullyVisible()) { "$text is not fully visible: ${node.boundsInWindow}" }
    val at: Offset = node.boundsInWindow.center
    scene.sendPointerEvent(PointerEventType.Move, at)
    scene.sendPointerEvent(PointerEventType.Press, at)
    frame()
    scene.sendPointerEvent(PointerEventType.Release, at)
    advance(300)
}

/** Scrolls every scrollable container to its end. */
internal fun SceneClock.scrollToEnd() {
    nodes().forEach { node ->
        node.config
            .getOrNull(SemanticsActions.ScrollBy)
            ?.action
            ?.invoke(0f, 10_000f)
    }
    advance(1_000)
}
