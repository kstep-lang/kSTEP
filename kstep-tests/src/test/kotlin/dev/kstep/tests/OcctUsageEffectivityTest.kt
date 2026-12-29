package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.UsageEffectivity
import dev.kstep.shape.importer.EffectivityReadStatus
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedComponent
import dev.kstep.shape.importer.ImportedEffectivityState
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.shape.importer.StepImporter
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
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

private const val ENTITY = "PRODUCT_DEFINITION_EFFECTIVITY"

// an apostrophe before `)` (ADR-0233) and text that looks like Part 21
private const val HOSTILE = "a');#999999=X('"

private const val CALLS =
    """effectivity(uPlate, "E-100 für Öffnung")
       effectivity(uPlate, "$HOSTILE")
       effectivity(uSlider, "E-101")"""

private const val EXTRAS =
    """pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
       styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
       place(uSlider, translation = vec(0.0, 0.0, 10.0))
       mechanism(of = unit, name = "slide unit") {
           val g = ground(uPlate)
           val c = link("slider", uSlider)
           prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
       }"""

private fun export(
    model: KStepModel,
    effectivities: List<UsageEffectivity> = model.usageEffectivities,
    validationProperties: Boolean = false,
    kinematics: Boolean = false,
    optional: Boolean = true,
): String =
    Ap242ShapeExporter.export(
        model.header,
        model.roots,
        model.shapes,
        model.placements,
        if (optional) model.usageStyles else emptyList(),
        model.sketches,
        if (optional) model.pmi else emptyList(),
        if (kinematics) model.mechanisms else emptyList(),
        validationProperties,
        model.revisionStatuses,
        model.revisionSequences,
        effectivities,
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

private fun ImportedStepModel.component(name: String): ImportedComponent =
    assemblies.flatMap { it.components }.single { it.name == name }

/** Named effectivity of assembly usages with real geometry (ADR-0237). */
class OcctUsageEffectivityTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-effectivity-occt").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "without a call nothing changes, with calls the old file is a prefix".config(
            enabled = available,
            timeout = limit,
        ) {
            val plain = modelOf(workDir, "plain.kstep.kts", effectivityScript(""))
            val model = modelOf(workDir, "with.kstep.kts", effectivityScript(CALLS))
            plain.usageEffectivities.shouldBeEmpty()
            export(model, emptyList()) shouldBe export(plain)
            export(plain) shouldNotContain ENTITY
            export(model).startsWith(bodyOf(export(plain))) shouldBe true
        }

        "the ids come back with umlauts and hostile text, and --validate is clean".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "round.kstep.kts", effectivityScript(CALLS))
            val text = export(model)
            val read = importedFrom(text)
            read.stats.unknownEntityTypes.shouldBeEmpty()
            read.warnings.none { "effectivit" in it } shouldBe true
            val plate = read.component("U-PLATE").effectivity!!
            plate.state shouldBe ImportedEffectivityState.READ
            plate.ids shouldBe listOf("E-100 für Öffnung", HOSTILE)
            read.component("U-SLIDER").effectivity!!.ids shouldBe listOf("E-101")
            read.component("U-UNIT").effectivity shouldBe null
            read.effectivities!!.status shouldBe EffectivityReadStatus.READ
            read.effectivities!!.unassigned shouldBe 0
            shape(read) shouldBe shape(importedFrom(export(model, emptyList())))
            StepImportValidation
                .validate(text.toByteArray(Charsets.UTF_8))
                .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                .clean shouldBe true
            val none = importedFrom(export(model, emptyList()))
            none.effectivities!!.status shouldBe EffectivityReadStatus.NONE
        }

        "effectivities go with colour, PMI, validation properties and kinematics".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "all.kstep.kts", effectivityScript(CALLS, EXTRAS))
            val without = export(model, emptyList(), validationProperties = true, kinematics = true)
            val all = export(model, validationProperties = true, kinematics = true)
            val read = importedFrom(all)
            val old = importedFrom(without)
            read.stats.unknownEntityTypes shouldBe old.stats.unknownEntityTypes
            shape(read) shouldBe shape(old)
            read.component("U-PLATE").effectivity!!.state shouldBe ImportedEffectivityState.READ
            read.component("U-SLIDER").color shouldBe old.component("U-SLIDER").color
        }

        "effectivities go with revision statuses and sequences".config(enabled = available, timeout = limit) {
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
                    effectivity(u, "E-7")
                }
                """.trimIndent()
            val read = importedFrom(export(modelOf(workDir, "seq.kstep.kts", script)))
            read.component("U-P").effectivity!!.ids shouldBe listOf("E-7")
            read.parts
                .single()
                .revision!!
                .sequence.earlier
                .map { it.id } shouldBe listOf("A")
        }

        "a manipulated file is never read as written".config(enabled = available, timeout = limit) {
            val text = export(modelOf(workDir, "tamper.kstep.kts", effectivityScript("effectivity(uPlate, \"E-1\")")))
            val line = text.lines().single { "=$ENTITY(" in it }
            val usage = line.substringAfter(",#").substringBefore(")")
            val product =
                text
                    .lines()
                    .first { "=PRODUCT(" in it }
                    .substringAfter("#")
                    .substringBefore("=")

            val cases =
                mapOf(
                    "reference bent" to line.replace(",#$usage)", ",#$product)"),
                    "reference gone" to line.replace(",#$usage)", ",#999999)"),
                    "id emptied" to line.replace("'E-1'", "''"),
                    "type replaced" to line.replace("'E-1'", "42"),
                    "kind replaced" to line.replace(ENTITY, "CONFIGURATION_EFFECTIVITY"),
                )
            for ((name, changed) in cases) {
                withClue(name) {
                    val read = importedFrom(text.replace(line, changed))
                    val found = read.component("U-PLATE").effectivity
                    (found?.state == ImportedEffectivityState.READ) shouldBe false
                }
            }
            // a duplicated line under a new id is harmless: the same name once
            val copy = line.replaceFirst(Regex("^#[0-9]+"), "#900001")
            val twice = importedFrom(text.replace(line, "$line\n$copy"))
            twice.component("U-PLATE").effectivity!!.ids shouldBe listOf("E-1")
        }

        "a direct call that cannot be written is refused without the value".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "direct.kstep.kts", effectivityScript("effectivity(uPlate, \"E\")"))
            val usage: NextAssemblyUsageOccurrence = model.usageEffectivities.single().usage
            val foreign =
                modelOf(workDir, "foreign.kstep.kts", effectivityScript("effectivity(uPlate, \"E\")"))
                    .usageEffectivities
                    .single()
                    .usage

            fun refused(effectivity: UsageEffectivity): String {
                val failure = shouldThrow<ShapeExportException> { export(model, listOf(effectivity)) }
                failure.message!! shouldNotContain "Zq7"
                return failure.message!!
            }
            refused(UsageEffectivity(foreign, "Zq7")) shouldContain "not reachable"
            refused(UsageEffectivity(usage, "Zq7".repeat(100)))
            refused(UsageEffectivity(usage, "Zq7\u0007"))
            refused(UsageEffectivity(usage, "Zq7\ud800"))
        }

        "kstep export writes it and kstep import reports it".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli.kstep.kts").writeText(effectivityScript(CALLS))
            runner.run("export", "cli.kstep.kts", "--out", "cli.step").exitCode shouldBe 0
            val text = runner.run("import", "cli.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain "effectivity E-101 (stated in the file)"
            val result = runner.run("import", "cli.step", "--output", "json")
            result.exitCode shouldBe 0
            val root = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            root["effectivities"]!!.jsonObject["status"]!!.jsonPrimitive.content shouldBe "read"
            val slider =
                root["assemblies"]!!
                    .jsonArray
                    .flatMap { it.jsonObject["components"]!!.jsonArray }
                    .map { it.jsonObject }
                    .single { it["name"]!!.jsonPrimitive.content == "U-SLIDER" }["effectivity"]!!
                    .jsonObject
            slider["state"]!!.jsonPrimitive.content shouldBe "read"
            slider["ids"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("E-101")
        }

        // the excerpt does not declare the effectivity entity
        "the block fits the shipped schema excerpt as far as that declares it".config(
            enabled = available,
            timeout = limit,
        ) {
            val source =
                OcctUsageEffectivityTest::class.java
                    .getResource("/dev/kstep/express/codegen/ap242-v1-entities.exp")!!
                    .readText()
            val checker = Part21SchemaChecker(ExpressSemanticModelBuilder.build(source).schemas.single())
            val model = modelOf(workDir, "excerpt.kstep.kts", effectivityScript(CALLS))
            val lastOld = instancesOf(export(model, emptyList())).maxOf { it.id }
            val findings = checker.check(instancesOf(export(model))) { it > lastOld }.findings
            findings.map { it.message }.distinct() shouldBe listOf("unknown entity")
            findings.map { it.entity }.distinct() shouldBe listOf(ENTITY)
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        if (schemaPath.isNotEmpty()) {
            "every instance of the effectivity block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val model = modelOf(workDir, "schema.kstep.kts", effectivityScript(CALLS))
                val lastOld = instancesOf(export(model, emptyList())).maxOf { it.id }
                Part21SchemaChecker(schema).check(instancesOf(export(model))) { it > lastOld }.findings.shouldBeEmpty()
            }
        }
    })
