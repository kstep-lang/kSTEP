package dev.kstep.tests

import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.script.KStepModel
import dev.kstep.shape.Ap242ShapeExporter
import dev.kstep.shape.ChangeOrder
import dev.kstep.shape.ChangeRequest
import dev.kstep.shape.ChangeRequester
import dev.kstep.shape.ShapeExportException
import dev.kstep.shape.importer.ChangeReadStatus
import dev.kstep.shape.importer.ImportValidationOutcome
import dev.kstep.shape.importer.ImportedApprovalDetailState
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

// an apostrophe before `)` (ADR-0233) and text that looks like Part 21
private const val HOSTILE = "a');#999999=X('"

private const val CALLS =
    """val cr = changeRequest(
           "CR-1", "Flansch für Öffnung", listOf(plate, slider),
           ChangeRequester("p-1", "Werk Ü", "Müller", "Jörg"),
       )
       val cr2 = changeRequest("CR-2", "$HOSTILE", listOf(plate))
       changeOrder("CO-1", listOf(cr, cr2), "order')")
       changeOrder("CO-2", listOf(cr2))"""

private const val EXTRAS =
    """pmi(plate) { datum("A", Faces.atMin(Direction3.Z)) }
       styleInstance(uSlider, StepColour.rgb(1.0, 0.0, 0.0))
       effectivity(uPlate, "E-1")
       val family = productConcept("PC-1", "Pumps", "industrial")
       configurationItem(family, "CI-1", "A", listOf(plate))
       part("EXTRA", "extra") {
           revision("B", status = RevisionStatus.APPROVED,
               approver = RevisionApprover("p-1", "Werk Ü", "approver", "Müller", "Jörg"))
           result(OcctKernel.makeBox(5.0, 5.0, 5.0))
       }
       place(uSlider, translation = vec(0.0, 0.0, 10.0))
       mechanism(of = unit, name = "slide unit") {
           val g = ground(uPlate)
           val c = link("slider", uSlider)
           prismatic("slide", g, c, at = vec(0.0, 0.0, 10.0), axis = Vec3.X, rangeMm = 0.0..20.0)
       }"""

private fun export(
    model: KStepModel,
    requests: List<ChangeRequest> = model.changeRequests,
    orders: List<ChangeOrder> = if (requests.isEmpty()) emptyList() else model.changeOrders,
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
        model.configurations,
        requests,
        orders,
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

/** Change requests and change orders with real geometry (ADR-0239). */
class OcctChangeManagementTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-change-occt").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "without a call nothing changes, with calls the old file is a prefix".config(
            enabled = available,
            timeout = limit,
        ) {
            val plain = modelOf(workDir, "plain.kstep.kts", changeScript(""))
            val model = modelOf(workDir, "with.kstep.kts", changeScript(CALLS))
            plain.changeRequests.shouldBeEmpty()
            export(model, emptyList()) shouldBe export(plain)
            export(plain) shouldNotContain "ACTION_REQUEST"
            export(model).startsWith(bodyOf(export(plain))) shouldBe true
        }

        "requests and orders come back with umlauts and hostile text, and --validate is clean".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "round.kstep.kts", changeScript(CALLS))
            val text = export(model)
            val read = importedFrom(text)
            val changes = read.changes!!
            changes.status shouldBe ChangeReadStatus.READ
            changes.unrecognised shouldBe 0
            changes.notEvaluated shouldBe 0
            changes.truncated shouldBe false
            val first = changes.requests[0]
            first.id shouldBe "CR-1"
            first.description shouldBe "Flansch für Öffnung"
            first.revisions.map { it.productId to it.revision } shouldBe listOf("PLATE" to null, "SLIDER" to null)
            first.requesterState shouldBe ImportedApprovalDetailState.READ
            first.requester!!.lastName shouldBe "Müller"
            first.requester!!.organization shouldBe "Werk Ü"
            changes.requests[1].description shouldBe HOSTILE
            changes.requests[1].requesterState shouldBe ImportedApprovalDetailState.NONE
            changes.orders.map { Triple(it.id, it.description, it.requests) } shouldBe
                listOf(
                    Triple("CO-1", "order')", listOf("CR-1", "CR-2")),
                    Triple("CO-2", null, listOf("CR-2")),
                )
            shape(read) shouldBe shape(importedFrom(export(model, emptyList())))
            StepImportValidation
                .validate(text.toByteArray(Charsets.UTF_8))
                .shouldBeInstanceOf<ImportValidationOutcome.Validated>()
                .clean shouldBe true
            importedFrom(export(model, emptyList())).changes!!.status shouldBe ChangeReadStatus.NONE
        }

        "a part and an assembly with revisions are named".config(enabled = available, timeout = limit) {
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
                    changeRequest("CR", "d", listOf(plate, top))
                }
                """.trimIndent()
            val read = importedFrom(export(modelOf(workDir, "rev.kstep.kts", script)))
            read.changes!!
                .requests
                .single()
                .revisions
                .map { it.productId to it.revision } shouldBe listOf("P" to "B", "T" to null)
        }

        "changes go with status, effectivity, configuration, colour, PMI, validation and kinematics".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "all.kstep.kts", changeScript(CALLS, EXTRAS))
            val without = export(model, emptyList(), validationProperties = true, kinematics = true)
            val all = export(model, validationProperties = true, kinematics = true)
            val read = importedFrom(all)
            val old = importedFrom(without)
            shape(read) shouldBe shape(old)
            read.changes!!.requests.size shouldBe 2
            read.changes!!.orders.size shouldBe 2
            read.changes!!.notEvaluated shouldBe 0
            read.configurations!!.items.size shouldBe old.configurations!!.items.size
            read.effectivities!!.status shouldBe old.effectivities!!.status
            // the only new warning comes from OCCT, which does not know ACTION_DIRECTIVE
            val added = read.warnings - old.warnings.toSet()
            added.size shouldBe 1
            added.single() shouldContain "ACTION_DIRECTIVE"
        }

        "requests alone add no warning".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "only.kstep.kts", changeScript("""changeRequest("CR", "d", listOf(plate))"""))
            importedFrom(export(model)).warnings shouldBe importedFrom(export(model, emptyList())).warnings
        }

        "a manipulated file is never read as written".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "tamper.kstep.kts", changeScript(CALLS))
            val text = export(model)

            fun line(entity: String) = text.lines().first { "=$entity(" in it }

            val change = line("CHANGE_REQUEST")
            val bent = importedFrom(text.replace(change, change.replace(Regex("\\(#[0-9]+,#"), "(#999999,#")))
            bent.changes!!.unrecognised shouldBe 1
            bent.warnings.any { it.startsWith("change requests:") } shouldBe true

            val formation = importedFrom(text.replace(change, change.replace(Regex(",#[0-9]+\\)\\)"), ",#999999))")))
            formation.changes!!
                .requests[0]
                .revisions
                .map { it.productId } shouldBe listOf("PLATE")

            val request = line("VERSIONED_ACTION_REQUEST")
            val gone = importedFrom(text.replace(request, request.replace("'CR-1'", "42")))
            gone.changes!!.requests.map { it.id } shouldBe listOf("CR-2")

            val role = line("PERSON_AND_ORGANIZATION_ROLE")
            val other = importedFrom(text.replace(role, role.replace("'initiator'", "'creator'")))
            other.changes!!.requests[0].requesterState shouldBe ImportedApprovalDetailState.NONE
            other.changes!!.notEvaluated shouldBe 1
        }

        "a direct call with an unreachable revision or a bad text is refused".config(
            enabled = available,
            timeout = limit,
        ) {
            val model = modelOf(workDir, "direct.kstep.kts", changeScript(CALLS))
            val foreign = modelOf(workDir, "foreign.kstep.kts", changeScript(CALLS))

            fun refused(request: ChangeRequest): String =
                shouldThrow<ShapeExportException> { export(model, listOf(request), emptyList()) }.message!!

            refused(ChangeRequest("Zq7", "d", foreign.changeRequests[0].revisions)) shouldContain "not reachable"
            val revisions = model.changeRequests[0].revisions
            refused(ChangeRequest("Zq7\u0007", "d", revisions)) shouldNotContain "Zq7"
            refused(
                ChangeRequest("CR", "d", revisions, ChangeRequester("Zq7", "o")),
            ) shouldNotContain "Zq7"
        }

        "the block keeps the WHERE and UNIQUE rules".config(enabled = available, timeout = limit) {
            val model = modelOf(workDir, "rules.kstep.kts", changeScript(CALLS))
            ConfigurationManagementRules.violations(instancesOf(export(model))).shouldBeEmpty()
        }

        // Only with -Pkstep.ap242.schema=<file>: registered conditionally, so without it nothing is skipped.
        val schemaPath = System.getProperty("kstep.ap242.schema").orEmpty()
        if (schemaPath.isNotEmpty()) {
            "every instance of the change block fits the AP242 schema".config(timeout = limit) {
                check(File(schemaPath).isFile) { "kstep.ap242.schema does not name a file" }
                check(available) { "the schema check needs OCCT" }
                val schema = ExpressSemanticModelBuilder.build(File(schemaPath).readText()).schemas.single()
                val checker = Part21SchemaChecker(schema)
                // with and without requester, with and without an order description
                val model = modelOf(workDir, "schema.kstep.kts", changeScript(CALLS))
                val lastOld = instancesOf(export(model, emptyList())).maxOf { it.id }
                val all = instancesOf(export(model))
                val result = checker.check(all) { it > lastOld }
                result.findings.shouldBeEmpty()
                result.uncheckedTypes.shouldBeEmpty()
                result.checked shouldBe all.count { it.id > lastOld }

                // counter tests: one missing argument, and a CHANGE_REQUEST on a PRODUCT
                val broken =
                    all.map {
                        if (it is Part21SimpleInstance && it.entityName == "ACTION_DIRECTIVE") {
                            it.copy(args = it.args.dropLast(1))
                        } else {
                            it
                        }
                    }
                checker.check(broken) { it > lastOld }.findings.size shouldNotBe 0
                val product = all.first { it is Part21SimpleInstance && it.entityName == "PRODUCT" }.id
                val wrong =
                    all.map {
                        if (it is Part21SimpleInstance && it.entityName == "CHANGE_REQUEST") {
                            val items = Part21Value.ListValue(listOf(Part21Value.Ref(product)))
                            it.copy(args = listOf(it.args[0], items))
                        } else {
                            it
                        }
                    }
                checker.check(wrong) { it > lastOld }.findings.size shouldNotBe 0
            }
        }

        "kstep export writes it and kstep import reports it".config(enabled = available, timeout = limit) {
            val runner = CliProcessRunner(workDir)
            File(workDir, "cli.kstep.kts").writeText(changeScript(CALLS))
            runner.run("export", "cli.kstep.kts", "--out", "cli.step").exitCode shouldBe 0
            // the runner reads UTF-8; a Windows console charset would otherwise write the umlauts
            val text = runner.run("import", "cli.step", jvmArgs = listOf("-Dstdout.encoding=UTF-8"))
            text.exitCode shouldBe 0
            text.stdout shouldContain "Change requests (stated in the file):"
            text.stdout shouldContain "request [CR-1]  Flansch für Öffnung"
            text.stdout shouldContain "requester Jörg Müller [p-1] of Werk Ü"
            val result = runner.run("import", "cli.step", "--output", "json")
            result.exitCode shouldBe 0
            val root = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            val changes = root["changes"]!!.jsonObject
            changes["status"]!!.jsonPrimitive.content shouldBe "read"
            changes["requests"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content } shouldBe
                listOf("CR-1", "CR-2")
            changes["orders"]!!.jsonArray.map { it.jsonObject["id"]!!.jsonPrimitive.content } shouldBe
                listOf("CO-1", "CO-2")
        }
    })
