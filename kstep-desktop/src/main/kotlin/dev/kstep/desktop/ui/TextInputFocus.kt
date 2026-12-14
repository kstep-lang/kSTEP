package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged

/**
 * Knows whether any text field of the window has the focus, so the single-key commands (H, T, V, I) do not fire while
 * the user types. Every text field adds [reportsTextInputFocus].
 */
internal class TextInputFocusTracker {
    private val focused = mutableStateMapOf<Any, Unit>()

    val anyFocused: Boolean get() = focused.isNotEmpty()

    fun set(
        token: Any,
        isFocused: Boolean,
    ) {
        if (isFocused) focused[token] = Unit else focused.remove(token)
    }
}

internal val LocalTextInputFocus = staticCompositionLocalOf<TextInputFocusTracker?> { null }

/** Reports the focus of this text field to [LocalTextInputFocus]; put it on the field itself, not on a container. */
@Composable
internal fun Modifier.reportsTextInputFocus(): Modifier {
    val tracker = LocalTextInputFocus.current ?: return this
    val token = remember { Any() }
    DisposableEffect(tracker, token) { onDispose { tracker.set(token, false) } }
    return onFocusChanged { tracker.set(token, it.isFocused) }
}
