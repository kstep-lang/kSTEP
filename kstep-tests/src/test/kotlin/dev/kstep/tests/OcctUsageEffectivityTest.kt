package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.EffectivityRange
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
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldMatch
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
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

private const val RANGES =
    """effectivity(uPlate, "E-1")
       datedEffectivity(uPlate, "D für Öffnung", from = "2026-03-01", until = "2027-12-31")
       datedEffectivity(uPlate, "U", until = "2027-12-31")
       serialEffectivity(uPlate, "S", "100", "200")
       serialEffectivity(uSlider, "$HOSTILE", "$HOSTILE", "$HOSTILE")
       lotEffectivity(uSlider, "L", "Los Ä-7", 50)
       lotEffectivity(uSlider, "M", "L-8", 50)"""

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

        "a name is written as the simple instance, unchanged".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "names.kstep.kts", effectivityScript("effectivity(uPlate, \"E-1\")"))
            val added = export(model).lines() - export(model, emptyList()).lines().toSet()
            added.single() shouldMatch Regex("""#\d+=PRODUCT_DEFINITION_EFFECTIVITY\('E-1',#\d+\);""")
        }

        "dated, serial and lot come back, with the same geometry and a clean --validate".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "ranges.kstep.kts", effectivityScript(RANGES))
            val text = export(model)
            text.startsWith(bodyOf(export(model, emptyList()))) shouldBe true
            // fixed expectations: the reader alone would not notice an order that writer and reader share
            text shouldContain "CALENDAR_DATE(2027,31,12)"
            text shouldContain "CALENDAR_DATE(2026,1,3)"
            text shouldContain "COUNT_MEASURE(50.)"
            text shouldContain "CONTEXT_DEPENDENT_UNIT("
            val read = importedFrom(text)
            val plate = read.component("U-PLATE").effectivity!!
            plate.state shouldBe ImportedEffectivityState.READ
            plate.ids shouldBe listOf("E-1")
            plate.ranges.map { it.id to it.range } shouldBe
                listOf(
                    "D für Öffnung" to
                        EffectivityRange.Dates(LocalDate.of(2026, 3, 1), LocalDate.of(2027, 12, 31)),
                    "U" to EffectivityRange.Dates(null, LocalDate.of(2027, 12, 31)),
                    "S" to EffectivityRange.SerialNumbers("100", "200"),
                )
            val slider = read.component("U-SLIDER").effectivity!!
            slider.ids.shouldBeEmpty()
            slider.ranges.map { it.id to it.range } shouldBe
                listOf(
                    HOSTILE to EffectivityRange.SerialNumbers(HOSTILE, HOSTILE),
                    "L" to EffectivityRange.Lot("Los Ä-7", 50),
                    "M" to EffectivityRange.Lot("L-8", 50),
                )
            slider.ranges.last().lotUnit shouldBe "each"
            read.effectivities!!.status shouldBe EffectivityReadStatus.READ
            read.effectivities!!.notEvaluated shouldBe 0
            read.effectivities!!.unrecognised shouldBe 0
            // OCCT reports the complex instances as unknown; structure and volumes stay
            shape(read) shouldBe shape(importedFrom(export(model, emptyList())))
            StepImportValidation
                .validate(text.toByteArray(Charsets.UTF_8))
                .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                .clean shouldBe true
            ConfigurationManagementRules.violations(instancesOf(text)).shouldBeEmpty()
        }

        "ranges go with status, sequence, colour, PMI, validation properties, kinematics and configuration".config(
            enabled = available,
            timeout = limit,
        ) {
            val configuration =
                """val family = productConcept("PC", "Family", "home")
                   configurationItem(family, "CI", "N", listOf(plate, slider))"""
            val model =
                modelOf(workDir, "all-ranges.kstep.kts", effectivityScript("$RANGES\n$configuration", EXTRAS))
            val without = export(model, emptyList(), validationProperties = true, kinematics = true)
            val all = export(model, validationProperties = true, kinematics = true)
            val read = importedFrom(all)
            val old = importedFrom(without)
            shape(read) shouldBe shape(old)
            read
                .component("U-PLATE")
                .effectivity!!
                .ranges.size shouldBe 3
            read
                .component("U-SLIDER")
                .effectivity!!
                .ranges.size shouldBe 3
            read.component("U-SLIDER").color shouldBe old.component("U-SLIDER").color
            ConfigurationManagementRules.violations(instancesOf(all)).shouldBeEmpty()
        }

        "a manipulated range is never read as written".config(enabled = available, timeout = limit) {
            val calls =
                """datedEffectivity(uPlate, "D", from = "2026-03-01", until = "2027-12-31")
                   lotEffectivity(uSlider, "L", "L-7", 50)"""
            val text = export(modelOf(workDir, "range-tamper.kstep.kts", effectivityScript(calls)))
            val written = importedFrom(text)
            val dated = text.lines().single { "DATED_EFFECTIVITY(" in it }
            val lot = text.lines().single { "LOT_EFFECTIVITY(" in it }
            val end = text.lines().single { "CALENDAR_DATE(2027,31,12)" in it }
            val measure = text.lines().single { "COUNT_MEASURE(50.)" in it }
            val refs = Regex("DATED_EFFECTIVITY\\((#\\d+),(#\\d+)\\)").find(dated)!!.destructured
            val (first, second) = refs
            val product =
                text
                    .lines()
                    .first { "=PRODUCT(" in it }
                    .substringBefore("=")
            val cases =
                mapOf(
                    "dates swapped" to (dated to dated.replace("($first,$second)", "($second,$first)")),
                    "date gone" to (dated to dated.replace(first, "#999999")),
                    "31 February" to (end to end.replace("2027,31,12", "2027,31,2")),
                    "part removed" to (dated to dated.replace(Regex("PRODUCT_DEFINITION_EFFECTIVITY\\(#\\d+\\)"), "")),
                    "kind renamed" to (dated to dated.replace("DATED_EFFECTIVITY(", "OTHER_EFFECTIVITY(")),
                    "negative size" to (measure to measure.replace("COUNT_MEASURE(50.)", "COUNT_MEASURE(-50.)")),
                    "usage bent" to
                        (
                            lot to
                                lot.replace(
                                    Regex("PRODUCT_DEFINITION_EFFECTIVITY\\(#\\d+\\)"),
                                    "PRODUCT_DEFINITION_EFFECTIVITY($product)",
                                )
                        ),
                )
            for ((name, change) in cases) {
                val (line, changed) = change
                withClue(name) {
                    (changed == line) shouldBe false
                    val result = StepImporter.read(text.replace(line, changed).toByteArray(Charsets.UTF_8))
                    if (result is StepImportResult.Success) {
                        val component = if (name in setOf("negative size", "usage bent")) "U-SLIDER" else "U-PLATE"
                        val found = result.model.component(component).effectivity
                        val same =
                            found?.state == ImportedEffectivityState.READ &&
                                found.ranges.map { it.id to it.range } ==
                                written
                                    .component(component)
                                    .effectivity!!
                                    .ranges
                                    .map { it.id to it.range }
                        same shouldBe false
                    }
                }
            }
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
            refused(UsageEffectivity(usage, "Zq7", EffectivityRange.Dates(null, null)))
            refused(UsageEffectivity(usage, "Zq7", EffectivityRange.Dates(LocalDate.of(1581, 1, 1), null)))
            refused(UsageEffectivity(usage, "Zq7", EffectivityRange.SerialNumbers("10", "9")))
            refused(UsageEffectivity(usage, "Zq7", EffectivityRange.Lot("Zq7", 0)))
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
            slider["ranges"] shouldBe null
        }

        "kstep import reports the ranges in text and JSON".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            val calls =
                """effectivity(uPlate, "E-1")
                   datedEffectivity(uPlate, "E-2", from = "2026-03-01", until = "2027-12-31")
                   serialEffectivity(uPlate, "E-3", "100", "200")
                   lotEffectivity(uPlate, "E-4", "L-7", 50)"""
            File(workDir, "cli-ranges.kstep.kts").writeText(effectivityScript(calls))
            runner.run("export", "cli-ranges.kstep.kts", "--out", "cli-ranges.step").exitCode shouldBe 0
            val text = runner.run("import", "cli-ranges.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain
                "effectivity E-1, E-2 (from 2026-03-01 until 2027-12-31), E-3 (serial numbers 100 to 200), " +
                "E-4 (lot L-7, 50 each) (stated in the file)"
            val result = runner.run("import", "cli-ranges.step", "--output", "json")
            result.exitCode shouldBe 0
            val plate =
                Json
                    .parseToJsonElement(result.stdout.trim())
                    .jsonObject["assemblies"]!!
                    .jsonArray
                    .flatMap { it.jsonObject["components"]!!.jsonArray }
                    .map { it.jsonObject }
                    .single { it["name"]!!.jsonPrimitive.content == "U-PLATE" }["effectivity"]!!
                    .jsonObject
            plate["ids"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("E-1")
            plate["ranges"]!!.jsonArray.map { it.jsonObject["kind"]!!.jsonPrimitive.content } shouldBe
                listOf("dates", "serial", "lot")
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
            val written = instancesOf(export(model))
            ConfigurationManagementRules.violations(written).shouldBeEmpty()
            val findings = checker.check(written) { it > lastOld }.findings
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
                val checker = Part21SchemaChecker(schema)
                val model = modelOf(workDir, "schema.kstep.kts", effectivityScript(RANGES))
                val lastOld = instancesOf(export(model, emptyList())).maxOf { it.id }
                val all = instancesOf(export(model))
                val result = checker.check(all) { it > lastOld }
                result.findings.shouldBeEmpty()
                result.uncheckedTypes.shouldBeEmpty()
                result.checked shouldBe all.count { it.id > lastOld }

                // counter test: a part with one argument less must be noticed
                val broken =
                    all.map { instance ->
                        if (instance is Part21ComplexInstance) {
                            val parts =
                                instance.parts.map {
                                    if (it.entityName ==
                                        "DATED_EFFECTIVITY"
                                    ) {
                                        it.copy(args = it.args.dropLast(1))
                                    } else {
                                        it
                                    }
                                }
                            Part21ComplexInstance(instance.id, parts)
                        } else {
                            instance
                        }
                    }
                checker.check(broken) { it > lastOld }.findings.size shouldNotBe 0
            }
        }
    })
