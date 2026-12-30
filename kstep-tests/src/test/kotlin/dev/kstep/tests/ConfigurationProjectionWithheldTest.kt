package dev.kstep.tests

import dev.kstep.preview.PreviewConfiguration
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.script.StandardValueFiles
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private fun script(calls: String) =
    "stepFile(fileName = \"w.step\") {\n" + standards(SKELETON_USE) + "\n" +
        "val d = ${skeletonCall()}.value\n" +
        "val appCtx = applicationContext { application = \"config control\" }.getOrThrow()\n" +
        "val prodCtx = productContext { name = \"e\"; frameOfReference = appCtx; " +
        "disciplineType = \"mechanical\" }.getOrThrow()\n" +
        "val defCtx = productDefinitionContext { name = \"e\"; frameOfReference = appCtx; " +
        "lifeCycleStage = \"design\" }.getOrThrow()\n" +
        "val top = productDefinition(\"T-D\") {\n" +
        "  formation = productDefinitionFormation(\"T-A\") {\n" +
        "    ofProduct = product(\"T\") { name = \"top \$d\"; frameOfReference = setOf(prodCtx) }.getOrThrow()\n" +
        "  }.getOrThrow()\n" +
        "  frameOfReference = defCtx\n" +
        "}.getOrThrow()\n" +
        "root(top)\n" + calls + "\n}\n"

/** ADR-0240 with ADR-0205: with a values file the whole configuration data is withheld. No OCCT. */
class ConfigurationProjectionWithheldTest :
    StringSpec({
        val folder = Files.createTempDirectory("kstep-config-withheld").toFile().canonicalFile
        File(folder, SKELETON_FILE).writeText(skeletonJson())
        val values = tempValuesFile()

        afterSpec {
            folder.deleteRecursively()
            values.parentFile.deleteRecursively()
        }

        fun configuration(calls: String): PreviewConfiguration? {
            val file = File(folder, "w.kstep.kts").apply { writeText(script(calls)) }
            return PreviewRenderer
                .render(
                    PreviewRequest(
                        PreviewSource.ScriptFile(file),
                        standardValues = StandardValueFiles.load(listOf(values.toPath())),
                        includeConfiguration = true,
                    ),
                ).shouldBeInstanceOf<PreviewOutcome.Rendered>()
                .configuration
        }

        "declared data of a run with a values file is withheld".config(timeout = 180.seconds) {
            configuration("revision(top)") shouldBe PreviewConfiguration.Withheld
            configuration("") shouldBe PreviewConfiguration.None
        }
    })
