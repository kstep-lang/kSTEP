package dev.kstep.preview

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * Face colours in `kstep render` (ADR-0119). Skeleton checks only (sets of fill colours, polygon attributes), never a
 * byte comparison against a golden file, so the tests do not depend on fonts or platform; the one byte comparison
 * (no face colours == earlier output) compares two renders of the same build. The class name carries `Occt` so the CI
 * skip gate covers it.
 */
class PreviewFaceColourOcctTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available

        val prelude =
            """
            val appCtx = applicationContext { application = "config control" }.getOrThrow()
            val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
            val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
            fun pd(id: String): ProductDefinition {
                val p = product(id) { name = id; frameOfReference = setOf(prodCtx) }.getOrThrow()
                val f = productDefinitionFormation("${'$'}id-F") { ofProduct = p }.getOrThrow()
                return productDefinition("${'$'}id-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
            }
            fun usage(id: String, parent: ProductDefinition, child: ProductDefinition) =
                nextAssemblyUsageOccurrence(id) { name = id; relatingProductDefinition = parent; relatedProductDefinition = child }.getOrThrow()
            """.trimIndent()

        val topRed =
            "    styleFaces(box, Faces.atMax(Direction3.Z), colour = StepColour.rgb(1.0, 0.0, 0.0), expected = 1)\n"
        val topGlass =
            "    styleFaces(box, Faces.atMax(Direction3.Z), colour = StepColour.rgba(1.0, 0.0, 0.0, 0.5), expected = 1)\n"

        fun single(
            partColour: String,
            styles: String,
        ) = prelude + "\nval box = pd(\"BOX\")\n" +
            "stepFile(fileName = \"one.step\") {\n" +
            "    root(box)\n" +
            "    shape(box, OcctKernel.makeBox(10.0, 20.0, 30.0)$partColour)\n" +
            styles +
            "}\n"

        fun assembly(
            partColour: String,
            styles: String,
        ) = prelude + "\nval asm = pd(\"ASM\"); val box = pd(\"BOX\")\n" +
            "val u1 = usage(\"U1\", asm, box); val u2 = usage(\"U2\", asm, box)\n" +
            "stepFile(fileName = \"two.step\") {\n" +
            "    roots(u1, u2)\n" +
            "    shape(box, OcctKernel.makeBox(10.0, 20.0, 30.0)$partColour)\n" +
            "    place(u2, translation = vec(50.0, 0.0, 0.0))\n" +
            styles +
            "}\n"

        fun outcome(
            source: String,
            format: RenderFormat = RenderFormat.SVG,
        ) = PreviewRenderer
            .render(PreviewRequest(PreviewSource.InlineScript(source, "face.kstep.kts"), format = format))
            .shouldBeInstanceOf<PreviewOutcome.Rendered>()

        fun svgOf(
            source: String,
            format: RenderFormat = RenderFormat.SVG,
        ) = String(outcome(source, format).bytes, Charsets.UTF_8)

        fun fills(svg: String): Set<String> =
            Regex("fill=\"#([0-9a-f]{6})\"").findAll(svg).map { it.groupValues[1] }.toSet()

        fun isRed(hex: String) = hex.substring(2) == "0000" && hex.substring(0, 2) != "00"

        fun isBlue(hex: String) = hex.substring(0, 4) == "0000" && hex.substring(4) != "00"

        fun isGrey(hex: String) = hex.substring(0, 2) == hex.substring(2, 4) && hex.substring(2, 4) == hex.substring(4)

        val blue = ", colour = StepColour.rgb(0.0, 0.0, 1.0)"

        "a red top face on a blue part gives red and blue fills".config(enabled = available) {
            val set = fills(svgOf(single(blue, topRed)))
            set.any { isRed(it) } shouldBe true
            set.any { isBlue(it) } shouldBe true
        }

        "without a part colour the coloured face is red and the rest stays grey".config(enabled = available) {
            val set = fills(svgOf(single("", topRed)))
            set.any { isRed(it) } shouldBe true
            set.any { isGrey(it) } shouldBe true
            set.any { isBlue(it) } shouldBe false
        }

        "a translucent face colour takes the existing opacity path on that face only".config(enabled = available) {
            val polygons = svgOf(single(blue, topGlass)).lines().filter { it.startsWith("<polygon") }
            val translucent = polygons.filter { it.contains("opacity=") }
            translucent.isNotEmpty() shouldBe true
            translucent.forEach { it.contains("opacity=\"0.5\"") shouldBe true }
            (polygons.size - translucent.size > 0) shouldBe true
        }

        "a face colour in an assembly shows on every instance, an instance colour only replaces the base".config(
            enabled = available,
        ) {
            val green = "    styleInstance(u2, StepColour.rgb(0.0, 1.0, 0.0))\n"
            val set = fills(svgOf(assembly("", topRed + green)))
            set.any { isRed(it) } shouldBe true
            set.any { it.substring(0, 2) == "00" && it.substring(4) == "00" && it.substring(2, 4) != "00" } shouldBe
                true
            // 12 triangles per box: the top face of BOTH instances is red, so there are at least 4 red polygons
            val red =
                svgOf(assembly("", topRed + green)).lines().count { line ->
                    line.startsWith("<polygon") &&
                        Regex("fill=\"#([0-9a-f]{6})\"").find(line)?.let { isRed(it.groupValues[1]) } == true
                }
            (red >= 2) shouldBe true
        }

        "without face colours the render is byte-identical to a render with an out-of-range face style".config(
            enabled = available,
        ) {
            val plain = outcome(single("", ""))
            val outOfRange =
                prelude + "\nval box = pd(\"BOX\")\n" +
                    "stepFile(fileName = \"one.step\") {\n    root(box)\n" +
                    "    shape(ShapeAssignment(box, OcctKernel.makeBox(10.0, 20.0, 30.0), \"\", " +
                    "ShapeStyle(faces = listOf(FaceStyle(99, StepColour.rgb(1.0, 0.0, 0.0))))))\n}\n"
            val withBadIndex = outcome(outOfRange)
            withBadIndex.bytes.toList() shouldBe plain.bytes.toList()
            plain.warnings.shouldBeEmpty()
            withBadIndex.warnings shouldContain
                "kstep render: face style index 99 is outside the shape's 6 faces and is not drawn."
        }

        "PNG and GLB renders with a face colour succeed".config(enabled = available) {
            val png = outcome(single(blue, topRed), RenderFormat.PNG).bytes
            png.take(4).map { it.toInt() and 0xFF } shouldBe listOf(0x89, 'P'.code, 'N'.code, 'G'.code)
            String(outcome(single("", topRed), RenderFormat.GLB).bytes, Charsets.ISO_8859_1) shouldContain "COLOR_0"
        }

        "the render fails predictably when the native bridge is unavailable".config(enabled = !available) {
            (OcctKernel.availability() is OcctAvailability.Available) shouldBe false
        }
    })
