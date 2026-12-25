package dev.kstep.desktop.ui

import androidx.compose.ui.input.key.Key
import dev.kstep.desktop.menu.ViewAction
import dev.kstep.viewer.camera.ViewPreset

/** The camera pose of a standard-view entry (ADR-0189 D4), or `null` for any other View entry. */
internal fun ViewAction.preset(): ViewPreset? =
    when (this) {
        ViewAction.VIEW_ISO -> ViewPreset.ISO
        ViewAction.VIEW_FRONT -> ViewPreset.FRONT
        ViewAction.VIEW_TOP -> ViewPreset.TOP
        ViewAction.VIEW_RIGHT -> ViewPreset.RIGHT
        else -> null
    }

/**
 * The standard view a plain key selects: `0` isometric, `1` front, `2` top, `3` right (ADR-0189 D4). `null` when the
 * key is not ours: with Meta, Ctrl, Alt or Shift held, and while a text field (script editor, search, AI prompt,
 * dialog fields) has the focus -- the digits are typed there. Both the main row and the number pad count.
 */
internal fun standardViewAction(
    key: Key,
    shift: Boolean,
    command: Boolean,
    alt: Boolean,
    textInputFocused: Boolean,
): ViewAction? {
    if (command || alt || shift || textInputFocused) return null
    return when (key) {
        Key.Zero, Key.NumPad0 -> ViewAction.VIEW_ISO
        Key.One, Key.NumPad1 -> ViewAction.VIEW_FRONT
        Key.Two, Key.NumPad2 -> ViewAction.VIEW_TOP
        Key.Three, Key.NumPad3 -> ViewAction.VIEW_RIGHT
        else -> null
    }
}
