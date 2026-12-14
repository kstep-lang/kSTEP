package dev.kstep.desktop.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.ai.keys.KeyLookup
import dev.kstep.desktop.ai.keys.KeychainBackend
import dev.kstep.desktop.ai.keys.Secret
import dev.kstep.desktop.ai.keys.SessionKeyStore
import dev.kstep.desktop.ai.keys.StoreFailure
import dev.kstep.desktop.ai.provider.AiProvider
import dev.kstep.desktop.ai.provider.ProviderCatalog
import dev.kstep.desktop.ai.repair.AttemptLine
import dev.kstep.desktop.ai.repair.CandidateCompiler
import dev.kstep.desktop.ai.repair.CompileOutcome
import dev.kstep.desktop.ai.repair.NotVerifiedReason
import dev.kstep.desktop.ai.repair.ProposalOrigin
import dev.kstep.desktop.ai.repair.RepairState
import dev.kstep.desktop.ai.repair.RunContext
import dev.kstep.desktop.ai.repair.Verdict
import dev.kstep.desktop.ai.settings.AiSettings
import dev.kstep.desktop.ai.settings.SettingsStore
import dev.kstep.desktop.aiwire.AiController
import dev.kstep.desktop.aiwire.AiUiState
import dev.kstep.desktop.aiwire.KeyStatus
import dev.kstep.desktop.aiwire.SandboxStatus
import dev.kstep.desktop.recent.PromptHistory
import dev.kstep.desktop.recent.PromptHistoryStore
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/**
 * Headless composition of the AI panel in the same scrollable container DesktopApp puts it in. A vertically scrollable
 * child measured with an infinite height throws, so every state with an attempt list must compose without throwing.
 */
class AiPanelSceneTest :
    StringSpec({
        val noKeychain =
            object : KeychainBackend {
                override val displayName = "none"

                override fun isAvailable() = false

                override fun put(
                    provider: AiProvider,
                    secret: Secret,
                ): StoreFailure? = StoreFailure.UNAVAILABLE

                override fun get(provider: AiProvider): KeyLookup = KeyLookup.Missing

                override fun has(provider: AiProvider): Boolean? = null

                override fun delete(provider: AiProvider): StoreFailure? = null
            }
        val ctx = RunContext(1, "a box", "base", false, 0)
        val lines = (1..6).map { AttemptLine(it, 4, "answer $it was rejected") }
        val longScript = (1..400).joinToString("\n") { "val line$it = $it" }

        fun render(
            repair: RepairState,
            sandbox: SandboxStatus = SandboxStatus.AVAILABLE,
            editorText: String = "val a = 1\n",
        ) {
            val controller =
                AiController(
                    SettingsStore(TestSupport.newDir()),
                    noKeychain,
                    SessionKeyStore(),
                    env = { null },
                    compiler = CandidateCompiler { _, _ -> CompileOutcome.Ok },
                    historyStore = PromptHistoryStore(TestSupport.newDir()),
                )
            val p = AiProvider.ANTHROPIC
            val ui =
                AiUiState(
                    AiSettings(),
                    p,
                    ProviderCatalog.modelById(p, null),
                    null,
                    KeyStatus.PRESENT,
                    true,
                    sandbox = sandbox,
                )
            val scene = ImageComposeScene(width = 420, height = 700)
            try {
                scene.setContent {
                    AiPanel(
                        controller = controller,
                        ui = ui,
                        repair = repair,
                        editorText = editorText,
                        hasFile = true,
                        focusNonce = 0,
                        onApply = {},
                        onApplyIf = { _, _ -> true },
                        onEscapeToEditor = {},
                        onProviderSetup = {},
                        draft = AiPromptDraft(),
                        modifier = Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                    )
                }
                scene.render()
                scene.render(400_000_000)
            } finally {
                scene.close()
                controller.close()
            }
        }

        "the panel composes in the idle, running, failed, stopped and proposal states".config(timeout = 90.seconds) {
            render(RepairState.Idle)
            render(RepairState.Requesting(ctx, 1, emptyList()))
            render(RepairState.Requesting(ctx, 2, lines))
            render(RepairState.Compiling(ctx, 2, lines.take(1)))
            render(RepairState.Failed("KSTEP-D-014", "gave up", lines))
            render(RepairState.Stopped)
            Verdict.entries.forEach {
                render(RepairState.Proposal("val a = 2\n", "base", it, lines, 3))
                render(RepairState.Proposal(longScript, "base", it, emptyList(), 1))
            }
        }

        "a not-checked proposal without a sandbox and the sandbox status texts compose".config(timeout = 90.seconds) {
            render(
                RepairState.Proposal(
                    "val a = 2\n",
                    "base",
                    Verdict.NOT_VERIFIED,
                    lines,
                    1,
                    NotVerifiedReason.SANDBOX_UNAVAILABLE,
                ),
            )
            SandboxStatus.entries.forEach { render(RepairState.Compiling(ctx, 1, emptyList()), it) }
        }

        "the consent text names the sandbox only where there is one".config(timeout = 30.seconds) {
            consentSandboxText(SandboxStatus.AVAILABLE) shouldContain "sandbox without network access"
            consentSandboxText(SandboxStatus.UNAVAILABLE) shouldNotContain "sandbox without network access"
            consentSandboxText(SandboxStatus.UNAVAILABLE) shouldContain "not run on this system"
            consentSandboxText(SandboxStatus.CHECKING) shouldNotContain "sandbox without network access"
            SandboxStatus.entries.forEach { consentSandboxText(it) shouldNotContain "This session only" }
        }

        "the status line uses the configured attempt limit".config(timeout = 30.seconds) {
            aiStatusText(RepairState.Requesting(ctx, 2, emptyList()), 3_000, 6) shouldBe "AI: attempt 2/6 · 3 s"
            aiStatusText(RepairState.Compiling(ctx, 1, emptyList()), 0) shouldBe "AI: attempt 1/4 · 0 s"
        }

        "a proposal with several change groups composes with and without a sandbox, while checking and after a failure"
            .config(timeout = 90.seconds) {
                val base = (1..40).joinToString("\n") { "l$it" } + "\n"
                val changed =
                    base
                        .trimEnd('\n')
                        .split('\n')
                        .toMutableList()
                        .also {
                            it[4] = "X5"
                            it[19] = "X20"
                            it[34] = "X35"
                        }.joinToString("\n") + "\n"
                val proposal = RepairState.Proposal(changed, base, Verdict.COMPILES, lines, 2)
                SandboxStatus.entries.forEach { render(proposal, it, base) }
                render(RepairState.CheckingSelection(proposal, setOf(0, 2), 3, changed, base, 0), editorText = base)
                render(RepairState.Failed("KSTEP-D-034", "needs the sandbox", lines, proposal), editorText = base)
                val subset =
                    proposal.copy(
                        verdict = Verdict.DOES_NOT_COMPILE,
                        origin = ProposalOrigin.SELECTION,
                        original = proposal,
                    )
                render(subset, editorText = base)
                render(RepairState.Proposal(base, base, Verdict.COMPILES, lines, 1), editorText = base) // identical
            }

        "the status line names the subset check".config(timeout = 30.seconds) {
            val p = RepairState.Proposal("a", "b", Verdict.COMPILES, emptyList(), 1)
            aiStatusText(RepairState.CheckingSelection(p, setOf(0, 1), 3, "x", "b", 0), 0) shouldBe
                "AI: checking 2 of 3 changes"
        }

        fun panel(
            past: List<String> = emptyList(),
            focusNonce: Int = 1,
            body: (SceneClock, AiPromptDraft, AiController, (Boolean) -> Unit) -> Unit,
        ) {
            val historyStore = PromptHistoryStore(TestSupport.newDir())
            historyStore.save(PromptHistory.of(past))
            val controller =
                AiController(
                    SettingsStore(TestSupport.newDir()),
                    noKeychain,
                    SessionKeyStore(),
                    env = { null },
                    compiler = CandidateCompiler { _, _ -> CompileOutcome.Ok },
                    historyStore = historyStore,
                )
            runBlocking { withTimeout(30.seconds) { controller.history.first { it.size == past.size } } }
            val p = AiProvider.ANTHROPIC
            val ui =
                AiUiState(AiSettings(), p, ProviderCatalog.modelById(p, null), null, KeyStatus.PRESENT, true)
            val draft = AiPromptDraft()
            var shown by mutableStateOf(true)
            val scene = ImageComposeScene(width = 420, height = 700)
            val clock = SceneClock(scene)
            try {
                scene.setContent {
                    if (shown) {
                        AiPanel(
                            controller = controller,
                            ui = ui,
                            repair = RepairState.Idle,
                            editorText = "val a = 1\n",
                            hasFile = true,
                            focusNonce = focusNonce,
                            onApply = {},
                            onApplyIf = { _, _ -> true },
                            onEscapeToEditor = {},
                            onProviderSetup = {},
                            draft = draft,
                            modifier = Modifier.width(420.dp).fillMaxHeight().verticalScroll(rememberScrollState()),
                        )
                    }
                }
                clock.advance(500)
                body(clock, draft, controller) {
                    shown = it
                    clock.advance(300)
                }
            } finally {
                scene.close()
                controller.close()
            }
        }

        "the prompt, caret and selection survive hiding the panel, and showing it sends nothing"
            .config(timeout = 60.seconds) {
                panel(focusNonce = 0) { clock, draft, controller, show ->
                    // set directly: typing through semantics would focus the field, and a focused field is covered below
                    draft.field = TextFieldValue("make a box", TextRange(2, 6))
                    clock.advance(100)
                    val before = draft.field
                    before.selection shouldBe TextRange(2, 6)
                    show(false)
                    clock.textFields() shouldBe emptyList()
                    show(true)
                    val field = clock.textFields().single().config
                    field.getOrNull(SemanticsProperties.EditableText)?.text shouldBe "make a box"
                    field.getOrNull(SemanticsProperties.TextSelectionRange) shouldBe TextRange(2, 6)
                    draft.field shouldBe before
                    controller.repair.value shouldBe RepairState.Idle
                }
            }

        // Compose collapses a selection when a text field loses the focus, so a focused field keeps the text and caret.
        "a focused prompt keeps its text and caret when the panel is hidden".config(timeout = 60.seconds) {
            panel { clock, draft, _, show ->
                clock.textFields().single().type("make a box")
                clock.advance(100)
                show(false)
                show(true)
                draft.field.text shouldBe "make a box"
                draft.field.selection shouldBe TextRange(10)
            }
        }

        "the place in the history survives hiding the panel".config(timeout = 60.seconds) {
            panel(past = listOf("older prompt")) { clock, draft, _, show ->
                clock.textFields().single().type("new draft")
                clock.advance(100)
                clock.pressKey(Key.DirectionUp)
                draft.field.text shouldBe "older prompt"
                show(false)
                show(true)
                val request =
                    clock
                        .textFields()
                        .single()
                        .config
                        .getOrNull(SemanticsActions.RequestFocus)
                checkNotNull(request?.action).invoke()
                clock.advance(100)
                clock.pressKey(Key.DirectionDown)
                draft.field.text shouldBe "new draft"
            }
        }

        "the text of the draft is not in its toString" {
            val draft = AiPromptDraft()
            draft.field = TextFieldValue("secret prompt")
            draft.toString() shouldNotContain "secret"
            draft.toString() shouldBe "AiPromptDraft(length=13)"
        }
    })
