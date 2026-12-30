package dev.kstep.desktop.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type

/** The scrollbars of the window: the Compose default is hardly visible; opaque colours give at least 3:1 (WCAG 1.4.11). */
internal fun scrollbarStyle(colors: ColorScheme): ScrollbarStyle =
    defaultScrollbarStyle().copy(unhoverColor = colors.outline, hoverColor = colors.onSurfaceVariant)

private const val PAGE_FRACTION = 0.9f

/**
 * Scrolls [scroll] by a key: arrows by [step], Page Up/Down by most of the viewport, Home and End to the ends. Only
 * keys without modifiers, and only key down (the key up is consumed too). With [pagesOnly] only Page Up and Page Down,
 * so that a text field inside keeps the other keys.
 */
internal fun scrollByKey(
    event: KeyEvent,
    scroll: ScrollState,
    step: Float,
    pagesOnly: Boolean = false,
): Boolean {
    if (event.isShiftPressed || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
    val page = scroll.viewportSize * PAGE_FRACTION
    val delta =
        when (event.key) {
            Key.PageUp -> -page
            Key.PageDown -> page
            Key.DirectionUp -> -step
            Key.DirectionDown -> step
            Key.MoveHome -> -scroll.value.toFloat()
            Key.MoveEnd -> (scroll.maxValue - scroll.value).toFloat()
            else -> return false
        }
    if (pagesOnly && event.key != Key.PageUp && event.key != Key.PageDown) return false
    if (event.type == KeyEventType.KeyDown) scroll.dispatchRawDelta(delta)
    return true
}
