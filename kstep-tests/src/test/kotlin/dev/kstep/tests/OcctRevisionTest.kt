package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.StandardValueFiles
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.RevisionStatusAssignment
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.RevisionReadStatus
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
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

private const val TIMESTAMP = "2026-01-01T00:00:00"
private const val HOSTILE = "x);a'b;#99=X();"

// an apostrophe before `)`: OCCT's own reader ends the string there unless it is written as \X\27 (ADR-0233). The
// number stays outside the file: with a used one, the old spelling could crash the reader.
private const val QUOTE_THEN_INSTANCE = "a');#999999=X('"
private const val ASSIGNMENT = "APPLIED_APPROVAL_ASSIGNMENT"

// two parts with `part`, the calls inside the blocks are given
private fun parts(
    first: String,
    second: String,
) = """
    stepFile(fileName = "r.step", timestamp = "$TIMESTAMP") {
        part("A", "a") { $first
            result(OcctKernel.makeBox(40.0, 30.0, 10.0)) }
        part("B", "b") { $second
            result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
    }
    """.trimIndent()

// the same two parts written as the raw chain, with the given formation id of A
private fun rawParts(formationOfA: String) =
    """
    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    fun raw(id: String, title: String, revision: String): ProductDefinition {
        val p = product(id) { name = title; frameOfReference = setOf(prodCtx) }.getOrThrow()
        val f = productDefinitionFormation(revision) { ofProduct = p }.getOrThrow()
        return productDefinition(id + "-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
    }
    stepFile(fileName = "r.step", timestamp = "$TIMESTAMP") {
        val a = raw("A", "a", "$formationOfA")
        root(a)
        shape(a, OcctKernel.makeBox(40.0, 30.0, 10.0))
        val b = raw("B", "b", "B-F")
        root(b)
        shape(b, OcctKernel.makeBox(10.0, 10.0, 10.0))
    }
    """.trimIndent()

private val FOUR =
    """
    stepFile(fileName = "four.step", timestamp = "$TIMESTAMP") {
        part("P1", "one") { revision("A", "Änderung für Öffnung", RevisionStatus.APPROVED)
            result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
        part("P2", "two") { revision("A", "$HOSTILE", RevisionStatus.NOT_YET_APPROVED)
            result(OcctKernel.makeBox(20.0, 10.0, 10.0)) }
        part("P3", "three") { revision("$HOSTILE", status = RevisionStatus.DISAPPROVED)
            result(OcctKernel.makeBox(30.0, 10.0, 10.0)) }
        part("P4", "four") { revision("D", status = RevisionStatus.WITHDRAWN)
            result(OcctKernel.makeBox(40.0, 10.0, 10.0)) }
        part("P5", "five") { revision("E")
            result(OcctKernel.makeBox(50.0, 10.0, 10.0)) }
    }
    """.trimIndent()

// an assembly TOP > UNIT > {PLATE, SLIDER} with PMI, an instance colour and a mechanism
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
    stepFile(fileName = "nested.step", timestamp = "$TIMESTAMP") {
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

// recognisably fictitious (ADR-0235); umlauts and the quote-then-instance pattern go through the file
private const val APPROVER_CALL =
    """RevisionApprover("E-17", "Müller & Söhne GmbH", "design release", lastName = "Mustermann", firstName = "Erika")"""
private const val HOSTILE_APPROVER_CALL =
    """RevisionApprover("$QUOTE_THEN_INSTANCE", "$QUOTE_THEN_INSTANCE", "Prüfung", lastName = "$QUOTE_THEN_INSTANCE")"""

// FOUR is pinned by other tests, so the approvals get their own model: two parts and an assembly
private val APPROVED_TWO =
    """
    stepFile(fileName = "approved.step", timestamp = "$TIMESTAMP") {
        part("P1", "one") { revision("A", status = RevisionStatus.APPROVED, approver = $APPROVER_CALL, approvalDate = "2026-01-15")
            result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
        part("P2", "two") { revision("B", status = RevisionStatus.DISAPPROVED, approver = $HOSTILE_APPROVER_CALL)
            result(OcctKernel.makeBox(20.0, 10.0, 10.0)) }
        part("P3", "three") { revision("C", status = RevisionStatus.APPROVED, approvalDate = "2026-02-28")
            result(OcctKernel.makeBox(30.0, 10.0, 10.0)) }
    }
    """.trimIndent()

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
    statuses: List<RevisionStatusAssignment> = model.revisionStatuses,
    styles: Boolean = true,
    pmi: Boolean = true,
    validationProperties: Boolean = false,
    kinematics: Boolean = false,
): String =
    Ap242ShapeExporter.export(
        model.header,
        model.roots,
        model.shapes,
        model.placements,
        if (styles) model.usageStyles else emptyList(),
        model.sketches,
        if (pmi) model.pmi else emptyList(),
        if (kinematics) model.mechanisms else emptyList(),
        validationProperties,
        statuses,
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
        model.occurrences.map { "${it.path} ${it.partIndex} ${it.global.matrix.toList()} ${it.boundingBox}" } +
        "${model.totals.occurrenceCount} ${model.totals.volume}"

private fun ImportedStepModel.revisionOf(name: String) = parts.single { it.name == name }.revision

/** Revision and release status with real geometry (ADR-0232). */
class OcctRevisionTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-revision-occt").toFile().canonicalFile
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()

        afterSpec { workDir.deleteRecursively() }

        "without revision the file is the raw chain, a revision without status changes only the id"
            .config(enabled = available, timeout = limit) {
                val plain = evaluate(workDir, "plain.kstep.kts", parts("", ""))
                plain.revisionStatuses.shouldBeEmpty()
                val text = export(plain)
                text shouldBe export(evaluate(workDir, "raw.kstep.kts", rawParts("A-F")))
                text shouldNotContain "APPROVAL"

                val named = evaluate(workDir, "named.kstep.kts", parts("""revision("C")""", ""))
                named.revisionStatuses.shouldBeEmpty()
                named.parts
                    .first()
                    .revision!!
                    .id shouldBe "C"
                export(named) shouldBe export(evaluate(workDir, "raw-c.kstep.kts", rawParts("C")))
                imported(export(named)).revisionOf("a")!!.id shouldBe "C"
                imported(export(named)).revisionOf("b") shouldBe null
                imported(text).revisions!!.status shouldBe RevisionReadStatus.NONE
            }

        "all four statuses, umlauts and quote characters come back, and --validate is clean"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "four.kstep.kts", FOUR)
                model.revisionStatuses.size shouldBe 4
                val text = export(model)
                val read = imported(text)
                read.stats.unknownEntityTypes.shouldBeEmpty()
                read.warnings.none { "revisions" in it } shouldBe true
                val expected =
                    mapOf(
                        "one" to Triple("A", "Änderung für Öffnung", RevisionStatus.APPROVED),
                        "two" to Triple("A", HOSTILE, RevisionStatus.NOT_YET_APPROVED),
                        "three" to Triple(HOSTILE, null, RevisionStatus.DISAPPROVED),
                        "four" to Triple("D", null, RevisionStatus.WITHDRAWN),
                        "five" to Triple("E", null, null),
                    )
                for ((name, values) in expected) {
                    withClue(name) {
                        val revision = read.revisionOf(name)!!
                        revision.id shouldBe values.first
                        revision.description shouldBe values.second
                        revision.status shouldBe values.third
                        revision.approvalState shouldBe
                            if (values.third == null) ImportedApprovalState.NONE else ImportedApprovalState.READ
                        revision.approvals shouldBe if (values.third == null) 0 else 1
                    }
                }
                val outcome = StepImportValidation.validate(text.toByteArray(Charsets.UTF_8))
                outcome.shouldBeInstanceOf<ImportValidationOutcome.Validated>().clean shouldBe true

                // counter test: OCCT reports an entity name it does not know
                val wrong = imported(text.replace("$ASSIGNMENT(", "${ASSIGNMENT}X("))
                wrong.stats.unknownEntityTypes shouldNotBe emptyList<String>()
                wrong.revisionOf("one")!!.approvalState shouldBe ImportedApprovalState.NONE
            }

        "a text with an apostrophe before a delimiter comes back from the file and from OCCT"
            .config(enabled = available, timeout = limit) {
                val asRevision =
                    export(
                        evaluate(
                            workDir,
                            "quote.kstep.kts",
                            parts("""revision("B", "$QUOTE_THEN_INSTANCE", RevisionStatus.APPROVED)""", ""),
                        ),
                    )
                val formation =
                    instances(asRevision)
                        .filterIsInstance<Part21SimpleInstance>()
                        .first { it.entityName == "PRODUCT_DEFINITION_FORMATION" }
                formation.args[1] shouldBe Part21Value.Str(QUOTE_THEN_INSTANCE)
                val named =
                    parts("", "").replace("part(\"A\", \"a\")", "part(\"A\", \"$QUOTE_THEN_INSTANCE\")")
                val asName = imported(export(evaluate(workDir, "quote-name.kstep.kts", named)))
                asName.stats.unknownEntityTypes.shouldBeEmpty()
                asName.parts.first().name shouldBe QUOTE_THEN_INSTANCE
                val read = imported(asRevision)
                read.stats.unknownEntityTypes.shouldBeEmpty()
                read.revisionOf("a")!!.description shouldBe QUOTE_THEN_INSTANCE
            }

        "geometry and structure are the same with and without a status".config(enabled = available, timeout = limit) {
            val model = evaluate(workDir, "same.kstep.kts", FOUR)
            val with = imported(export(model))
            val without = imported(export(model, statuses = emptyList()))
            structureOf(with) shouldBe structureOf(without)
        }

        "an assembly status goes with PMI, instance colour, validation properties and kinematics"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "nested.kstep.kts", NESTED)
                val definitions = model.shapes.map { it.productDefinition }
                val top =
                    (model.roots.first() as dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence)
                        .relatingProductDefinition as dev.kstep.generated.ap242v1.ProductDefinition
                val statuses =
                    listOf(
                        RevisionStatusAssignment(definitions.first(), RevisionStatus.APPROVED),
                        RevisionStatusAssignment(top, RevisionStatus.WITHDRAWN),
                    )
                val bare = export(model, statuses, styles = false, pmi = false)
                val styled = export(model, statuses, pmi = false)
                val withPmi = export(model, statuses)
                val withValues = export(model, statuses, validationProperties = true)
                val all = export(model, statuses, validationProperties = true, kinematics = true)
                styled.startsWith(body(bare)) shouldBe true
                withPmi.startsWith(body(styled)) shouldBe true
                withValues.startsWith(body(withPmi)) shouldBe true
                all.startsWith(body(withValues)) shouldBe true

                val read = imported(all)
                // the mechanism brings an entity OCCT has no class for, with and without a status
                read.stats.unknownEntityTypes shouldBe
                    imported(export(model, emptyList(), validationProperties = true, kinematics = true))
                        .stats.unknownEntityTypes
                structureOf(read) shouldBe structureOf(imported(export(model, emptyList())))
                read.revisionOf("PLATE")!!.status shouldBe RevisionStatus.APPROVED
                read.revisionOf("PLATE")!!.id shouldBe null
                read.revisionOf("SLIDER") shouldBe null
                read.assemblies
                    .single { it.name == "TOP" }
                    .revision!!
                    .status shouldBe RevisionStatus.WITHDRAWN
                read.assemblies.single { it.name == "UNIT" }.revision shouldBe null
            }

        "a status for a revision outside the exported roots is refused".config(enabled = available, timeout = limit) {
            val model = evaluate(workDir, "reach.kstep.kts", parts("", ""))
            val other = evaluate(workDir, "other.kstep.kts", parts("", ""))
            val failure =
                shouldThrow<ShapeExportException> {
                    export(
                        model,
                        listOf(
                            RevisionStatusAssignment(
                                other.shapes.first().productDefinition,
                                RevisionStatus.APPROVED,
                            ),
                        ),
                    )
                }
            failure.message!! shouldContain "not reachable"
        }

        "a failed part block leaves no status".config(enabled = available, timeout = limit) {
            val model =
                evaluate(
                    workDir,
                    "failed.kstep.kts",
                    """
                    stepFile(fileName = "f.step") {
                        try {
                            part("X", "x") { revision("B", status = RevisionStatus.APPROVED) }
                        } catch (e: Exception) {
                        }
                        part("A", "a") { result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }
                    }
                    """.trimIndent(),
                )
            model.revisionStatuses.shouldBeEmpty()
            export(model) shouldNotContain "APPROVAL"
        }

        "a manipulated file is never read as the written status".config(enabled = available, timeout = limit) {
            val model =
                evaluate(
                    workDir,
                    "tamper.kstep.kts",
                    parts("""revision("B", status = RevisionStatus.APPROVED)""", ""),
                )
            val text = export(model)

            val changed = imported(text.replace("'approved'", "'disapproved'"))
            changed.revisionOf("a")!!.status shouldBe RevisionStatus.DISAPPROVED

            val all = instances(text).filterIsInstance<Part21SimpleInstance>()
            val assignment = all.single { it.entityName == ASSIGNMENT }
            val formation =
                ((assignment.args[1] as Part21Value.ListValue).items.single() as Part21Value.Ref).id
            val twice =
                body(text) + "#9001=APPROVAL_STATUS('disapproved');\n#9002=APPROVAL(#9001,'unspecified');\n" +
                    "#9003=$ASSIGNMENT(#9002,(#$formation));\n" + text.substring(text.lastIndexOf("ENDSEC;"))
            val conflicting = imported(twice).revisionOf("a")!!
            conflicting.approvalState shouldBe ImportedApprovalState.CONFLICTING
            conflicting.status shouldBe null
            conflicting.approvals shouldBe 2

            val definition = all.first { it.entityName == "PRODUCT_DEFINITION" }.id
            val bent = imported(text.replace("(#$formation));", "(#$definition));"))
            bent.revisionOf("a")!!.approvalState shouldBe ImportedApprovalState.NONE
            bent.revisions!!.notEvaluated shouldBe 1

            val dangling = imported(text.replace("(#$formation));", "(#999999));"))
            dangling.revisions!!.unrecognised shouldBe 1
            dangling.warnings.any { it.startsWith("revisions: 1 ") } shouldBe true
        }

        "kstep export writes the status and kstep import reports it".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli.kstep.kts")
                .writeText(parts("""revision("B", "new", RevisionStatus.APPROVED)""", ""))
            val exported = runner.run("export", "cli.kstep.kts", "--out", "cli.step")
            exported.exitCode shouldBe 0
            val text = runner.run("import", "cli.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain "    revision B  status approved (stated in the file)"
            val result = runner.run("import", "cli.step", "--output", "json")
            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["revisions"]!!.jsonObject["status"]!!.jsonPrimitive.content shouldBe "read"
            val first =
                json["parts"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it["name"]!!.jsonPrimitive.content == "a" }
            val approval = first["revision"]!!.jsonObject["approval"]!!.jsonObject
            approval["status"]!!.jsonPrimitive.content shouldBe "approved"
        }

        "a value of a values file is withheld in the part summary, not in the file"
            .config(enabled = available, timeout = limit) {
                File(workDir, SKELETON_FILE).writeText(skeletonJson())
                val values = tempValuesFile()
                try {
                    val script =
                        "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" +
                            "val d = ${skeletonCall()}.value\n" +
                            "part(\"A\", \"a\") { revision(\"R \$d\", \"hole \$d\", RevisionStatus.APPROVED)\n" +
                            "result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }\n}\n"
                    val outcome =
                        KStepScriptHost.eval(
                            File(workDir, "withheld.kstep.kts").apply { writeText(script) },
                            standardValues = StandardValueFiles.load(listOf(values.toPath())),
                        )
                    val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
                    val revision = model.parts.single().revision!!
                    revision.id shouldBe "R (withheld)"
                    revision.description shouldBe "hole (withheld)"
                    model.revisionStatuses.size shouldBe 1
                    export(model) shouldContain "R 73.125"
                } finally {
                    values.parentFile.deleteRecursively()
                }
            }

        "a definition reached only by shape(...) has no revision (KSTEP-P-025)".config(
            enabled = available,
            timeout = limit,
        ) {
            val script =
                rawParts("B")
                    .replace("    root(a)\n", "")
                    .replace("shape(a, OcctKernel.makeBox(40.0, 30.0, 10.0))", "shape(a, box)\n    revision(a)")
            val outcome =
                KStepScriptHost.eval(
                    File(workDir, "shape-only.kstep.kts").apply {
                        writeText("val box = OcctKernel.makeBox(40.0, 30.0, 10.0)\n$script")
                    },
                )
            val failure = outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            failure.code shouldBe KStepPartCodes.REVISION_TARGET
        }

        "the revision of an assembly without geometry of its own round-trips and validates"
            .config(enabled = available, timeout = limit) {
                val script =
                    NESTED
                        .replace("id + \"-F\"", "id + \"-R\"")
                        .replace(
                            "roots(uUnit, uPlate, uSlider)",
                            "roots(uUnit, uPlate, uSlider)\n    revision(top, RevisionStatus.APPROVED)\n" +
                                "    revision(plate)",
                        )
                val model = evaluate(workDir, "assembly-rev.kstep.kts", script)
                model.revisions.map { it.info.id } shouldBe listOf("TOP-R", "PLATE-R")
                val text = export(model)
                val read = imported(text)
                val top = read.assemblies.single { it.name == "TOP" }.revision!!
                top.id shouldBe "TOP-R"
                top.status shouldBe RevisionStatus.APPROVED
                StepImportValidation
                    .validate(text.toByteArray(Charsets.UTF_8))
                    .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                    .clean shouldBe true

                File(workDir, "assembly-rev.step").writeText(text)
                val cli = CliProcessRunner(workDir).run("import", "assembly-rev.step")
                cli.exitCode shouldBe 0
                cli.stdout shouldContain "revision TOP-R  status approved (stated in the file)"

                // a manipulated file is never read as the written status
                imported(text.replace("'approved'", "'disapproved'"))
                    .assemblies
                    .single { it.name == "TOP" }
                    .revision!!
                    .status shouldBe RevisionStatus.DISAPPROVED
                val assignment =
                    instances(text).filterIsInstance<Part21SimpleInstance>().single { it.entityName == ASSIGNMENT }
                val formation = ((assignment.args[1] as Part21Value.ListValue).items.single() as Part21Value.Ref).id
                val twice =
                    body(text) + "#9001=APPROVAL_STATUS('disapproved');\n#9002=APPROVAL(#9001,'unspecified');\n" +
                        "#9003=$ASSIGNMENT(#9002,(#$formation));\n" + text.substring(text.lastIndexOf("ENDSEC;"))
                val conflicting = imported(twice).assemblies.single { it.name == "TOP" }.revision!!
                conflicting.status shouldBe null
                conflicting.approvalState shouldBe ImportedApprovalState.CONFLICTING
            }

        // Schema check against the excerpt shipped in the repository; it has no APPLIED_APPROVAL_ASSIGNMENT.
        "the block fits the shipped schema excerpt as far as that declares it"
            .config(enabled = available, timeout = limit) {
                val source =
                    OcctRevisionTest::class.java
                        .getResource("/dev/kstep/express/codegen/ap242-v1-entities.exp")!!
                        .readText()
                val checker =
                    Part21SchemaChecker(ExpressSemanticModelBuilder.build(source).schemas.single())
                val model = evaluate(workDir, "excerpt.kstep.kts", FOUR)
                val lastOld = instances(export(model, emptyList())).maxOf { it.id }
                val all = instances(export(model))
                // the block is written directly behind the structure and geometry
                val block = all.filter { it.id > lastOld }
                block.size shouldBe 12
                val findings = checker.check(all) { it > lastOld }.findings
                findings.map { it.entity }.distinct() shouldBe listOf(ASSIGNMENT)
                findings.map { it.message }.distinct() shouldBe listOf("unknown entity")
            }

        "approver and date come back for parts, the status block is a prefix, and --validate is clean"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "approved.kstep.kts", APPROVED_TWO)
                val text = export(model)
                val bare =
                    export(
                        model,
                        model.revisionStatuses.map { RevisionStatusAssignment(it.productDefinition, it.status) },
                    )
                bare shouldNotContain "APPROVAL_PERSON_ORGANIZATION"
                bare shouldNotContain "CALENDAR_DATE"
                text.startsWith(body(bare)) shouldBe true
                // year, day, month
                text shouldContain "CALENDAR_DATE(2026,15,1)"

                val read = imported(text)
                read.stats.unknownEntityTypes.shouldBeEmpty()
                read.warnings.none { "revision" in it } shouldBe true
                structureOf(read) shouldBe structureOf(imported(bare))
                val one = read.revisionOf("one")!!
                one.approverState shouldBe ImportedApprovalDetailState.READ
                one.approver!!.organization shouldBe "Müller & Söhne GmbH"
                one.approver!!.lastName shouldBe "Mustermann"
                one.approvalDate shouldBe LocalDate.of(2026, 1, 15)
                val two = read.revisionOf("two")!!
                two.approver!!.personId shouldBe QUOTE_THEN_INSTANCE
                two.approver!!.lastName shouldBe QUOTE_THEN_INSTANCE
                two.approver!!.firstName shouldBe null
                two.approvalDateState shouldBe ImportedApprovalDetailState.NONE
                val three = read.revisionOf("three")!!
                three.approverState shouldBe ImportedApprovalDetailState.NONE
                three.approvalDate shouldBe LocalDate.of(2026, 2, 28)
                StepImportValidation
                    .validate(text.toByteArray(Charsets.UTF_8))
                    .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                    .clean shouldBe true
            }

        "an assembly approval goes with PMI, instance colour, validation properties and kinematics"
            .config(enabled = available, timeout = limit) {
                val script =
                    NESTED
                        .replace("id + \"-F\"", "id + \"-R\"")
                        .replace(
                            "roots(uUnit, uPlate, uSlider)",
                            "roots(uUnit, uPlate, uSlider)\n    revision(top, RevisionStatus.APPROVED, " +
                                "approver = $APPROVER_CALL, approvalDate = \"2026-01-15\")",
                        )
                val model = evaluate(workDir, "assembly-approved.kstep.kts", script)
                val bare =
                    model.revisionStatuses.map { RevisionStatusAssignment(it.productDefinition, it.status) }
                val text = export(model, validationProperties = true, kinematics = true)
                val before = export(model, bare, validationProperties = true, kinematics = true)
                val read = imported(text)
                val old = imported(before)
                read.stats.unknownEntityTypes shouldBe old.stats.unknownEntityTypes
                structureOf(read) shouldBe structureOf(old)
                val top = read.assemblies.single { it.name == "TOP" }.revision!!
                top.approver!!.role shouldBe "design release"
                top.approvalDate shouldBe LocalDate.of(2026, 1, 15)
                StepImportValidation
                    .validate(text.toByteArray(Charsets.UTF_8))
                    .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                    .clean shouldBe true
            }

        "a manipulated approval is never read as the written one".config(enabled = available, timeout = limit) {
            val model =
                evaluate(
                    workDir,
                    "tamper-approval.kstep.kts",
                    parts(
                        """revision("B", status = RevisionStatus.APPROVED, approver = $APPROVER_CALL,
                            approvalDate = "2026-01-15")""",
                        "",
                    ),
                )
            val text = export(model)
            val all = instances(text).filterIsInstance<Part21SimpleInstance>()
            val approval = all.single { it.entityName == "APPROVAL" }.id
            val person = all.single { it.entityName == "PERSON" }.id
            val both = all.single { it.entityName == "PERSON_AND_ORGANIZATION" }.id
            val role = all.single { it.entityName == "APPROVAL_ROLE" }.id

            fun a(changed: String) = imported(changed).revisionOf("a")!!

            a(text.replace("CALENDAR_DATE(2026,15,1)", "CALENDAR_DATE(2026,16,1)")).approvalDate shouldBe
                LocalDate.of(2026, 1, 16)

            val second =
                body(text) + "#9001=PERSON('E-18','Muster',$,$,$,$);\n" +
                    "#9002=APPROVAL_PERSON_ORGANIZATION(#9001,#$approval,#$role);\n" +
                    text.substring(text.lastIndexOf("ENDSEC;"))
            val ambiguous = a(second)
            ambiguous.approverState shouldBe ImportedApprovalDetailState.AMBIGUOUS
            ambiguous.approver shouldBe null

            val bent = a(text.replace("(#$both,#$approval,", "(#$both,#$person,"))
            bent.approverState shouldBe ImportedApprovalDetailState.NONE
            bent.status shouldBe RevisionStatus.APPROVED

            val dangling = a(text.replace("PERSON_AND_ORGANIZATION(#$person,", "PERSON_AND_ORGANIZATION(#999999,"))
            dangling.approverState shouldBe ImportedApprovalDetailState.UNREADABLE
            dangling.approvalDate shouldBe LocalDate.of(2026, 1, 15)
        }

        "kstep export and import carry approver and date in text and JSON".config(
            enabled = available,
            timeout = limit,
        ) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli-approval.kstep.kts")
                .writeText(
                    parts(
                        """revision("B", status = RevisionStatus.APPROVED, approver = $APPROVER_CALL,
                            approvalDate = "2026-01-15")""",
                        "",
                    ),
                )
            runner.run("export", "cli-approval.kstep.kts", "--out", "cli-approval.step").exitCode shouldBe 0
            val text = runner.run("import", "cli-approval.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain "approval by 'Erika Mustermann' (id 'E-17'), organization"
            text.stdout shouldContain "role 'design release', date 2026-01-15 (stated in the file)"
            val result = runner.run("import", "cli-approval.step", "--output", "json")
            result.exitCode shouldBe 0
            val approval =
                Json
                    .parseToJsonElement(result.stdout.trim())
                    .jsonObject["parts"]!!
                    .jsonArray
                    .map { it.jsonObject }
                    .single { it["name"]!!.jsonPrimitive.content == "a" }["revision"]!!
                    .jsonObject["approval"]!!
                    .jsonObject
            approval["approver"]!!.jsonObject["lastName"]!!.jsonPrimitive.content shouldBe "Mustermann"
            approval["date"]!!.jsonObject["value"]!!.jsonPrimitive.content shouldBe "2026-01-15"
        }

        "a direct call with a text that would not read back is refused without naming it"
            .config(enabled = available, timeout = limit) {
                val model = evaluate(workDir, "direct.kstep.kts", parts("""revision("B")""", ""))
                val definition = model.shapes.first().productDefinition
                val good = RevisionApprover("E-17", "Example GmbH", "design release", lastName = "Mustermann")
                val bad =
                    listOf(
                        good.copy(lastName = "Zq7\u0007"),
                        good.copy(organization = "Zq7".repeat(100)),
                        good.copy(role = ""),
                        good.copy(lastName = null),
                    ).map { RevisionStatusAssignment(definition, RevisionStatus.APPROVED, it) } +
                        RevisionStatusAssignment(
                            definition,
                            RevisionStatus.APPROVED,
                            approvalDate = LocalDate.of(999, 1, 1),
                        ) +
                        RevisionStatusAssignment(
                            definition,
                            RevisionStatus.APPROVED,
                            approvalDate = LocalDate.of(1581, 12, 31),
                        )
                for ((index, assignment) in bad.withIndex()) {
                    withClue(index) {
                        val failure = shouldThrow<ShapeExportException> { export(model, listOf(assignment)) }
                        failure.message!! shouldContain "does not read back"
                        failure.message!! shouldNotContain "Zq7"
                        failure.message!! shouldNotContain "Mustermann"
                    }
                }
            }

        "a value of a values file is withheld in the approver of the part summary"
            .config(enabled = available, timeout = limit) {
                File(workDir, SKELETON_FILE).writeText(skeletonJson())
                val values = tempValuesFile()
                try {
                    val script =
                        "stepFile(fileName = \"v.step\") {\n" + standards(SKELETON_USE) + "\n" +
                            "val d = ${skeletonCall()}.value\n" +
                            "part(\"A\", \"a\") { revision(\"B\", status = RevisionStatus.APPROVED, " +
                            "approver = RevisionApprover(\"i \$d\", \"o \$d\", \"r \$d\", " +
                            "lastName = \"l \$d\", firstName = \"f \$d\"))\n" +
                            "result(OcctKernel.makeBox(10.0, 10.0, 10.0)) }\n}\n"
                    val outcome =
                        KStepScriptHost.eval(
                            File(workDir, "withheld-approver.kstep.kts").apply { writeText(script) },
                            standardValues = StandardValueFiles.load(listOf(values.toPath())),
                        )
                    val model = outcome.shouldBeInstanceOf<KStepScriptOutcome.Success>().model
                    val approver =
                        model.parts
                            .single()
                            .revision!!
                            .approver!!
                    listOf(
                        approver.personId,
                        approver.organization,
                        approver.role,
                        approver.lastName,
                        approver.firstName,
                    ) shouldBe listOf("i", "o", "r", "l", "f").map { "$it (withheld)" }
                    export(model) shouldContain "l 73.125"
                } finally {
                    values.parentFile.deleteRecursively()
                }
            }

        // the four entities of ADR-0235 are not in the excerpt: nothing else may be reported for them
        "the approval entities fit the shipped schema excerpt as far as that declares it"
            .config(enabled = available, timeout = limit) {
                val source =
                    OcctRevisionTest::class.java
                        .getResource("/dev/kstep/express/codegen/ap242-v1-entities.exp")!!
                        .readText()
                val checker = Part21SchemaChecker(ExpressSemanticModelBuilder.build(source).schemas.single())
                val model = evaluate(workDir, "excerpt-approved.kstep.kts", APPROVED_TWO)
                val lastOld = instances(export(model, emptyList())).maxOf { it.id }
                val written = instances(export(model))
                ConfigurationManagementRules.violations(written).shouldBeEmpty()
                val findings = checker.check(written) { it > lastOld }.findings
                findings.map { it.message }.distinct() shouldBe listOf("unknown entity")
                findings.map { it.entity }.toSet() shouldBe
                    setOf(
                        ASSIGNMENT,
                        "APPROVAL_PERSON_ORGANIZATION",
                        "APPROVAL_DATE_TIME",
                        "APPROVAL_ROLE",
                        "CALENDAR_DATE",
                    )
            }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        if (schemaPath.isNotEmpty()) {
            "every instance of the revision block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val checker = Part21SchemaChecker(schema)
                val model = evaluate(workDir, "schema.kstep.kts", FOUR)
                val lastOld = instances(export(model, emptyList())).maxOf { it.id }
                val all = instances(export(model))
                val result = checker.check(all) { it > lastOld }
                result.findings.shouldBeEmpty()
                result.uncheckedTypes.shouldBeEmpty()

                val approved = evaluate(workDir, "schema-approved.kstep.kts", APPROVED_TWO)
                val before = instances(export(approved, emptyList())).maxOf { it.id }
                val second = checker.check(instances(export(approved))) { it > before }
                second.findings.shouldBeEmpty()
                second.uncheckedTypes.shouldBeEmpty()

                // counter test: the checker must notice one missing argument
                val broken =
                    all.map {
                        if (it is Part21SimpleInstance && it.entityName == ASSIGNMENT) {
                            it.copy(args = it.args.dropLast(1))
                        } else {
                            it
                        }
                    }
                checker.check(broken) { it > lastOld }.findings.size shouldNotBe 0
            }
        }
    })
