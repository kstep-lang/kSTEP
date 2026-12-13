package dev.kstep.desktop.mcp

import dev.kstep.desktop.edit.EditorState
import dev.kstep.desktop.edit.EditorView
import dev.kstep.desktop.edit.LineEnding
import dev.kstep.desktop.pick.ExplodeScenes
import dev.kstep.desktop.pick.TestScenes.triangle
import dev.kstep.desktop.pick.explodeVectors
import dev.kstep.desktop.pick.explodedScene
import dev.kstep.desktop.run.DesktopModel
import dev.kstep.desktop.run.DesktopState
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonObject
import java.nio.file.Path
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

/** What the MCP tools report is the model, not the exploded picture (ADR-0152). */
class McpExplodeUnchangedTest :
    StringSpec({
        "get_parts and get_assembly_tree are identical before and after exploding".config(timeout = 60.seconds) {
            val file = Path.of("/tmp/a.kstep.kts")
            val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
            val tree = treeOf(Triple("root", -1, -1), Triple("P0", 0, 0), Triple("P1", 0, 1))
            val host = SnapshotHost("t")
            val model = DesktopModel(mesh, 2, 1, Instant.EPOCH, 5, emptyList(), parts = table, tree = tree)
            McpSnapshotPublisher(host).onEditorOrRun(
                EditorView(EditorState.Editing(file, "a", null, "a", LineEnding.LF, false, false), 0, 0, 0),
                DesktopState.Ok(file, 1, model),
                false,
                true,
            )

            fun read(tool: String) =
                McpToolRegistry(FakeHost(host.snapshot), McpToolLimits())
                    .call(tool, JsonObject(emptyMap()), McpProtocol.STRUCTURED_VERSION)
                    .toString()
            val tools = listOf("kstep_desktop_get_parts", "kstep_desktop_get_assembly_tree")
            val before = tools.map(::read)
            before.first() shouldContain "P1"

            explodedScene(mesh, table, explodeVectors(table), 1.0)

            tools.map(::read) shouldBe before
        }
    })
