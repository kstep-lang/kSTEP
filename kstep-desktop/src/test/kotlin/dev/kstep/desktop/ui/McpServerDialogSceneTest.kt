@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import dev.kstep.desktop.mcp.DesktopMcpServerManager
import dev.kstep.desktop.mcp.FakeHost
import dev.kstep.desktop.mcp.McpActivityTracker
import dev.kstep.desktop.mcp.McpPreferencesStore
import dev.kstep.desktop.mcp.McpSettings
import dev.kstep.desktop.mcp.McpTokenStore
import dev.kstep.desktop.mcp.snap
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path

/**
 * The MCP dialog composed headlessly: it renders, and a picture is written to build/mcp-dialog.png for a look by a
 * person. The picture is not compared (fonts differ per machine).
 */
class McpServerDialogSceneTest :
    StringSpec({
        "the dialog renders in a 640 x 620 scene and the picture is written" {
            val dir = Files.createTempDirectory("mcp-dialog-scene")
            val port = ServerSocket(0).use { it.localPort }
            val prefs = McpPreferencesStore(dir)
            prefs.save(McpSettings(true, port))
            val manager = DesktopMcpServerManager(prefs, McpTokenStore(dir), FakeHost(snap()), McpActivityTracker())
            manager.startFromSettings()
            manager.awaitIdle()
            val scene = ImageComposeScene(width = 640, height = 800)
            val clock = SceneClock(scene)
            try {
                scene.setContent { McpServerDialog(manager, onClose = {}) }
                clock.frame()
                clock.advance(800)
                val png = scene.render(clock.nanos).encodeToData()!!.bytes
                (png.size > 1000) shouldBe true
                Files.write(Path.of("build/mcp-dialog.png"), png)
            } finally {
                manager.setEnabled(false)
                scene.close()
            }
        }
    })
