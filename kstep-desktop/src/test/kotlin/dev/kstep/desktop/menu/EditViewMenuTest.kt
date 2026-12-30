package dev.kstep.desktop.menu

import dev.kstep.desktop.pick.SectionMode
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The Edit and View menus (ADR-0074): the order, the states, the texts, the registered shortcuts. */
class EditViewMenuTest :
    StringSpec({
        val base = MenuContext(scriptOpen = false, knowledgeOpen = false, exportEnabled = false)
        val open =
            base
                .copy(scriptOpen = true, editorOpen = true, fileOpen = true, visibilityAvailable = true)
                .copy(geometryShown = true)

        "the Edit menu lists its entries in order with the separators" {
            editMenu() shouldBe
                listOf(
                    MenuEntry.EditItem(EditAction.UNDO),
                    MenuEntry.EditItem(EditAction.REDO),
                    MenuEntry.Separator,
                    MenuEntry.EditItem(EditAction.CUT),
                    MenuEntry.EditItem(EditAction.COPY),
                    MenuEntry.EditItem(EditAction.PASTE),
                    MenuEntry.EditItem(EditAction.SELECT_ALL),
                    MenuEntry.Separator,
                    MenuEntry.EditItem(EditAction.FIND),
                    MenuEntry.EditItem(EditAction.REPLACE),
                    MenuEntry.EditItem(EditAction.GO_TO_LINE),
                )
            MenuTitles.EDIT shouldBe "Edit"
            MenuTitles.VIEW shouldBe "View"
        }

        "the View menu lists its entries in order with the separators" {
            viewMenu() shouldBe
                listOf(
                    MenuEntry.ViewItem(ViewAction.RUN),
                    MenuEntry.ViewItem(ViewAction.RUN_UNSAVED),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.HOME),
                    MenuEntry.ViewItem(ViewAction.VIEW_ISO),
                    MenuEntry.ViewItem(ViewAction.VIEW_FRONT),
                    MenuEntry.ViewItem(ViewAction.VIEW_TOP),
                    MenuEntry.ViewItem(ViewAction.VIEW_RIGHT),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.PREVIOUS_BLOCK),
                    MenuEntry.ViewItem(ViewAction.NEXT_BLOCK),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.TRANSPARENT),
                    MenuEntry.ViewItem(ViewAction.HIDE),
                    MenuEntry.ViewItem(ViewAction.ISOLATE),
                    MenuEntry.ViewItem(ViewAction.SHOW_ALL),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.SECTION_OFF),
                    MenuEntry.ViewItem(ViewAction.SECTION_X),
                    MenuEntry.ViewItem(ViewAction.SECTION_Y),
                    MenuEntry.ViewItem(ViewAction.SECTION_Z),
                    MenuEntry.ViewItem(ViewAction.SECTION_BOX),
                    MenuEntry.ViewItem(ViewAction.SECTION_CONTOUR),
                    MenuEntry.ViewItem(ViewAction.SECTION_FLIP),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.SOFT_WRAP),
                    MenuEntry.ViewItem(ViewAction.PREVIEW_UNSAVED),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.FOCUS_BANNER),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.CONFIGURATION_DATA),
                )
        }

        "the standard views are single-key entries 0 to 3 without a registered shortcut (ADR-0189 D4)" {
            val views = listOf(ViewAction.VIEW_ISO, ViewAction.VIEW_FRONT, ViewAction.VIEW_TOP, ViewAction.VIEW_RIGHT)
            views.map { it.keyHint } shouldBe listOf('0', '1', '2', '3').map { KeyHint(it, false) }
            for (os in MenuOs.entries) for (a in views) shortcutOf(a, os) shouldBe null
        }

        "the standard views are judged like Home: a script first, then geometry" {
            for (a in listOf(ViewAction.VIEW_ISO, ViewAction.VIEW_FRONT, ViewAction.VIEW_TOP, ViewAction.VIEW_RIGHT)) {
                stateOf(a, base) shouldBe stateOf(ViewAction.HOME, base)
                val noGeometry = open.copy(geometryShown = false)
                stateOf(a, noGeometry) shouldBe stateOf(ViewAction.HOME, noGeometry)
                stateOf(a, open) shouldBe ActionState(true, null)
            }
        }

        "every Edit entry needs an open editor" {
            for (a in EditAction.entries) stateOf(a, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
        }

        "Undo and Redo need history, Find, Replace and Go to Line only an editor" {
            stateOf(EditAction.UNDO, open) shouldBe ActionState(false, MenuReasons.NOTHING_TO_UNDO)
            stateOf(EditAction.REDO, open) shouldBe ActionState(false, MenuReasons.NOTHING_TO_REDO)
            stateOf(EditAction.UNDO, open.copy(canUndo = true)) shouldBe ActionState(true, null)
            stateOf(EditAction.REDO, open.copy(canRedo = true)) shouldBe ActionState(true, null)
            for (a in listOf(EditAction.FIND, EditAction.REPLACE, EditAction.GO_TO_LINE)) {
                stateOf(a, open) shouldBe ActionState(true, null)
            }
        }

        "Run needs a file, Home too" {
            stateOf(ViewAction.RUN, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
            stateOf(ViewAction.RUN, open) shouldBe ActionState(true, null)
            stateOf(ViewAction.HOME, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
        }

        "Home and the visibility entries name the first missing thing: file, geometry, part list, selection" {
            val visibility =
                listOf(ViewAction.TRANSPARENT, ViewAction.HIDE, ViewAction.ISOLATE, ViewAction.SHOW_ALL)
            val noGeometry = base.copy(fileOpen = true)
            val noPartList = noGeometry.copy(geometryShown = true)
            val parts = noPartList.copy(visibilityAvailable = true)
            for (a in visibility + ViewAction.HOME) {
                stateOf(a, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
                // a leftover geometry or part list does not count without a file
                stateOf(a, parts.copy(fileOpen = false)) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
                stateOf(a, noGeometry) shouldBe ActionState(false, "No geometry to show")
                stateOf(a, noGeometry.copy(visibilityAvailable = true)) shouldBe
                    ActionState(false, "No geometry to show")
            }
            stateOf(ViewAction.HOME, noPartList) shouldBe ActionState(true, null)
            for (a in visibility) {
                stateOf(a, noPartList) shouldBe ActionState(false, "No part list for this preview")
            }
            for (a in visibility - ViewAction.SHOW_ALL) {
                stateOf(a, parts) shouldBe ActionState(false, MenuReasons.SELECT_PART_FIRST)
            }
        }

        "the check mark belongs to AI Panel, Soft Wrap, Preview Unsaved Changes and the section modes only" {
            val modes =
                listOf(
                    ViewAction.SECTION_OFF,
                    ViewAction.SECTION_X,
                    ViewAction.SECTION_Y,
                    ViewAction.SECTION_Z,
                    ViewAction.SECTION_BOX,
                    ViewAction.SECTION_CONTOUR,
                )
            for (a in ViewAction.entries) {
                val checkable =
                    a == ViewAction.AI_PANEL || a == ViewAction.SOFT_WRAP || a == ViewAction.PREVIEW_UNSAVED
                if (a !in modes) checkedOf(a, open) shouldBe (if (checkable) false else null)
            }
            // exactly the chosen mode is checked
            for (mode in SectionMode.entries) {
                modes.map { checkedOf(it, open.copy(sectionMode = mode)) } shouldBe
                    SectionMode.entries.map { it == mode }
            }
            checkedOf(ViewAction.AI_PANEL, open.copy(aiPanelShown = true)) shouldBe true
            checkedOf(ViewAction.SOFT_WRAP, open.copy(softWrap = true)) shouldBe true
            checkedOf(ViewAction.PREVIEW_UNSAVED, open.copy(previewUnsaved = true)) shouldBe true
            ViewAction.AI_PANEL.menuText(MenuOs.MAC) shouldBe "AI Panel"
        }

        "the section entries need geometry, Flip also a cutting plane" {
            for (a in ViewAction.entries.filter { it.name.startsWith("SECTION_") }) {
                stateOf(a, open) shouldBe ActionState(false, "No geometry shown")
            }
            val shown = open.copy(sectionAvailable = true)
            stateOf(ViewAction.SECTION_X, shown) shouldBe ActionState(true, null)
            stateOf(ViewAction.SECTION_FLIP, shown) shouldBe
                ActionState(false, MenuReasons.SECTION_OFF_FIRST)
            stateOf(ViewAction.SECTION_FLIP, shown.copy(sectionMode = SectionMode.Box)) shouldBe
                ActionState(false, MenuReasons.SECTION_BOX_HAS_NO_SIDE)
            stateOf(ViewAction.SECTION_FLIP, shown.copy(sectionMode = SectionMode.Y)) shouldBe ActionState(true, null)
        }

        "the AI panel needs a window of at least 900 dp" {
            isAiWindowWideEnough(899f) shouldBe false
            isAiWindowWideEnough(899.5f) shouldBe false
            isAiWindowWideEnough(900f) shouldBe true
        }

        "the AI panel is shown only when asked for, outside a workspace and in a wide window" {
            for (visible in listOf(false, true)) {
                for (knowledge in listOf(false, true)) {
                    for (wide in listOf(false, true)) {
                        isAiPanelShown(visible, knowledge, wide) shouldBe (visible && !knowledge && wide)
                    }
                }
            }
        }

        "a narrow window disables AI Panel with the reason, the workspace reason wins" {
            val narrow = open.copy(aiWindowWideEnough = false)
            stateOf(ViewAction.AI_PANEL, narrow) shouldBe
                ActionState(false, "Widen the window to at least 900 pixels")
            stateOf(ViewAction.AI_PANEL, narrow.copy(knowledgeOpen = true)) shouldBe
                ActionState(false, MenuReasons.KNOWLEDGE_UNAVAILABLE)
            for (os in MenuOs.entries) {
                registeredShortcut(ViewAction.AI_PANEL, narrow, os) shouldBe null
                ShortcutRouting.route(ShortcutKey.Letter('K'), true, false, false, os, narrow) shouldBe
                    ShortcutRouting.Route.ShowReason(MenuReasons.AI_NEEDS_WIDTH)
            }
        }

        "Banner Actions without a banner answers its key with the reason" {
            for (os in MenuOs.entries) {
                ShortcutRouting.route(ShortcutKey.Letter('B'), true, true, false, os, open) shouldBe
                    ShortcutRouting.Route.ShowReason("No banner with actions is shown")
            }
        }

        "Previous and Next Block need a folder" {
            for (a in listOf(ViewAction.PREVIOUS_BLOCK, ViewAction.NEXT_BLOCK)) {
                stateOf(a, open) shouldBe ActionState(false, MenuReasons.NO_FOLDER_OPEN)
                stateOf(a, open.copy(knowledgeOpen = true)) shouldBe ActionState(true, null)
            }
        }

        "the visibility entries check the model first, then the selection" {
            for (a in listOf(ViewAction.TRANSPARENT, ViewAction.HIDE, ViewAction.ISOLATE)) {
                // no model and no selection: the first reason wins
                stateOf(a, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
                stateOf(a, open) shouldBe ActionState(false, MenuReasons.SELECT_PART_FIRST)
                stateOf(a, open.copy(hasSelection = true)) shouldBe ActionState(true, null)
            }
        }

        "Show All needs a model and something that changed" {
            stateOf(ViewAction.SHOW_ALL, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
            stateOf(ViewAction.SHOW_ALL, open.copy(nothingChanged = true)) shouldBe
                ActionState(false, MenuReasons.NOTHING_CHANGED)
            stateOf(ViewAction.SHOW_ALL, open) shouldBe ActionState(true, null)
        }

        "Preview Unsaved Changes has no key, is enabled for scripts and follows the saved setting" {
            for (os in MenuOs.entries) {
                shortcutOf(ViewAction.PREVIEW_UNSAVED, os) shouldBe null
                registeredShortcut(ViewAction.PREVIEW_UNSAVED, base, os) shouldBe null
            }
            ViewAction.PREVIEW_UNSAVED.keyHint shouldBe null
            ViewAction.PREVIEW_UNSAVED.menuText(MenuOs.MAC) shouldBe "Preview Unsaved Changes"
            // no file, an open draft offer and unsaved or saved text all leave it enabled
            stateOf(ViewAction.PREVIEW_UNSAVED, base) shouldBe ActionState(true, null)
            stateOf(ViewAction.PREVIEW_UNSAVED, open.copy(draftOfferOpen = true)) shouldBe ActionState(true, null)
            stateOf(ViewAction.PREVIEW_UNSAVED, open.copy(editorDirty = false)) shouldBe ActionState(true, null)
            // notes preview only the saved file
            stateOf(ViewAction.PREVIEW_UNSAVED, open.copy(knowledgeOpen = true)) shouldBe
                ActionState(false, MenuReasons.NOTES_SAVED_ONLY)
            stateOf(ViewAction.PREVIEW_UNSAVED, open.copy(editorIsScript = false)) shouldBe
                ActionState(false, MenuReasons.NOTES_SAVED_ONLY)
            // the check mark follows the saved value
            base.previewUnsaved shouldBe false
            base.copy(previewUnsaved = true).previewUnsaved shouldBe true
        }

        "Soft Wrap is always available, with no key, and follows the preference" {
            stateOf(ViewAction.SOFT_WRAP, base) shouldBe ActionState(true, null)
            stateOf(ViewAction.SOFT_WRAP, open) shouldBe ActionState(true, null)
            stateOf(ViewAction.SOFT_WRAP, open.copy(knowledgeOpen = true)) shouldBe ActionState(true, null)
            for (os in MenuOs.entries) {
                shortcutOf(ViewAction.SOFT_WRAP, os) shouldBe null
                registeredShortcut(ViewAction.SOFT_WRAP, base, os) shouldBe null
            }
            ViewAction.SOFT_WRAP.keyHint shouldBe null
            ViewAction.SOFT_WRAP.menuText(MenuOs.MAC) shouldBe "Soft Wrap"
            base.softWrap shouldBe false
            base.copy(softWrap = true).softWrap shouldBe true
        }

        "Soft Wrap comes after Next Block and its own separator" {
            val entries = viewMenu()
            val wrap = entries.indexOf(MenuEntry.ViewItem(ViewAction.SOFT_WRAP))
            entries[wrap - 1] shouldBe MenuEntry.Separator
            (entries.indexOf(MenuEntry.ViewItem(ViewAction.NEXT_BLOCK)) < wrap - 1) shouldBe true
        }

        "Run Unsaved gives its reasons in order: no file, a note, a draft offer, nothing to run" {
            stateOf(ViewAction.RUN_UNSAVED, base) shouldBe ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
            val file = open.copy(editorDirty = true)
            stateOf(ViewAction.RUN_UNSAVED, file) shouldBe ActionState(true, null)
            stateOf(ViewAction.RUN_UNSAVED, file.copy(editorIsScript = false)) shouldBe
                ActionState(false, "Notes preview only the saved file")
            stateOf(ViewAction.RUN_UNSAVED, file.copy(draftOfferOpen = true)) shouldBe
                ActionState(false, "Resolve the draft offer first")
            stateOf(ViewAction.RUN_UNSAVED, open) shouldBe ActionState(false, "No unsaved changes")
            // the reasons are checked in this order
            stateOf(ViewAction.RUN_UNSAVED, open.copy(editorIsScript = false, draftOfferOpen = true)) shouldBe
                ActionState(false, "Notes preview only the saved file")
            shortcutOf(ViewAction.RUN_UNSAVED, MenuOs.MAC) shouldBe Shortcut(ShortcutKey.Letter('R'), shift = true)
        }

        "Banner Actions needs a banner with a usable button and says why otherwise" {
            stateOf(ViewAction.FOCUS_BANNER, open) shouldBe
                ActionState(false, "No banner with actions is shown")
            stateOf(ViewAction.FOCUS_BANNER, open.copy(bannerHasActions = true)) shouldBe ActionState(true, null)
            shortcutOf(ViewAction.FOCUS_BANNER, MenuOs.MAC) shouldBe Shortcut(ShortcutKey.Letter('B'), shift = true)
            bannerShortcutHint(MenuOs.MAC) shouldBe "⇧⌘B"
            bannerShortcutHint(MenuOs.LINUX) shouldBe "Ctrl+Shift+B"
            registeredShortcut(ViewAction.FOCUS_BANNER, open, MenuOs.LINUX) shouldBe null
        }

        "no two shortcuts of the File, Edit and View menus and the editor keys collide on any system" {
            for (os in MenuOs.entries) {
                val all =
                    FileAction.entries.mapNotNull { it.shortcut } +
                        EditAction.entries.mapNotNull { shortcutOf(it, os) } +
                        ViewAction.entries.mapNotNull { shortcutOf(it, os) } +
                        EditorOwnedShortcuts.of(os).toList()
                all.size shouldBe all.toSet().size
            }
        }

        "the AI panel is off in a workspace" {
            stateOf(ViewAction.AI_PANEL, open) shouldBe ActionState(true, null)
            stateOf(ViewAction.AI_PANEL, open.copy(knowledgeOpen = true)) shouldBe
                ActionState(false, MenuReasons.KNOWLEDGE_UNAVAILABLE)
        }

        "a disabled entry registers no shortcut, Undo and Redo also need the editor focus" {
            for (os in MenuOs.entries) {
                for (a in EditAction.entries) registeredShortcut(a, base, os) shouldBe null
                for (a in ViewAction.entries) {
                    if (!stateOf(a, base).enabled) registeredShortcut(a, base, os) shouldBe null
                }
                val ready = open.copy(canUndo = true, canRedo = true)
                registeredShortcut(EditAction.UNDO, ready, os) shouldBe null
                registeredShortcut(EditAction.REDO, ready, os) shouldBe null
                registeredShortcut(EditAction.UNDO, ready.copy(editorFocused = true), os) shouldBe
                    shortcutOf(EditAction.UNDO, os)
                registeredShortcut(EditAction.FIND, ready, os) shouldBe shortcutOf(EditAction.FIND, os)
            }
        }

        "an entry with a single-key hint has no shortcut on any system" {
            for (os in MenuOs.entries) {
                for (a in ViewAction.entries) {
                    if (a.keyHint != null) shortcutOf(a, os) shouldBe null
                }
            }
        }

        "the menu text carries the key hint in brackets, two blanks before it" {
            ViewAction.HOME.menuText(MenuOs.MAC) shouldBe "Home  (H)"
            ViewAction.TRANSPARENT.menuText(MenuOs.LINUX) shouldBe "Toggle Transparent  (T)"
            ViewAction.HIDE.menuText(MenuOs.WINDOWS) shouldBe "Toggle Hidden  (V)"
            ViewAction.ISOLATE.menuText(MenuOs.MAC) shouldBe "Isolate  (I)"
            ViewAction.SHOW_ALL.menuText(MenuOs.MAC) shouldBe "Show All  (⇧V)"
            ViewAction.SHOW_ALL.menuText(MenuOs.LINUX) shouldBe "Show All  (Shift+V)"
            ViewAction.RUN.menuText(MenuOs.MAC) shouldBe "Run Script"
        }

        "the shortcuts are shown per system, with Shift, Option and the arrows" {
            val l = ShortcutKey.Letter('F')
            Shortcut(l, shift = true, alt = true).display(MenuOs.MAC) shouldBe "⇧⌥⌘F"
            Shortcut(l, alt = true).display(MenuOs.MAC) shouldBe "⌥⌘F"
            Shortcut(ShortcutKey.Up, alt = true).display(MenuOs.MAC) shouldBe "⌥⌘↑"
            Shortcut(ShortcutKey.Down, alt = true).display(MenuOs.MAC) shouldBe "⌥⌘↓"
            Shortcut(ShortcutKey.Up, alt = true).display(MenuOs.WINDOWS) shouldBe "Ctrl+Alt+Up"
            Shortcut(ShortcutKey.Down, alt = true).display(MenuOs.LINUX) shouldBe "Ctrl+Alt+Down"
            Shortcut(l, shift = true, alt = true).display(MenuOs.LINUX) shouldBe "Ctrl+Shift+Alt+F"
            KeyHint('V', true).hintText(MenuOs.MAC) shouldBe "⇧V"
            KeyHint('T', false).hintText(MenuOs.WINDOWS) shouldBe "T"
        }

        "the toolbar texts are the shared reason constants" {
            MenuReasons.SELECT_PART_FIRST shouldBe "Select a part first"
            MenuReasons.NOTHING_CHANGED shouldBe "Nothing is hidden or transparent"
            MenuReasons.NOTHING_TO_UNDO shouldBe "Nothing to undo"
            MenuReasons.NOTHING_TO_REDO shouldBe "Nothing to redo"
        }

        "a menu text beginning with a bracket never reaches Swing as HTML" {
            MenuText.safe("<html>x") shouldBe "‹html>x"
        }
    })
