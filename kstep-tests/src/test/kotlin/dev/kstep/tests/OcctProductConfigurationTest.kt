package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.ConfigurationItem
import dev.kstep.shape.ProductConcept
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.importer.ConfigurationReadStatus
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.shape.importer.StepImporter
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val ENTITY = "CONFIGURATION_ITEM"

// an apostrophe before `)` (ADR-0233) and text that looks like Part 21
private const val HOSTILE = "a');#999999=X('"

private const val CALLS =
    """configurationItem(family, "CI-1", "Variante für Öffnung", listOf(plate, slider), "$HOSTILE", "purpose')")
       configurationItem(family, "CI-2", "B", listOf(plate))"""

private const val EXTRAS =
    """pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
       styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
       effectivity(uPlate, "E-1")
       place(uSlider, translation = vec(0.0, 0.0, 10.0))
       mechanism(of = unit, name = "slide unit") {
           val g = ground(uPlate)
           val c = link("slider", uSlider)
           prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
       }"""

private fun export(
    model: KStepModel,
    configurations: List<ConfigurationItem> = model.configurations,
    validationProperties: Boolean = false,
    kinematics: Boolean = false,
): String =
    Ap242ShapeExporter.export(
        model.header,
        model.roots,
        model.shapes,
        model.placements,
        model.usageStyles,
        model.sketches,
        model.pmi,
        if (kinematics) model.mechanisms else emptyList(),
        validationProperties,
        model.revisionStatuses,
        model.revisionSequences,
        model.usageEffectivities,
        configurations,
    )

private fun instancesOf(text: String): List<Part21EntityInstance> =
    Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT).instances

private fun bodyOf(text: String): String = text.substring(0, text.lastIndexOf("ENDSEC;"))

private fun importedFrom(text: String): ImportedStepModel {
    val result = StepImporter.read(text.toByteArray(Charsets.UTF_8))
    check(result is StepImportResult.Success) { "import failed: $result" }
    return result.model
}

private fun shape(model: ImportedStepModel): List<String> =
    model.parts.map { "${it.name} ${it.volume} ${it.topology} ${it.boundingBox}" } +
        "${model.totals.occurrenceCount} ${model.totals.volume}"

/** Product concepts and configuration items with real geometry (ADR-0238). */
class OcctProductConfigurationTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-configuration-occt").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "without a call nothing changes, with calls the old file is a prefix".config(
            enabled = available,
            timeout = limit,
        ) {
            val plain = modelOf(workDir, "plain.kstep.kts", configurationScript("", concept = ""))
            val model = modelOf(workDir, "with.kstep.kts", configurationScript(CALLS))
            plain.configurations.shouldBeEmpty()
            export(model, emptyList()) shouldBe export(plain)
            export(plain) shouldNotContain ENTITY
            export(model).startsWith(bodyOf(export(plain))) shouldBe true
        }

        "the items come back with umlauts and hostile text, and --validate is clean".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "round.kstep.kts", configurationScript(CALLS))
            val text = export(model)
            val read = importedFrom(text)
            val configurations = read.configurations!!
            configurations.status shouldBe ConfigurationReadStatus.READ
            configurations.unrecognised shouldBe 0
            configurations.truncated shouldBe false
            configurations.items.map { it.id } shouldBe listOf("CI-1", "CI-2")
            val first = configurations.items[0]
            first.name shouldBe "Variante für Öffnung"
            first.description shouldBe HOSTILE
            first.purpose shouldBe "purpose')"
            first.concept!!.name shouldBe "Pumps"
            first.concept!!.marketSegment shouldBe "industrial"
            first.designs.map { it.productId to it.revision } shouldBe listOf("PLATE" to null, "SLIDER" to null)
            configurations.items[1].designs.map { it.productId } shouldBe listOf("PLATE")
            shape(read) shouldBe shape(importedFrom(export(model, emptyList())))
            StepImportValidation
                .validate(text.toByteArray(Charsets.UTF_8))
                .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                .clean shouldBe true
            importedFrom(export(model, emptyList())).configurations!!.status shouldBe ConfigurationReadStatus.NONE
        }

        "a part and an assembly with revisions are named as designs".config(enabled = available, timeout = limit) {
            val script =
                """
                stepFile(fileName = "r.step", timestamp = "2026-01-01T00:00:00") {
                    val plate = part("P", "plate") {
                        revision("B", status = RevisionStatus.APPROVED, replaces = "A")
                        earlierRevision("A")
                        result(OcctKernel.makeBox(40.0, 30.0, 10.0))
                    }.productDefinition
                    val app = applicationContext { application = "configuration control" }.getOrThrow()
                    val pc = productContext { name = "e"; frameOfReference = app; disciplineType = "m" }.getOrThrow()
                    val dc = productDefinitionContext { name = "e"; frameOfReference = app; lifeCycleStage = "d" }
                        .getOrThrow()
                    val p = product("T") { name = "top"; frameOfReference = setOf(pc) }.getOrThrow()
                    val f = productDefinitionFormation("T-F") { ofProduct = p }.getOrThrow()
                    val top = productDefinition("T-D") { formation = f; frameOfReference = dc }.getOrThrow()
                    val u = nextAssemblyUsageOccurrence("U-P") {
                        name = "U-P"; relatingProductDefinition = top; relatedProductDefinition = plate
                    }.getOrThrow()
                    root(u)
                    val family = productConcept("PC", "Family", "home", "described")
                    configurationItem(family, "CI", "N", listOf(plate, top))
                }
                """.trimIndent()
            val read = importedFrom(export(modelOf(workDir, "rev.kstep.kts", script)))
            val item = read.configurations!!.items.single()
            item.concept!!.description shouldBe "described"
            item.designs.map { it.productId to it.revision } shouldBe listOf("P" to "B", "T" to null)
        }

        "configurations go with status, effectivity, colour, PMI, validation properties and kinematics".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "all.kstep.kts", configurationScript(CALLS, EXTRAS))
            val without = export(model, emptyList(), validationProperties = true, kinematics = true)
            val all = export(model, validationProperties = true, kinematics = true)
            val read = importedFrom(all)
            val old = importedFrom(without)
            shape(read) shouldBe shape(old)
            read.configurations!!.items.size shouldBe 2
            read.effectivities!!.status shouldBe old.effectivities!!.status
            read.warnings.filter { "configuration" in it && "unknown" !in it }.shouldBeEmpty()
        }

        "a manipulated file is never read as written".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "tamper.kstep.kts", configurationScript(CALLS))
            val text = export(model)
            val design = text.lines().first { "=CONFIGURATION_DESIGN(" in it }
            val bent = importedFrom(text.replace(design, design.replace(Regex(",#[0-9]+\\)"), ",#999999)")))
            val configurations = bent.configurations!!
            configurations.unrecognised shouldBe 1
            configurations.items[0].designs.map { it.productId } shouldBe listOf("SLIDER")
            bent.warnings.any { it.startsWith("configurations:") } shouldBe true

            val itemLine = text.lines().first { "=$ENTITY(" in it }
            val gone = importedFrom(text.replace(itemLine, itemLine.replace("'CI-1'", "42")))
            gone.configurations!!.items.map { it.id } shouldBe listOf("CI-2")
        }

        "a direct call with an unreachable design or a bad text is refused".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "direct.kstep.kts", configurationScript(CALLS))
            val foreign = modelOf(workDir, "foreign.kstep.kts", configurationScript(CALLS))
            val concept = ProductConcept("PC", "Family", "home")

            fun refused(item: ConfigurationItem): String =
                shouldThrow<ShapeExportException> { export(model, listOf(item)) }.message!!

            refused(ConfigurationItem(concept, "Zq7", "N", foreign.configurations[0].designs)) shouldContain
                "not reachable"
            refused(
                ConfigurationItem(concept, "Zq7\u0007", "N", model.configurations[0].designs),
            ) shouldNotContain "Zq7"
        }

        "the block keeps the WHERE and UNIQUE rules".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "rules.kstep.kts", configurationScript(CALLS))
            ConfigurationManagementRules.violations(instancesOf(export(model))).shouldBeEmpty()
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        if (schemaPath.isNotEmpty()) {
            "every instance of the configuration block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val checker = Part21SchemaChecker(schema)
                // one item with all texts, one with the optional fields unset, one concept with a description
                val calls =
                    listOf(
                        CALLS,
                        """val more = productConcept("PC-2", "Valves", "home", "described")""",
                        """configurationItem(more, "CI-3", "C", listOf(slider))""",
                    ).joinToString("\n       ")
                val model = modelOf(workDir, "schema.kstep.kts", configurationScript(calls))
                val lastOld = instancesOf(export(model, emptyList())).maxOf { it.id }
                val all = instancesOf(export(model))
                val result = checker.check(all) { it > lastOld }
                result.findings.shouldBeEmpty()
                result.uncheckedTypes.shouldBeEmpty()
                result.checked shouldBe all.count { it.id > lastOld }

                // counter test: the checker must notice one missing argument
                val broken =
                    all.map {
                        if (it is Part21SimpleInstance && it.entityName == ENTITY) {
                            it.copy(args = it.args.dropLast(1))
                        } else {
                            it
                        }
                    }
                checker.check(broken) { it > lastOld }.findings.size shouldNotBe 0
            }
        }

        "kstep export writes it and kstep import reports it".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli.kstep.kts").writeText(configurationScript(CALLS))
            runner.run("export", "cli.kstep.kts", "--out", "cli.step").exitCode shouldBe 0
            // the runner reads UTF-8; a Windows console charset would otherwise write the umlauts
            val text = runner.run("import", "cli.step", jvmArgs = listOf("-Dstdout.encoding=UTF-8"))
            text.exitCode shouldBe 0
            text.stdout shouldContain "Configurations (stated in the file):"
            text.stdout shouldContain "Variante für Öffnung [CI-1]  concept Pumps [PC-1], market segment industrial"
            val result = runner.run("import", "cli.step", "--output", "json")
            result.exitCode shouldBe 0
            val root = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            val configurations = root["configurations"]!!.jsonObject
            configurations["status"]!!.jsonPrimitive.content shouldBe "read"
            val items = configurations["items"]!!.jsonArray.map { it.jsonObject }
            items.map { it["id"]!!.jsonPrimitive.content } shouldBe listOf("CI-1", "CI-2")
            items[0]["designs"]!!.jsonArray.map { it.jsonObject["productId"]!!.jsonPrimitive.content } shouldBe
                listOf("PLATE", "SLIDER")
        }
    })
