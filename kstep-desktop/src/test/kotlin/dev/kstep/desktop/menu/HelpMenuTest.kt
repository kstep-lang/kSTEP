package dev.kstep.desktop.menu

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import dev.kstep.cli.kstepVersion
import dev.kstep.desktop.recent.RecentList
import dev.kstep.desktop.ui.AboutKeyResult
import dev.kstep.desktop.ui.AboutView
import dev.kstep.desktop.ui.aboutKey
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldStartWith
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/** The Help menu, the shortcut overview and the slimmer toolbar (ADR-0076). */
class HelpMenuTest :
    StringSpec({
        val uiRoot =
            generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui") }
                .first { Files.isDirectory(it) }
        val desktopApp = Files.readString(uiRoot.resolve("DesktopApp.kt"))

        fun rows(os: MenuOs) = shortcutOverview(os).flatMap { it.rows }

        "the overview names every menu key, every hint and every editor key exactly once" {
            for (os in MenuOs.entries) {
                val keys = rows(os).flatMap { it.keys }
                val expected =
                    ShortcutRouting.menuOwnedShortcuts(os).keys.map { it.display(os) } +
                        ViewAction.entries.mapNotNull { it.keyHint?.hintText(os) } +
                        EditorOwnedShortcuts.of(os).map { it.display(os) }
                keys.sorted() shouldContainExactly expected.sorted()
            }
        }

        "no key text appears twice in the overview" {
            for (os in MenuOs.entries) {
                val keys = rows(os).flatMap { it.keys }
                keys.toSet().size shouldBe keys.size
            }
        }

        "groups come in the order File, Edit, View, AI, Editor with the labels of the menu" {
            for (os in MenuOs.entries) {
                val groups = shortcutOverview(os)
                groups.map { it.title } shouldContainExactly listOf("File", "Edit", "View", "AI", "Editor")
                groups[0].rows.map { it.label } shouldContainExactly
                    FileAction.entries.filter { it.shortcut != null }.map { it.label }
                groups[1].rows.map { it.label } shouldContainExactly EditAction.entries.map { it.label }
                // Soft Wrap, Preview Unsaved Changes, MCP Server, Reset Motion, Configuration Data and the section entries have no key
                groups[2].rows.map { it.label } shouldContainExactly
                    ViewAction.entries
                        .filter {
                            it != ViewAction.SOFT_WRAP &&
                                it != ViewAction.PREVIEW_UNSAVED &&
                                it != ViewAction.MCP_SERVER &&
                                it != ViewAction.RESET_MOTION &&
                                it != ViewAction.CONFIGURATION_DATA &&
                                !it.name.startsWith("SECTION_") &&
                                it != ViewAction.AI_PANEL
                        }.map { it.label }
                groups[3].rows.map { it.label } shouldContainExactly listOf(ViewAction.AI_PANEL.label)
                groups[4].rows.map { it.label } shouldContainExactly
                    listOf(EditorShortcut.FIND_NEXT.label, EditorShortcut.FIND_PREVIOUS.label)
                groups[1]
                    .rows
                    .single { it.label == EditAction.REDO.label }
                    .keys.size shouldBe 2
                groups.map { it.footnote != null } shouldContainExactly listOf(false, false, true, false, false)
            }
        }

        "Help entries: About is in Help on every system (hand test D3d-3, ADR-0076 update)" {
            // macOS gets a second About entry in the application menu, but Help keeps its own: both open one dialog.
            for (os in MenuOs.entries) {
                helpMenuEntries(os) shouldContainExactly
                    listOf(HelpAction.DOCUMENTATION, HelpAction.SHORTCUTS, HelpAction.ABOUT)
                helpMenuEntries(os).last() shouldBe HelpAction.ABOUT
            }
        }

        "the View group lists Toggle Hidden, Isolate, Show All and Banner Actions, the AI group the panel" {
            fun viewRow(
                os: MenuOs,
                label: String,
            ) = shortcutOverview(os)
                .single { it.title == if (label == ViewAction.AI_PANEL.label) "AI" else "View" }
                .rows
                .single { it.label == label }
                .keys
            for (os in MenuOs.entries) {
                viewRow(os, ViewAction.HIDE.label) shouldContainExactly listOf(KeyHint('V', false).hintText(os))
                viewRow(os, ViewAction.ISOLATE.label) shouldContainExactly listOf(KeyHint('I', false).hintText(os))
                viewRow(os, ViewAction.SHOW_ALL.label) shouldContainExactly listOf(KeyHint('V', true).hintText(os))
                // ADR-0189 D4: the standard views are listed with their single keys, and the footer says what they keep
                viewRow(os, ViewAction.VIEW_ISO.label) shouldContainExactly listOf("0")
                viewRow(os, ViewAction.VIEW_FRONT.label) shouldContainExactly listOf("1")
                viewRow(os, ViewAction.VIEW_TOP.label) shouldContainExactly listOf("2")
                viewRow(os, ViewAction.VIEW_RIGHT.label) shouldContainExactly listOf("3")
                shortcutOverview(os).single { it.title == "View" }.footnote!! shouldContain "keys 0 to 3"
                viewRow(os, ViewAction.AI_PANEL.label) shouldContainExactly
                    listOf(checkNotNull(shortcutOf(ViewAction.AI_PANEL, os)).display(os))
                viewRow(os, ViewAction.FOCUS_BANNER.label) shouldContainExactly
                    listOf(checkNotNull(shortcutOf(ViewAction.FOCUS_BANNER, os)).display(os))
            }
            viewRow(MenuOs.MAC, "Toggle Hidden") shouldContainExactly listOf("V")
            viewRow(MenuOs.MAC, "Show All") shouldContainExactly listOf("\u21e7V")
            viewRow(MenuOs.MAC, "AI Panel") shouldContainExactly listOf("\u2318K")
            viewRow(MenuOs.WINDOWS, "Show All") shouldContainExactly listOf("Shift+V")
            viewRow(MenuOs.WINDOWS, "AI Panel") shouldContainExactly listOf("Ctrl+K")
            viewRow(MenuOs.WINDOWS, "Banner Actions") shouldContainExactly listOf("Ctrl+Shift+B")
        }

        "Soft Wrap and Preview Unsaved Changes have no key and are deliberately not in the overview" {
            for (os in MenuOs.entries) {
                val labels = rows(os).map { it.label }
                labels.contains(ViewAction.SOFT_WRAP.label) shouldBe false
                labels.contains(ViewAction.PREVIEW_UNSAVED.label) shouldBe false
            }
        }

        "every action with a key has exactly one row, and every row comes from such an action" {
            for (os in MenuOs.entries) {
                val expected =
                    FileAction.entries.filter { it.shortcut != null }.map { it.label } +
                        EditAction.entries.filter { shortcutOf(it, os) != null }.map { it.label } +
                        ViewAction.entries
                            .filter { shortcutOf(it, os) != null || it.keyHint != null }
                            .map { it.label } +
                        listOf(EditorShortcut.FIND_NEXT.label, EditorShortcut.FIND_PREVIOUS.label)
                rows(os).map { it.label }.sorted() shouldContainExactly expected.sorted()
            }
        }

        "the shortcut list height follows the window within 160 and 480" {
            shortcutsMaxHeightDp(100f) shouldBe 160f
            shortcutsMaxHeightDp(360f) shouldBe 160f
            shortcutsMaxHeightDp(500f) shouldBe 300f
            shortcutsMaxHeightDp(680f) shouldBe 480f
            shortcutsMaxHeightDp(2000f) shouldBe 480f
        }

        "Redo shows its two keys separated by a slash" {
            for (os in MenuOs.entries) {
                val redo = rows(os).single { it.label == EditAction.REDO.label }
                redo.keys.size shouldBe 2
                keysText(redo) shouldBe redo.keys.joinToString(" / ")
            }
        }

        "Help entries are always enabled" {
            val ctx = MenuContext(scriptOpen = false, knowledgeOpen = false, exportEnabled = false)
            for (a in HelpAction.entries) stateOf(a, ctx) shouldBe ActionState(true, null)
        }

        "AboutInfo carries the fixed texts, the Version and Java rows and no build date" {
            val info = AboutInfo.of("1.2.3", "21.0.5", "Eclipse Adoptium")
            info.name shouldBe "kSTEP Desktop"
            info.description shouldBe "Type-safe Kotlin DSL for the STEP standard (ISO 10303)."
            info.note shouldBe "Unpublished development tool"
            info.copyright shouldBe "© 2026 Irakli Betchvaia"
            info.rows shouldBe
                listOf(AboutRow("Version", "1.2.3"), AboutRow("Java", "21.0.5 (Eclipse Adoptium)"))
            info.links shouldBe listOf(AboutLink.WEBSITE, AboutLink.LICENSE)
        }

        "javaDescription with and without vendor; without a version the row says unknown" {
            AboutInfo.javaDescription("21.0.5", "Eclipse Adoptium") shouldBe "21.0.5 (Eclipse Adoptium)"
            AboutInfo.javaDescription("21.0.5", null) shouldBe "21.0.5"
            AboutInfo.javaDescription("21.0.5", " ") shouldBe "21.0.5"
            AboutInfo.javaDescription(null, "Eclipse Adoptium") shouldBe null
            AboutInfo.javaDescription(" ", null) shouldBe null
            AboutInfo.of("1", null, null).rows.last() shouldBe AboutRow("Java", "unknown")
        }

        "clipboardText is the name and one line per row" {
            val info = AboutInfo.of("1.2.3", "21.0.5", "Eclipse Adoptium")
            AboutInfo.clipboardText(info.name, info.rows) shouldBe
                "kSTEP Desktop\nVersion: 1.2.3\nJava: 21.0.5 (Eclipse Adoptium)"
        }

        "the About links are fixed https addresses" {
            AboutLink.entries.map { it.label to it.url } shouldBe
                listOf(
                    "kstep.dev" to "https://kstep.dev",
                    "Apache License 2.0" to "https://www.apache.org/licenses/LICENSE-2.0",
                )
        }

        "aboutKey: Escape and Enter on key down close About and go back from the licences, nothing else" {
            val keys = listOf(Key.Escape, Key.Enter, Key.NumPadEnter, Key.A, Key.Spacebar)
            for (view in AboutView.entries) {
                for (key in keys) {
                    for (type in listOf(KeyEventType.KeyDown, KeyEventType.KeyUp)) {
                        val expected =
                            when {
                                type != KeyEventType.KeyDown || key == Key.A || key == Key.Spacebar ->
                                    AboutKeyResult.NONE
                                view == AboutView.ABOUT -> AboutKeyResult.CLOSE
                                else -> AboutKeyResult.BACK
                            }
                        aboutKey(view, key, type) shouldBe expected
                    }
                }
            }
        }

        "the menu mnemonics are F, E, V, A, T, H and all different" {
            MenuTitles.MNEMONICS shouldBe
                mapOf(
                    MenuTitles.FILE to 'F',
                    MenuTitles.EDIT to 'E',
                    MenuTitles.VIEW to 'V',
                    MenuTitles.AI to 'A',
                    MenuTitles.TOOLS to 'T',
                    MenuTitles.HELP to 'H',
                )
            MenuTitles.MNEMONICS.values
                .toSet()
                .size shouldBe 6
            MenuTitles.HELP shouldBe "Help"
        }

        "a plain key has neither the primary key nor Alt" {
            isPlainKey(command = false, alt = false) shouldBe true
            isPlainKey(command = false, alt = true) shouldBe false
            isPlainKey(command = true, alt = false) shouldBe false
        }

        "the editor key table is unchanged and every editor key is its own" {
            EditorOwnedShortcuts.of(MenuOs.MAC) shouldBe
                setOf(
                    Shortcut(ShortcutKey.Letter('G')),
                    Shortcut(ShortcutKey.Letter('G'), shift = true),
                    Shortcut(ShortcutKey.Letter('Y')),
                )
            val other =
                setOf(
                    Shortcut(ShortcutKey.Letter('G')),
                    Shortcut(ShortcutKey.Letter('G'), shift = true),
                    Shortcut(ShortcutKey.Letter('Z'), shift = true),
                )
            EditorOwnedShortcuts.of(MenuOs.WINDOWS) shouldBe other
            EditorOwnedShortcuts.of(MenuOs.LINUX) shouldBe other
            for (os in MenuOs.entries) {
                EditorShortcut.entries
                    .map { shortcutOf(it, os) }
                    .toSet()
                    .size shouldBe 3
            }
        }

        "the Alt+H fix: the Home key of the window handler ignores Alt" {
            desktopApp.contains(
                "isPlainKey(command, event.isAltPressed) && !textFocus && event.key == Key.H",
            ) shouldBe
                true
        }

        "the toolbar no longer holds Open Folder, Recent or Close Workspace" {
            val start = desktopApp.indexOf("private fun Toolbar(")
            start shouldNotBe -1
            val end = desktopApp.indexOf("\n@Composable", start).let { if (it < 0) desktopApp.length else it }
            val block = desktopApp.substring(start, end)
            block.contains("Open Folder…") shouldBe false
            block.contains("RecentMenu") shouldBe false
            block.contains("Close Workspace") shouldBe false
            desktopApp.contains("RecentMenu") shouldBe false
            desktopApp.contains("openFolderTip") shouldBe false
            desktopApp.contains("Open a folder of notes") shouldBe false
        }

        "File menu keeps Open Folder, Recent and Close Workspace" {
            val actions =
                fileMenu(
                    MenuOs.MAC,
                    RecentList.empty(),
                ).filterIsInstance<MenuEntry.Action>().map { it.action }
            actions.contains(FileAction.OPEN_FOLDER) shouldBe true
            actions.contains(FileAction.CLOSE_WORKSPACE) shouldBe true
            fileMenu(MenuOs.MAC, RecentList.empty()).any { it is MenuEntry.Recent } shouldBe true
            stateOf(FileAction.CLOSE_WORKSPACE, MenuContext(false, true, false)) shouldBe ActionState(true, null)
            stateOf(FileAction.CLOSE_WORKSPACE, MenuContext(false, false, false)).reason shouldBe
                MenuReasons.NO_FOLDER_OPEN
        }

        "the documentation address is the fixed https one" {
            DOCUMENTATION_URL shouldBe "https://github.com/kstep-lang/kSTEP/blob/master/docs/usage.adoc"
            DOCUMENTATION_URL shouldStartWith "https://"
        }

        "the documentation notice only appears when the browser did not open" {
            documentationFeedback(opened = true, copied = false) shouldBe null
            documentationFeedback(opened = true, copied = true) shouldBe null
            documentationFeedback(opened = false, copied = false) shouldBe
                "Could not open a browser. Documentation: $DOCUMENTATION_URL"
            documentationFeedback(opened = false, copied = true) shouldBe
                "Could not open a browser. Documentation: $DOCUMENTATION_URL (copied to clipboard)"
        }

        "opening the documentation copies the address only when the browser fails".config(timeout = 60.seconds) {
            val opened = mutableListOf<String>()
            val copied = mutableListOf<String>()
            val copy: suspend (String) -> Boolean = {
                copied += it
                true
            }
            openDocumentation(
                {
                    opened += it
                    true
                },
                copy,
            ) shouldBe null
            opened shouldContainExactly listOf(DOCUMENTATION_URL)
            copied.shouldBeEmpty()
            openDocumentation({ false }, copy) shouldBe documentationFeedback(opened = false, copied = true)
            copied shouldContainExactly listOf(DOCUMENTATION_URL)
            openDocumentation({ error("no desktop") }, copy) shouldBe
                documentationFeedback(opened = false, copied = true)
            openDocumentation({ false }, { false }) shouldBe documentationFeedback(opened = false, copied = false)
        }

        "the version of the jar is a real version" {
            kstepVersion() shouldNotBe "unknown"
            kstepVersion() shouldMatch Regex("""\d+\.\d+\.\d+.*""")
        }
    })
