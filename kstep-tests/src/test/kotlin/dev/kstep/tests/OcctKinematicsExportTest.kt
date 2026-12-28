package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.KinematicsReadStatus
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImporter
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.step21.Part21ComplexInstance
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
import io.github.oshai.kotlinlogging.KotlinLogging
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.doubles.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import java.io.File
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val logger = KotlinLogging.logger {}

private const val EXAMPLE = "linear-axis-assembly.kstep.kts"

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
    kinematics: Boolean,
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
    )

private fun instances(text: String): List<Part21EntityInstance> =
    Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT).instances

private fun names(instance: Part21EntityInstance): List<String> =
    when (instance) {
        is Part21SimpleInstance -> listOf(instance.entityName)
        is Part21ComplexInstance -> instance.parts.map { it.entityName }
    }

private fun count(
    all: List<Part21EntityInstance>,
    entity: String,
): Int = all.count { entity in names(it) }

// Changes one pair of a written file: a one-sided range, a gear pair and a cylindrical pair.
private fun variants(all: List<Part21EntityInstance>): Map<String, List<Part21EntityInstance>> {
    fun change(
        entity: String,
        transform: (Part21SimpleInstance) -> Part21SimpleInstance,
    ) = all.map { if (it is Part21SimpleInstance && it.entityName == entity) transform(it) else it }

    fun number(value: String) = Part21Value.Num(value)

    val head = 6
    val result = LinkedHashMap<String, List<Part21EntityInstance>>()
    if (all.any { it is Part21SimpleInstance && it.entityName == "PRISMATIC_PAIR_WITH_RANGE" }) {
        result["one-sided range"] =
            change("PRISMATIC_PAIR_WITH_RANGE") {
                it.copy(
                    args =
                        it.args.dropLast(2) + Part21Value.Unset + it.args.last(),
                )
            }
        result["gear pair"] =
            change("PRISMATIC_PAIR_WITH_RANGE") {
                it.copy(
                    entityName = "GEAR_PAIR",
                    args = it.args.take(head) + listOf("10.", "20.", "0.", "0.", "2.").map(::number),
                )
            }
        result["cylindrical pair"] =
            change("PRISMATIC_PAIR_WITH_RANGE") {
                it.copy(entityName = "CYLINDRICAL_PAIR", args = it.args.take(head) + List(6) { Part21Value.Derived })
            }
    }
    return result
}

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

/** `kstep export --kinematics` with real geometry (ADR-0221). */
class OcctKinematicsExportTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-kinematics-occt").toFile().canonicalFile
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        val example =
            OcctKinematicsExportTest::class.java
                .getResource("/examples/$EXAMPLE")!!
                .readText()
                .replace("\r\n", "\n")

        afterSpec { workDir.deleteRecursively() }

        "without the flag the file is the one without a mechanism, with it that file is a prefix"
            .config(enabled = available, timeout = limit) {
                val start = example.indexOf("    // --- mechanism ---")
                val end = example.indexOf("    // --- intended contacts")
                val noMechanism = example.removeRange(start, end)
                val model = evaluate(workDir, "with.kstep.kts", example)
                val plainModel = evaluate(workDir, "without.kstep.kts", noMechanism)
                plainModel.mechanisms.shouldBeEmpty()

                val without = export(model, kinematics = false)
                without shouldBe export(plainModel, kinematics = false)
                val with = export(model, kinematics = true)
                with shouldNotBe without
                with.startsWith(body(without)) shouldBe true

                val all = instances(with)
                count(all, "KINEMATIC_LINK") shouldBe 3
                count(all, "SCREW_PAIR") shouldBe 1
                count(all, "PRISMATIC_PAIR_WITH_RANGE") shouldBe 1
                count(all, "REVOLUTE_PAIR_WITH_RANGE") shouldBe 1
                count(all, "PAIR_REPRESENTATION_RELATIONSHIP") shouldBe 3
                count(all, "KINEMATIC_LINK_REPRESENTATION_ASSOCIATION") shouldBe 11
                count(all, "CONTEXT_DEPENDENT_KINEMATIC_LINK_REPRESENTATION") shouldBe 11
            }

        "a reader sees the same parts, volumes, topology and placements with and without kinematics"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "reimport.kstep.kts", example)
                val without = imported(export(model, kinematics = false))
                val with = imported(export(model, kinematics = true))
                structureOf(with) shouldBe structureOf(without)
                with.stats.freeRootCount shouldBe without.stats.freeRootCount
                without.stats.unknownEntityTypes.shouldBeEmpty()
                // known: OCCT does not know this complex instance with a transformation
                with.stats.unknownEntityTypes
                    .map { it.trim() }
                    .toSet() shouldBe
                    setOf("KINEMATIC_LINK_REPRESENTATION_ASSOCIATION")
                with.stats.unknownEntityCount shouldBe 11

                // kSTEP's own reader (ADR-0224)
                without.kinematics!!.status shouldBe KinematicsReadStatus.NONE
                val kinematics = with.kinematics!!
                kinematics.status shouldBe KinematicsReadStatus.READ
                kinematics.unrecognised shouldBe 0
                val mechanism = kinematics.mechanisms.single()
                mechanism.name shouldBe "X axis"
                mechanism.links.map { it.name } shouldContainExactlyInAnyOrder
                    model.mechanisms
                        .single()
                        .links
                        .map { it.name }
                mechanism.links.sumOf { it.components.size } shouldBe 11
                mechanism.links
                    .single { it.isGround }
                    .components.size shouldBe 8
                mechanism.joints.size shouldBe 3
                for ((joint, read) in model.mechanisms
                    .single()
                    .joints
                    .zip(mechanism.joints)) {
                    read.status shouldBe KinematicsReadStatus.READ
                    read.name shouldBe joint.id
                    read.kind shouldBe joint.kind
                    mechanism.links[read.fromLink!!].name shouldBe joint.from.name
                    mechanism.links[read.toLink!!].name shouldBe joint.to.name
                    (read.at!! - joint.at).norm() shouldBeLessThan 1e-6
                    (read.axis!! - joint.axis).norm() shouldBeLessThan 1e-9
                    read.pitchMm shouldBe joint.pitchMm
                    val range = joint.range
                    if (range == null) {
                        read.lower shouldBe null
                        read.upper shouldBe null
                    } else {
                        read.lower!! shouldBe (range.start plusOrMinus 1e-9)
                        read.upper!! shouldBe (range.endInclusive plusOrMinus 1e-9)
                    }
                }
                with.warnings.filter { it.startsWith("kinematics") }.shouldBeEmpty()
            }

        "a mechanism of a sub-assembly works beside instance colour and PMI".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = evaluate(workDir, "nested.kstep.kts", NESTED)
            val without = export(model, kinematics = false)
            val with = export(model, kinematics = true)
            with.startsWith(body(without)) shouldBe true
            count(instances(with), "KINEMATIC_LINK_REPRESENTATION_ASSOCIATION") shouldBe 2
            count(instances(with), "STYLED_ITEM") shouldBe count(instances(without), "STYLED_ITEM")
            Ap242Pmi.read(with) shouldBe Ap242Pmi.read(without)
            val reimported = imported(with)
            structureOf(reimported) shouldBe structureOf(imported(without))
            val kinematics = reimported.kinematics!!
            kinematics.status shouldBe KinematicsReadStatus.READ
            val mechanism = kinematics.mechanisms.single()
            mechanism.assembly shouldBe "UNIT"
            val slide = mechanism.joints.single()
            slide.lower shouldBe 0.0
            slide.upper shouldBe 20.0
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped. The schema is
        // not part of this repository.
        if (schemaPath.isNotEmpty()) {
            "every instance of the kinematic block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema =
                    ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val checker = Part21SchemaChecker(schema)
                for ((name, text) in listOf("linear" to example, "nested" to NESTED)) {
                    val model = evaluate(workDir, "schema-$name.kstep.kts", text)
                    val lastOld = instances(export(model, kinematics = false)).maxOf { it.id }
                    val all = instances(export(model, kinematics = true))
                    val block = checker.check(all) { it > lastOld }
                    logger.info {
                        "$name: kinematic block ${block.checked} instances, ${block.findings.size} findings, " +
                            "unchecked ${block.uncheckedTypes}"
                    }
                    block.findings.shouldBeEmpty()
                    block.checked shouldBe all.count { it.id > lastOld }

                    val whole = checker.check(all)
                    logger.info {
                        "$name: whole file ${whole.checked} instances, ${whole.findings.size} findings " +
                            "(${whole.findings.map { "${it.entity}: ${it.message}" }.distinct().take(20)}), " +
                            "unchecked ${whole.uncheckedTypes}"
                    }

                    // counter test: the checker must notice one missing argument
                    val broken =
                        all.map {
                            if (it is Part21SimpleInstance && it.entityName == "KINEMATIC_JOINT") {
                                it.copy(args = it.args.dropLast(1))
                            } else {
                                it
                            }
                        }
                    checker.check(broken) { it > lastOld }.findings.size shouldNotBe 0

                    // the variants the reader tests build by hand have to fit the schema too (ADR-0224)
                    for ((variant, changed) in variants(all)) {
                        val findings = checker.check(changed) { it > lastOld }.findings
                        logger.info { "$name, $variant: ${findings.size} findings" }
                        findings.shouldBeEmpty()
                    }
                }
            }
        }
    })
