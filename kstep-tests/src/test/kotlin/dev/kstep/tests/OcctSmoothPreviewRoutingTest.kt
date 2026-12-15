package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.preview.PreviewOutcome
import dev.kstep.preview.PreviewRenderer
import dev.kstep.preview.PreviewRequest
import dev.kstep.preview.PreviewSource
import dev.kstep.preview.RenderFormat
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * ADR-0165 routing: the finer mesh is used for SVG and PNG only. STL and 3MF are written from the same mesh as the
 * preview, so they must keep the export mesh.
 */
class OcctSmoothPreviewRoutingTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        val script =
            """
            val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            val part = product("BALL-1") { name = "Ball"; frameOfReference = setOf(prodCtx) }.getOrThrow()
            val ballFormation = productDefinitionFormation("BALL-1-F") { ofProduct = part }.getOrThrow()
            val definition = productDefinition("BALL-1-D") { formation = ballFormation; frameOfReference = defCtx }.getOrThrow()
            stepFile(fileName = "ball.step") {
                root(definition)
                shape(definition, OcctKernel.makeSphere(12.0))
            }
            """.trimIndent()

        fun render(
            format: RenderFormat,
            hint: String? = null,
        ) = PreviewRenderer
            .render(
                PreviewRequest(
                    PreviewSource.InlineScript(script, "ball.kstep.kts"),
                    format = format,
                    outPathHint = hint,
                ),
            ).shouldBeInstanceOf<PreviewOutcome.Rendered>()

        "SVG and PNG get gradients, STL and 3MF keep exactly the export mesh".config(enabled = available) {
            val exportTriangles = OcctKernel.makeSphere(12.0).use { it.triangulate().triangleCount }
            val fineTriangles = OcctKernel.makeSphere(12.0).use { it.triangulateForPreview().triangleCount }
            (fineTriangles > exportTriangles) shouldBe true

            // the mesh writers drop a few degenerate pole triangles, so the written count is at most the export count
            fun keepsExportMesh(written: Int) = written <= exportTriangles && written >= exportTriangles - 8
            keepsExportMesh(render(RenderFormat.STL).meshExport!!.triangleCount) shouldBe true
            keepsExportMesh(render(RenderFormat.THREE_MF).meshExport!!.triangleCount) shouldBe true
            // an output path hint that resolves to a mesh format keeps the export mesh as well
            keepsExportMesh(render(RenderFormat.AUTO, "x.stl").meshExport!!.triangleCount) shouldBe true

            val svg = String(render(RenderFormat.SVG).bytes, Charsets.UTF_8)
            svg.contains("<linearGradient") shouldBe true
            val auto = String(render(RenderFormat.AUTO).bytes, Charsets.UTF_8)
            auto.contains("<linearGradient") shouldBe true
            val png = render(RenderFormat.PNG).bytes
            (png.size > 8 && png[1] == 'P'.code.toByte()) shouldBe true
        }

        "a placed assembly renders as SVG and PNG and shares one preview budget".config(enabled = available) {
            val code =
                requireNotNull(
                    OcctSmoothPreviewRoutingTest::class.java.getResourceAsStream("/export-placed-assembly.kstep.kts"),
                ).use { String(it.readBytes(), Charsets.UTF_8) }
            val source = PreviewSource.InlineScript(code, "placed.kstep.kts")
            for (format in listOf(RenderFormat.SVG, RenderFormat.PNG)) {
                val out = PreviewRenderer.render(PreviewRequest(source, format = format))
                out.shouldBeInstanceOf<PreviewOutcome.Rendered>().bytes.isNotEmpty() shouldBe true
            }
        }
    })
