package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.ImportedValidationProperties
import dev.kstep.shape.importer.PartValidation
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.importer.ValidationStatus
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.validation.KStepExchangeCodes
import dev.kstep.shape.validation.ValidationPropertyException
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import io.github.oshai.kotlinlogging.KotlinLogging
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldContain
import java.io.File
import java.nio.file.Files
import kotlin.math.PI
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger {}

private val PREAMBLE =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(id + "-F") { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    """.trimIndent()

// A box, a plate with a through hole and a cube with a blind hole.
private val SOLIDS =
    PREAMBLE + "\n" +
        """
        val box = part("BOX")
        val plate = part("PLATE")
        val hollow = part("HOLLOW")
        stepFile(fileName = "solids.step", timestamp = "2026-01-01T00:00:00") {
            roots(box, plate, hollow)
            shape(box, OcctKernel.makeBox(40.0, 30.0, 10.0))
            shape(plate, OcctKernel.hole(OcctKernel.makeBox(40.0, 40.0, 10.0), diameter = 8.0, depth = 10.0, x = 20.0, y = 20.0, z = 10.0))
            shape(hollow, OcctKernel.hole(OcctKernel.makeBox(20.0, 20.0, 20.0), diameter = 8.0, depth = 10.0, x = 10.0, y = 10.0, z = 20.0))
        }
        """.trimIndent()

// A part that is only a sketch, beside a solid.
private val NO_SOLID =
    PREAMBLE + "\n" +
        """
        val solid = part("BOX")
        stepFile(fileName = "no-solid.step") {
            root(solid)
            shape(solid, OcctKernel.makeBsplineSurface(listOf(listOf(Point3(0.0, 0.0, 0.0), Point3(0.0, 10.0, 0.0)), listOf(Point3(10.0, 0.0, 0.0), Point3(10.0, 10.0, 1.0))), 1, 1))
        }
        """.trimIndent()

// A mechanism inside a sub-assembly that is itself used by the top assembly, with a part that has PMI and an instance
// colour.
private val NESTED =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun part(id: String): ProductDefinition {
        val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(id + "-F") { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    val top = part("TOP")
    val unit = part("UNIT")
    val plate = part("PLATE")
    val slider = part("SLIDER")
    fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
        nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow()
    stepFile(fileName = "nested.step", timestamp = "2026-01-01T00:00:00") {
        val uUnit = usage("U-UNIT", top, unit)
        val uPlate = usage("U-PLATE", unit, plate)
        val uSlider = usage("U-SLIDER", unit, slider)
        roots(uUnit, uPlate, uSlider)
        shape(plate, OcctKernel.makeBox(40.0, 30.0, 10.0))
        shape(slider, OcctKernel.makeBox(10.0, 10.0, 10.0))
        pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
        styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
        place(uSlider, translation = vec(0.0, 0.0, 10.0))
        place(uUnit, translation = vec(5.0, 6.0, 7.0))
        mechanism(of = unit, name = "slide unit") {
            val g = ground(uPlate)
            val c = link("slider", uSlider)
            prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
        }
    }
    """.trimIndent()

private fun evaluate(
    directory: File,
    name: String,
    text: String,
): KStepModel {
    val script = File(directory, name).apply { writeText(text) }
    val outcome = KStepScriptHost.eval(script)
    check(outcome is KStepScriptOutcome.Success) { "script failed: $outcome" }
    return outcome.model
}

private fun export(
    model: KStepModel,
    validationProperties: Boolean,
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
    )

private fun instances(text: String): List<Part21EntityInstance> =
    Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT).instances

// Everything before the final ENDSEC of the data section.
private fun body(text: String): String = text.substring(0, text.lastIndexOf("ENDSEC;"))

private fun imported(text: String): ImportedStepModel {
    val result = StepImporter.read(text.toByteArray(Charsets.UTF_8))
    check(result is StepImportResult.Success) { "import failed: $result" }
    return result.model
}

private fun structureOf(model: ImportedStepModel): List<String> {
    val parts =
        model.parts.map { "${it.name} ${it.volume} ${it.topology} ${it.boundingBox}" }
    val occurrences =
        model.occurrences.map { "${it.path} ${it.partIndex} ${it.global.matrix.toList()} ${it.boundingBox}" }
    return parts + occurrences + "${model.totals.occurrenceCount} ${model.totals.volume}"
}

private fun checked(text: String): ImportedValidationProperties = imported(text).validationProperties!!

private fun ImportedStepModel.validationOf(name: String): PartValidation =
    validationProperties!!.parts.single { parts[it.partIndex].name == name }

private val VOLUME = Regex("VOLUME_MEASURE\\(([^)]*)\\)")
private val CENTRE = Regex("CARTESIAN_POINT\\('centre point',\\(([^,]*),")

// One statement of a box of 20 x 30 x 40 mm (the file m-box.step is in metres), in the given unit.
private fun appended(
    prefix: String,
    volume: String,
    area: String,
    centroid: String,
): String {
    val fixture =
        OcctValidationPropertiesTest::class.java.getResource("/import/m-box.step")!!.readText()
    val block =
        "#900=(LENGTH_UNIT() NAMED_UNIT(*) SI_UNIT($prefix,.METRE.));\n" +
            "#901=DERIVED_UNIT_ELEMENT(#900,3.);\n#902=DERIVED_UNIT((#901));\n" +
            "#903=DERIVED_UNIT_ELEMENT(#900,2.);\n#904=DERIVED_UNIT((#903));\n" +
            "#910=MEASURE_REPRESENTATION_ITEM('volume measure',VOLUME_MEASURE($volume),#902);\n" +
            "#911=REPRESENTATION('volume',(#910),#351);\n" +
            "#912=PROPERTY_DEFINITION('geometric validation property','volume',#356);\n" +
            "#913=PROPERTY_DEFINITION_REPRESENTATION(#912,#911);\n" +
            "#920=MEASURE_REPRESENTATION_ITEM('surface area measure',AREA_MEASURE($area),#904);\n" +
            "#921=REPRESENTATION('surface area',(#920),#351);\n" +
            "#922=PROPERTY_DEFINITION('geometric validation property','surface area',#356);\n" +
            "#923=PROPERTY_DEFINITION_REPRESENTATION(#922,#921);\n" +
            "#930=CARTESIAN_POINT('centre point',($centroid));\n" +
            "#931=REPRESENTATION('centroid',(#930),#351);\n" +
            "#932=PROPERTY_DEFINITION('geometric validation property','centroid',#356);\n" +
            "#933=PROPERTY_DEFINITION_REPRESENTATION(#932,#931);\n"
    return body(fixture) + block + fixture.substring(fixture.lastIndexOf("ENDSEC;"))
}

/** Geometric validation properties with real geometry (ADR-0223). */
class OcctValidationPropertiesTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-gvp-occt").toFile().canonicalFile
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()

        afterSpec { workDir.deleteRecursively() }

        "without the flag the file is unchanged, with it that file is a prefix and every value passes"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "solids.kstep.kts", SOLIDS)
                val without = export(model, validationProperties = false)
                without shouldBe
                    Ap242ShapeExporter.export(model.header, model.roots, model.shapes, model.placements)
                val with = export(model, validationProperties = true)
                with shouldNotBe without
                with.startsWith(body(without)) shouldBe true

                val read = imported(with)
                structureOf(read) shouldBe structureOf(imported(without))
                read.stats.unknownEntityTypes.shouldBeEmpty()
                read.validationProperties!!.status shouldBe ValidationStatus.PASSED
                read.validationProperties!!.parts.size shouldBe 3
                checked(without).status shouldBe ValidationStatus.UNCHECKED
                checked(without).parts.shouldBeEmpty()

                val expected =
                    mapOf(
                        "BOX" to Triple(12000.0, 3800.0, listOf(20.0, 15.0, 5.0)),
                        "PLATE" to Triple(16000.0 - 160.0 * PI, 4800.0 + 48.0 * PI, listOf(20.0, 20.0, 5.0)),
                        "HOLLOW" to
                            Triple(
                                8000.0 - 160.0 * PI,
                                2400.0 + 80.0 * PI,
                                listOf(10.0, 10.0, (80000.0 - 2400.0 * PI) / (8000.0 - 160.0 * PI)),
                            ),
                    )
                for ((name, values) in expected) {
                    withClue(name) {
                        val part = read.validationOf(name)
                        part.volume.stated!! shouldBe (values.first plusOrMinus 1e-3)
                        part.area.stated!! shouldBe (values.second plusOrMinus 1e-3)
                        val point = part.centroid.stated!!
                        point.x shouldBe (values.third[0] plusOrMinus 1e-6)
                        point.y shouldBe (values.third[1] plusOrMinus 1e-6)
                        point.z shouldBe (values.third[2] plusOrMinus 1e-6)
                    }
                }
            }

        "a changed volume or centroid is a deviation, a removed block is unchecked"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "changed.kstep.kts", SOLIDS)
                val with = export(model, validationProperties = true)

                val volume = VOLUME.find(with)!!.groups[1]!!
                val moreVolume =
                    with.replaceRange(volume.range, (volume.value.toDouble() * 1.01).toString())
                checked(moreVolume).status shouldBe ValidationStatus.DEVIATION
                checked(moreVolume).parts.count { it.volume.status == ValidationStatus.DEVIATION } shouldBe 1

                val x = CENTRE.find(with)!!.groups[1]!!
                val moved = with.replaceRange(x.range, (x.value.toDouble() + 1.0).toString())
                checked(moved).status shouldBe ValidationStatus.DEVIATION
                checked(moved).parts.count { it.centroid.status == ValidationStatus.DEVIATION } shouldBe 1

                val removed =
                    with
                        .lines()
                        .filterNot { "geometric validation property" in it }
                        .joinToString("\n")
                checked(removed).status shouldBe ValidationStatus.UNCHECKED
            }

        "values in metres, square metres and cubic metres are converted to millimetres"
            .config(enabled = available, timeout = limit) {
                val metres = checked(appended("$", "24000.", "5200.", "10.,15.,20."))
                withClue(metres.toString()) { metres.status shouldBe ValidationStatus.PASSED }
                val wrong = checked(appended(".MILLI.", "24000.", "5200.", "10.,15.,20."))
                wrong.status shouldBe ValidationStatus.DEVIATION
            }

        "a file written by OCCT's own writer passes".config(enabled = available, timeout = limit) {
            val text = OcctValidationPropertiesTest::class.java.getResource("/import/validation-props-occt.step")!!
            val result = checked(text.readText())
            withClue(result.toString()) {
                result.status shouldBe ValidationStatus.PASSED
                result.parts.size shouldBe 1
                result.parts
                    .single()
                    .volume.stated!! shouldBe (13000.0 plusOrMinus 1e-6)
                result.notEvaluated shouldBe 0
            }
        }

        "a part without a solid is refused".config(enabled = available, timeout = limit) {
            val model = evaluate(workDir, "nosolid.kstep.kts", NO_SOLID)
            shouldThrow<ValidationPropertyException> {
                export(model, validationProperties = true)
            }.code shouldBe KStepExchangeCodes.NOT_EXPORTABLE
        }

        "validation properties go with PMI, instance colour and kinematics".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = evaluate(workDir, "nested.kstep.kts", NESTED)
            val without = export(model, validationProperties = false)
            val with = export(model, validationProperties = true)
            with.startsWith(body(without)) shouldBe true
            Ap242Pmi.read(with) shouldBe Ap242Pmi.read(without)
            val both = export(model, validationProperties = true, kinematics = true)
            both.startsWith(body(with)) shouldBe true
            structureOf(imported(both)) shouldBe structureOf(imported(without))
            checked(both).status shouldBe ValidationStatus.PASSED
            checked(both).parts.size shouldBe 2
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        if (schemaPath.isNotEmpty()) {
            "every instance of the validation property block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val checker = Part21SchemaChecker(schema)
                val model = evaluate(workDir, "schema-solids.kstep.kts", SOLIDS)
                val lastOld = instances(export(model, validationProperties = false)).maxOf { it.id }
                val all = instances(export(model, validationProperties = true))
                val block = checker.check(all) { it > lastOld }
                logger.info {
                    "validation block ${block.checked} instances, ${block.findings.size} findings, " +
                        "unchecked ${block.uncheckedTypes}"
                }
                block.findings.shouldBeEmpty()
                block.checked shouldBe all.count { it.id > lastOld }

                // counter test: the checker must notice one missing argument
                val broken =
                    all.map {
                        if (it is Part21SimpleInstance && it.entityName == "MEASURE_REPRESENTATION_ITEM") {
                            it.copy(args = it.args.dropLast(1))
                        } else {
                            it
                        }
                    }
                val findings = checker.check(broken) { it > lastOld }.findings
                findings.size shouldNotBe 0
                findings.first().entity shouldContain "MEASURE"
            }
        }
    })
