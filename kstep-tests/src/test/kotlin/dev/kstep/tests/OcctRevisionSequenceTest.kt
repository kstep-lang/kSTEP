package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.StandardValueFiles
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.RevisionSequence
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedSequenceState
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.StepImportResult
import dev.kstep.shape.importer.StepImportValidation
import dev.kstep.shape.importer.StepImporter
import dev.kstep.step21.Part21EntityInstance
import dev.kstep.step21.Part21ReadMode
import dev.kstep.step21.Part21Reader
import dev.kstep.step21.Part21SimpleInstance
import dev.kstep.step21.Part21Value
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

private const val RELATIONSHIP = "PRODUCT_DEFINITION_FORMATION_RELATIONSHIP"

// an apostrophe before `)` (ADR-0233) and text that looks like Part 21
private const val HOSTILE_TEXT = "a');#999999=X('"

private fun twoParts(
    first: String,
    second: String = "",
    firstName: String = "a",
    secondName: String = "b",
) = """
    stepFile(fileName = "s.step", timestamp = "2026-01-01T00:00:00") {
        part("A", "$firstName") { $first
            result(OcctKernel.makeBox(40.0, 30.0, 10.0)) }
        part("B", "$secondName") { $second
            result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
    }
    """.trimIndent()

private const val THREE =
    """revision("C", replaces = "B")
       earlierRevision("A")
       earlierRevision("B", "dickerer Flansch für Öffnung", replaces = "A")"""

private const val HOSTILE_SEQUENCE =
    """revision("C", replaces = "$HOSTILE_TEXT")
       earlierRevision("$HOSTILE_TEXT", "$HOSTILE_TEXT")"""

private fun evaluate(
    directory: File,
    name: String,
    text: String,
): KStepModel {
    val outcome = KStepScriptHost.eval(File(directory, name).apply { writeText(text) })
    check(outcome is KStepScriptOutcome.Success) { "script failed: $outcome" }
    return outcome.model
}

private fun export(
    model: KStepModel,
    sequences: List<RevisionSequence> = model.revisionSequences,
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
        sequences,
    )

private fun instances(text: String): List<Part21EntityInstance> =
    Part21Reader.readRawDocument(text, Part21ReadMode.TOLERANT).instances

private fun body(text: String): String = text.substring(0, text.lastIndexOf("ENDSEC;"))

private fun imported(text: String): ImportedStepModel {
    val result = StepImporter.read(text.toByteArray(Charsets.UTF_8))
    check(result is StepImportResult.Success) { "import failed: $result" }
    return result.model
}

private fun structureOf(model: ImportedStepModel): List<String> =
    model.parts.map { "${it.name} ${it.volume} ${it.topology} ${it.boundingBox}" } +
        "${model.totals.occurrenceCount} ${model.totals.volume}"

private fun ImportedStepModel.revisionOf(name: String) = parts.single { it.name == name }.revision

private fun clean(text: String) =
    StepImportValidation
        .validate(text.toByteArray(Charsets.UTF_8))
        .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
        .clean shouldBe true

/** Earlier revisions and their sequence with real geometry (ADR-0236). */
class OcctRevisionSequenceTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-sequence-occt").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "without earlier revisions nothing changes, with them the old file is a prefix"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "prefix.kstep.kts", twoParts(THREE))
                val plain = evaluate(workDir, "plain.kstep.kts", twoParts("""revision("C")"""))
                plain.revisionSequences.shouldBeEmpty()
                export(model, emptyList()) shouldBe export(plain)
                export(plain) shouldNotContain RELATIONSHIP
                export(model).startsWith(body(export(plain))) shouldBe true
                model.revisionSequences
                    .single()
                    .earlier
                    .map { it.id } shouldBe listOf("B", "A")
                model.parts
                    .first()
                    .revision!!
                    .earlier
                    .map { it.id } shouldBe listOf("B", "A")
                model.revisions
                    .single()
                    .info.earlier.size shouldBe 2
            }

        "the sequence comes back with umlauts and hostile texts, and --validate is clean"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "round.kstep.kts", twoParts(THREE, HOSTILE_SEQUENCE))
                val text = export(model)
                val read = imported(text)
                read.stats.unknownEntityTypes.shouldBeEmpty()
                read.warnings.none { "revision" in it } shouldBe true
                val a = read.revisionOf("a")!!
                a.id shouldBe "C"
                a.sequence.state shouldBe ImportedSequenceState.READ
                a.sequence.laterStated shouldBe false
                a.sequence.earlier.map { it.id to it.description } shouldBe
                    listOf("B" to "dickerer Flansch für Öffnung", "A" to null)
                val b = read.revisionOf("b")!!.sequence
                b.earlier.map { it.id to it.description } shouldBe listOf(HOSTILE_TEXT to HOSTILE_TEXT)
                read.revisions!!.unassigned shouldBe 0
                structureOf(read) shouldBe structureOf(imported(export(model, emptyList())))
                clean(text)
            }

        "a sequence goes with status, approver, colour, PMI, validation properties and kinematics"
            .config(enabled = available, timeout = limit) {
                val script =
                    """
                    stepFile(fileName = "all.step", timestamp = "2026-01-01T00:00:00") {
                        val plate = part("P", "plate") {
                            revision(
                                "B", status = RevisionStatus.APPROVED, replaces = "A",
                                approver = RevisionApprover("E-17", "Example GmbH", "check", lastName = "Mustermann"),
                                approvalDate = "2026-01-15",
                            )
                            earlierRevision("A")
                            result(OcctKernel.makeBox(40.0, 30.0, 10.0))
                        }.productDefinition
                        val slider = part("S", "slider") {
                            result(OcctKernel.makeBox(10.0, 10.0, 10.0))
                        }.productDefinition
                        val app = applicationContext { application = "configuration control" }.getOrThrow()
                        val pc = productContext { name = "e"; frameOfReference = app; disciplineType = "m" }.getOrThrow()
                        val dc = productDefinitionContext { name = "e"; frameOfReference = app; lifeCycleStage = "d" }
                            .getOrThrow()
                        val p = product("T") { name = "top"; frameOfReference = setOf(pc) }.getOrThrow()
                        val f = productDefinitionFormation("T-F") { ofProduct = p }.getOrThrow()
                        val top = productDefinition("T-D") { formation = f; frameOfReference = dc }.getOrThrow()
                        fun usage(id: String, child: ProductDefinition) = nextAssemblyUsageOccurrence(id) {
                            name = id; relatingProductDefinition = top; relatedProductDefinition = child
                        }.getOrThrow()
                        val uPlate = usage("U-P", plate)
                        val uSlider = usage("U-S", slider)
                        roots(uPlate, uSlider)
                        pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
                        styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
                        place(uSlider, translation = vec(0.0, 0.0, 10.0))
                        mechanism(of = top, name = "slide") {
                            val g = ground(uPlate)
                            val c = link("slider", uSlider)
                            prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
                        }
                    }
                    """.trimIndent()
                val model = evaluate(workDir, "all.kstep.kts", script)
                val without = export(model, emptyList(), validationProperties = true, kinematics = true)
                val all = export(model, validationProperties = true, kinematics = true)
                val read = imported(all)
                val old = imported(without)
                read.stats.unknownEntityTypes shouldBe old.stats.unknownEntityTypes
                structureOf(read) shouldBe structureOf(old)
                val revision = read.parts.single { it.name == "plate" }.revision!!
                revision.sequence.earlier.map { it.id } shouldBe listOf("A")
                revision.approver!!.lastName shouldBe "Mustermann"
                clean(all)
            }

        "two parts with the same name keep their own sequences".config(enabled = available, timeout = limit) {
            val model =
                evaluate(
                    workDir,
                    "same-name.kstep.kts",
                    twoParts(THREE, HOSTILE_SEQUENCE, firstName = "x", secondName = "x"),
                )
            export(model) shouldContain RELATIONSHIP
        }

        "a part number stays unique: two revisions of one number are refused (KSTEP-P-011)"
            .config(enabled = available, timeout = limit) {
                val script = twoParts(THREE, HOSTILE_SEQUENCE).replace("part(\"B\"", "part(\"A\"")
                val outcome = KStepScriptHost.eval(File(workDir, "twice.kstep.kts").apply { writeText(script) })
                outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>().code shouldBe
                    KStepPartCodes.DUPLICATE_PART
            }

        "a failed part block leaves neither sequence nor number".config(enabled = available, timeout = limit) {
            val model =
                evaluate(
                    workDir,
                    "failed.kstep.kts",
                    """
                    stepFile(fileName = "f.step") {
                        try {
                            part("A", "x") { revision("B"); earlierRevision("A")
                                result(OcctKernel.makeBox(1.0, 1.0, 1.0)) }
                        } catch (e: Exception) {
                        }
                        part("A", "a") { result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
                    }
                    """.trimIndent(),
                )
            model.revisionSequences.shouldBeEmpty()
            model.revisions.shouldBeEmpty()
        }

        "a manipulated file is never read as the written sequence".config(enabled = available, timeout = limit) {
            val text = export(evaluate(workDir, "tamper.kstep.kts", twoParts(THREE)))
            val all = instances(text).filterIsInstance<Part21SimpleInstance>()
            val links = all.filter { it.entityName == RELATIONSHIP }
            val ends = links.map { link -> link.args.drop(3).map { (it as Part21Value.Ref).id } }
            val (earlierB, current) = ends.first()
            val (earlierA, _) = ends.last()
            val other = all.filter { it.entityName == "PRODUCT_DEFINITION_FORMATION" }.map { it.id }
            val foreign = other.first { it !in listOf(earlierA, earlierB, current) }

            fun appended(line: String) = body(text) + line + "\n" + text.substring(text.lastIndexOf("ENDSEC;"))

            fun link(
                from: Int,
                to: Int,
            ) = "#9001=$RELATIONSHIP('9','sequence','',#$from,#$to);"

            val cases =
                mapOf(
                    "swapped ends" to text.replace(",#$earlierB,#$current)", ",#$current,#$earlierB)"),
                    "cycle" to appended(link(current, earlierA)),
                    "foreign formation" to text.replace(",#$earlierB,#$current)", ",#$foreign,#$current)"),
                    "reference removed" to text.replace(",#$earlierB,#$current)", ",#999999,#$current)"),
                )
            for ((name, changed) in cases) {
                withClue(name) {
                    val sequence = imported(changed).revisionOf("a")!!.sequence
                    (
                        sequence.state == ImportedSequenceState.READ &&
                            sequence.earlier.map { it.id } == listOf("B", "A")
                    ) shouldBe false
                }
            }
            imported(cases.getValue("swapped ends")).revisionOf("a")!!.sequence.laterStated shouldBe true
        }

        "a direct call that cannot be written is refused without the value".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = evaluate(workDir, "direct.kstep.kts", twoParts("""revision("B")"""))
            val definition = model.shapes.first().productDefinition
            val foreign =
                evaluate(workDir, "foreign.kstep.kts", twoParts("")).shapes.first().productDefinition

            fun refused(
                of: ProductDefinition,
                vararg earlier: EarlierRevision,
            ): String {
                val failure =
                    shouldThrow<ShapeExportException> {
                        export(model, listOf(RevisionSequence(of, earlier.toList())))
                    }
                failure.message!! shouldNotContain "Zq7"
                return failure.message!!
            }
            refused(foreign, EarlierRevision("Zq7")) shouldContain "not reachable"
            refused(definition, EarlierRevision("Zq7".repeat(100))) shouldContain "does not read back"
            refused(definition, EarlierRevision("Zq7\u0007")) shouldContain "does not read back"
            refused(definition, EarlierRevision("Zq7", "")) shouldContain "does not read back"
            refused(definition, EarlierRevision("A-F")) shouldContain "does not read back"

            // a second formation of the same product in the model
            val raw =
                evaluate(
                    workDir,
                    "raw-two.kstep.kts",
                    """
                    val app = applicationContext { application = "configuration control" }.getOrThrow()
                    val pc = productContext { name = "e"; frameOfReference = app; disciplineType = "m" }.getOrThrow()
                    val dc = productDefinitionContext { name = "e"; frameOfReference = app; lifeCycleStage = "d" }
                        .getOrThrow()
                    val p = product("A") { name = "a"; frameOfReference = setOf(pc) }.getOrThrow()
                    fun def(id: String, revision: String) = productDefinition(id) {
                        formation = productDefinitionFormation(revision) { ofProduct = p }.getOrThrow()
                        frameOfReference = dc
                    }.getOrThrow()
                    stepFile(fileName = "r.step") {
                        val one = def("D1", "B")
                        roots(one, def("D2", "Q"))
                        shape(one, OcctKernel.makeBox(1.0, 1.0, 1.0))
                    }
                    """.trimIndent(),
                )
            val failure =
                shouldThrow<ShapeExportException> {
                    export(
                        raw,
                        listOf(RevisionSequence(raw.shapes.first().productDefinition, listOf(EarlierRevision("Zq7")))),
                    )
                }
            failure.message!! shouldContain "another formation"
            failure.message!! shouldNotContain "Zq7"
        }

        "a value of a values file is withheld in the part summary, not in the sequence"
            .config(enabled = available, timeout = limit) {
                File(workDir, SKELETON_FILE).writeText(skeletonJson())
                val values = tempValuesFile()
                try {
                    val script =
                        "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" +
                            "val d = ${skeletonCall()}.value\n" +
                            "part(\"A\", \"a\") { revision(\"B\", replaces = \"R \$d\")\n" +
                            "earlierRevision(\"R \$d\", \"hole \$d\")\n" +
                            "result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }\n}\n"
                    val outcome =
                        KStepScriptHost.eval(
                            File(workDir, "withheld.kstep.kts").apply { writeText(script) },
                            standardValues = StandardValueFiles.load(listOf(values.toPath())),
                        )
                    val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
                    val shown = EarlierRevision("R (withheld)", "hole (withheld)")
                    model.parts
                        .single()
                        .revision!!
                        .earlier shouldBe listOf(shown)
                    model.revisions
                        .single()
                        .info.earlier shouldBe listOf(shown)
                    model.revisionSequences
                        .single()
                        .earlier
                        .single()
                        .id shouldBe "R 73.125"
                    export(model) shouldContain "R 73.125"
                } finally {
                    values.parentFile.deleteRecursively()
                }
            }

        "kstep export writes the sequence and kstep import reports it".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli.kstep.kts").writeText(twoParts(THREE))
            runner.run("export", "cli.kstep.kts", "--out", "cli.step").exitCode shouldBe 0
            val text = runner.run("import", "cli.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain "earlier revisions B, A (stated in the file)"
            val result = runner.run("import", "cli.step", "--output", "json")
            result.exitCode shouldBe 0
            val sequence =
                Json
                    .parseToJsonElement(result.stdout.trim())
                    .jsonObject["parts"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it["name"]!!.jsonPrimitive.content == "a" }["revision"]!!
                    .jsonObject["sequence"]!!
                    .jsonObject
            sequence["state"]!!.jsonPrimitive.content shouldBe "read"
            sequence["earlier"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content } shouldBe
                listOf("B", "A")
        }

        // the excerpt does not declare the relationship entity
        "the block fits the shipped schema excerpt as far as that declares it"
            .config(enabled = available, timeout = limit) {
                val source =
                    OcctRevisionSequenceTest::class.java
                        .getResource("/dev/kstep/express/codegen/ap242-v1-entities.exp")!!
                        .readText()
                val checker = Part21SchemaChecker(ExpressSemanticModelBuilder.build(source).schemas.single())
                val model = evaluate(workDir, "excerpt.kstep.kts", twoParts(THREE))
                val lastOld = instances(export(model, emptyList())).maxOf { it.id }
                val written = instances(export(model))
                ConfigurationManagementRules.violations(written).shouldBeEmpty()
                val findings = checker.check(written) { it > lastOld }.findings
                findings.map { it.message }.distinct() shouldBe listOf("unknown entity")
                findings.map { it.entity }.distinct() shouldBe listOf(RELATIONSHIP)
            }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        if (schemaPath.isNotEmpty()) {
            "every instance of the sequence block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val model = evaluate(workDir, "schema.kstep.kts", twoParts(THREE))
                val lastOld = instances(export(model, emptyList())).maxOf { it.id }
                val result = Part21SchemaChecker(schema).check(instances(export(model))) { it > lastOld }
                result.findings.shouldBeEmpty()
                result.uncheckedTypes.shouldBeEmpty()
            }
        }
    })
