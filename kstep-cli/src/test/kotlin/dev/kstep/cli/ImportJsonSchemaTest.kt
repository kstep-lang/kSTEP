package dev.kstep.cli

import dev.kstep.geometry.LengthUnitState
import dev.kstep.geometry.RgbColor
import dev.kstep.geometry.StepLengthUnitInfo
import dev.kstep.geometry.StepReadStats
import dev.kstep.geometry.XcafNodeKind
import dev.kstep.geometry.select.Point3
import dev.kstep.shape.EffectivityRange
import dev.kstep.shape.RevisionStatus
import dev.kstep.shape.Vec3
import dev.kstep.shape.importer.ChangeReadStatus
import dev.kstep.shape.importer.CheckedCentroid
import dev.kstep.shape.importer.CheckedValue
import dev.kstep.shape.importer.ConfigurationReadStatus
import dev.kstep.shape.importer.EffectivityReadStatus
import dev.kstep.shape.importer.ImportPresentation
import dev.kstep.shape.importer.ImportedAffectedRevision
import dev.kstep.shape.importer.ImportedApprovalDetailState
import dev.kstep.shape.importer.ImportedApprovalState
import dev.kstep.shape.importer.ImportedApprover
import dev.kstep.shape.importer.ImportedAssembly
import dev.kstep.shape.importer.ImportedBody
import dev.kstep.shape.importer.ImportedChangeOrder
import dev.kstep.shape.importer.ImportedChangeRequest
import dev.kstep.shape.importer.ImportedChangeRequester
import dev.kstep.shape.importer.ImportedChanges
import dev.kstep.shape.importer.ImportedComponent
import dev.kstep.shape.importer.ImportedConfigurationItem
import dev.kstep.shape.importer.ImportedConfigurations
import dev.kstep.shape.importer.ImportedDesign
import dev.kstep.shape.importer.ImportedEdgeStyle
import dev.kstep.shape.importer.ImportedEffectivities
import dev.kstep.shape.importer.ImportedEffectivity
import dev.kstep.shape.importer.ImportedEffectivityRange
import dev.kstep.shape.importer.ImportedEffectivityState
import dev.kstep.shape.importer.ImportedFaceStyle
import dev.kstep.shape.importer.ImportedJoint
import dev.kstep.shape.importer.ImportedKinematics
import dev.kstep.shape.importer.ImportedLink
import dev.kstep.shape.importer.ImportedMechanism
import dev.kstep.shape.importer.ImportedOccurrence
import dev.kstep.shape.importer.ImportedPart
import dev.kstep.shape.importer.ImportedPlacement
import dev.kstep.shape.importer.ImportedPmi
import dev.kstep.shape.importer.ImportedPmiItem
import dev.kstep.shape.importer.ImportedPmiStatus
import dev.kstep.shape.importer.ImportedProductConcept
import dev.kstep.shape.importer.ImportedRevision
import dev.kstep.shape.importer.ImportedRevisionSequence
import dev.kstep.shape.importer.ImportedRevisions
import dev.kstep.shape.importer.ImportedRoot
import dev.kstep.shape.importer.ImportedSequenceState
import dev.kstep.shape.importer.ImportedStepModel
import dev.kstep.shape.importer.ImportedTotals
import dev.kstep.shape.importer.ImportedValidationProperties
import dev.kstep.shape.importer.KinematicsReadStatus
import dev.kstep.shape.importer.PartValidation
import dev.kstep.shape.importer.RevisionReadStatus
import dev.kstep.shape.importer.StepPrescan
import dev.kstep.shape.importer.StructureSource
import dev.kstep.shape.importer.ValidationStatus
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.pmi.PmiDatumToleranceKind
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.PmiSizeKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.LocalDate

/**
 * Pins the key sets of the `kstep import` JSON document (ADR-0030, ADR-0038): the keys that existed before
 * Welle R must stay, new keys are additive. Hand-built models, no OCCT.
 */
class ImportJsonSchemaTest :
    StringSpec({
        val identity = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0)
        val rigid = ImportedPlacement(null, identity, true)
        val command = CliCommand.Import("x.step", jsonOutput = true, validate = false, renderOut = null)

        fun model(
            part: ImportedPart,
            presentation: ImportPresentation? = null,
            unit: StepLengthUnitInfo? = null,
            pmi: ImportedPmi? = null,
            kinematics: ImportedKinematics? = null,
        ) = ImportedStepModel(
            prescan = StepPrescan(listOf("AUTOMOTIVE_DESIGN"), null, null, mapOf("pmi" to 1)),
            stats = StepReadStats(10, 0, emptyList(), 1),
            lengthUnit = "mm",
            structureSource = StructureSource.XCAF,
            parts = listOf(part),
            assemblies = emptyList(),
            roots = listOf(ImportedRoot(XcafNodeKind.PART, 0)),
            occurrences = listOf(ImportedOccurrence(emptyList(), 0, rigid, null)),
            totals = ImportedTotals(1, null, null),
            warnings = emptyList(),
            sourceLengthUnit = unit,
            presentation = presentation,
            pmi = pmi,
            kinematics = kinematics,
        )

        fun json(m: ImportedStepModel): JsonObject = importJson(command, m, null, null, validationFailed = false)

        val plain = ImportedPart(0, "Plain", null, null, 1000.0, null, null)

        "the top-level key set is the pre-Welle-R set plus sourceLengthUnit and presentation" {
            json(model(plain)).keys shouldBe
                setOf(
                    "status",
                    "command",
                    "file",
                    "header",
                    "occt",
                    "lengthUnit",
                    "entityCount",
                    "structureSource",
                    "unknownEntities",
                    "ignored",
                    "parts",
                    "assemblies",
                    "roots",
                    "occurrences",
                    "totals",
                    "warnings",
                    "sourceLengthUnit",
                    "presentation",
                    "pmi",
                    "validationProperties",
                    "kinematics",
                    "revisions",
                )
        }

        "without a comparison the validationProperties block says unchecked" {
            val block = json(model(plain))["validationProperties"]!!.jsonObject
            block["status"]!!.jsonPrimitive.content shouldBe "unchecked"
            block.keys shouldBe
                setOf(
                    "status",
                    "reason",
                    "notEvaluated",
                    "unassigned",
                    "unrecognised",
                    "truncated",
                    "tolerance",
                    "parts",
                )
            block["tolerance"]!!.jsonObject.keys shouldBe
                setOf("relative", "centroidMm", "centroidRelative", "smallPartMm")
            importText(command, model(plain), null, null) shouldContain "Validation properties: not examined"
        }

        "the validation properties block has one form for each of the four states" {
            fun value(status: ValidationStatus) = CheckedValue(status, 1010.0, 1000.0, 10.0, 5.0, "not stated")

            fun checked(status: ValidationStatus) =
                ImportedValidationProperties(
                    status,
                    listOf(
                        PartValidation(
                            0,
                            status,
                            value(status),
                            value(status),
                            CheckedCentroid(
                                status,
                                Point3(1.0, 0.0, 0.0),
                                Point3(0.0, 0.0, 0.0),
                                1.0,
                                0.02,
                                "not stated",
                            ),
                        ),
                    ),
                    0,
                    0,
                    0,
                    false,
                )

            validationPropertiesText(checked(ValidationStatus.PASSED), listOf(plain)) shouldBe
                "Validation properties: passed (1 part(s), volume, area, centroid)"
            val deviation = validationPropertiesText(checked(ValidationStatus.DEVIATION), listOf(plain))
            deviation shouldContain "Validation properties: deviation (1 part(s))"
            deviation shouldContain
                "Plain  volume deviation: stated 1010.000000 mm3, computed 1000.000000 mm3, deviation 10.000000, " +
                "limit 5.000000"
            deviation shouldContain "Plain  centroid deviation"
            validationPropertiesText(checked(ValidationStatus.UNCHECKED), listOf(plain)) shouldContain
                "Plain  area unchecked: not stated"
            validationPropertiesText(checked(ValidationStatus.PARTIAL), listOf(plain)) shouldContain
                "Validation properties: partial"
            val none = ImportedValidationProperties(ValidationStatus.UNCHECKED, emptyList(), 0, 0, 0, false)
            validationPropertiesText(none, listOf(plain)) shouldBe
                "Validation properties: none in the file (unchecked)"
            for (status in ValidationStatus.entries) {
                val block = jsonValidationProperties(checked(status))
                block["status"]!!.jsonPrimitive.content shouldBe status.name.lowercase()
                block["parts"]!!
                    .jsonArray[0]
                    .jsonObject
                    .keys shouldBe setOf("partIndex", "status", "volume", "area", "centroid")
            }
        }

        fun joint(
            name: String,
            status: KinematicsReadStatus,
            entity: String,
            kind: JointKind?,
            lower: Double?,
            upper: Double?,
            pitch: Double? = null,
        ): ImportedJoint {
            val read = status == KinematicsReadStatus.READ
            return ImportedJoint(
                name,
                status,
                entity,
                kind,
                0,
                1,
                Vec3(0.0, 50.0, 40.0).takeIf { read },
                Vec3(1.0, -0.0, 0.0).takeIf { read },
                lower,
                upper,
                pitch,
                if (read) null else "this kind of pair is not supported",
            )
        }

        fun kinematics(status: KinematicsReadStatus) =
            ImportedKinematics(
                status,
                listOf(
                    ImportedMechanism(
                        "X axis",
                        "AXIS",
                        status,
                        listOf(
                            ImportedLink(0, "ground", true, listOf("U-PLATE", "U-MOTOR")),
                            ImportedLink(1, "carriage", false, List(20) { "C$it" }),
                        ),
                        listOf(
                            joint(
                                "slide",
                                KinematicsReadStatus.READ,
                                "PRISMATIC_PAIR",
                                JointKind.PRISMATIC,
                                0.0,
                                300.0,
                            ),
                            joint("nut", KinematicsReadStatus.READ, "SCREW_PAIR", JointKind.SCREW, null, null, 5.0),
                            joint("open", KinematicsReadStatus.READ, "REVOLUTE_PAIR", JointKind.REVOLUTE, null, 90.0),
                            joint("x", KinematicsReadStatus.UNSUPPORTED, "GEAR_PAIR", null, null, null),
                        ),
                        null,
                    ),
                ),
                2,
                listOf("PAIR_VALUE"),
                null,
            )

        "the kinematics block has fixed key sets" {
            val none = json(model(plain))["kinematics"]!!.jsonObject
            none["status"]!!.jsonPrimitive.content shouldBe "not_read"
            none["reason"]!!.jsonPrimitive.content shouldBe "not examined"
            none.keys shouldBe setOf("status", "reason", "unrecognised", "unrecognisedTypes", "mechanisms")
            importText(command, model(plain), null, null) shouldContain "Kinematics: not read (not examined)"

            val block =
                json(model(plain, kinematics = kinematics(KinematicsReadStatus.READ)))["kinematics"]!!.jsonObject
            block.keys shouldBe setOf("status", "unrecognised", "unrecognisedTypes", "mechanisms")
            val mechanism = block["mechanisms"]!!.jsonArray[0].jsonObject
            mechanism.keys shouldBe setOf("name", "assembly", "status", "links", "joints")
            mechanism["links"]!!
                .jsonArray[0]
                .jsonObject.keys shouldBe setOf("index", "name", "ground", "components")
            val joints = mechanism["joints"]!!.jsonArray.map { it.jsonObject }
            val keys =
                setOf(
                    "name",
                    "status",
                    "entity",
                    "kind",
                    "from",
                    "to",
                    "at",
                    "axis",
                    "unit",
                    "lower",
                    "upper",
                    "pitchMm",
                )
            joints[0].keys shouldBe keys
            joints[3].keys shouldBe keys + "reason"
            joints[0]["unit"]!!.jsonPrimitive.content shouldBe "mm"
            joints[1]["unit"]!!.jsonPrimitive.content shouldBe "deg"
            joints[3]["unit"] shouldBe JsonNull
            joints[3]["at"] shouldBe JsonNull
            joints[0]["at"]!!.jsonObject.keys shouldBe setOf("x", "y", "z")
        }

        "the kinematics text has one form for each status" {
            val read = kinematicsText(kinematics(KinematicsReadStatus.READ))
            read shouldContain "Kinematics: read (1 mechanism(s), 4 joint(s))"
            read shouldContain "  X axis (assembly AXIS)"
            read shouldContain "    link ground (ground): U-PLATE, U-MOTOR"
            read shouldContain ", and 4 more"
            read shouldContain
                "    joint slide  prismatic  ground -> carriage  at (0, 50, 40)  axis (1, 0, 0)  range 0..300 mm"
            read shouldContain "joint nut  screw  ground -> carriage  at (0, 50, 40)  axis (1, 0, 0)  pitch 5 mm"
            read shouldContain "range ..90 deg"
            read shouldContain
                "joint x  GEAR_PAIR  ground -> carriage  unsupported: this kind of pair is not supported"
            read shouldContain "  not read: 2 other kinematic instance(s): PAIR_VALUE"
            for (status in listOf(KinematicsReadStatus.UNSUPPORTED, KinematicsReadStatus.INVALID)) {
                kinematicsText(kinematics(status)) shouldContain "Kinematics: ${status.name.lowercase()} ("
                jsonKinematics(kinematics(status))["status"]!!.jsonPrimitive.content shouldBe status.name.lowercase()
            }
            val empty = ImportedKinematics(KinematicsReadStatus.NONE, emptyList(), 0, emptyList(), null)
            kinematicsText(empty) shouldBe "Kinematics: none in the file"
            jsonKinematics(empty)["status"]!!.jsonPrimitive.content shouldBe "none"
            val unread = ImportedKinematics(KinematicsReadStatus.NOT_READ, emptyList(), 0, emptyList(), "too large")
            kinematicsText(unread) shouldBe "Kinematics: not read (too large)"
        }

        "without PMI data the pmi block says not_read with no items" {
            val pmi = json(model(plain))["pmi"]!!.jsonObject
            pmi["status"]!!.jsonPrimitive.content shouldBe "not_read"
            pmi["items"] shouldBe JsonArray(emptyList())
            pmi.keys shouldBe setOf("status", "items", "unrecognised", "truncated", "reason")
        }

        val allKinds =
            ImportedPmi(
                ImportedPmiStatus.READ,
                listOf<PmiRead>(
                    PmiRead.Datum("A", 123),
                    PmiRead.LinearDistance(12, 34, 10.0, -0.1, 0.1),
                    PmiRead.Size(PmiSizeKind.DIAMETER, listOf(56), 20.0, -0.05, 0.05),
                    PmiRead.Size(PmiSizeKind.WIDTH, listOf(7, 9), 8.0, -0.1, 0.1),
                    PmiRead.FormTolerance(PmiFormKind.FLATNESS, 12, 0.05),
                    PmiRead.DatumTolerance(PmiDatumToleranceKind.PARALLELISM, 12, 0.05, listOf("A", "B")),
                ).map { ImportedPmiItem(it, 0) },
                unrecognised = 1,
                truncated = false,
            )

        "PMI items come out with fixed kind names and the keys of their kind" {
            val pmi = json(model(plain, pmi = allKinds))["pmi"]!!.jsonObject
            pmi["status"]!!.jsonPrimitive.content shouldBe "read"
            pmi["unrecognised"]!!.jsonPrimitive.content shouldBe "1"
            val items = pmi["items"]!!.jsonArray.map { it.jsonObject }
            items.map { it["kind"]!!.jsonPrimitive.content } shouldBe
                listOf("datum", "linearDistance", "diameter", "width", "flatness", "parallelism")
            items[0].keys shouldBe setOf("kind", "label", "stepFaces", "partIndex")
            items[1].keys shouldBe setOf("kind", "stepFaces", "nominal", "lower", "upper", "partIndex")
            items[2].keys shouldBe setOf("kind", "stepFaces", "nominal", "lower", "upper", "partIndex")
            items[4].keys shouldBe setOf("kind", "stepFaces", "zone", "partIndex")
            items[5].keys shouldBe setOf("kind", "stepFaces", "zone", "datums", "partIndex")
            items[5]["datums"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("A", "B")
            items[3]["stepFaces"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("7", "9")
            items[0]["partIndex"]!!.jsonPrimitive.content shouldBe "0"
        }

        "the text report has a PMI block with entity numbers" {
            val text = importText(command, model(plain, pmi = allKinds), null, null)
            text shouldContain "PMI: 6 items, 1 not recognised"
            text shouldContain "datum A  face #123"
            text shouldContain "distance #12 -> #34  10.000 mm  -0.100/+0.100"
            text shouldContain "parallelism #12  zone 0.050 mm  datums A|B"
        }

        fun assembled(
            effectivity: ImportedEffectivity?,
            effectivities: ImportedEffectivities?,
        ): ImportedStepModel {
            val m = model(plain)
            val component =
                ImportedComponent(
                    "U-1",
                    null,
                    XcafNodeKind.PART,
                    0,
                    rigid,
                    effectivity = effectivity,
                )
            return ImportedStepModel(
                prescan = m.prescan,
                stats = m.stats,
                lengthUnit = m.lengthUnit,
                structureSource = m.structureSource,
                parts = m.parts,
                assemblies = listOf(ImportedAssembly(0, "TOP", null, listOf(component))),
                roots = listOf(ImportedRoot(XcafNodeKind.ASSEMBLY, 0)),
                occurrences = m.occurrences,
                totals = m.totals,
                warnings = m.warnings,
                effectivities = effectivities,
            )
        }

        fun component(m: ImportedStepModel): JsonObject =
            json(m)["assemblies"]!!
                .jsonArray[0]
                .jsonObject["components"]!!
                .jsonArray[0]
                .jsonObject

        fun totals(
            status: EffectivityReadStatus,
            reason: String? = null,
            count: Int = 0,
        ) = ImportedEffectivities(status, count, count, count, count > 0, reason)

        "without a stated effectivity neither key appears (ADR-0237)" {
            for (totals in listOf(null, totals(EffectivityReadStatus.NONE))) {
                val m = assembled(null, totals)
                component(m).keys shouldBe setOf("name", "usageId", "child", "placement", "colour")
                json(m).keys shouldBe json(model(plain)).keys
                importText(command, m, null, null) shouldNotContain "ffectivit"
            }
        }

        "ranges have their own key, their kind and only the values stated (ADR-0237)" {
            val ranges =
                listOf(
                    ImportedEffectivityRange("D", EffectivityRange.Dates(null, LocalDate.of(2027, 12, 31))),
                    ImportedEffectivityRange("S", EffectivityRange.SerialNumbers("100", null)),
                    ImportedEffectivityRange("L", EffectivityRange.Lot("L-7", 50), "each"),
                )
            val stated = ImportedEffectivity(ImportedEffectivityState.READ, listOf("N"), ranges)
            val m = assembled(stated, totals(EffectivityReadStatus.READ))
            val block = component(m)["effectivity"]!!.jsonObject
            block.keys shouldBe setOf("state", "ids", "ranges")
            val listed = block["ranges"]!!.jsonArray.map { it.jsonObject }
            listed.map { it.keys } shouldBe
                listOf(
                    setOf("id", "kind", "until"),
                    setOf("id", "kind", "from"),
                    setOf("id", "kind", "lot", "size", "unit"),
                )
            listed.map { it["kind"]!!.jsonPrimitive.content } shouldBe listOf("dates", "serial", "lot")
            importText(command, m, null, null) shouldContain
                "effectivity N, D (until 2027-12-31), S (serial numbers from 100), L (lot L-7, 50 each) " +
                "(stated in the file)"
        }

        "names and ranges together are listed up to 16" {
            val names = (1..10).map { "N$it" }
            val ranges =
                (1..10).map { ImportedEffectivityRange("R$it", EffectivityRange.SerialNumbers("1", "2")) }
            val m =
                assembled(
                    ImportedEffectivity(ImportedEffectivityState.READ, names, ranges),
                    totals(EffectivityReadStatus.READ),
                )
            val text = importText(command, m, null, null)
            text shouldContain "N10, R1 (serial numbers 1 to 2)"
            text shouldContain "R6 (serial numbers 1 to 2) and 4 more (stated in the file)"
            text shouldNotContain "R7 "
        }

        "each effectivity state has its JSON and text form" {
            for (state in ImportedEffectivityState.entries) {
                val ids = if (state == ImportedEffectivityState.READ) listOf("E-1", "E-2") else emptyList()
                val m = assembled(ImportedEffectivity(state, ids), totals(EffectivityReadStatus.READ))
                val block = component(m)["effectivity"]!!.jsonObject
                block.keys shouldBe setOf("state", "ids")
                block["state"]!!.jsonPrimitive.content shouldBe state.name.lowercase()
                block["ids"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe ids
                val expected =
                    when (state) {
                        ImportedEffectivityState.READ -> "effectivity E-1, E-2 (stated in the file)"
                        ImportedEffectivityState.NOT_EVALUATED -> "effectivity not evaluated"
                        ImportedEffectivityState.INVALID -> "effectivity invalid"
                        ImportedEffectivityState.UNREADABLE -> "effectivity unreadable"
                    }
                importText(command, m, null, null) shouldContain expected
            }
        }

        "at most 16 ids are printed, the JSON holds all" {
            val ids = (1..20).map { "E$it" }
            val m =
                assembled(
                    ImportedEffectivity(ImportedEffectivityState.READ, ids),
                    totals(EffectivityReadStatus.READ),
                )
            importText(command, m, null, null) shouldContain "E16 and 4 more (stated in the file)"
            component(m)["effectivity"]!!.jsonObject["ids"]!!.jsonArray.size shouldBe 20
        }

        "the totals appear when something is stated or reading failed" {
            val read = assembled(null, totals(EffectivityReadStatus.READ, count = 2))
            val block = json(read)["effectivities"]!!.jsonObject
            block.keys shouldBe setOf("status", "notEvaluated", "unassigned", "unrecognised", "truncated")
            importText(command, read, null, null) shouldContain
                "Effectivities: 2 not evaluated, 2 usage(s) not assigned to a component, 2 not recognised, truncated"
            val failed = assembled(null, totals(EffectivityReadStatus.NOT_READ, "why"))
            json(failed)["effectivities"]!!.jsonObject["reason"]!!.jsonPrimitive.content shouldBe "why"
            importText(command, failed, null, null) shouldContain "Effectivities: not read (why)"
        }

        fun configured(configurations: ImportedConfigurations?): ImportedStepModel {
            val m = model(plain)
            return ImportedStepModel(
                prescan = m.prescan,
                stats = m.stats,
                lengthUnit = m.lengthUnit,
                structureSource = m.structureSource,
                parts = m.parts,
                assemblies = m.assemblies,
                roots = m.roots,
                occurrences = m.occurrences,
                totals = m.totals,
                warnings = m.warnings,
                configurations = configurations,
            )
        }

        fun changed(changes: ImportedChanges?): ImportedStepModel {
            val m = model(plain)
            return ImportedStepModel(
                prescan = m.prescan,
                stats = m.stats,
                lengthUnit = m.lengthUnit,
                structureSource = m.structureSource,
                parts = m.parts,
                assemblies = m.assemblies,
                roots = m.roots,
                occurrences = m.occurrences,
                totals = m.totals,
                warnings = m.warnings,
                changes = changes,
            )
        }

        fun changes(
            requests: List<ImportedChangeRequest> = emptyList(),
            orders: List<ImportedChangeOrder> = emptyList(),
            status: ChangeReadStatus = ChangeReadStatus.READ,
            reason: String? = null,
            count: Int = 0,
        ) = ImportedChanges(status, requests, orders, count, count, count > 0, reason)

        "without a stated change the key is left out (ADR-0239)" {
            for (none in listOf(null, changes(status = ChangeReadStatus.NONE))) {
                json(changed(none)).keys shouldBe json(model(plain)).keys
                importText(command, changed(none), null, null) shouldNotContain "Change requests"
            }
        }

        "the changes have their JSON and text form" {
            val who = ImportedChangeRequester("p1", "Last", "First", "Org")
            val full =
                ImportedChangeRequest(
                    "CR-1",
                    "2",
                    "why",
                    "wider",
                    listOf(ImportedAffectedRevision("P", "B"), ImportedAffectedRevision("Q", null)),
                    ImportedApprovalDetailState.READ,
                    who,
                )
            val bare =
                ImportedChangeRequest(
                    "CR-2",
                    null,
                    null,
                    null,
                    emptyList(),
                    ImportedApprovalDetailState.NONE,
                    null,
                )
            val unclear =
                ImportedChangeRequest(
                    "CR-3",
                    null,
                    null,
                    null,
                    emptyList(),
                    ImportedApprovalDetailState.AMBIGUOUS,
                    null,
                )
            val order = ImportedChangeOrder("CO-1", "do it", listOf("CR-1", "CR-2"))
            val m = changed(changes(listOf(full, bare, unclear), listOf(order)))
            val block = json(m)["changes"]!!.jsonObject
            block.keys shouldBe setOf("status", "requests", "orders", "notEvaluated", "unrecognised", "truncated")
            val requests = block["requests"]!!.jsonArray.map { it.jsonObject }
            requests[0].keys shouldBe
                setOf("id", "version", "purpose", "description", "revisions", "requester")
            requests[0]["requester"]!!.jsonObject.keys shouldBe
                setOf("state", "personId", "lastName", "firstName", "organization")
            requests[1].keys shouldBe setOf("id", "revisions")
            requests[2]["requester"]!!.jsonObject.keys shouldBe setOf("state")
            block["orders"]!!.jsonArray[0].jsonObject.keys shouldBe setOf("id", "description", "requests")
            val text = importText(command, m, null, null)
            text shouldContain "Change requests (stated in the file):"
            text shouldContain "  request [CR-1]  wider"
            text shouldContain "    affects P  revision B"
            text shouldContain "    affects Q  no revision stated"
            text shouldContain "    requester First Last [p1] of Org"
            text shouldContain "    requester ambiguous"
            text shouldContain "  order [CO-1]  do it"
            text shouldContain "    requests CR-1, CR-2"
        }

        "the change report is bounded" {
            val revisions = (1..1000).map { ImportedAffectedRevision("D$it", null) }
            val requests =
                (1..40).map {
                    ImportedChangeRequest(
                        "R$it",
                        null,
                        null,
                        null,
                        revisions,
                        ImportedApprovalDetailState.NONE,
                        null,
                    )
                }
            val m = changed(changes(requests))
            val text = importText(command, m, null, null)
            text shouldContain "    and 984 more"
            text shouldContain "  and 8 more"
            text shouldNotContain "[R33]"
            val block = json(m)["changes"]!!.jsonObject
            val listed = block["requests"]!!.jsonArray.map { it.jsonObject }
            val entries = listed.size + listed.sumOf { it["revisions"]!!.jsonArray.size }
            entries shouldBe MAX_JSON_CHANGE_ENTRIES
            block["truncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "omissions and a failed change read are reported" {
            val omitted = changed(changes(count = 2))
            importText(command, omitted, null, null) shouldContain
                "  omitted: 2 not evaluated, 2 not recognised, truncated"
            val failed = changed(changes(status = ChangeReadStatus.NOT_READ, reason = "why"))
            json(failed)["changes"]!!.jsonObject["reason"]!!.jsonPrimitive.content shouldBe "why"
            importText(command, failed, null, null) shouldContain "Change requests: not read (why)"
        }

        fun configurations(
            items: List<ImportedConfigurationItem>,
            status: ConfigurationReadStatus = ConfigurationReadStatus.READ,
            reason: String? = null,
            count: Int = 0,
        ) = ImportedConfigurations(status, items, count, count, count > 0, reason)

        "without a stated configuration the key is left out (ADR-0238)" {
            for (none in listOf(null, configurations(emptyList(), ConfigurationReadStatus.NONE))) {
                json(configured(none)).keys shouldBe json(model(plain)).keys
                importText(command, configured(none), null, null) shouldNotContain "onfiguration"
            }
        }

        "the configurations have their JSON and text form" {
            val concept = ImportedProductConcept("PC", "Family", null, "home")
            val designs = listOf(ImportedDesign("P", "B"), ImportedDesign("Q", null))
            val full = ImportedConfigurationItem("CI", "Name", "d", "p", concept, designs)
            val bare = ImportedConfigurationItem("CI-2", "Other", null, null, null, emptyList())
            val m = configured(configurations(listOf(full, bare)))
            val block = json(m)["configurations"]!!.jsonObject
            block.keys shouldBe setOf("status", "items", "notEvaluated", "unrecognised", "truncated")
            val items = block["items"]!!.jsonArray.map { it.jsonObject }
            items[0].keys shouldBe setOf("id", "name", "description", "purpose", "concept", "designs")
            items[0]["concept"]!!.jsonObject.keys shouldBe setOf("id", "name", "marketSegment")
            items[0]["designs"]!!.jsonArray.map { it.jsonObject.keys } shouldBe
                listOf(setOf("productId", "revision"), setOf("productId"))
            items[1].keys shouldBe setOf("id", "name", "designs")
            val text = importText(command, m, null, null)
            text shouldContain "Configurations (stated in the file):"
            text shouldContain "  Name [CI]  concept Family [PC], market segment home"
            text shouldContain "    design P  revision B"
            text shouldContain "    design Q  no revision stated"
            text shouldContain "  Other [CI-2]  concept not stated"
            text shouldNotContain "omitted"
        }

        "text shows 32 items and 16 designs, the JSON bounds the designs" {
            val designs = (1..1000).map { ImportedDesign("D$it", null) }
            val items = (1..40).map { ImportedConfigurationItem("I$it", "n", null, null, null, designs) }
            val m = configured(configurations(items))
            val text = importText(command, m, null, null)
            text shouldContain "    and 984 more"
            text shouldContain "  and 8 more"
            text shouldNotContain "[I33]"
            val block = json(m)["configurations"]!!.jsonObject
            block["items"]!!.jsonArray.sumOf { it.jsonObject["designs"]!!.jsonArray.size } shouldBe 5000
            block["truncated"]!!.jsonPrimitive.content shouldBe "true"
        }

        "omissions and a failed read are reported" {
            val omitted = configured(configurations(emptyList(), count = 2))
            importText(command, omitted, null, null) shouldContain
                "  omitted: 2 not evaluated, 2 not recognised, truncated"
            val failed = configured(configurations(emptyList(), ConfigurationReadStatus.NOT_READ, "why"))
            json(failed)["configurations"]!!.jsonObject["reason"]!!.jsonPrimitive.content shouldBe "why"
            importText(command, failed, null, null) shouldContain "Configurations: not read (why)"
        }

        "the occurrence key set includes colour (ADR-0045), null without a colour" {
            val occurrence = json(model(plain))["occurrences"]!!.jsonArray[0].jsonObject
            occurrence.keys shouldBe setOf("path", "part", "placement", "boundingBox", "colour")
            occurrence["colour"] shouldBe JsonNull
        }

        "an occurrence colour comes out as r, g, b, alpha" {
            val m = model(plain)
            val coloured =
                ImportedStepModel(
                    prescan = m.prescan,
                    stats = m.stats,
                    lengthUnit = m.lengthUnit,
                    structureSource = m.structureSource,
                    parts = m.parts,
                    assemblies = m.assemblies,
                    roots = m.roots,
                    occurrences = listOf(ImportedOccurrence(emptyList(), 0, rigid, null, RgbColor(1.0, 0.0, 0.0))),
                    totals = m.totals,
                    warnings = m.warnings,
                )
            val colour = json(coloured)["occurrences"]!!.jsonArray[0].jsonObject["colour"]!!.jsonObject
            colour.keys shouldBe setOf("r", "g", "b", "alpha")
        }

        "the ignored block keeps exactly colours, layers and pmi with their occurrence counts" {
            val ignored = json(model(plain))["ignored"]!!.jsonObject
            ignored.keys shouldBe setOf("colours", "layers", "pmi")
            ignored["pmi"]!!.jsonPrimitive.content shouldBe "1"
            ignored["colours"]!!.jsonPrimitive.content shouldBe "0"
        }

        "the part key set is the pre-Welle-R set plus colour, layers, faceStyles and (ADR-0042) edgeStyles" {
            json(model(plain))["parts"]!!.jsonArray[0].jsonObject.keys shouldBe
                setOf(
                    "index",
                    "name",
                    "productId",
                    "volume",
                    "topology",
                    "boundingBox",
                    "colour",
                    "layers",
                    "faceStyles",
                    "edgeStyles",
                    "revision",
                )
        }

        "the revisions block and a part revision have one form for every state (ADR-0232)" {
            val none = json(model(plain))
            none["revisions"]!!.jsonObject.keys shouldBe
                setOf("status", "reason", "notEvaluated", "unassigned", "unrecognised", "truncated")
            none["revisions"]!!.jsonObject["status"]!!.jsonPrimitive.content shouldBe "not_read"
            none["parts"]!!.jsonArray[0].jsonObject["revision"] shouldBe JsonNull
            jsonRevisions(ImportedRevisions(RevisionReadStatus.NONE, 0, 0, 0, false, null)).keys shouldBe
                setOf("status", "notEvaluated", "unassigned", "unrecognised", "truncated")
            revisionSummaryText(ImportedRevisions(RevisionReadStatus.READ, 0, 0, 0, false, null)) shouldBe null
            revisionSummaryText(ImportedRevisions(RevisionReadStatus.READ, 1, 2, 3, true, null)) shouldBe
                "Revisions: 1 approval item(s) not on a revision, 2 revision(s) not assigned to a part, " +
                "3 approval(s) not recognised, truncated"

            val lines =
                mapOf(
                    ImportedApprovalState.NONE to "    revision B",
                    ImportedApprovalState.READ to "    revision B  status approved (stated in the file)",
                    ImportedApprovalState.UNKNOWN to "    revision B  status unknown 'released' (stated in the file)",
                    ImportedApprovalState.CONFLICTING to
                        "    revision B  status conflicting (2 approvals in the file)",
                )
            for ((state, line) in lines) {
                val revision =
                    ImportedRevision(
                        "B",
                        null,
                        state,
                        RevisionStatus.APPROVED.takeIf { state == ImportedApprovalState.READ },
                        when (state) {
                            ImportedApprovalState.READ -> "approved"
                            ImportedApprovalState.UNKNOWN -> "released"
                            else -> null
                        },
                        if (state == ImportedApprovalState.NONE) 0 else 2,
                    )
                revisionText(revision) shouldBe line
                val block = jsonRevision(revision).jsonObject
                block.keys shouldBe setOf("id", "description", "approval")
                block["description"] shouldBe JsonNull
                val approval = block["approval"]!!.jsonObject
                approval.keys shouldBe setOf("state", "status", "text", "count")
                approval["state"]!!.jsonPrimitive.content shouldBe state.name.lowercase()
                val part = ImportedPart(0, "A", null, null, 1.0, null, null, revision = revision)
                importText(command, model(part), null, null) shouldContain line
            }
            revisionText(ImportedRevision(null, null, ImportedApprovalState.NONE, null, null, 0)) shouldBe
                "    revision (not stated)"
        }

        "a sequence adds keys only when the file states something, with fixed texts per state (ADR-0236)" {
            fun revision(
                sequence: ImportedRevisionSequence,
                id: String? = "C",
            ) = ImportedRevision(id, null, ImportedApprovalState.NONE, null, null, 0, sequence = sequence)

            fun earlier(id: String?) = ImportedRevision(id, null, ImportedApprovalState.NONE, null, null, 0)

            val none = revision(ImportedRevisionSequence(ImportedSequenceState.NONE))
            jsonRevision(none).jsonObject.keys shouldBe setOf("id", "description", "approval")

            val read =
                revision(ImportedRevisionSequence(ImportedSequenceState.READ, listOf(earlier("B"), earlier(null))))
            revisionText(read) shouldBe
                "    revision C\n        earlier revisions B, (not stated) (stated in the file)"
            val block = jsonRevision(read).jsonObject["sequence"]!!.jsonObject
            block.keys shouldBe setOf("state", "earlier", "laterStated")
            block["state"]!!.jsonPrimitive.content shouldBe "read"
            block["earlier"]!!.jsonArray.map { it.jsonObject.keys }.toSet() shouldBe
                setOf(setOf("id", "description", "approval"))

            val many = List(18) { earlier("r$it") }
            revisionText(revision(ImportedRevisionSequence(ImportedSequenceState.READ, many)))!! shouldContain
                "r14, r15 and 2 more (stated in the file)"

            for (state in listOf(
                ImportedSequenceState.AMBIGUOUS,
                ImportedSequenceState.INVALID,
                ImportedSequenceState.UNREADABLE,
            )) {
                val word = state.name.lowercase()
                val broken = revision(ImportedRevisionSequence(state))
                revisionText(broken) shouldBe "    revision C\n        earlier revisions $word"
                val json = jsonRevision(broken).jsonObject["sequence"]!!.jsonObject
                json["state"]!!.jsonPrimitive.content shouldBe word
                json["earlier"] shouldBe JsonArray(emptyList())
            }

            val later = revision(ImportedRevisionSequence(ImportedSequenceState.NONE, laterStated = true))
            revisionText(later) shouldBe "    revision C\n        a later revision is stated in the file"
            jsonRevision(later)
                .jsonObject["sequence"]!!
                .jsonObject["laterStated"]!!
                .jsonPrimitive.content shouldBe
                "true"

            val totals =
                ImportedRevisions(
                    RevisionReadStatus.READ,
                    0,
                    0,
                    0,
                    false,
                    null,
                    relationshipsNotEvaluated = 1,
                    relationshipsUnrecognised = 2,
                    sequenceTruncated = true,
                )
            val json = jsonRevisions(totals)
            json["relationshipsNotEvaluated"]!!.jsonPrimitive.content shouldBe "1"
            json["relationshipsUnrecognised"]!!.jsonPrimitive.content shouldBe "2"
            json["sequenceTruncated"]!!.jsonPrimitive.content shouldBe "true"
            revisionSummaryText(totals) shouldBe
                "Revisions: 1 formation relationship(s) not a sequence, 2 sequence relationship(s) not recognised, " +
                "revision sequences truncated"
        }

        "approver and date add keys only when the file states something, with fixed texts per state (ADR-0235)" {
            fun revision(
                approverState: ImportedApprovalDetailState,
                dateState: ImportedApprovalDetailState,
            ) = ImportedRevision(
                "B",
                null,
                ImportedApprovalState.READ,
                RevisionStatus.APPROVED,
                "approved",
                1,
                approverState,
                ImportedApprover("E-17", "Mustermann", "Erika", "Example GmbH", "design release")
                    .takeIf { approverState == ImportedApprovalDetailState.READ },
                dateState,
                LocalDate.of(2026, 1, 15).takeIf { dateState == ImportedApprovalDetailState.READ },
            )
            val head = "    revision B  status approved (stated in the file)"
            val full = revision(ImportedApprovalDetailState.READ, ImportedApprovalDetailState.READ)
            revisionText(full) shouldBe
                head + "\n        approval by 'Erika Mustermann' (id 'E-17'), organization 'Example GmbH', " +
                "role 'design release', date 2026-01-15 (stated in the file)"
            val approval = jsonRevision(full).jsonObject["approval"]!!.jsonObject
            approval.keys shouldBe setOf("state", "status", "text", "count", "approver", "date")
            approval["approver"]!!.jsonObject.keys shouldBe
                setOf("state", "personId", "lastName", "firstName", "organization", "role")
            approval["date"]!!.jsonObject.keys shouldBe setOf("state", "value")
            approval["date"]!!.jsonObject["value"]!!.jsonPrimitive.content shouldBe "2026-01-15"

            for (state in listOf(ImportedApprovalDetailState.AMBIGUOUS, ImportedApprovalDetailState.UNREADABLE)) {
                val word = state.name.lowercase()
                val broken = revision(state, state)
                revisionText(broken) shouldBe
                    "$head\n        approval approver $word, date $word (stated in the file)"
                val block = jsonRevision(broken).jsonObject["approval"]!!.jsonObject
                block["approver"]!!.jsonObject["state"]!!.jsonPrimitive.content shouldBe word
                block["approver"]!!.jsonObject["lastName"] shouldBe JsonNull
                block["date"]!!.jsonObject["value"] shouldBe JsonNull
            }

            val dateOnly = revision(ImportedApprovalDetailState.NONE, ImportedApprovalDetailState.READ)
            revisionText(dateOnly) shouldBe "$head\n        approval date 2026-01-15 (stated in the file)"
            jsonRevision(dateOnly).jsonObject["approval"]!!.jsonObject.keys shouldBe
                setOf("state", "status", "text", "count", "date")

            val neither = revision(ImportedApprovalDetailState.NONE, ImportedApprovalDetailState.NONE)
            revisionText(neither) shouldBe head
            jsonRevision(neither).jsonObject["approval"]!!.jsonObject.keys shouldBe
                setOf("state", "status", "text", "count")

            val truncated =
                ImportedRevisions(RevisionReadStatus.READ, 0, 0, 0, false, null, detailsTruncated = true)
            jsonRevisions(truncated)["detailsTruncated"]!!.jsonPrimitive.content shouldBe "true"
            revisionSummaryText(truncated) shouldBe "Revisions: approvers and dates not read"
        }

        "without styles colour is null and layers, faceStyles and edgeStyles are empty" {
            val part = json(model(plain))["parts"]!!.jsonArray[0].jsonObject
            part["colour"] shouldBe JsonNull
            part["layers"] shouldBe JsonArray(emptyList())
            part["faceStyles"] shouldBe JsonArray(emptyList())
            part["edgeStyles"] shouldBe JsonArray(emptyList())
            json(model(plain))["sourceLengthUnit"] shouldBe JsonNull
            json(model(plain))["presentation"] shouldBe JsonNull
        }

        "styles come out with their values, in the given order, and bodies carry colour and layers" {
            val styled =
                ImportedPart(
                    0,
                    "Styled",
                    null,
                    null,
                    1000.0,
                    null,
                    null,
                    bodies = listOf(ImportedBody(6.0, 6, RgbColor(1.0, 0.0, 0.0), listOf("B"))),
                    color = RgbColor(1.0, 0.5, 0.0),
                    layers = listOf("Layer-A", "Layer-B"),
                    faceStyles =
                        listOf(
                            ImportedFaceStyle(2, RgbColor(0.0, 0.0, 1.0), listOf("F")),
                            ImportedFaceStyle(5, null, listOf("G")),
                        ),
                    edgeStyles =
                        listOf(
                            ImportedEdgeStyle(3, RgbColor(1.0, 0.0, 0.0)),
                            ImportedEdgeStyle(7, RgbColor(0.0, 0.5, 0.0)),
                        ),
                    surfaceTypes = mapOf("plane" to 5, "bsplineSurface" to 1),
                )
            val unit = StepLengthUnitInfo(LengthUnitState.DECLARED, listOf("INCH"), 25.4)
            val doc =
                json(model(styled, ImportPresentation(2, 3, listOf("A", "B"), 1, 0, 0), unit))
            val part = doc["parts"]!!.jsonArray[0].jsonObject
            part["colour"]!!
                .jsonObject["g"]!!
                .jsonPrimitive.content
                .toDouble() shouldBe (0.5 plusOrMinus 1e-12)
            part["layers"]!!.jsonArray.map { it.jsonPrimitive.content } shouldBe listOf("Layer-A", "Layer-B")
            val faces = part["faceStyles"]!!.jsonArray.map { it.jsonObject }
            faces.map { it["face"]!!.jsonPrimitive.content } shouldBe listOf("2", "5")
            faces[1]["colour"] shouldBe JsonNull
            val edges = part["edgeStyles"]!!.jsonArray.map { it.jsonObject }
            edges.map { it.keys } shouldBe listOf(setOf("edge", "colour"), setOf("edge", "colour"))
            edges.map { it["edge"]!!.jsonPrimitive.content } shouldBe listOf("3", "7")
            edges[1]["colour"]!!
                .jsonObject["g"]!!
                .jsonPrimitive.content
                .toDouble() shouldBe (0.5 plusOrMinus 1e-12)
            part["surfaceTypes"]!!.jsonObject.keys shouldBe setOf("plane", "bsplineSurface")
            val body = part["bodies"]!!.jsonArray[0].jsonObject
            body.keys shouldBe setOf("volume", "faces", "colour", "layers")
            val u = doc["sourceLengthUnit"]!!.jsonObject
            u.keys shouldBe setOf("state", "names", "factorToMm")
            u["state"]!!.jsonPrimitive.content shouldBe "declared"
            u["factorToMm"]!!.jsonPrimitive.content.toDouble() shouldBe 25.4
            doc["presentation"]!!.jsonObject.keys shouldBe
                setOf(
                    "coloredTargets",
                    "layerAssignments",
                    "layers",
                    "unattached",
                    "instanceStylesIgnored",
                    "truncated",
                )
        }

        "the colour object carries alpha, 1.0 for an opaque colour and the opacity otherwise (ADR-0042)" {
            fun colourOf(c: RgbColor): JsonObject {
                val part = ImportedPart(0, "A", null, null, 1.0, null, null, color = c)
                return json(model(part))["parts"]!!.jsonArray[0].jsonObject["colour"]!!.jsonObject
            }
            colourOf(RgbColor(1.0, 0.5, 0.0)).keys shouldBe setOf("r", "g", "b", "alpha")
            colourOf(RgbColor(1.0, 0.5, 0.0))["alpha"]!!.jsonPrimitive.content.toDouble() shouldBe 1.0
            colourOf(RgbColor(1.0, 0.5, 0.0, 0.25))["alpha"]!!.jsonPrimitive.content.toDouble() shouldBe 0.25
        }

        "the text report prints alpha only below 1.0 and one line per coloured edge (ADR-0042)" {
            val styled =
                ImportedPart(
                    0,
                    "Styled",
                    null,
                    null,
                    1000.0,
                    null,
                    null,
                    color = RgbColor(1.0, 0.5, 0.0, 0.5),
                    faceStyles = listOf(ImportedFaceStyle(3, RgbColor(0.0, 0.0, 1.0), emptyList())),
                    edgeStyles = listOf(ImportedEdgeStyle(4, RgbColor(1.0, 0.0, 0.0))),
                )
            val text = importText(command, model(styled), null, null)
            text.contains("    colour (1, 0.5, 0) alpha 0.5") shouldBe true
            text.contains("    face 3  colour (0, 0, 1)") shouldBe true
            text.contains("    face 3  colour (0, 0, 1) alpha") shouldBe false
            text.contains("    edge 4  colour (1, 0, 0)") shouldBe true
            text.contains("    edge 4  colour (1, 0, 0) alpha") shouldBe false
        }

        "a missing unit reports state missing with a null factor" {
            val doc = json(model(plain, unit = StepLengthUnitInfo(LengthUnitState.MISSING, emptyList(), null)))
            doc["sourceLengthUnit"]!!.jsonObject["factorToMm"] shouldBe JsonNull
            doc["sourceLengthUnit"]!!.jsonObject["state"]!!.jsonPrimitive.content shouldBe "missing"
        }

        "the text report shows unit, colour, layers and styled faces on short lines" {
            val styled =
                ImportedPart(
                    0,
                    "Styled",
                    null,
                    null,
                    1000.0,
                    null,
                    null,
                    color = RgbColor(1.0, 0.5, 0.0),
                    layers = listOf("Layer-A"),
                    faceStyles = listOf(ImportedFaceStyle(3, RgbColor(0.0, 0.0, 1.0), listOf("Layer-F"))),
                )
            val unit = StepLengthUnitInfo(LengthUnitState.DECLARED, listOf("INCH"), 25.4)
            val text = importText(command, model(styled, unit = unit), null, null)
            text.contains("unit mm (file: INCH)") shouldBe true
            text.contains("    colour (1, 0.5, 0)  layers [Layer-A]") shouldBe true
            text.contains("    face 3  colour (0, 0, 1)  layers [Layer-F]") shouldBe true
            text.lines().all { it.length <= 160 } shouldBe true
            val missing =
                importText(
                    command,
                    model(plain, unit = StepLengthUnitInfo(LengthUnitState.MISSING, emptyList(), null)),
                    null,
                    null,
                )
            missing.contains("unit mm (file: none declared)") shouldBe true
        }

        "control characters in layer names never reach the output (they are removed natively)" {
            // The native layer drops control characters; the JSON writer additionally escapes any that remain.
            val part = ImportedPart(0, "L", null, null, 1.0, null, null, layers = listOf("a\u0007b"))
            val text = json(model(part)).toString()
            text shouldNotContain "\u0007"
        }
    })
