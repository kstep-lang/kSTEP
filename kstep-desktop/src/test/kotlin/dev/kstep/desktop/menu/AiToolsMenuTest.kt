package dev.kstep.desktop.menu

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

/** The AI and Tools menus and File > New / Save As (ADR-0153). */
class AiToolsMenuTest :
    StringSpec({
        val base = MenuContext(scriptOpen = false, knowledgeOpen = false, exportEnabled = false)

        "the AI menu lists provider settings, the panel and the history entry" {
            aiMenu() shouldBe
                listOf(
                    MenuEntry.AiItem(AiAction.PROVIDER_SETTINGS),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.AI_PANEL),
                    MenuEntry.AiItem(AiAction.CLEAR_HISTORY),
                )
        }

        "the Tools menu lists Convert, the feature history and the MCP server" {
            toolsMenu() shouldBe
                listOf(
                    MenuEntry.Action(FileAction.CONVERT),
                    MenuEntry.Action(FileAction.OPEN_FEATURE_HISTORY),
                    MenuEntry.Separator,
                    MenuEntry.ViewItem(ViewAction.MCP_SERVER),
                )
        }

        "Provider Settings is always enabled, Clear Prompt History only with a history" {
            stateOf(AiAction.PROVIDER_SETTINGS, base) shouldBe ActionState(true, null)
            stateOf(AiAction.CLEAR_HISTORY, base) shouldBe ActionState(false, "No prompt history yet")
            stateOf(AiAction.CLEAR_HISTORY, base.copy(hasPromptHistory = true)) shouldBe ActionState(true, null)
        }

        "Save As names the first thing that is in the way" {
            val script = base.copy(scriptOpen = true)
            stateOf(FileAction.SAVE_AS, base.copy(knowledgeOpen = true, draftOfferOpen = true)) shouldBe
                ActionState(false, MenuReasons.OPEN_SCRIPT_FIRST)
            stateOf(FileAction.SAVE_AS, script.copy(knowledgeOpen = true, draftOfferOpen = true)) shouldBe
                ActionState(false, MenuReasons.KNOWLEDGE_UNAVAILABLE)
            stateOf(FileAction.SAVE_AS, script.copy(draftOfferOpen = true)) shouldBe
                ActionState(false, MenuReasons.RESOLVE_DRAFT_OFFER_FIRST)
            stateOf(FileAction.SAVE_AS, script) shouldBe ActionState(true, null)
        }

        "New and Save As have their shortcuts and no shortcut is used twice on any system" {
            FileAction.NEW.shortcut shouldBe Shortcut(ShortcutKey.Letter('N'))
            FileAction.SAVE_AS.shortcut shouldBe Shortcut(ShortcutKey.Letter('S'), shift = true)
            for (os in MenuOs.entries) {
                val all =
                    FileAction.entries.mapNotNull { it.shortcut } +
                        EditAction.entries.mapNotNull { shortcutOf(it, os) } +
                        ViewAction.entries.mapNotNull { shortcutOf(it, os) }
                all.size shouldBe all.toSet().size
            }
        }

        "the mnemonics of the top menus are unique" {
            MenuTitles.MNEMONICS.values
                .toSet()
                .size shouldBe MenuTitles.MNEMONICS.size
        }
    })
