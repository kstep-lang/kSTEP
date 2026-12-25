package dev.kstep.desktop.edit

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/**
 * The text of File > New (ADR-0153, ADR-0189 D2). The no-bridge variant evaluates without OCCT; the box variant is
 * evaluated for real where the bridge exists and refuses predictably where it does not. Test code only; the app
 * never evaluates.
 */
class NewScriptTemplateTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun eval(text: String): KStepScriptOutcome {
            val file: File = Files.createTempFile("new-", ".kstep.kts").toFile()
            try {
                file.writeText(text)
                return KStepScriptHost.eval(file)
            } finally {
                file.delete()
            }
        }

        "the template without the bridge evaluates without diagnostics".config(timeout = 120.seconds) {
            // Success means: compiled, ran and every root passed its own validation
            eval(NewScriptTemplate.text(false)).shouldBeInstanceOf<KStepScriptOutcome.Success>()
        }

        "the template without the bridge names the millimetre unit and the missing bridge, and uses no OCCT" {
            val text = NewScriptTemplate.text(false)
            text shouldContain NewScriptTemplate.MM_HINT
            text shouldContain NewScriptTemplate.NO_BRIDGE_HINT
            text shouldNotContain "OcctKernel"
        }

        "the template with the bridge is a 40 x 30 x 20 box that is exported as a shape" {
            val text = NewScriptTemplate.text(true)
            text shouldContain NewScriptTemplate.MM_HINT
            text shouldContain "makeBox(40.0, 30.0, 20.0)"
            text shouldContain "shape(definition, box)"
            text shouldNotContain NewScriptTemplate.NO_BRIDGE_HINT
            text.lines().none { it.startsWith("        val") } shouldBe true // readable, not indented as a raw string
        }

        "the box template evaluates to one 40x30x20 shape".config(enabled = available, timeout = 120.seconds) {
            val success = eval(NewScriptTemplate.text(true)).shouldBeInstanceOf<KStepScriptOutcome.Success>()
            success.model.shapes shouldHaveSize 1
            val box =
                success.model.shapes
                    .single()
                    .shape
            try {
                val bounds = box.measurement.boundingBox.shouldNotBeNull()
                (bounds.maxX - bounds.minX) shouldBe (40.0 plusOrMinus 1e-6)
                (bounds.maxY - bounds.minY) shouldBe (30.0 plusOrMinus 1e-6)
                (bounds.maxZ - bounds.minZ) shouldBe (20.0 plusOrMinus 1e-6)
            } finally {
                box.close()
            }
        }

        "the box template fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = 120.seconds,
        ) {
            val outcome = eval(NewScriptTemplate.text(true)).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.code shouldBe KStepScriptOutcomeCodes.RUNTIME_ERROR
            outcome.exceptionClass shouldContain "OcctUnavailableException"
        }
    })
