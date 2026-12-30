package dev.kstep.cli

import dev.kstep.geometry.StepReadStats
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.importer.ChangeReadStatus
import dev.kstep.shape.importer.ConfigurationReadStatus
import dev.kstep.shape.importer.EffectivityReadStatus
import dev.kstep.shape.importer.ImportedAffectedRevision
import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedApprover
import dev.kstep.shape.importer.ImportedAssembly
import dev.kstep.shape.importer.ImportedChangeOrder
import dev.kstep.shape.importer.ImportedChangeRequest
import dev.kstep.shape.importer.ImportedChangeRequester
import dev.kstep.shape.importer.ImportedChanges
import dev.kstep.shape.importer.ImportedComponent
import dev.kstep.shape.importer.ImportedConfigurationItem
import dev.kstep.shape.importer.ImportedConfigurations
import dev.kstep.shape.importer.ImportedDesign
import dev.kstep.shape.importer.ImportedEffectivities
import dev.kstep.shape.importer.ImportedEffectivity
import dev.kstep.shape.importer.ImportedEffectivityRange
import dev.kstep.shape.importer.ImportedEffectivityState
import dev.kstep.shape.importer.ImportedPart
import dev.kstep.shape.importer.ImportedPlacement
import dev.kstep.shape.importer.ImportedRevision
import dev.kstep.shape.importer.ImportedRevisions
import dev.kstep.shape.importer.ImportedRoot
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.ImportedTotals
import dev.kstep.shape.importer.RevisionReadStatus
import dev.kstep.shape.importer.StepPrescan
import dev.kstep.shape.importer.StructureSource
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate

/** The document of the configuration worker (ADR-0240), built from hand-made models, without OCCT. */
class ConfigurationWorkerReportTest :
    StringSpec({
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        val rigid = ImportedPlacement(null, identity, true)
        val command = CliCommand.Import("x.step", jsonOutput = true, validate = false, renderOut = null)

        val revision =
            ImportedRevision(
                "B",
                "m\uFFFD",
                ImportedApprovalState.READ,
                RevisionStatus.APPROVED,
                "approved",
                1,
                ImportedApprovalDetailState.READ,
                ImportedApprover("p-1", "M\u00FCller", "J\u00F6rg", "Werk \u00DC", "approver"),
                ImportedApprovalDetailState.READ,
                LocalDate.of(2026, 3, 1),
            )

        fun part(
            index: Int,
            productId: String?,
            revision: ImportedRevision?,
        ) = ImportedPart(index, "part $index", productId, null, 1000.0, null, null, revision = revision)

        fun component(
            child: XcafNodeKind,
            index: Int,
            effectivity: ImportedEffectivity?,
        ) = ImportedComponent("c$index", "U$index", child, index, rigid, effectivity = effectivity)

        val effectivity =
            ImportedEffectivity(
                ImportedEffectivityState.READ,
                listOf("E-1"),
                listOf(ImportedEffectivityRange("S-1", EffectivityRange.SerialNumbers("100", "200"))),
            )

        fun model(
            revisions: ImportedRevisions? = ImportedRevisions(RevisionReadStatus.READ, 0, 0, 0, false, null),
            effectivities: ImportedEffectivities? =
                ImportedEffectivities(EffectivityReadStatus.READ, 0, 0, 0, false, null),
            configurations: ImportedConfigurations? =
                ImportedConfigurations(
                    ConfigurationReadStatus.READ,
                    listOf(
                        ImportedConfigurationItem(
                            "CI-1",
                            "A",
                            null,
                            null,
                            null,
                            listOf(ImportedDesign("P0", "B")),
                        ),
                    ),
                    0,
                    0,
                    false,
                    null,
                ),
            changes: ImportedChanges? =
                ImportedChanges(
                    ChangeReadStatus.READ,
                    listOf(
                        ImportedChangeRequest(
                            "CR-1",
                            null,
                            null,
                            "Flange",
                            listOf(ImportedAffectedRevision("P0", "B")),
                            ImportedApprovalDetailState.READ,
                            ImportedChangeRequester("p-2", "Meier", null, null),
                        ),
                    ),
                    listOf(ImportedChangeOrder("CO-1", null, listOf("CR-1"))),
                    0,
                    0,
                    false,
                    null,
                ),
        ) = ImportedStepModel(
            prescan = StepPrescan(listOf("AUTOMOTIVE_DESIGN"), null, null, emptyMap()),
            stats = StepReadStats(10, 0, emptyList(), 1),
            lengthUnit = "mm",
            structureSource = StructureSource.XCAF,
            parts = listOf(part(0, "P0", revision), part(1, null, null)),
            assemblies =
                listOf(
                    ImportedAssembly(
                        0,
                        "unit",
                        "U",
                        listOf(
                            component(XcafNodeKind.PART, 0, effectivity),
                            component(XcafNodeKind.PART, 1, null),
                            component(XcafNodeKind.PART, 9, effectivity),
                        ),
                        revision,
                    ),
                ),
            roots = listOf(ImportedRoot(XcafNodeKind.ASSEMBLY, 0)),
            occurrences = emptyList(),
            totals = ImportedTotals(1, null, null),
            warnings = emptyList(),
            revisions = revisions,
            effectivities = effectivities,
            configurations = configurations,
            changes = changes,
        )

        fun report(m: ImportedStepModel) = ConfigurationWorker.configurationReport(m)

        fun importDocument(m: ImportedStepModel): JsonObject = importJson(command, m, null, null, false)

        fun JsonObject.status(key: String) =
            getValue(key)
                .jsonObject
                .getValue("status")
                .jsonPrimitive.content

        "every block equals the one of kstep import" {
            val m = model()
            val own = report(m)
            val imported = importDocument(m)
            for (key in listOf("revisions", "effectivities", "configurations", "changes")) {
                own[key] shouldBe imported[key]
            }
            val items = own.getValue("items").jsonArray.map { it.jsonObject }
            items.map { it.getValue("kind").jsonPrimitive.content } shouldBe listOf("part", "assembly")
            items[0]["revision"] shouldBe
                imported
                    .getValue("parts")
                    .jsonArray[0]
                    .jsonObject["revision"]
            items[1]["revision"] shouldBe
                imported
                    .getValue("assemblies")
                    .jsonArray[0]
                    .jsonObject["revision"]
            own.getValue("itemsWithoutRevision").jsonPrimitive.content shouldBe "1"
        }

        "usages name assembly and child, also without a readable child" {
            val m = model()
            val usages = report(m).getValue("usages").jsonArray.map { it.jsonObject }
            usages.size shouldBe 2
            val imported =
                importDocument(m)
                    .getValue("assemblies")
                    .jsonArray[0]
                    .jsonObject
                    .getValue("components")
                    .jsonArray
            usages[0]["effectivity"] shouldBe imported[0].jsonObject["effectivity"]
            usages[0]["assemblyProductId"]!!.jsonPrimitive.content shouldBe "U"
            usages[0]
                .getValue("child")
                .jsonObject["productId"]!!
                .jsonPrimitive.content shouldBe "P0"
            usages[1]
                .getValue("child")
                .jsonObject["productId"]
                .toString() shouldBe "null"
            report(m).getValue("productIds").jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("P0", "U")
        }

        "a block the file does not state is none, one that was not examined is not_read" {
            val none =
                report(
                    model(
                        effectivities = ImportedEffectivities(EffectivityReadStatus.NONE, 0, 0, 0, false, null),
                        configurations =
                            ImportedConfigurations(ConfigurationReadStatus.NONE, emptyList(), 0, 0, false, null),
                        changes =
                            ImportedChanges(ChangeReadStatus.NONE, emptyList(), emptyList(), 0, 0, false, null),
                    ),
                )
            for (key in listOf("effectivities", "configurations", "changes")) none.status(key) shouldBe "none"
            val missing =
                report(model(revisions = null, effectivities = null, configurations = null, changes = null))
            for (key in listOf("revisions", "effectivities", "configurations", "changes")) {
                missing.status(key) shouldBe "not_read"
                missing
                    .getValue(key)
                    .jsonObject
                    .getValue("reason")
                    .jsonPrimitive.content shouldBe "not examined"
            }
        }

        "the printed line is ASCII and keeps umlauts and replacement characters" {
            val json = report(model())
            val printed = asciiJson(json.toString())
            printed.all { it.code < 0x80 } shouldBe true
            printed shouldContain "M\\u00fcller"
            printed shouldContain "\\ufffd"
            Json.parseToJsonElement(printed) shouldBe json
        }
    })
