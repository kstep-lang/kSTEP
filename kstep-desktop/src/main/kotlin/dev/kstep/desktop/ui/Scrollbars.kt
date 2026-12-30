package dev.kstep.desktop.ui

import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.material3.ColorScheme

/** The scrollbars of the window: the Compose default is hardly visible; opaque colours give at least 3:1 (WCAG 1.4.11). */
internal fun scrollbarStyle(colors: ColorScheme): ScrollbarStyle =
    defaultScrollbarStyle().copy(unhoverColor = colors.outline, hoverColor = colors.onSurfaceVariant)
