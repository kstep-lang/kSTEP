package dev.kstep.desktop.ui

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import dev.kstep.desktop.TestSupport
import dev.kstep.desktop.edit.EditorSession
import dev.kstep.desktop.edit.EditorState
import dev.kstep.desktop.mcp.McpActivity
import dev.kstep.desktop.mcp.McpPhase
import dev.kstep.desktop.run.SandboxNotice
import dev.kstep.desktop.status.AgentNotice
import dev.kstep.desktop.status.PreviewOriginLabel
import dev.kstep.desktop.status.StatusSegments
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.seconds

/** The status bar composed headlessly (ADR-0099): the MCP indicator at the right edge, nothing overlaps. */
class StatusBarSceneTest :
    StringSpec({
        fun measure(
            widthDp: Int,
            phase: McpPhase = McpPhase.Ready,
            withMcp: Boolean = true,
            editable: Boolean = false,
            all: Boolean = false,
        ): Map<String, Rect> {
            val bounds = HashMap<String, Rect>()
            val scene = ImageComposeScene(width = widthDp, height = 24, density = Density(1f))
            try {
                scene.setContent {
                    StatusBar(
                        fileName = "assembly.kstep.kts",
                        exportText = "Exported bracket.step (12.4 KB)",
                        onShowInFolder = {},
                        sandboxNotice = SandboxNotice("Script runs without sandbox", "no bubblewrap"),
                        statusSegments =
                            StatusSegments.build(null, "● Ok", 12L, 4312, null, null, null, null, 2, 0, true),
                        previewLabel = PreviewOriginLabel.UNSAVED_OLDER,
                        accent = ACCENT_LIGHT,
                        mcp =
                            if (withMcp) {
                                McpIndicatorModel(4711, editable || all, all, McpActivity(phase), configuration = all)
                            } else {
                                null
                            },
                        onMcpClick = {},
                        probe = { tag, rect -> bounds[tag] = rect },
                    )
                }
                scene.render()
                scene.render(400_000_000)
            } finally {
                scene.close()
            }
            return bounds
        }

        "at the minimum width the indicator is whole at the right edge and overlaps nothing".config(
            timeout = 60.seconds,
        ) {
            val bounds = measure(640)
            val mcp = bounds.getValue(TAG_MCP_INDICATOR)
            (mcp.right <= 640f) shouldBe true
            (mcp.width > 0f) shouldBe true
            bounds.filterKeys { it != TAG_MCP_INDICATOR }.values.forEach { (it.right <= mcp.left + 0.5f) shouldBe true }
        }

        "wide, the indicator keeps its width and sits at the right edge".config(timeout = 60.seconds) {
            val narrow = measure(640).getValue(TAG_MCP_INDICATOR)
            val wide = measure(1600).getValue(TAG_MCP_INDICATOR)
            wide.width shouldBe narrow.width
            (wide.right > 1500f) shouldBe true
        }

        "every phase and the edit permission render, and the edit word makes it wider".config(timeout = 60.seconds) {
            McpPhase.entries.forEach { measure(900, it).containsKey(TAG_MCP_INDICATOR) shouldBe true }
            (
                measure(900, editable = true).getValue(TAG_MCP_INDICATOR).width >
                    measure(900).getValue(TAG_MCP_INDICATOR).width
            ) shouldBe true
        }

        "the longest label with all three permissions fits at 640 without overlap".config(timeout = 60.seconds) {
            val bounds = measure(640, all = true)
            val mcp = bounds.getValue(TAG_MCP_INDICATOR)
            (mcp.right <= 640f) shouldBe true
            (mcp.width > measure(640, editable = true).getValue(TAG_MCP_INDICATOR).width) shouldBe true
            bounds.filterKeys { it != TAG_MCP_INDICATOR }.values.forEach { (it.right <= mcp.left + 0.5f) shouldBe true }
        }

        "without a running server there is no indicator".config(timeout = 60.seconds) {
            measure(900, withMcp = false).containsKey(TAG_MCP_INDICATOR) shouldBe false
        }

        "Undo takes back the agent edit, typing removes the link and keeps the text".config(timeout = 60.seconds) {
            val file = TestSupport.script(TestSupport.newDir(), "agent", "one two")
            val session = EditorSession()
            val scene = ImageComposeScene(width = 640, height = 24, density = Density(1f))
            val bounds = HashMap<String, Rect>()
            try {
                session.open(file)
                TestSupport.await(30_000) { session.view.value.state is EditorState.Editing } shouldBe true
                session.applyAgentEdit("one two", "one 2")
                val offered = checkNotNull(session.view.value.agentUndo)
                scene.setContent {
                    val view by session.view.collectAsState()
                    val undo = offered.takeIf { it == view.agentUndo }
                    StatusBar(
                        fileName = "agent.kstep.kts",
                        exportText = "Exported bracket.step (12.4 KB)",
                        onShowInFolder = {},
                        sandboxNotice = null,
                        statusSegments =
                            StatusSegments.build(null, "● Ok", 12L, 4312, null, null, null, null, 0, 0, true),
                        previewLabel = null,
                        accent = ACCENT_LIGHT,
                        mcp = McpIndicatorModel(4711, true, false, McpActivity(McpPhase.Ready)),
                        onMcpClick = {},
                        probe = { tag, rect -> bounds[tag] = rect },
                        agentEdit =
                            AgentEditPart(
                                AgentNotice.EDITED,
                                undo?.let { token -> { session.undoAgentEdit(token) } },
                            ),
                    )
                }
                val clock = SceneClock(scene)
                clock.advance(400)
                val mcp = bounds.getValue(TAG_MCP_INDICATOR)
                bounds.filterKeys { it != TAG_MCP_INDICATOR }.values.forEach {
                    (it.right <= mcp.left + 0.5f) shouldBe true
                }
                clock.nodes().any {
                    it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("Undo agent edit") == true
                } shouldBe true
                clock.click("Undo")
                session.view.value.text shouldBe "one two"
                clock.nodeWithText("Undo") shouldBe null

                session.applyAgentEdit("one two", "one 2")
                session.onTextChanged("one 2!", 6)
                clock.advance(300)
                clock.nodeWithText("Undo") shouldBe null
                clock.nodeWithText(AgentNotice.EDITED) shouldNotBe null
            } finally {
                scene.close()
                session.close()
            }
        }
    })
