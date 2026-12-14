package dev.kstep.desktop.menu

import dev.kstep.desktop.recent.RecentEntry
import dev.kstep.desktop.recent.RecentKind
import dev.kstep.desktop.recent.RecentList
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.ints.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import java.nio.file.Files
import java.nio.file.Path

/**
 * On macOS with JDK 21 and 25 a native menu with fewer than three items does not open (the Help menu did not). The
 * rule is enforced for every system, so the Linux CI catches a menu that is too short.
 */
class MenuMinimumItemsTest :
    StringSpec({
        "every top menu has at least three items on every system" {
            for (os in MenuOs.entries) {
                val counts =
                    mapOf(
                        MenuTitles.FILE to fileMenu(os, RecentList.empty(false)).count { it != MenuEntry.Separator },
                        MenuTitles.EDIT to editMenu().count { it != MenuEntry.Separator },
                        MenuTitles.VIEW to viewMenu().count { it != MenuEntry.Separator },
                        MenuTitles.AI to aiMenu().count { it != MenuEntry.Separator },
                        MenuTitles.TOOLS to toolsMenu().count { it != MenuEntry.Separator },
                        MenuTitles.HELP to helpMenuEntries(os).size,
                    )
                counts.keys shouldBe MenuTitles.MNEMONICS.keys
                for ((_, count) in counts) count shouldBeGreaterThanOrEqual 3
            }
        }

        "Open Recent has at least three items with zero, one and two entries" {
            var list = RecentList.empty(false)
            for (i in 0..2) {
                RecentSubmenuModel.of(list).itemCount shouldBeGreaterThanOrEqual 3
                list = list.touch(RecentEntry(Path.of("/w/s$i.kstep.kts"), RecentKind.SCRIPT))
            }
        }

        "the menu bar builds exactly seven menus, so a new submenu is noticed here" {
            val source =
                generateSequence(Path.of(System.getProperty("kstep.desktop.fixtures")).toAbsolutePath()) { it.parent }
                    .map { it.resolve("src/main/kotlin/dev/kstep/desktop/ui/FileMenuBar.kt") }
                    .first { Files.isRegularFile(it) }
            val text = Files.readString(source)
            Regex("""\bMenu\(""").findAll(text).count() shouldBe 7
            // the top menus stand in the order of the mnemonic table: File, Edit, View, AI, Tools, Help
            val order =
                Regex("""\bMenu\(MenuTitles\.(\w+), mnemonic""").findAll(text).map { it.groupValues[1] }.toList()
            order shouldBe listOf("FILE", "EDIT", "VIEW", "AI", "TOOLS", "HELP")
        }
    })
