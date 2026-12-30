package dev.kstep.cli

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.script.DeclaredRevision
import dev.kstep.script.KStepModel
import dev.kstep.script.RevisionInfo
import dev.kstep.shape.ChangeOrder
import dev.kstep.shape.ChangeRequest
import dev.kstep.shape.ChangeRequester
import dev.kstep.shape.ConfigurationItem
import dev.kstep.shape.EarlierRevision
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.ProductConcept
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionSequence
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.RevisionStatusAssignment
import dev.kstep.shape.UsageEffectivity
import dev.kstep.step21.Part21Header
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0232: a file without merged geometry carries no status, and the export says so. */
class ExportRevisionNoteTest :
    StringSpec({
        "a structure-only export names the statuses it did not write".config(timeout = 60.seconds) {
            val application = applicationContext { application = "configuration control" }.getOrThrow()
            val productCtx =
                productContext {
                    name = "engineering"
                    frameOfReference = application
                    disciplineType = "mechanical"
                }.getOrThrow()
            val definitionCtx =
                productDefinitionContext {
                    name = "engineering"
                    frameOfReference = application
                    lifeCycleStage = "design"
                }.getOrThrow()
            val part =
                product("A") {
                    name = "a"
                    frameOfReference = setOf(productCtx)
                }.getOrThrow()
            val revision = productDefinitionFormation("B") { ofProduct = part }.getOrThrow()
            val definition =
                productDefinition("A-D") {
                    formation = revision
                    frameOfReference = definitionCtx
                }.getOrThrow()
            val header =
                Part21Header(fileName = "x.step", timestamp = "2026-01-01T00:00:00", schemaIdentifiers = listOf("X"))
            val model = KStepModel(header, listOf(definition), emptyList())

            val plain = produceStepText(model, requireGeometry = false).shouldBeInstanceOf<StepProduction.Ok>()
            plain.stderrNotes shouldBe emptyList()

            val statuses = listOf(RevisionStatusAssignment(definition, RevisionStatus.APPROVED))
            val info = RevisionInfo("B", status = RevisionStatus.APPROVED)
            val marked =
                produceStepText(
                    model.copy(
                        revisionStatuses = statuses,
                        revisions = listOf(DeclaredRevision(definition, info, fromPart = true)),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            marked.stderrNotes shouldBe
                listOf("kstep export: the revision status of 1 part(s) was NOT written: it needs merged geometry.")
            marked.text shouldBe plain.text
            marked.text shouldNotContain "APPROVAL"

            // ADR-0236: earlier revisions are not written without geometry either
            val sequence = RevisionSequence(definition, listOf(EarlierRevision("Secret")))
            val sequenced =
                produceStepText(model.copy(revisionSequences = listOf(sequence)), requireGeometry = false)
                    .shouldBeInstanceOf<StepProduction.Ok>()
            sequenced.stderrNotes shouldBe
                listOf("kstep export: the earlier revisions of 1 part(s) were NOT written: they need merged geometry.")
            sequenced.text shouldBe plain.text

            // ADR-0237: neither is an effectivity; no id in the note
            val usage =
                nextAssemblyUsageOccurrence("U") {
                    name = "u"
                    relatingProductDefinition = definition
                    relatedProductDefinition = definition
                }.getOrThrow()
            val effective =
                produceStepText(
                    model.copy(
                        usageEffectivities =
                            listOf(UsageEffectivity(usage, "Secret"), UsageEffectivity(usage, "Other")),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            effective.stderrNotes shouldBe
                listOf(
                    "kstep export: the effectivity of 1 assembly usage(s) was NOT written: it needs merged geometry.",
                )
            effective.text shouldBe plain.text

            // the range forms count per usage like the names
            val ranged =
                produceStepText(
                    model.copy(
                        usageEffectivities =
                            listOf(
                                UsageEffectivity(usage, "Secret", EffectivityRange.Lot("Hidden", 3)),
                                UsageEffectivity(usage, "Other", EffectivityRange.SerialNumbers("1", null)),
                            ),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            ranged.stderrNotes shouldBe effective.stderrNotes
            ranged.text shouldBe plain.text

            // ADR-0238: nor is a configuration; no id in the note
            val configured =
                produceStepText(
                    model.copy(
                        configurations =
                            listOf(
                                ConfigurationItem(
                                    ProductConcept("Secret", "n", "s"),
                                    "Secret",
                                    "n",
                                    listOf(definition),
                                ),
                            ),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            configured.stderrNotes shouldBe
                listOf("kstep export: 1 configuration item(s) were NOT written: they need merged geometry.")
            configured.text shouldBe plain.text

            // ADR-0239: nor is a change request; counts only, no id and no name in the note
            val request =
                ChangeRequest(
                    "Secret",
                    "Hidden",
                    listOf(definition),
                    ChangeRequester("Secret", "Hidden", "Name"),
                )
            val changed =
                produceStepText(
                    model.copy(
                        changeRequests = listOf(request),
                        changeOrders = listOf(ChangeOrder("Secret", listOf(request))),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            changed.stderrNotes shouldBe
                listOf(
                    "kstep export: 1 change request(s) and 1 change order(s) were NOT written: they need merged " +
                        "geometry.",
                )
            changed.text shouldBe plain.text

            // ADR-0234: a status declared for an assembly or a raw product definition
            val assembly =
                produceStepText(
                    model.copy(
                        revisionStatuses = statuses,
                        revisions = listOf(DeclaredRevision(definition, info, fromPart = false)),
                    ),
                    requireGeometry = false,
                ).shouldBeInstanceOf<StepProduction.Ok>()
            assembly.stderrNotes shouldBe
                listOf(
                    "kstep export: the revision status of 1 part(s) or assembly(ies) was NOT written: " +
                        "it needs merged geometry.",
                )

            // ADR-0235: an approver or a date adds one sentence without any name
            val approver =
                RevisionApprover("E-17", "Example GmbH", "design release", lastName = "Mustermann", firstName = "Erika")
            for (assignment in listOf(
                RevisionStatusAssignment(definition, RevisionStatus.APPROVED, approver = approver),
                RevisionStatusAssignment(definition, RevisionStatus.APPROVED, approvalDate = LocalDate.of(2026, 1, 15)),
            )) {
                val detailed =
                    produceStepText(
                        model.copy(
                            revisionStatuses = listOf(assignment),
                            revisions = listOf(DeclaredRevision(definition, info, fromPart = true)),
                        ),
                        requireGeometry = false,
                    ).shouldBeInstanceOf<StepProduction.Ok>()
                detailed.stderrNotes shouldBe
                    listOf(
                        "kstep export: the revision status of 1 part(s) was NOT written: it needs merged geometry. " +
                            "The approver and date were not written either.",
                    )
                detailed.text shouldBe plain.text
            }
        }
    })
