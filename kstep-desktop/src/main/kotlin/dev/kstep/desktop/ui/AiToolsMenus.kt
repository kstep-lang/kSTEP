package dev.kstep.desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.window.MenuScope
import dev.kstep.desktop.menu.AiAction
import dev.kstep.desktop.menu.FileAction
import dev.kstep.desktop.menu.MenuContext
import dev.kstep.desktop.menu.MenuEntry
import dev.kstep.desktop.menu.MenuOs
import dev.kstep.desktop.menu.ViewAction
import dev.kstep.desktop.menu.aiMenu
import dev.kstep.desktop.menu.iconOf
import dev.kstep.desktop.menu.stateOf
import dev.kstep.desktop.menu.toolsMenu

/** The items of the AI menu (ADR-0153). The AI Panel entry is the same View action as before and routes like it. */
@Composable
internal fun MenuScope.aiMenuItems(
    os: MenuOs,
    ctx: MenuContext,
    onView: (ViewAction) -> Unit,
    onAi: (AiAction) -> Unit,
) {
    for (entry in aiMenu()) {
        when (entry) {
            is MenuEntry.Separator -> Separator()
            is MenuEntry.ViewItem -> viewItem(entry.action, os, ctx, onView)
            is MenuEntry.AiItem -> {
                val a = entry.action
                val state = stateOf(a, ctx)
                Item(
                    a.label,
                    icon = menuIcon(iconOf(a), enabled = state.enabled),
                    enabled = state.enabled,
                    onClick = { onAi(a) },
                )
            }
            else -> Unit
        }
    }
}

/** The items of the Tools menu (ADR-0153): entries that moved here from File and View, with their old routing. */
@Composable
internal fun MenuScope.toolsMenuItems(
    os: MenuOs,
    ctx: MenuContext,
    onAction: (FileAction) -> Unit,
    onView: (ViewAction) -> Unit,
) {
    for (entry in toolsMenu()) {
        when (entry) {
            is MenuEntry.Separator -> Separator()
            is MenuEntry.Action -> actionItem(entry.action, os, ctx, onAction)
            is MenuEntry.ViewItem -> viewItem(entry.action, os, ctx, onView)
            else -> Unit
        }
    }
}
