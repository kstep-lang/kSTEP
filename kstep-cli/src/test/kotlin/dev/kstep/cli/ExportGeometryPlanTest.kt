package dev.kstep.cli

import dev.kstep.geometry.OcctAvailability
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

private val available = OcctAvailability.Available("test-library", "7.9.3")
private val unavailable = OcctAvailability.Unavailable("no bridge")

class ExportGeometryPlanTest :
    StringSpec({
        "placements without any shape are ignored with a note, never silently" {
            val plan = planExportGeometry(0, false, unavailable, placementCount = 2)
            plan.shouldBeInstanceOf<ExportGeometryPlan.StructureOnly>()
            plan.ignoredPlacementsNote shouldBe "2 placement(s) ignored: the script registers no shape(...)"
        }

        "without placements no note is produced (byte-identical structure export path)" {
            val plan = planExportGeometry(0, false, unavailable)
            plan shouldBe ExportGeometryPlan.StructureOnly()
        }

        "placements with shapes but without OCCT are reported as ignored" {
            val plan = planExportGeometry(3, false, unavailable, placementCount = 1)
            plan.shouldBeInstanceOf<ExportGeometryPlan.StructureOnly>()
            plan.unmergedReason shouldBe "no bridge"
            plan.ignoredPlacementsNote shouldBe "1 placement(s) ignored: no geometry was merged (OCCT unavailable)"
        }

        "with OCCT and shapes the plan is Merge regardless of placements" {
            planExportGeometry(3, false, available, placementCount = 3) shouldBe ExportGeometryPlan.Merge
            planExportGeometry(3, true, available) shouldBe ExportGeometryPlan.Merge
        }

        "--require-geometry keeps failing closed when there is no geometry or no OCCT" {
            planExportGeometry(
                0,
                true,
                unavailable,
                placementCount = 2,
            ).shouldBeInstanceOf<ExportGeometryPlan.Fail>().code shouldBe
                "KSTEP-S-006"
            planExportGeometry(
                2,
                true,
                unavailable,
                placementCount = 2,
            ).shouldBeInstanceOf<ExportGeometryPlan.Fail>().code shouldBe
                "KSTEP-S-007"
        }

        "countPlacedUsages counts one per context-dependent shape representation" {
            countPlacedUsages(
                "#1=CONTEXT_DEPENDENT_SHAPE_REPRESENTATION(#2,#3);\n#4=CONTEXT_DEPENDENT_SHAPE_REPRESENTATION(#5,#6);",
            ) shouldBe
                2
            countPlacedUsages("#1=PRODUCT_DEFINITION_SHAPE('','',#2);") shouldBe 0
        }
    })

class ExportGeometryPlanSketchTest :
    StringSpec({
        "sketches without shapes merge as sketches, with or without roots, even with --require-geometry and no OCCT" {
            val plan = ExportGeometryPlan.MergeSketch()
            planExportGeometry(0, false, unavailable, sketchCount = 1) shouldBe plan
            planExportGeometry(0, true, unavailable, sketchCount = 1) shouldBe plan
            planExportGeometry(0, false, unavailable, sketchCount = 2) shouldBe plan
            planExportGeometry(0, true, unavailable, sketchCount = 2, rootCount = 3) shouldBe plan
        }

        "placements and instance colours next to sketches without shapes are ignored with a note" {
            val plan =
                planExportGeometry(0, false, unavailable, placementCount = 1, instanceColourCount = 2, sketchCount = 1)
                    .shouldBeInstanceOf<ExportGeometryPlan.MergeSketch>()
            plan.ignoredPlacementsNote shouldBe
                "1 placement(s) and 2 instance colour(s) ignored: the script registers no shape(...)"
            plan.unmergedShapesReason shouldBe null
        }

        "a sketch together with shapes merges everything when OCCT is available" {
            planExportGeometry(1, false, available, sketchCount = 1) shouldBe ExportGeometryPlan.Merge
            planExportGeometry(2, true, available, sketchCount = 3, rootCount = 2) shouldBe ExportGeometryPlan.Merge
        }

        "a sketch together with shapes writes the sketches and skips the shapes when OCCT is unavailable" {
            val plan =
                planExportGeometry(2, false, unavailable, placementCount = 1, sketchCount = 1)
                    .shouldBeInstanceOf<ExportGeometryPlan.MergeSketch>()
            plan.unmergedShapesReason shouldBe unavailable.reason
            plan.ignoredPlacementsNote shouldBe "1 placement(s) ignored: no geometry was merged (OCCT unavailable)"
        }

        "a sketch together with shapes and --require-geometry fails closed when OCCT is unavailable" {
            val plan =
                planExportGeometry(1, true, unavailable, sketchCount = 1)
                    .shouldBeInstanceOf<ExportGeometryPlan.Fail>()
            plan.errorKind shouldBe "geometry_unavailable"
        }

        "without sketches the plan is unchanged" {
            planExportGeometry(0, false, unavailable) shouldBe ExportGeometryPlan.StructureOnly()
        }
    })

class ExportGeometryPlanPlacedSketchTest :
    StringSpec({
        "placements that target a sketch are applied (no ignored note) when there are no shapes" {
            val plan =
                planExportGeometry(
                    0,
                    false,
                    unavailable,
                    placementCount = 2,
                    instanceColourCount = 1,
                    sketchCount = 1,
                    placedSketchCount = 1,
                ).shouldBeInstanceOf<ExportGeometryPlan.MergeSketch>()
            plan.placeSketches shouldBe true
            plan.ignoredPlacementsNote shouldBe null
        }

        "without a placed sketch the legacy ignored note stays and nothing is applied" {
            val plan =
                planExportGeometry(0, false, unavailable, placementCount = 1, sketchCount = 1, placedSketchCount = 0)
                    .shouldBeInstanceOf<ExportGeometryPlan.MergeSketch>()
            plan.placeSketches shouldBe false
            plan.ignoredPlacementsNote shouldBe "1 placement(s) ignored: the script registers no shape(...)"
        }

        "a placed sketch next to shapes without OCCT keeps the legacy branch (shapes are skipped)" {
            val plan =
                planExportGeometry(1, false, unavailable, placementCount = 1, sketchCount = 1, placedSketchCount = 1)
                    .shouldBeInstanceOf<ExportGeometryPlan.MergeSketch>()
            plan.placeSketches shouldBe false
            plan.ignoredPlacementsNote shouldBe "1 placement(s) ignored: no geometry was merged (OCCT unavailable)"
        }

        "a placed sketch next to shapes merges everything when OCCT is available" {
            planExportGeometry(1, false, available, sketchCount = 1, placedSketchCount = 1) shouldBe
                ExportGeometryPlan.Merge
        }
    })

class GeometryFailureKindTest :
    StringSpec({
        "a PMI failure keeps its own errorKind, any other code is a generic geometry failure" {
            geometryFailureKind(dev.kstep.script.KStepScriptOutcomeCodes.PMI_INVALID) shouldBe "pmi_invalid"
            dev.kstep.script.KStepScriptOutcomeCodes.PMI_INVALID shouldBe "KSTEP-S-019"
            geometryFailureKind(dev.kstep.script.KStepScriptOutcomeCodes.GEOMETRY_EXPORT_FAILED) shouldBe
                "geometry_export_failed"
        }
    })
