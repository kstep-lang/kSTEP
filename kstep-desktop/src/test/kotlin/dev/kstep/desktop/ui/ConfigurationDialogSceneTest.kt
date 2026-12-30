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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import dev.kstep.desktop.run.ConfigurationData
import dev.kstep.desktop.run.ConfigurationItemEntry
import dev.kstep.desktop.run.ConfigurationRef
import dev.kstep.desktop.run.LastRun
import dev.kstep.desktop.run.ShownConfiguration
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.shouldBe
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
                                    ConfigurationDialog(dialog.state, height.toFloat()) {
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
                val end = d.top("Parts and assemblies")
                (end < paged) shouldBe true
                d.state = shown(many, LastRun.RUNNING, "The preview is running. Shown: the last successful run.")
                d.clock.advance(300)
                d.top("Parts and assemblies") shouldBe end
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
                    val close =
                        d.nodes().single { node ->
                            node.config.getOrNull(SemanticsProperties.Role) != null &&
                                node.children.plus(node).any { with(d) { it.text() } == "Close" }
                        }
                    close.size.height.toFloat() shouldBeGreaterThanOrEqual 24f
                    close.size.width.toFloat() shouldBeGreaterThanOrEqual 24f
                    (close.positionInRoot.y + close.size.height <= size.second) shouldBe true
                    val png =
                        d.scene
                            .render(d.clock.nanos)
                            .encodeToData()!!
                            .bytes
                    Files.write(Path.of("build/configuration-dialog-$name.png"), png)
                }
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
