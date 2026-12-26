package dev.kstep.tests

import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFormat
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepStandardsCodes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

/** ADR-0203: the preview of an unsaved buffer uses standard values and keeps the package file as a dependency. */
class StandardValuePreviewTest :
    StringSpec({
        val folder = Files.createTempDirectory("kstep-preview-values").toFile()
        File(folder, "rules").mkdirs()
        File(folder, VALUES_FILE).writeText(valuesRulePackage())

        afterSpec { folder.deleteRecursively() }

        fun render(call: String): PreviewOutcome =
            PreviewRenderer.render(
                PreviewRequest(
                    source =
                        PreviewSource.BufferScript(
                            "stepFile(fileName = \"p.step\") {\n${standards(VALUES_USE)}\n$call\n}\n",
                            "p.kstep.kts",
                            folder,
                        ),
                    format = RenderFormat.TEXT,
                    width = 640,
                    height = 480,
                    withStep = false,
                    outPathHint = null,
                ),
            )

        "a value is used and listed".config(timeout = 180.seconds) {
            val outcome = render(standardCall()).shouldBeInstanceOf<PreviewOutcome.Rendered>()
            outcome.standardValues.single().value shouldBe 12.5
            outcome.dependencies shouldContain VALUES_FILE
        }

        "a failed lookup is a script error with its code".config(timeout = 180.seconds) {
            val outcome = render(standardCall(size = "Z9")).shouldBeInstanceOf<PreviewOutcome.ScriptFailed>()
            outcome.outcome
                .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                .code shouldBe KStepStandardsCodes.LOOKUP
            outcome.dependencies shouldContain VALUES_FILE
        }
    })
