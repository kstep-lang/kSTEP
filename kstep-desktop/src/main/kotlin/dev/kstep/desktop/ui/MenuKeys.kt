package dev.kstep.desktop.ui

import androidx.compose.ui.input.key.Key
import dev.kstep.desktop.menu.ShortcutKey

/**
 * The keys of the menu shortcuts as the window's key handler sees them (the reverse of [keyFor]); any other key is not
 * menu-owned. A menu letter that is missing here would fail silently while its entry is disabled.
 */
internal val MENU_KEYS: Map<Key, ShortcutKey> =
    buildMap {
        put(Key.N, ShortcutKey.Letter('N'))
        put(Key.O, ShortcutKey.Letter('O'))
        put(Key.S, ShortcutKey.Letter('S'))
        put(Key.E, ShortcutKey.Letter('E'))
        put(Key.Z, ShortcutKey.Letter('Z'))
        put(Key.Y, ShortcutKey.Letter('Y'))
        put(Key.F, ShortcutKey.Letter('F'))
        put(Key.H, ShortcutKey.Letter('H'))
        put(Key.L, ShortcutKey.Letter('L'))
        put(Key.R, ShortcutKey.Letter('R'))
        put(Key.K, ShortcutKey.Letter('K'))
        put(Key.X, ShortcutKey.Letter('X'))
        put(Key.C, ShortcutKey.Letter('C'))
        put(Key.V, ShortcutKey.Letter('V'))
        put(Key.A, ShortcutKey.Letter('A'))
        put(Key.B, ShortcutKey.Letter('B'))
        put(Key.DirectionUp, ShortcutKey.Up)
        put(Key.DirectionDown, ShortcutKey.Down)
    }

internal fun menuKey(key: Key): ShortcutKey? = MENU_KEYS[key]
