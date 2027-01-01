@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.SystemTheme
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import dev.kstep.desktop.mcp.DesktopMcpServerManager
import dev.kstep.desktop.mcp.FakeHost
import dev.kstep.desktop.mcp.McpActivityTracker
import dev.kstep.desktop.mcp.McpDialogText
import dev.kstep.desktop.mcp.McpPreferencesStore
import dev.kstep.desktop.mcp.McpSettings
import dev.kstep.desktop.mcp.McpTokenStore
import dev.kstep.desktop.mcp.snap
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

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

        class Dialog(
            val clock: SceneClock,
            val manager: DesktopMcpServerManager,
            val port: Int,
            val dir: Path,
        ) {
            var closed = 0
            val back = BackInput()
        }

        fun withDialog(
            running: Boolean = false,
            width: Int = 640,
            height: Int = 800,
            body: (Dialog) -> Unit,
        ) {
            val dir = Files.createTempDirectory("mcp-dialog-keys")
            val port = ServerSocket(0).use { it.localPort }
            val prefs = McpPreferencesStore(dir)
            prefs.save(McpSettings(running, port))
            val manager = DesktopMcpServerManager(prefs, McpTokenStore(dir), FakeHost(snap()), McpActivityTracker())
            manager.startFromSettings() // loads the settings; starts the server only when they say on
            manager.awaitIdle()
            val scene = ImageComposeScene(width = width, height = height)
            val clock = SceneClock(scene)
            val dialog = Dialog(clock, manager, port, dir)
            var shown by mutableStateOf(true)
            try {
                scene.setContent {
                    MaterialTheme(lightColorScheme()) {
                        CompositionLocalProvider(
                            LocalSystemTheme provides SystemTheme.Light,
                            LocalScrollbarStyle provides scrollbarStyle(MaterialTheme.colorScheme),
                        ) {
                            dialog.back.Provide {
                                if (shown) {
                                    McpServerDialog(manager, onClose = {
                                        dialog.closed++
                                        shown = false
                                    })
                                }
                            }
                        }
                    }
                }
                clock.advance(800)
                body(dialog)
                // the stored value is the one in the file, not only the one in memory
                McpPreferencesStore(dir).load().port shouldBe manager.settingsState.value.port
            } finally {
                manager.setEnabled(false)
                scene.close()
            }
        }

        fun Dialog.scroller(): SemanticsNode =
            clock.nodes().single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }

        fun Dialog.scrolled(): Float = scroller().config[SemanticsProperties.VerticalScrollAxisRange].value()

        /** True if the pixel where the thumb starts differs from the dialog's ground beside the list. */
        fun Dialog.thumbShown(): Boolean {
            val box = scroller().boundsInWindow
            val pixels =
                clock.scene
                    .render(clock.nanos)
                    .toComposeImageBitmap()
                    .toPixelMap()
            val y = box.top.toInt() + 4
            return pixels[box.right.toInt() - 4, y] != pixels[box.left.toInt() - 6, y]
        }

        fun Dialog.enterPort(text: String) {
            val field = clock.textFields().single()
            checkNotNull(field.config.getOrNull(SemanticsActions.RequestFocus)?.action).invoke()
            clock.advance(100)
            clock.textFields().single().replaceText(text)
            clock.advance(100)
        }

        fun other(port: Int): Int = if (port == 45_000) 45_001 else 45_000

        "Close stores a typed port".config(timeout = 60.seconds) {
            withDialog { d ->
                d.enterPort(other(d.port).toString())
                d.clock.click("Close")
                d.closed shouldBe 1
                d.manager.settingsState.value.port shouldBe other(d.port)
            }
        }

        "Escape stores a typed port".config(timeout = 60.seconds) {
            withDialog { d ->
                d.enterPort(other(d.port).toString())
                d.clock.pressKey(Key.Escape, d.back)
                d.closed shouldBe 1
                d.manager.settingsState.value.port shouldBe other(d.port)
            }
        }

        "an invalid port is shown, dropped and does not block closing".config(timeout = 60.seconds) {
            for (bad in listOf("70000", "abc")) {
                withDialog { d ->
                    d.enterPort(bad)
                    d.clock.nodeWithText(McpDialogText.PORT_RANGE) shouldNotBe null
                    d.clock.click("Close")
                    d.closed shouldBe 1
                    d.manager.settingsState.value.port shouldBe d.port
                }
            }
        }

        "with a running server the port is off and Close changes nothing".config(timeout = 60.seconds) {
            withDialog(running = true) { d ->
                val before = d.manager.status.value
                val field =
                    d.clock.nodes().single { it.config.getOrNull(SemanticsProperties.EditableText) != null }
                field.config.getOrNull(SemanticsProperties.Disabled) shouldNotBe null
                d.clock.click("Close")
                d.manager.status.value shouldBe before
                d.manager.settingsState.value.port shouldBe d.port
            }
        }

        "Enter right after opening only closes".config(timeout = 60.seconds) {
            withDialog { d ->
                val before = d.manager.status.value
                d.clock.focusIsOn("Close") shouldBe true
                d.clock.pressKey(Key.Enter)
                d.closed shouldBe 1
                d.manager.status.value shouldBe before
                d.manager.settingsState.value.enabled shouldBe false
            }
        }

        "the same port typed again retries a save that failed".config(timeout = 60.seconds) {
            withDialog { d ->
                val target = d.dir.resolve("mcp.json")
                Files.delete(target)
                val blocker = Files.createFile(Files.createDirectory(target).resolve("blocker"))
                val port = other(d.port)
                d.enterPort(port.toString())
                d.clock.pressKey(Key.Enter)
                d.manager.lastSaveFailed.value shouldBe true
                Files.delete(blocker)
                Files.delete(target)
                d.clock.pressKey(Key.Enter)
                d.manager.lastSaveFailed.value shouldBe false
                McpPreferencesStore(d.dir).load().port shouldBe port
            }
        }

        "in a small window every control can be reached".config(timeout = 90.seconds) {
            for (running in listOf(false, true)) {
                withDialog(running, 640, 480) { d ->
                    fun controls() =
                        d.clock.nodes().filter {
                            it.config.getOrNull(SemanticsProperties.ToggleableState) != null ||
                                it.config.getOrNull(SemanticsProperties.EditableText) != null ||
                                (
                                    it.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                                        it.config.getOrNull(SemanticsActions.OnClick) != null
                                )
                        }
                    val count = controls().size
                    (count >= 8) shouldBe true
                    for (index in 0 until count) {
                        val view = d.scroller().boundsInWindow
                        val node = controls()[index]
                        val outside =
                            node.positionInRoot.y + node.size.height > view.bottom ||
                                node.positionInRoot.y < view.top
                        // "Close" is outside of the scrolled list and always in view
                        if (outside) {
                            checkNotNull(d.scroller().config[SemanticsActions.ScrollBy].action)
                                .invoke(0f, node.positionInRoot.y - view.top)
                            d.clock.advance(1_000)
                        }
                        withClue("control $index of $count") { controls()[index].fullyVisible() shouldBe true }
                    }
                }
            }
        }

        "the scrollbar shows only when the content does not fit".config(timeout = 60.seconds) {
            withDialog(true, 640, 480) { d -> d.thumbShown() shouldBe true }
            withDialog(true, 640, 1600) { d -> d.thumbShown() shouldBe false }
        }

        "Page Up and Page Down read the whole subtitle of the changes switch".config(timeout = 90.seconds) {
            for (onSwitch in listOf(false, true)) {
                withDialog(true, 640, 480) { d ->
                    if (onSwitch) {
                        val changes =
                            d.clock.nodes().filter {
                                it.config.getOrNull(SemanticsProperties.ToggleableState) != null
                            }[2]
                        checkNotNull(changes.config[SemanticsActions.RequestFocus].action).invoke()
                        d.clock.advance(500)
                    }
                    repeat(6) { d.clock.pressKey(Key.PageUp) }
                    d.scrolled() shouldBe 0f
                    val seen = mutableListOf<ClosedFloatingPointRange<Float>>()
                    var height = 0f
                    var before = -1f
                    while (d.scrolled() != before) {
                        before = d.scrolled()
                        val view = d.scroller().boundsInWindow
                        val text = checkNotNull(d.clock.nodeWithText(McpDialogText.ACTIONS_SUBTITLE))
                        height = text.size.height.toFloat()
                        val from = maxOf(0f, view.top - text.positionInRoot.y)
                        val to = minOf(height, view.bottom - text.positionInRoot.y)
                        if (from < to) seen.add(from..to)
                        d.clock.pressKey(Key.PageDown)
                    }
                    var covered = 0f
                    for (part in seen.sortedBy { it.start }) {
                        if (part.start <= covered + 0.5f) covered = maxOf(covered, part.endInclusive)
                    }
                    (height > 0f) shouldBe true
                    covered shouldBeGreaterThanOrEqual height - 0.5f
                    val png =
                        d.clock.scene
                            .render(d.clock.nanos)
                            .encodeToData()!!
                            .bytes
                    Files.write(Path.of("build/mcp-dialog-small-end.png"), png)
                }
            }
        }

        "arrows, Home and End in the port field do not scroll the dialog".config(timeout = 60.seconds) {
            withDialog(false, 640, 480) { d ->
                val field = d.clock.textFields().single()
                checkNotNull(field.config[SemanticsActions.RequestFocus].action).invoke()
                d.clock.advance(1_000)
                val at = d.scrolled()
                for (key in listOf(Key.DirectionUp, Key.DirectionDown, Key.MoveHome, Key.MoveEnd)) {
                    d.clock.pressKey(key)
                    d.scrolled() shouldBe at
                }
                d.clock.pressKey(Key.PageUp)
                (d.scrolled() < at) shouldBe true
            }
        }

        "turning the server off switches the permissions off; a new token does too".config(timeout = 90.seconds) {
            withDialog(running = true) { d ->
                fun toggles() =
                    d.clock.nodes().filter { it.config.getOrNull(SemanticsProperties.ToggleableState) != null }

                fun allow() {
                    d.manager.setAllowActions(true)
                    d.manager.setAllowFiles(true)
                    d.manager.setAllowConfiguration(true)
                    d.clock.advance(500)
                    toggles().drop(1).forEach {
                        it.config.getOrNull(SemanticsProperties.ToggleableState) shouldBe ToggleableState.On
                    }
                }

                fun off(node: SemanticsNode) =
                    node.config.getOrNull(SemanticsProperties.ToggleableState) shouldBe ToggleableState.Off

                allow()
                d.manager.regenerateToken() shouldBe true
                d.clock.advance(500)
                toggles().drop(1).forEach(::off)
                toggles()[2].config.getOrNull(SemanticsProperties.Disabled) shouldBe null
                allow()
                d.manager.setEnabled(false)
                d.manager.awaitIdle()
                d.clock.advance(500)
                toggles().drop(1).forEach {
                    off(it)
                    it.config.getOrNull(SemanticsProperties.Disabled) shouldNotBe null
                }
                val changes = toggles()[2]
                changes.config[SemanticsProperties.ContentDescription].joinToString() shouldContain
                    McpDialogText.ACTIONS_LOCKED
                changes.config[SemanticsProperties.StateDescription] shouldContain McpDialogText.ACTIONS_SUBTITLE
            }
        }

        "there are four switches with their own names; a locked one says why".config(timeout = 90.seconds) {
            for (running in listOf(false, true)) {
                withDialog(running) { d ->
                    fun toggles() =
                        d.clock.nodes().filter { it.config.getOrNull(SemanticsProperties.ToggleableState) != null }

                    fun name(node: SemanticsNode) =
                        node.config
                            .getOrNull(SemanticsProperties.ContentDescription)
                            ?.joinToString()
                            .orEmpty()
                    val switches = toggles()
                    switches.size shouldBe 4
                    switches.forEach {
                        it.config.getOrNull(SemanticsProperties.Role) shouldBe Role.Switch
                        it.size.width.toFloat() shouldBeGreaterThanOrEqual 24f
                        it.size.height.toFloat() shouldBeGreaterThanOrEqual 24f
                    }
                    val titles =
                        listOf(
                            McpDialogText.SWITCH,
                            McpDialogText.CONFIG_SWITCH,
                            McpDialogText.ACTIONS_SWITCH,
                            McpDialogText.FILES_SWITCH,
                        )
                    switches.zip(titles).forEach { (node, title) -> name(node) shouldStartWith title }
                    switches.count { name(it).startsWith(McpDialogText.CONFIG_SWITCH) } shouldBe 1
                    val config = switches[1]
                    (config.config.getOrNull(SemanticsProperties.Disabled) != null) shouldBe !running
                    name(config).contains(McpDialogText.ACTIONS_LOCKED) shouldBe !running
                    config.config.getOrNull(SemanticsProperties.StateDescription)!! shouldContain
                        McpDialogText.CONFIG_SUBTITLE
                    // the subtitle is not a second way to switch
                    d.clock.click(McpDialogText.CONFIG_SUBTITLE)
                    d.manager.allowConfiguration.value shouldBe false
                    if (running) {
                        checkNotNull(toggles()[1].config.getOrNull(SemanticsActions.OnClick)?.action).invoke()
                        d.clock.advance(300)
                        d.manager.allowConfiguration.value shouldBe true
                        toggles()[1].config.getOrNull(SemanticsProperties.ToggleableState) shouldBe ToggleableState.On
                        d.manager.allowActions.value shouldBe false
                    }
                }
            }
        }
    })
