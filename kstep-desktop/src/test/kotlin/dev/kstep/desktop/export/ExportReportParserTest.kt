package dev.kstep.desktop.export

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

class ExportReportParserTest :
    StringSpec({
        fun parse(
            json: String,
            format: ExportFormat = ExportFormat.STEP,
        ) = ExportReportParser.parse(json, format)

        "a STEP export with merged geometry is produced" {
            parse(
                """{"status":"success","outPath":"x","rootCount":1,"shapeCount":2,""" +
                    """"geometry":{"merged":true,"shapeCount":2,"occt":{"available":true}}}""",
            ) shouldBe ExportReport.Produced
        }

        "a STEP export of a script without shapes is a valid structure-only export" {
            parse("""{"status":"success","outPath":"x","rootCount":1,"shapeCount":0}""") shouldBe ExportReport.Produced
        }

        "shapes that were not merged are reported as unavailable, never as a good export" {
            val report =
                parse(
                    """{"status":"success","shapeCount":2,"geometry":{"merged":false,"shapeCount":2,""" +
                        """"occt":{"available":false,"reason":"no bridge"},"reason":"no bridge"}}""",
                )
            report.shouldBeInstanceOf<ExportReport.Unavailable>().reason shouldBe "no bridge"
        }

        "shapes without any geometry object are not trusted either" {
            parse("""{"status":"success","shapeCount":1}""").shouldBeInstanceOf<ExportReport.Unavailable>()
        }

        "a mesh export reports geometry, a summary as no geometry and a notice as unavailable" {
            parse("""{"status":"success","content":"geometry","occt":{"available":true}}""", ExportFormat.GLB) shouldBe
                ExportReport.Produced
            val none = parse("""{"status":"success","content":"summary"}""", ExportFormat.GLB)
            none
                .shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .code shouldBe "KSTEP-D-022"
            parse(
                """{"status":"success","content":"notice","fallbackReason":"occt_unavailable",""" +
                    """"occt":{"available":false,"reason":"no lib"}}""",
                ExportFormat.GLB,
            ).shouldBeInstanceOf<ExportReport.Unavailable>()
        }

        "geometry_unavailable is unavailable without OCCT and no geometry with OCCT" {
            parse(
                """{"status":"error","errorKind":"geometry_unavailable","occt":{"available":false,"reason":"r"}}""",
                ExportFormat.STL,
            ).shouldBeInstanceOf<ExportReport.Unavailable>()
            parse(
                """{"status":"error","errorKind":"geometry_unavailable","fallbackReason":"no_shapes","occt":{"available":true}}""",
                ExportFormat.STL,
            ).shouldBeInstanceOf<ExportReport.Failed>().errors.single().code shouldBe "KSTEP-D-022"
        }

        "geometry_required and a mesh problem are KSTEP-D-022" {
            parse("""{"status":"error","errorKind":"geometry_required"}""")
                .shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .code shouldBe "KSTEP-D-022"
            parse(
                """{"status":"error","errorKind":"mesh_export_invalid","message":"bad triangle count"}""",
                ExportFormat.STL,
            ).shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .code shouldBe "KSTEP-D-022"
        }

        "script errors keep their KSTEP-S codes and lines" {
            val report =
                parse(
                    """{"status":"error","errorKind":"compilation_error","code":"KSTEP-S-001",""" +
                        """"diagnostics":[{"severity":"ERROR","message":"nope","line":3,"column":4}]}""",
                )
            val error = report.shouldBeInstanceOf<ExportReport.Failed>().errors.single()
            error.code shouldBe "KSTEP-S-001"
            error.line shouldBe 3
        }

        "garbage never throws and is unreadable" {
            parse("not json").shouldBeInstanceOf<ExportReport.Unreadable>()
            parse("[1,2]").shouldBeInstanceOf<ExportReport.Unreadable>()
            parse("""{"status":"maybe"}""").shouldBeInstanceOf<ExportReport.Unreadable>()
            parse("""{"status":"error","errorKind":"zzz"}""").shouldBeInstanceOf<ExportReport.Failed>()
        }

        "a pmi_invalid export failure shows its message instead of an unknown error" {
            val json =
                """{"status":"error","errorKind":"pmi_invalid","code":"KSTEP-S-019","message":"datum A is not on a face"}"""
            val failed = parse(json).shouldBeInstanceOf<ExportReport.Failed>()
            failed.errors.single().message shouldBe "datum A is not on a face"
        }

        "a hostile message loses its ANSI escapes" {
            val report =
                parse("""{"status":"error","errorKind":"geometry_export_failed","message":"\u001b[31mred\u001b[0m"}""")
            report
                .shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .message shouldBe "red"
        }

        "a STEP export with sketches carries the counts as a note" {
            parse("""{"status":"success","shapeCount":0,"sketchCount":2,"curveCount":6,"sketches":[]}""") shouldBe
                ExportReport.ProducedWithNote("Saved with 2 sketch(es) (6 curve(s)).")
        }

        "a mesh export of a script with sketches says that sketches are not in the mesh" {
            parse(
                """{"status":"success","content":"geometry","sketchCount":1,"occt":{"available":true}}""",
                ExportFormat.GLB,
            ) shouldBe ExportReport.ProducedWithNote("Sketches are not part of GLB. Export STEP to keep them.")
            parse(
                """{"status":"success","content":"geometry","sketchCount":0,"occt":{"available":true}}""",
                ExportFormat.STL,
            ) shouldBe ExportReport.Produced
        }

        "hostile counts are clamped or ignored and never throw" {
            parse("""{"status":"success","sketchCount":"2"}""") shouldBe ExportReport.Produced
            parse("""{"status":"success","sketchCount":-5}""") shouldBe ExportReport.Produced
            parse("""{"status":"success","sketchCount":99999999999}""") shouldBe ExportReport.Produced
            parse("""{"status":"success","sketchCount":5000000,"curveCount":[1]}""") shouldBe
                ExportReport.ProducedWithNote("Saved with 1000000 sketch(es) (0 curve(s)).")
        }

        "an under-constrained and an over-constrained sketch fail with a plain message" {
            val under =
                parse(
                    """{"status":"error","errorKind":"sketch_failed","sketch":{"status":"under_constrained",""" +
                        """"kind":"UNDER_CONSTRAINED","degreesOfFreedom":2,"details":["p1 can move"]}}""",
                ).shouldBeInstanceOf<ExportReport.Failed>().errors.single()
            under.code shouldBe "KSTEP-D-022"
            under.message shouldContain "under-constrained"
            under.message shouldContain "2 degree(s) of freedom"
            under.message shouldContain "p1 can move"
            parse(
                """{"status":"error","errorKind":"sketch_failed","sketch":{"status":"over_constrained","details":[]}}""",
            ).shouldBeInstanceOf<ExportReport.Failed>().errors.single().message shouldContain "over-constrained"
        }

        "a missing sketch solver is a failure with its own text, not an OCCT notice" {
            val error =
                parse("""{"status":"error","errorKind":"sketch_solver_unavailable"}""")
                    .shouldBeInstanceOf<ExportReport.Failed>()
                    .errors
                    .single()
            error.message shouldContain "PlaneGCS"
        }

        "a failed model check lists at most five violations and counts the rest" {
            val violations = (1..7).joinToString(",") { """{"code":"C$it","message":"m$it"}""" }
            val error =
                parse(
                    """{"status":"error","errorKind":"model_validation_failed",""" +
                        """"findings":[{"entityType":"product","violations":[$violations]}]}""",
                ).shouldBeInstanceOf<ExportReport.Failed>().errors.single()
            error.message shouldContain "7 violation(s)"
            error.message shouldContain "[C5]"
            error.message shouldNotContain "[C6]"
            error.message shouldContain "…and 2 more"
        }

        "a model check without a verdict fails closed" {
            parse("""{"status":"error","errorKind":"model_validation_unavailable","message":"limit hit"}""")
                .shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .message shouldContain "limit hit"
        }

        "a sketch export reports how many sketches and curves were saved" {
            for (format in listOf(ExportFormat.DXF, ExportFormat.SVG)) {
                parse("""{"status":"success","outPath":"x","sketchCount":2,"curveCount":9}""", format)
                    .shouldBeInstanceOf<ExportReport.ProducedWithNote>()
                    .note shouldBe "Saved 2 sketch(es) as contours (9 curve(s))."
            }
            parse("""{"status":"success","outPath":"x"}""", ExportFormat.DXF) shouldBe ExportReport.Produced
        }

        "hostile sketch counts are bounded" {
            parse("""{"status":"success","sketchCount":2000000,"curveCount":-5}""", ExportFormat.SVG)
                .shouldBeInstanceOf<ExportReport.ProducedWithNote>()
                .note shouldBe "Saved 1000000 sketch(es) as contours (0 curve(s))."
            parse("""{"status":"success","sketchCount":99999999999}""", ExportFormat.SVG) shouldBe ExportReport.Produced
            parse("""{"status":"success","sketchCount":"3"}""", ExportFormat.SVG) shouldBe ExportReport.Produced
        }

        "sketch_required says there is nothing to draw" {
            parse("""{"status":"error","errorKind":"sketch_required","message":"x"}""", ExportFormat.DXF)
                .shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .message shouldBe "This script registers no sketch, so there is nothing to draw. Nothing was exported."
        }

        "sketch_export_failed names the format and cleans the worker message" {
            parse(
                """{"status":"error","errorKind":"sketch_export_failed","message":"out.svg: bad\u001b[31m number\u0007"}""",
                ExportFormat.SVG,
            ).shouldBeInstanceOf<ExportReport.Failed>()
                .errors
                .single()
                .message
                .also {
                    it shouldContain "could not be written as SVG"
                    it shouldContain "Nothing was exported."
                    it shouldNotContain "\u001b"
                    it shouldNotContain "\u0007"
                }
        }
    })
