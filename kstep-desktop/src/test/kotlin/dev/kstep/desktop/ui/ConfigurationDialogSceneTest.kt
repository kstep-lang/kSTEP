@file:OptIn(InternalComposeUiApi::class)

package dev.kstep.desktop.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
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
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.kstep.cli.okf.DisplayName
import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ConfigurationItemEntry
import dev.kstep.desktop.run.ConfigurationRef
import dev.kstep.desktop.run.LastRun
import dev.kstep.desktop.run.ShownConfiguration
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.seconds

/**
 * The configuration dialog composed headlessly (ADR-0240). The semantics are those of Compose; what a screen reader
 * gets from them is not tested here. Pictures for a look by a person go to build/configuration-dialog-*.png.
 */
class ConfigurationDialogSceneTest :
    StringSpec({
        val s = ConfigurationSample
        val many: ConfigurationData =
            s.data(
                items =
                    s.list(
                        *Array<ConfigurationItemEntry>(30) {
                            s.item(ConfigurationRef(100 + it, "P$it", "part $it", "B"))
                        },
                    ),
                usages = s.list(),
            )

        fun shown(
            data: ConfigurationData?,
            run: LastRun = LastRun.OK,
            line: String = "Shown: the latest run.",
        ) = ShownConfiguration(data, run, line, false)

        class Dialog(
            val scene: ImageComposeScene,
            val clock: SceneClock,
        ) {
            var state by mutableStateOf(shown(null, LastRun.NONE, "Run the script to see its configuration data."))
            var fileName by mutableStateOf<String?>(null)
            var closed = 0
            val back = BackInput()

            fun nodes(): List<SemanticsNode> = clock.nodes()

            fun status(): SemanticsNode = nodes().single { it.config.getOrNull(SemanticsProperties.LiveRegion) != null }

            fun SemanticsNode.text(): String =
                config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }.orEmpty()

            fun focused(): String =
                nodes()
                    .filter { it.config.getOrNull(SemanticsProperties.Focused) == true }
                    .joinToString { node ->
                        node.text() + node.children.joinToString { it.text() }
                    }

            fun all(): String = nodes().joinToString("\n") { it.text() }

            fun top(text: String): Float = nodes().first { it.text() == text }.positionInRoot.y

            fun list(): SemanticsNode =
                nodes().single { it.config.getOrNull(SemanticsProperties.TestTag) == "configuration-list" }

            fun focusedNodes(): List<SemanticsNode> =
                nodes().filter { it.config.getOrNull(SemanticsProperties.Focused) == true }

            fun close(): SemanticsNode =
                nodes().single { node ->
                    node.config.getOrNull(SemanticsProperties.Role) != null &&
                        node.children.plus(node).any { it.text() == "Close" }
                }

            fun pixels() = scene.render(clock.nanos).toComposeImageBitmap().toPixelMap()

            fun picture(name: String) {
                val png = scene.render(clock.nanos).encodeToData()!!.bytes
                Files.write(Path.of("build/configuration-dialog-$name.png"), png)
            }
        }

        fun withDialog(
            width: Int = 800,
            height: Int = 700,
            dark: Boolean = false,
            body: (Dialog) -> Unit,
        ) {
            val scene = ImageComposeScene(width = width, height = height)
            val clock = SceneClock(scene)
            val dialog = Dialog(scene, clock)
            var open by mutableStateOf(true)
            try {
                scene.setContent {
                    MaterialTheme(if (dark) darkColorScheme() else lightColorScheme()) {
                        // DIM follows the system theme, not the MaterialTheme: keep both the same, as in the app
                        CompositionLocalProvider(
                            LocalSystemTheme provides if (dark) SystemTheme.Dark else SystemTheme.Light,
                            LocalScrollbarStyle provides scrollbarStyle(MaterialTheme.colorScheme),
                        ) {
                            dialog.back.Provide {
                                if (open) {
                                    ConfigurationDialog(dialog.state, height.toFloat(), dialog.fileName) {
                                        dialog.closed++
                                        open = false
                                    }
                                }
                            }
                        }
                    }
                }
                clock.advance(800)
                body(dialog)
            } finally {
                scene.close()
            }
        }

        "one status node follows the states, the focus stays on Close".config(timeout = 60.seconds) {
            withDialog { d ->
                val id = d.status().id
                val steps =
                    listOf(
                        shown(s.data()),
                        shown(s.data(), LastRun.RUNNING, "The preview is running. Shown: the last successful run."),
                        shown(many),
                        shown(many, LastRun.FAILED, "The last run failed. Shown: the last successful run."),
                        shown(s.data()),
                        shown(s.data(), LastRun.FAILED, "The last run failed."),
                        shown(s.data()),
                        shown(null, LastRun.UNAVAILABLE, "Geometry is unavailable, so the script gave no result."),
                    )
                for (step in steps) {
                    d.state = step
                    d.clock.advance(300)
                    val status = d.status()
                    status.id shouldBe id
                    with(d) { status.text() } shouldBe configurationStatusText(step)
                    with(d) { status.text() } shouldNotContain "Lovelace"
                    d.focused() shouldContain "Close"
                }
                d.all() shouldNotContain "Lovelace"
                d.all() shouldContain CONFIGURATION_DECLARED_NOTE
            }
        }

        "keys scroll the list, a new state does not, Escape closes".config(timeout = 60.seconds) {
            withDialog { d ->
                d.state = shown(many)
                d.clock.advance(300)
                val start = d.top("Parts and assemblies")
                d.clock.pressKey(Key.DirectionDown)
                d.top("Parts and assemblies") shouldBe start - 40f
                d.clock.pressKey(Key.MoveHome)
                d.top("Parts and assemblies") shouldBe start
                d.clock.pressKey(Key.PageDown)
                val paged = d.top("Parts and assemblies")
                (start - paged > 100f) shouldBe true
                d.clock.pressKey(Key.PageUp)
                d.top("Parts and assemblies") shouldBe start
                d.clock.pressKey(Key.MoveEnd)

                // within the list: a warning status row is higher and moves the whole list, not the scroll position
                fun scrolled(): Float = d.top("Parts and assemblies") - d.list().positionInRoot.y
                val end = d.top("Parts and assemblies")
                val scrolledEnd = scrolled()
                (end < paged) shouldBe true
                d.state = shown(many, LastRun.RUNNING, "The preview is running. Shown: the last successful run.")
                d.clock.advance(300)
                scrolled() shouldBe scrolledEnd
                d.focused() shouldContain "Close"
                d.clock.pressKey(Key.Escape, d.back)
                d.closed shouldBe 1
            }
        }

        "it fits a small window and the Close target is large enough; pictures are written".config(
            timeout = 60.seconds,
        ) {
            for (
            (name, size, dark) in
            listOf(
                Triple("light", 800 to 700, false),
                Triple("dark", 800 to 700, true),
                Triple("small", 640 to 480, false),
            )
            ) {
                withDialog(size.first, size.second, dark) { d ->
                    d.state = shown(s.data(truncated = true))
                    d.clock.advance(500)
                    val close = d.close()
                    close.size.height.toFloat() shouldBeGreaterThanOrEqual 40f
                    close.size.width.toFloat() shouldBeGreaterThanOrEqual 24f
                    (close.positionInRoot.y + close.size.height <= size.second) shouldBe true
                    d.picture(name)
                }
            }
        }

        "Tab reaches the list, which has a name, and draws a frame that does not move it".config(timeout = 60.seconds) {
            for (dark in listOf(false, true)) {
                withDialog(dark = dark) { d ->
                    d.state = shown(many)
                    d.clock.advance(300)
                    val unfocused = d.list().boundsInWindow

                    fun edge(): androidx.compose.ui.graphics.Color =
                        d.pixels()[unfocused.left.toInt(), unfocused.center.y.toInt()]

                    fun ground(): androidx.compose.ui.graphics.Color =
                        d.pixels()[unfocused.left.toInt() - 4, unfocused.center.y.toInt()]
                    edge() shouldBe ground()
                    d.clock.pressKey(Key.Tab)
                    val focused = d.focusedNodes()
                    withClue(focused.map { it.config }) {
                        focused.any { node ->
                            node.config
                                .getOrNull(SemanticsProperties.ContentDescription)
                                ?.any { it.startsWith("Configuration data list. Parts and assemblies: 30") } == true
                        } shouldBe true
                    }
                    d.list().boundsInWindow shouldBe unfocused
                    Wcag.contrast(edge(), ground()) shouldBeGreaterThanOrEqual 3f
                    d.picture("focus-" + if (dark) "dark" else "light")
                    d.clock.pressKey(Key.MoveEnd)
                    Wcag.contrast(edge(), ground()) shouldBeGreaterThanOrEqual 3f
                }
            }
        }

        "old data has a warning surface, current data has none".config(timeout = 60.seconds) {
            for (dark in listOf(false, true)) {
                val surface = if (dark) WARNING_BACKGROUND_DARK else WARNING_BACKGROUND_LIGHT
                Wcag.contrast(warningTextColor(dark), surface) shouldBeGreaterThanOrEqual 4.5f
                withDialog(dark = dark) { d ->
                    // just above the right end of the status text: inside the padding of the warning surface
                    fun sample(): androidx.compose.ui.graphics.Color {
                        val box = d.status().boundsInWindow
                        return d.pixels()[box.right.toInt() - 2, box.top.toInt() - 3]
                    }
                    d.state = shown(s.data())
                    d.clock.advance(300)
                    sample() shouldNotBe surface
                    d.state = shown(s.data(), LastRun.FAILED, "The last run failed. Shown: the last successful run.")
                    d.clock.advance(300)
                    sample() shouldBe surface
                    d.picture("stale-" + if (dark) "dark" else "light")
                }
            }
        }

        "the file name is read in full with invisible characters shown".config(timeout = 60.seconds) {
            val name = "a\u202Eb".padEnd(120, 'x') + ".kstep.kts"
            withDialog { d ->
                d.fileName = name
                d.clock.advance(300)
                val node =
                    d.nodes().single { it.config.getOrNull(SemanticsProperties.ContentDescription) != null }
                val said = node.config[SemanticsProperties.ContentDescription].single()
                said shouldBe DisplayName.escaped(name)
                said shouldNotContain "\u202E"
                said shouldContain "U+202E"
                with(d) { node.text() } shouldBe configurationFileLabel(name)
            }
        }

        "a small window with a long name, old and cut data keeps counts, list and Close".config(timeout = 60.seconds) {
            val data =
                s.data(
                    items =
                        s.list(
                            *Array<ConfigurationItemEntry>(30) {
                                s.item(ConfigurationRef(100 + it, "P$it", "part $it", "B"))
                            },
                            total = 412,
                        ),
                    truncated = true,
                )
            withDialog(640, 480) { d ->
                d.fileName = "a".repeat(190) + ".kstep.kts"
                d.state = shown(data, LastRun.FAILED, "The last run failed. Shown: the last successful run.")
                d.clock.advance(500)
                val counts = d.nodes().single { with(d) { it.text() } == configurationCounts(data) }
                counts.fullyVisible() shouldBe true
                d
                    .list()
                    .size.height
                    .toFloat() shouldBeGreaterThanOrEqual 100f
                val close = d.close()
                close.fullyVisible() shouldBe true
                (close.boundsInWindow.bottom <= 480f) shouldBe true
                d.picture("small-stale")
            }
        }

        "the scrollbar has at least 3 to 1 against dialog and surface in both themes" {
            for (colors in listOf(lightColorScheme(), darkColorScheme())) {
                val style = scrollbarStyle(colors)
                for (background in listOf(colors.surfaceContainerHigh, colors.surface)) {
                    for (thumb in listOf(style.unhoverColor, style.hoverColor)) {
                        thumb.alpha shouldBe 1f
                        Wcag.contrast(thumb, background) shouldBeGreaterThanOrEqual 3f
                    }
                }
            }
        }

        "the texts have at least 4.5 to 1 against the dialog in both themes" {
            for (dark in listOf(false, true)) {
                val colors = if (dark) darkColorScheme() else lightColorScheme()
                val background = colors.surfaceContainerHigh
                for (text in listOf(colors.onSurface, colors.onSurfaceVariant, secondaryText(dark), colors.primary)) {
                    Wcag.contrast(text, background) shouldBeGreaterThanOrEqual 4.5f
                }
            }
        }
    })
