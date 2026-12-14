package dev.kstep.desktop.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType

/** The views of the About dialog (ADR-0076; the licence of one bundled library, ADR-0154). */
internal enum class AboutView { ABOUT, LICENSES, LICENSE_DETAIL }

/** What a key does in the About dialog. */
internal enum class AboutKeyResult { CLOSE, BACK, NONE }

/** Escape and Enter on key down close the About view and go back from the licence views; everything else does nothing. */
internal fun aboutKey(
    view: AboutView,
    key: Key,
    type: KeyEventType,
): AboutKeyResult {
    if (type != KeyEventType.KeyDown) return AboutKeyResult.NONE
    if (key != Key.Escape && key != Key.Enter && key != Key.NumPadEnter) return AboutKeyResult.NONE
    return when (view) {
        AboutView.ABOUT -> AboutKeyResult.CLOSE
        AboutView.LICENSES, AboutView.LICENSE_DETAIL -> AboutKeyResult.BACK
    }
}
