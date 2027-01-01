package dev.kstep.desktop.mcp

import dev.kstep.desktop.run.DesktopErrorCodes
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class McpUiBridgeTest :
    StringSpec({
        "the block's result comes back" {
            val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                McpUiBridge(ui, isUiThread = { false }).onUi { 42 } shouldBe 42
            } finally {
                ui.close()
            }
        }

        "a busy UI thread gives UI_BUSY within a second and the block never runs later" {
            val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            val release = CountDownLatch(1)
            val ran = AtomicBoolean(false)
            try {
                CoroutineScope(ui).launch { release.await() }
                Thread.sleep(100)
                val started = System.nanoTime()
                val e =
                    shouldThrow<McpToolException> { McpUiBridge(ui, { false }, timeoutMs = 50).onUi { ran.set(true) } }
                e.code shouldBe McpToolCodes.UI_BUSY
                ((System.nanoTime() - started) / 1_000_000 < 1000) shouldBe true
                release.countDown()
                Thread.sleep(200)
                ran.get() shouldBe false
            } finally {
                release.countDown()
                ui.close()
            }
        }

        "a call from the UI thread itself is refused" {
            val ui = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
            try {
                shouldThrow<IllegalStateException> { McpUiBridge(ui, { true }).onUi { 1 } }
            } finally {
                ui.close()
            }
        }
    })

class McpDialogStateTest :
    StringSpec({
        val settings = McpSettings(true, 7391)

        "the file switch: locked without actions and a running server, off always possible, wording exact" {
            McpDialogText.ACTIONS_SWITCH shouldBe "Allow changes (this session only)"
            McpDialogText.FILES_SWITCH shouldBe "Allow agents to save and export files"
            McpDialogText.FILES_HINT shouldBe
                "Agents can save the open file, export to your last export folder and open recent files. Every file " +
                "action asks you first. Off when changes or the server are turned off, on a new token and after a restart."
            McpDialogText.FILES_LOCKED shouldBe "Allow agents to make changes first"
            val running = McpServerStatus.Running(7391, 7391)
            val open = McpGrants(open = true)
            val acts = McpGrants(open = true, actions = true)
            val files = McpGrants(open = true, actions = true, files = true)
            mcpDialogState(running, settings, true, false, acts).filesEnabled shouldBe true
            mcpDialogState(running, settings, true, false, open).filesEnabled shouldBe false
            mcpDialogState(running, settings, true, false, open).filesReason shouldBe McpDialogText.FILES_LOCKED
            mcpDialogState(McpServerStatus.Off, settings, true, false).filesEnabled shouldBe false
            mcpDialogState(running, settings, true, false, files).filesChecked shouldBe true
        }

        "the permission texts say when the permission ends" {
            for (part in listOf("names", "person ids", "AI model", "turned off", "new token", "restart")) {
                McpDialogText.CONFIG_SUBTITLE shouldContain part
            }
            for (text in listOf(McpDialogText.ACTIONS_SUBTITLE, McpDialogText.FILES_HINT)) {
                for (part in listOf("turned off", "new token", "restart")) text shouldContain part
                text shouldNotContain "stays on"
            }
            McpDialogText.REGEN_TEXT shouldBe
                "Agents using the current token lose access until you add the new command again. Changes, file " +
                "actions and reading configuration data are turned off; turn on again what you need."
        }

        "the hint says it cannot save, export or open files, until the file switch is on" {
            McpDialogText.hint(true).contains("It cannot save, export or open files itself") shouldBe true
            McpDialogText.hint(true, true).contains("It cannot save, export or open files itself") shouldBe false
            McpDialogText.hint(true, true).contains("only after you agreed in a dialog each time") shouldBe true
        }

        "the status texts" {
            mcpDialogState(McpServerStatus.Off, settings, false, false).statusText shouldBe "Off"
            mcpDialogState(McpServerStatus.Running(7391, 7391), settings, true, false).statusText shouldBe
                "Running on 127.0.0.1:7391"
            mcpDialogState(McpServerStatus.Running(7392, 7391), settings, true, false).statusText shouldBe
                "Port 7391 was busy — running on 7392."
            mcpDialogState(McpServerStatus.NoFreePort(7391, 7400), settings, true, false).statusText shouldBe
                "No free port between 7391 and 7400 (KSTEP-D-050)"
            mcpDialogState(McpServerStatus.TokenUnavailable, settings, false, false).statusText shouldBe
                "Could not store the token (KSTEP-D-051)"
            mcpDialogState(McpServerStatus.Off, settings, true, true).warningText shouldBe
                "Settings could not be saved (KSTEP-D-052)"
            mcpDialogState(McpServerStatus.Off, settings, true, false).warningText shouldBe null
        }

        "the hint names what an agent can read and says it cannot change anything while changes are off" {
            val hint = McpDialogText.hint(false)
            hint.endsWith("Changes are turned off.") shouldBe true
            listOf("127.0.0.1", "token", "errors", "parts", "selection", "cannot change anything").forEach {
                hint shouldContain it
            }
            hint shouldNotContain "only to read the status and the editor text"
        }

        "the hint with changes allowed says what may change and never claims it cannot change anything" {
            val hint = McpDialogText.hint(true)
            hint shouldNotContain "cannot change anything"
            listOf("editor text", "runs", "selection", "visibility", "cannot save").forEach { hint shouldContain it }
        }

        "the permission switches are locked while the server is off, stopping or not started" {
            val off = mcpDialogState(McpServerStatus.Off, McpSettings(), false, false)
            off.actionsEnabled shouldBe false
            off.actionsChecked shouldBe false
            off.actionsReason shouldBe McpDialogText.ACTIONS_LOCKED
            val here = McpServerStatus.Running(7391, 7391)
            val running = mcpDialogState(here, McpSettings(), true, false, McpGrants(open = true))
            running.actionsEnabled shouldBe true
            running.actionsReason shouldBe null
            running.configurationReason shouldBe null
            val stopping = mcpDialogState(here, McpSettings(), true, false, McpGrants())
            stopping.actionsEnabled shouldBe false
            stopping.configurationEnabled shouldBe false
            stopping.actionsReason shouldBe McpDialogText.STOPPING
            stopping.configurationReason shouldBe McpDialogText.STOPPING
            listOf(McpServerStatus.NoFreePort(1, 2), McpServerStatus.TokenUnavailable).forEach {
                mcpDialogState(it, McpSettings(), true, false).actionsEnabled shouldBe false
            }
        }

        "the port is editable only while the server is not running" {
            mcpDialogState(McpServerStatus.Off, settings, true, false).portEditable shouldBe true
            mcpDialogState(McpServerStatus.NoFreePort(1, 2), settings, true, false).portEditable shouldBe true
            val running = mcpDialogState(McpServerStatus.Running(7391, 7391), settings, true, false)
            running.portEditable shouldBe false
            running.portReason shouldBe "Turn the server off to change the port"
        }

        "use-this-port is offered only after a fallback" {
            mcpDialogState(McpServerStatus.Running(7391, 7391), settings, true, false).useActualPortLabel shouldBe null
            mcpDialogState(McpServerStatus.Running(7393, 7391), settings, true, false).useActualPortLabel shouldBe
                "Use 7393 from now on"
        }

        "copy is disabled with a reason while there is no token" {
            val none = mcpDialogState(McpServerStatus.Off, settings, false, false)
            none.copyEnabled shouldBe false
            none.copyReason shouldBe McpDialogText.NO_TOKEN
            mcpDialogState(McpServerStatus.Off, settings, true, false).copyEnabled shouldBe true
        }

        "the preview carries the literal <token> and the real port; the command carries the real token" {
            val preview = mcpDialogState(McpServerStatus.Running(7392, 7391), settings, true, false).commandPreview
            preview shouldContain "http://127.0.0.1:7392/mcp"
            preview shouldContain "Bearer <token>"
            withDir { dir ->
                val token = McpTokenStore(dir).getOrCreate()
                val text = McpCommand.text(7392, token)
                text shouldContain "Bearer ${token.value}"
                text shouldContain "claude mcp add --transport http kstep-desktop http://127.0.0.1:7392/mcp"
                text shouldNotContain "<token>"
            }
        }

        "parsePortInput accepts only trimmed digits in 1024..65535" {
            parsePortInput("  7391 ") shouldBe 7391
            parsePortInput("1024") shouldBe 1024
            parsePortInput("65535") shouldBe 65535
            listOf("1023", "65536", "7391a", "-1", "", "  ", "0x1F90", "７３９１", "007391999").forEach {
                parsePortInput(it) shouldBe null
            }
        }

        "the error codes exist and are distinct" {
            listOf(
                DesktopErrorCodes.MCP_NO_FREE_PORT,
                DesktopErrorCodes.MCP_TOKEN_WRITE_FAILED,
                DesktopErrorCodes.MCP_SETTINGS_WRITE_FAILED,
            ) shouldBe listOf("KSTEP-D-050", "KSTEP-D-051", "KSTEP-D-052")
        }
    })
