package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctUnavailableException
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.drawing.DrawingOutcome
import dev.kstep.preview.drawing.DrawingRenderer
import dev.kstep.preview.drawing.DrawingRequest
import dev.kstep.render.drawing.DrawingFormat
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.comparables.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * ADR-0177 (wave 7i): the muffler showcase scripts end to end. Needs the native bridge (the class name carries `Occt`
 * for the CI skip gate). The geometry is illustrative; the tests check that it builds, is one valid solid and draws.
 */
class OcctMufflerShowcaseTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 180.seconds

        fun load(name: String): String =
            requireNotNull(
                OcctMufflerShowcaseTest::class.java.getResourceAsStream("/examples/$name"),
            ) { "missing $name" }
                .use { String(it.readBytes(), Charsets.UTF_8) }

        fun volumeOf(
            script: String,
            name: String,
        ): Double {
            val success = KStepScriptHost.eval(script, name).shouldBeInstanceOf<KStepScriptOutcome.Success>()
            val shape =
                success.model.shapes
                    .single()
                    .shape
            shape.topology.solids shouldBe 1
            return shape.volume
        }

        "the muffler script builds one solid with a volume in a plausible range, within the time bound".config(
            enabled = available,
            timeout = timeout,
        ) {
            val mark = TimeSource.Monotonic.markNow()
            val volume = volumeOf(load("muffler.kstep.kts"), "muffler.kstep.kts")
            // Illustrative bound only: the wall material of a 60 mm radius, 300 mm long shell is of the order of 0.1-0.5 litre.
            volume shouldBeGreaterThan 1.0e4
            volume shouldBeLessThan 1.0e6
            (mark.elapsedNow() < 120.seconds) shouldBe true
        }

        "the muffler drawing renders A-A and B-B sections with hatching, the cutting plane and a title block".config(
            enabled = available,
            timeout = timeout,
        ) {
            val outcome =
                DrawingRenderer.render(
                    DrawingRequest(
                        PreviewSource.InlineScript(load("muffler.kstep.kts"), "muffler.kstep.kts"),
                        format = DrawingFormat.SVG,
                    ),
                )
            val rendered = outcome.shouldBeInstanceOf<DrawingOutcome.Rendered>()
            val svg = String(rendered.document, Charsets.UTF_8)
            svg shouldContain "<g id=\"cutting-plane-A\">"
            svg shouldContain "<g id=\"section-A-hatch\""
            svg shouldContain ">A-A</text>"
            svg shouldContain "MUF-001"
            svg shouldContain "Irakli Betchvaia"
            Regex("""\d{4}-\d{2}-\d{2}""").containsMatchIn(svg) shouldBe true
            svg.contains(">today()<") shouldBe false
            svg shouldContain "<g id=\"cutting-plane-B\">"
            svg shouldContain "<g id=\"section-B-hatch\""
            svg shouldContain ">B-B</text>"
            rendered.sections.map { it.name } shouldBe listOf("A", "B")
            rendered.sections.all { it.hatchLines > 0 } shouldBe true
            rendered.stats.size shouldBe 4
            svg shouldContain "<g id=\"centerlines\""
        }

        "the cutaway script builds one solid with less volume than the full muffler".config(
            enabled = available,
            timeout = timeout,
        ) {
            val full = volumeOf(load("muffler.kstep.kts"), "muffler.kstep.kts")
            val cut = volumeOf(load("muffler-cutaway.kstep.kts"), "muffler-cutaway.kstep.kts")
            cut shouldBeGreaterThan 0.0
            cut shouldBeLessThan full
        }

        "the muffler script resolves; fails predictably when the native bridge is unavailable" {
            val script = load("muffler.kstep.kts")
            script.isNotBlank() shouldBe true
            if (!available) {
                val outcome = KStepScriptHost.eval(script, "muffler.kstep.kts")
                val error = outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.exceptionClass shouldContain OcctUnavailableException::class.simpleName!!
            }
        }
    })
