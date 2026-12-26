package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import javax.imageio.ImageIO
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration.Companion.seconds

// Mirrors dev.kstep.geometry.occt.OcctNativeLibrary.OVERRIDE_PROPERTY, which is `internal` to
// kstep-geometry and therefore not visible from this module -- the property NAME itself is not
// secret (it is documented in that class's own KDoc and in this module's README "Building"
// section), only the resolution logic behind it is internal.
private const val OCCT_OVERRIDE_PROPERTY = "kstep.occt.bridge.library"

private const val CONTEXT_PRELUDE =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    """

/**
 * Subprocess-level, out-of-process integration coverage for `kstep render` (`kstep-cli`'s
 * `RenderCommand.kt`) -- see [CliExportIntegrationTest]'s KDoc for why a genuine child process is
 * used rather than calling `main()` in this test JVM. See
 * docs/adr/ADR-0011-headless-preview-rendering.adoc for the full content/exit-code contract this
 * class exercises.
 *
 * Geometry-dependent cases are gated on [OcctKernel.availability] like every other OCCT-gated
 * suite in this repo (`OcctBridgeSmokeTest`, `RenderOcctPipelineTest`); the Pflicht-Fallback cases
 * (R8/R9) force OCCT "off" for a single subprocess via `OcctNativeLibrary.OVERRIDE_PROPERTY`
 * pointed at a non-existent path -- this is a genuinely different JVM process from this test's
 * own, so it does not disturb this suite's own (in-process, cached) [OcctKernel.availability]
 * reads.
 */
class CliRenderIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-render-integration-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun copyFixture(name: String): File {
            val target = File(workDir, name)
            val resource =
                requireNotNull(CliRenderIntegrationTest::class.java.getResourceAsStream("/$name")) {
                    "test resource /$name not found on classpath"
                }
            resource.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            return target
        }

        // Hardened against DTD/external-entity resolution -- this parser exists specifically to
        // catch an SvgEscaping regression (R15 below), so it must not itself become an XXE vector
        // if a future regression ever lets a `<!DOCTYPE ...>` reach the generated SVG; an
        // unhardened DocumentBuilderFactory would resolve such an entity (local file read, or an
        // outbound network call from CI) instead of surfacing the regression it is meant to catch.
        fun parseXml(xml: String) {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            factory.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true)
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            factory.newDocumentBuilder().parse(xml.byteInputStream(Charsets.UTF_8))
        }

        // R1
        "a product-structure-only script renders a .txt preview by default" {
            val script = File(workDir, "assembly-r1.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R1-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R1-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R1-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r1.step") { root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", script.name)

            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Wrote assembly-r1.txt"
            val outFile = File(workDir, "assembly-r1.txt")
            outFile.exists() shouldBe true
            val text = outFile.readText()
            text shouldContain "roots       1"
            text shouldContain "geometry    none"
            text shouldContain "Validation"
            text shouldContain "PRODUCT_DEFINITION"
        }

        // R2
        "--with-step includes the Part-21 text; without it the text is absent" {
            val script = File(workDir, "assembly-r2.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R2-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R2-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R2-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r2.step") { root(definition) }
                    """.trimIndent(),
            )

            val withStep = runner.run("render", script.name, "--with-step", "-o", "r2-with.txt")
            withStep.exitCode shouldBe 0
            val withStepText = File(workDir, "r2-with.txt").readText()
            withStepText shouldContain "ISO-10303-21;"
            withStepText shouldContain "END-ISO-10303-21;"

            val without = runner.run("render", script.name, "-o", "r2-without.txt")
            without.exitCode shouldBe 0
            val withoutText = File(workDir, "r2-without.txt").readText()
            withoutText.contains("ISO-10303-21;") shouldBe false
        }

        // R3
        "--format svg on a product-structure-only script renders a text-card SVG, not a triangle mesh" {
            val script = File(workDir, "assembly-r3.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R3-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R3-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R3-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r3.step") { root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", script.name, "--format", "svg")

            result.exitCode shouldBe 0
            val svg = File(workDir, "assembly-r3.svg").readText()
            svg shouldContain "<svg"
            svg shouldContain "</svg>"
            svg shouldContain "product structure only"
            svg.contains("<polygon") shouldBe false
            parseXml(svg)
        }

        // R4
        "a WHERE-rule violation exits 1 and writes no output file" {
            val script = File(workDir, "invalid-r4.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    stepFile(fileName = "invalid.step") {
                        root(product(id = "") { name = "Nameless"; frameOfReference = setOf(prodCtx) })
                    }
                    """.trimIndent(),
            )

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "validation_failed"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
            File(workDir, "invalid-r4.txt").exists() shouldBe false
            File(workDir, "invalid-r4.svg").exists() shouldBe false
        }

        // R5
        "a script that fails to compile renders human-readable text starting with \"Script failed to compile:\"" {
            val script = File(workDir, "does-not-compile-r5.kstep.kts")
            script.writeText("this is not valid kotlin {{{")

            val result = runner.run("render", script.name)

            result.exitCode shouldBe 1
            result.stdout shouldContain "Script failed to compile:"
        }

        // R6
        "a real OCCT box renders a well-formed, non-trivial SVG (content=geometry)".config(enabled = available) {
            val script = copyFixture("hello-box.kstep.kts")

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "geometry"
            json["fallback"]?.jsonPrimitive?.boolean shouldBe false
            val geometry = json["geometry"]?.jsonObject
            ((geometry?.get("triangleCount")?.jsonPrimitive?.int ?: 0) >= 6) shouldBe true

            val svgFile = File(workDir, "hello-box.svg")
            svgFile.exists() shouldBe true
            val svg = svgFile.readText()
            // A 10x20x30 box culls to 6 visible triangles (see IsometricProjectionTest's
            // identical unit-cube reasoning) -- a few hundred bytes of markup, not a large file;
            // this just proves the writer produced real triangle data, not an empty shell.
            (svg.length > 500) shouldBe true
            svg.contains("unavailable") shouldBe false
            parseXml(svg)
            (svg.split("<polygon").size - 1 >= 6) shouldBe true
        }

        // ADR-0053: the part list is a desktop-worker extra, never part of the public JSON contract
        "a real OCCT GLB render prints no parts in the public JSON".config(enabled = available) {
            val script = copyFixture("hello-box.kstep.kts")

            val result = runner.run("render", "--format", "glb", "--output", "json", script.name)

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "geometry"
            json.containsKey("glb") shouldBe true
            json.containsKey("parts") shouldBe false
            json.containsKey("partsOmitted") shouldBe false
        }

        // R7
        "a real OCCT box renders a plausible, distinctly-shaded isometric PNG".config(enabled = available) {
            val script = copyFixture("hello-box.kstep.kts")

            val result =
                runner.run(
                    "render",
                    script.name,
                    "--format",
                    "png",
                    "-w",
                    "800",
                    "--height",
                    "600",
                    "-o",
                    "box-r7.png",
                )

            result.exitCode shouldBe 0
            val pngFile = File(workDir, "box-r7.png")
            pngFile.exists() shouldBe true
            val image = ImageIO.read(pngFile)
            image.width shouldBe 800
            image.height shouldBe 600

            var nonBackground = 0
            val histogram = mutableMapOf<Int, Int>()
            for (y in 0 until image.height) {
                for (x in 0 until image.width) {
                    val rgb = image.getRGB(x, y)
                    if (rgb != -1) {
                        nonBackground++
                        val level = rgb and 0xFF
                        histogram[level] = (histogram[level] ?: 0) + 1
                    }
                }
            }
            val fraction = nonBackground.toDouble() / (image.width * image.height)
            (fraction in 0.15..0.75) shouldBe true
            (histogram.values.count { it >= 500 } >= 3) shouldBe true
        }

        // R8
        "geometry script falls back to a text-card SVG when OCCT is forced unavailable (Pflicht-Fallback)" {
            val script = copyFixture("hello-box.kstep.kts")

            val result =
                runner.run(
                    "render",
                    "--output",
                    "json",
                    script.name,
                    "-o",
                    "box-r8-fallback.svg",
                    jvmArgs = listOf("-D$OCCT_OVERRIDE_PROPERTY=/nonexistent/libkstep_occt_bridge.so"),
                )

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["fallback"]?.jsonPrimitive?.boolean shouldBe true
            json["fallbackReason"]?.jsonPrimitive?.content shouldBe "occt_unavailable"
            json["occt"]
                ?.jsonObject
                ?.get("available")
                ?.jsonPrimitive
                ?.boolean shouldBe false

            val svg = File(workDir, "box-r8-fallback.svg").readText()
            parseXml(svg)
            svg shouldContain "OCCT"
            svg shouldContain "unavailable"
            svg shouldContain "apt-get"
            svg.contains("<polygon") shouldBe false
            result.stderr shouldContain "reason"
        }

        // R9
        "geometry script falls back to a text preview when OCCT is forced unavailable" {
            val script = copyFixture("hello-box.kstep.kts")

            val result =
                runner.run(
                    "render",
                    script.name,
                    "--format",
                    "text",
                    "-o",
                    "box-r9-fallback.txt",
                    jvmArgs = listOf("-D$OCCT_OVERRIDE_PROPERTY=/nonexistent/libkstep_occt_bridge.so"),
                )

            result.exitCode shouldBe 0
            val text = File(workDir, "box-r9-fallback.txt").readText()
            text shouldContain "Geometry preview unavailable"
            text shouldContain "apt-get"
        }

        // R10
        "--require-geometry turns the OCCT-unavailable fallback into a failure" {
            val script = copyFixture("hello-box.kstep.kts")

            val result =
                runner.run(
                    "render",
                    script.name,
                    "--require-geometry",
                    "-o",
                    "box-r10.svg",
                    jvmArgs = listOf("-D$OCCT_OVERRIDE_PROPERTY=/nonexistent/libkstep_occt_bridge.so"),
                )

            result.exitCode shouldBe 1
            result.stderr shouldContain "require-geometry"
        }

        // R11 -- the self-guarded/portable script pattern ADR-0011 recommends, run unconditionally
        // (works whether or not this machine actually has OCCT).
        "a self-guarded script that only builds geometry when OCCT is available renders content=summary cleanly" {
            val script = copyFixture("hello-box-guarded.kstep.kts")

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            if (available) {
                json["content"]?.jsonPrimitive?.content shouldBe "geometry"
            } else {
                json["content"]?.jsonPrimitive?.content shouldBe "summary"
                json["fallback"]?.jsonPrimitive?.boolean shouldBe false
            }
        }

        // R12
        "a script that closed its own shape before registering it falls back to a notice".config(enabled = available) {
            val script = copyFixture("hello-box-closed.kstep.kts")

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "notice"
            json["fallbackReason"]?.jsonPrimitive?.content shouldBe "shape_closed_by_script"
        }

        // R14
        "-o with an explicit .png extension resolves auto-format to png" {
            val script = File(workDir, "assembly-r14.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R14-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R14-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R14-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r14.step") { root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", script.name, "-o", "custom-r14.png")

            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Wrote custom-r14.png"
            val pngFile = File(workDir, "custom-r14.png")
            pngFile.exists() shouldBe true
            ImageIO.read(pngFile) // must decode as a real PNG
        }

        // R15
        "a name containing SVG/script-injection characters is escaped, not embedded raw" {
            val script = File(workDir, "injection-r15.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R15-001") { name = "</text><script>alert(1)</script>"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R15-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R15-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "</text><script>alert(1)</script>", description = listOf("desc")) { root(part); root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", script.name, "--format", "svg")

            result.exitCode shouldBe 0
            val svg = File(workDir, "injection-r15.svg").readText()
            // A product's own `name` never reaches the default (non---with-step) text card at all
            // -- only PreviewSummary.modelLines' "file name" line (fed from stepFile's `fileName`)
            // is guaranteed present regardless of flags, so the payload is planted there. Asserting
            // only the RAW form's absence cannot fail even if SvgEscaping.escape() regressed to an
            // identity function (parseXml would still parse the raw markup as valid, well-nested
            // XML) -- positively assert the ESCAPED form is present too.
            svg.contains("<script>alert") shouldBe false
            svg shouldContain "&lt;/text&gt;&lt;script&gt;alert(1)&lt;/script&gt;"
            parseXml(svg)
        }

        // R16
        "an out-of-range --width is rejected without allocating anything" {
            val script = File(workDir, "assembly-r16.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R16-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R16-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R16-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r16.step") { root(definition) }
                    """.trimIndent(),
            )

            val tooWide = runner.run("render", script.name, "--width", "99999")
            tooWide.exitCode shouldBe 1

            val zero = runner.run("render", script.name, "--width", "0")
            zero.exitCode shouldBe 1
        }

        // R17
        "kstep export on a geometry-carrying script merges the geometry and reports shapeCount and geometry in JSON"
            .config(
                enabled = available,
            ) {
                val script = copyFixture("hello-box.kstep.kts")

                val result = runner.run("export", "--output", "json", script.name, "--out", "hello-box-r17.step")

                result.exitCode shouldBe 0
                File(workDir, "hello-box-r17.step").exists() shouldBe true
                result.stderr shouldNotContain "not wired into 'export'"
                val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
                json["shapeCount"]?.jsonPrimitive?.int shouldBe 1
                json["geometry"]
                    ?.jsonObject
                    ?.get("merged")
                    ?.jsonPrimitive
                    ?.boolean shouldBe true
                File(workDir, "hello-box-r17.step").readText() shouldContain "ADVANCED_BREP_SHAPE_REPRESENTATION"
            }

        // R18 -- regression test for a real, reproduced crash: a root(...) that is not one of the
        // twelve supported kstep-core AP242 V1/support entity types used to make Part21Writer.emit
        // throw an uncaught Part21WriteException deep inside PreviewSummary.entityListLines,
        // leaving stdout empty for a JSON-consuming caller (MCP, CI). Must now degrade to a normal,
        // successful preview whose entity list just says "unavailable".
        "a root() that is not a supported entity type renders a clean preview instead of crashing with a stack trace" {
            val script = File(workDir, "unsupported-r18.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    stepFile(fileName = "u.step") { root(appCtx); root("this is not an AP242 entity") }
                    """.trimIndent(),
            )

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 0
            result.stderr.contains("Exception in thread") shouldBe false
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "success"
            val text = File(workDir, "unsupported-r18.txt").readText()
            text shouldContain "Part 21 instances (unavailable"
        }

        // R19 -- regression test: only the PNG branch of writeContainer called mkdirs() on the
        // output path's parent directory; the identical --out into a not-yet-existing directory
        // crashed with an uncaught FileNotFoundException for svg/text.
        "-o into a not-yet-existing directory creates it for svg and text formats too, not just png" {
            val script = File(workDir, "assembly-r19.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R19-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R19-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R19-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r19.step") { root(definition) }
                    """.trimIndent(),
            )

            val svgResult = runner.run("render", script.name, "-o", "nested-r19-svg/preview.svg")
            svgResult.exitCode shouldBe 0
            File(workDir, "nested-r19-svg/preview.svg").exists() shouldBe true

            val textResult = runner.run("render", script.name, "-o", "nested-r19-txt/preview.txt")
            textResult.exitCode shouldBe 0
            File(workDir, "nested-r19-txt/preview.txt").exists() shouldBe true
        }

        // R20 -- regression test: an --out that cannot be written (here: it names an existing
        // directory) used to propagate a raw java.io.FileNotFoundException/stack trace and leave
        // stdout empty even under --output json; must now report a clean io_error and exit 1.
        "-o pointing at an existing directory reports a clean io_error instead of a raw stack trace" {
            val script = File(workDir, "assembly-r20.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R20-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R20-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R20-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r20.step") { root(definition) }
                    """.trimIndent(),
            )
            val dirTarget = File(workDir, "adir-r20").apply { mkdirs() }

            val result = runner.run("render", "--output", "json", script.name, "-o", dirTarget.name)

            result.exitCode shouldBe 1
            result.stderr.contains("Exception in thread") shouldBe false
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "io_error"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
        }

        // R20b -- regression test: ImageIO.write(RenderedImage, String, File) calls
        // output.delete() internally before opening the ImageOutputStream, so with --format png
        // an *empty* existing directory at --out used to be silently deleted and replaced by the
        // PNG file (exit 0, "Wrote ...") instead of failing like svg/text do on the same input.
        "-o at an existing empty directory with --format png reports io_error, not a silently deleted directory" {
            val script = File(workDir, "assembly-r20b.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R20B-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R20B-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R20B-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r20b.step") { root(definition) }
                    """.trimIndent(),
            )
            val dirTarget = File(workDir, "pngdir-r20b").apply { mkdirs() }

            val result =
                runner.run(
                    "render",
                    "--output",
                    "json",
                    script.name,
                    "--format",
                    "png",
                    "-o",
                    dirTarget.name,
                )

            result.exitCode shouldBe 1
            result.stderr.contains("Exception in thread") shouldBe false
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "io_error"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
            dirTarget.isDirectory shouldBe true
        }

        // R21 -- regression test for kSTEP's multi-shape-composition-and-fill-light wave (see
        // docs/adr/ADR-0013-multi-shape-composition-and-fill-light.adoc), reworded by ADR-0035:
        // a model whose shapes are NOT connected by any assembly usage still previews only the
        // FIRST shape (no placement exists to combine them), and warns with the ADR-0035 wording.
        // Pins both the still-single-shape behavior AND the wording, so a silent behavior change
        // fails this test rather than going unnoticed.
        "a model with three unplaced shapes still previews only shape 1, with the no-structure warning".config(
            enabled = available,
        ) {
            val script = File(workDir, "assembly-r21.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val partA = product("R21-A") { name = "Plate"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val formationA = productDefinitionFormation("R21-A-F") { ofProduct = partA }.getOrThrow()
                    val definitionA = productDefinition("R21-A-D") { formation = formationA; frameOfReference = defCtx }.getOrThrow()
                    val boxA = OcctKernel.makeBox(10.0, 10.0, 10.0)

                    val partB = product("R21-B") { name = "Pillar"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val formationB = productDefinitionFormation("R21-B-F") { ofProduct = partB }.getOrThrow()
                    val definitionB = productDefinition("R21-B-D") { formation = formationB; frameOfReference = defCtx }.getOrThrow()
                    val boxB = OcctKernel.makeBox(5.0, 5.0, 20.0)

                    val partC = product("R21-C") { name = "Block"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val formationC = productDefinitionFormation("R21-C-F") { ofProduct = partC }.getOrThrow()
                    val definitionC = productDefinition("R21-C-D") { formation = formationC; frameOfReference = defCtx }.getOrThrow()
                    val boxC = OcctKernel.makeBox(8.0, 8.0, 8.0)

                    stepFile(fileName = "r21.step") {
                        root(definitionA)
                        root(definitionB)
                        root(definitionC)
                        shape(definitionA, boxA)
                        shape(definitionB, boxB)
                        shape(definitionC, boxC)
                    }
                    """.trimIndent(),
            )

            val result = runner.run("render", "--output", "json", script.name)

            result.exitCode shouldBe 0
            result.stderr.contains("Exception in thread") shouldBe false
            result.stderr shouldContain "model carries 3 shape(s) but no assembly usage places them"
            result.stderr shouldContain "previewing shape 1 of 3"
            result.stderr shouldContain "ADR-0035-placement-aware-render.adoc"

            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            val geometry = json["geometry"]?.jsonObject
            geometry?.get("shapeCount")?.jsonPrimitive?.int shouldBe 3
            geometry?.get("previewedShapeIndex")?.jsonPrimitive?.int shouldBe 0
            geometry?.get("instanceCount")?.jsonPrimitive?.int shouldBe 1
        }

        // ADR-0035 -- the placed assembly of `kstep export` (housing, bracket turned 90 degrees,
        // one screw part used twice) renders as ONE merged GLB: 4 instances of 3 parts, and the
        // accessor bounds equal the hand-calculated global bounding box [0,40] x [0,40] x [0,22].
        "a placed assembly renders all instances at their places (GLB bounds equal the export bbox)".config(
            enabled = available,
        ) {
            val script = copyFixture("export-placed-assembly.kstep.kts")

            val result = runner.run("render", "--output", "json", script.name, "-f", "glb")

            result.exitCode shouldBe 0
            result.stderr shouldNotContain "previewing shape"
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "geometry"
            val geometry = json["geometry"]?.jsonObject
            geometry?.get("instanceCount")?.jsonPrimitive?.int shouldBe 4
            geometry?.get("distinctShapeCount")?.jsonPrimitive?.int shouldBe 3
            // 4 boxes x 12 triangles.
            geometry?.get("meshTriangleCount")?.jsonPrimitive?.int shouldBe 48
            json["glb"]
                ?.jsonObject
                ?.get("triangleCount")
                ?.jsonPrimitive
                ?.int shouldBe 48

            val bytes = File(workDir, "export-placed-assembly.glb").readBytes()
            val jsonLength =
                java.nio.ByteBuffer
                    .wrap(bytes)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                    .getInt(12)
            val document = String(bytes, 20, jsonLength, Charsets.UTF_8)
            val accessors = document.substring(document.indexOf("\"accessors\""))

            fun bounds(key: String) =
                Regex("\"$key\":\\[([^\\]]*)]")
                    .find(accessors)!!
                    .groupValues[1]
                    .split(",")
                    .map { it.trim().toDouble() }
            bounds("min") shouldBe listOf(0.0, 0.0, 0.0)
            bounds("max") shouldBe listOf(40.0, 40.0, 22.0)
        }

        // R22 -- docs/adr/ADR-0016-gltf-glb-export.adoc: `-f glb` on a real OCCT box writes a
        // well-formed binary glTF document whose reported counters match the box's known
        // triangulation (12 triangles for a rectangular box: 6 faces x 2 triangles).
        "a real OCCT box renders a well-formed GLB (content=geometry)".config(enabled = available) {
            val script = copyFixture("hello-box.kstep.kts")

            val result = runner.run("render", "--output", "json", script.name, "-f", "glb")

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "geometry"
            json["fallback"]?.jsonPrimitive?.boolean shouldBe false
            json["format"]?.jsonPrimitive?.content shouldBe "glb"

            val glbFile = File(workDir, "hello-box.glb")
            glbFile.exists() shouldBe true
            val bytes = glbFile.readBytes()
            String(bytes, 0, 4, Charsets.US_ASCII) shouldBe "glTF"

            val glb = json["glb"]?.jsonObject
            glb?.get("triangleCount")?.jsonPrimitive?.int shouldBe 12
            glb?.get("vertexCount")?.jsonPrimitive?.int shouldBe 36
            glb?.get("droppedTriangleCount")?.jsonPrimitive?.int shouldBe 0
            glb?.get("byteLength")?.jsonPrimitive?.int shouldBe bytes.size
            bytes.size.toLong() shouldBe glbFile.length()

            // The `-f glb` counters above come from the raw, unprojected mesh
            // (`content.mesh.triangleCount`, exposed on `geometry` as `meshTriangleCount`) --
            // NOT from `geometry.triangleCount`, which is the 2D-projected, painter-culled
            // count the SVG/PNG paths use (6 visible triangles for this box, see R6's identical
            // isometric-culling reasoning above). Assert both so a future change that collapses
            // the two numbers back together (e.g. the ADR-0016 "lazy-projection alternative"
            // Folge-Welle) is caught by a red test instead of silently changing the documented
            // JSON contract.
            val geometry = json["geometry"]?.jsonObject
            geometry?.get("meshTriangleCount")?.jsonPrimitive?.int shouldBe 12
            geometry?.get("triangleCount")?.jsonPrimitive?.int shouldBe 6
        }

        // R23 -- the GLB expression of `kstep render`'s Container-Regel: a product-structure-only
        // script still gets a well-formed, geometry-free .glb file at exit 0, exactly as it gets
        // a text-card SVG/PNG/.txt today.
        "--format glb on a product-structure-only script renders a valid geometry-free GLB" {
            val script = File(workDir, "assembly-r23.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R23-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R23-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R23-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r23.step") { root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", "--output", "json", script.name, "--format", "glb")

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["content"]?.jsonPrimitive?.content shouldBe "summary"
            val glb = json["glb"]?.jsonObject
            glb?.get("triangleCount")?.jsonPrimitive?.int shouldBe 0

            val glbFile = File(workDir, "assembly-r23.glb")
            glbFile.exists() shouldBe true
            val bytes = glbFile.readBytes()
            String(bytes, 0, 4, Charsets.US_ASCII) shouldBe "glTF"
        }

        // R24 -- the Pflicht-Fallback (ADR-0011), expressed in GLB: OCCT forced unavailable still
        // produces a valid, geometry-free .glb whose asset.extras.kstep.summary carries the
        // notice text (there is no triangle mesh to draw, so the GLB is the only place that text
        // can go); --require-geometry turns the same situation into a clean failure, same as
        // every other format.
        "geometry script falls back to a notice-carrying GLB when OCCT is forced unavailable" {
            val script = copyFixture("hello-box.kstep.kts")

            val result =
                runner.run(
                    "render",
                    "--output",
                    "json",
                    script.name,
                    "-f",
                    "glb",
                    "-o",
                    "box-r24-fallback.glb",
                    jvmArgs = listOf("-D$OCCT_OVERRIDE_PROPERTY=/nonexistent/libkstep_occt_bridge.so"),
                )

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["fallback"]?.jsonPrimitive?.boolean shouldBe true
            json["fallbackReason"]?.jsonPrimitive?.content shouldBe "occt_unavailable"

            val glbFile = File(workDir, "box-r24-fallback.glb")
            glbFile.exists() shouldBe true
            val bytes = glbFile.readBytes()
            String(bytes, 0, 4, Charsets.US_ASCII) shouldBe "glTF"
            val summaryText = String(bytes, Charsets.UTF_8)
            summaryText shouldContain "OCCT"
            summaryText shouldContain "unavailable"
            // Tamper-guard for the redactPaths(...) call in PreviewSummary.noticeLines: the
            // forced-unavailable OCCT reason embeds the -Dkstep.occt.bridge.library override
            // path itself (/nonexistent/libkstep_occt_bridge.so) -- if that redaction call is
            // ever dropped again, this absolute path would leak verbatim into the committed/
            // shared .glb's asset.extras.kstep.summary, same as the reproduced MAJOR finding
            // this test guards against.
            summaryText shouldNotContain "/nonexistent"

            val requireResult =
                runner.run(
                    "render",
                    script.name,
                    "-f",
                    "glb",
                    "--require-geometry",
                    "-o",
                    "box-r24-required.glb",
                    jvmArgs = listOf("-D$OCCT_OVERRIDE_PROPERTY=/nonexistent/libkstep_occt_bridge.so"),
                )
            requireResult.exitCode shouldBe 1
            File(workDir, "box-r24-required.glb").exists() shouldBe false
        }

        // R25
        "-o with an explicit .glb extension resolves auto-format to glb" {
            val script = File(workDir, "assembly-r25.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R25-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R25-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R25-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r25.step") { root(definition) }
                    """.trimIndent(),
            )

            val result = runner.run("render", script.name, "-o", "modell-r25.glb")

            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Wrote modell-r25.glb"
            val glbFile = File(workDir, "modell-r25.glb")
            glbFile.exists() shouldBe true
            String(glbFile.readBytes(), 0, 4, Charsets.US_ASCII) shouldBe "glTF"
        }

        // R26 -- same io_error parity as R20/R20b, for the glb format.
        "-o pointing at an existing directory with --format glb reports a clean io_error" {
            val script = File(workDir, "assembly-r26.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val part = product("R26-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val prodFormation = productDefinitionFormation("R26-001-F") { ofProduct = part }.getOrThrow()
                    val definition = productDefinition("R26-001-D") { formation = prodFormation; frameOfReference = defCtx }.getOrThrow()
                    stepFile(fileName = "r26.step") { root(definition) }
                    """.trimIndent(),
            )
            val dirTarget = File(workDir, "adir-r26").apply { mkdirs() }

            val result = runner.run("render", "--output", "json", script.name, "-f", "glb", "-o", dirTarget.name)

            result.exitCode shouldBe 1
            result.stderr.contains("Exception in thread") shouldBe false
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "io_error"
            json["command"]?.jsonPrimitive?.content shouldBe "render"
            dirTarget.isDirectory shouldBe true
        }

        // ADR-0203.
        fun valuesScript(
            name: String,
            lines: String,
        ): File {
            File(workDir, "rules").mkdirs()
            File(workDir, VALUES_FILE).writeText(valuesRulePackage())
            return File(workDir, name).apply {
                writeText(
                    CONTEXT_PRELUDE +
                        """
                        val item = product("SV-001") { name = "Part"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                        """.trimIndent() +
                        "\nstepFile(fileName = \"sv.step\") {\n" + standards(VALUES_USE) + "\n" + lines +
                        "\nroot(item)\n}\n",
                )
            }
        }

        "render names the standard value on stderr and in JSON".config(timeout = 180.seconds) {
            val script = valuesScript("values.kstep.kts", standardCall())

            val result = runner.run("render", script.name, "--output", "json")

            result.exitCode shouldBe 0
            result.stderr shouldContain "Standard value demo-values@2026-03#demo-holes"
            val standards = Json.parseToJsonElement(result.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["values"]!!.jsonArray.size shouldBe 1
        }

        "render without standard(...) has no standards field".config(timeout = 180.seconds) {
            val script = valuesScript("plain.kstep.kts", "")

            val result = runner.run("render", script.name, "--output", "json")

            result.exitCode shouldBe 0
            result.stderr shouldNotContain "Standard value"
            Json.parseToJsonElement(result.stdout.trim()).jsonObject["standards"] shouldBe null
        }

        "a failed lookup ends render with exit 1 and writes no file".config(timeout = 180.seconds) {
            val script = valuesScript("lookup.kstep.kts", standardCall(unit = "deg"))

            val result = runner.run("render", script.name, "-o", "lookup.txt")

            result.exitCode shouldBe 1
            (result.stdout + result.stderr) shouldContain "KSTEP-N-012"
            File(workDir, "lookup.txt").exists() shouldBe false
        }

        // ADR-0205: render and export with a rule skeleton and a values file.
        "render and export withhold the value of a values file".config(timeout = 180.seconds) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val script = valuesScript("skeleton.kstep.kts", skeletonCall())
            script.writeText(script.readText().replace(VALUES_USE, SKELETON_USE))
            val values = tempValuesFile()
            try {
                val option = arrayOf("--standard-values", values.absolutePath)
                val results =
                    listOf(
                        runner.run("render", script.name, "-o", "skeleton.txt", *option),
                        runner.run("render", script.name, "-o", "skeleton.txt", "--output", "json", *option),
                        runner.run("export", script.name, "--out", "skeleton.step", *option),
                        runner.run("export", script.name, "--out", "skeleton.step", "--output", "json", *option),
                    )
                for (result in results) {
                    result.exitCode shouldBe 0
                    requireNoValueLeak(result.stdout + result.stderr)
                    (result.stdout + result.stderr).contains(values.parentFile.name) shouldBe false
                }
                results[0].stderr shouldContain "value withheld"
            } finally {
                values.parentFile.deleteRecursively()
            }
        }

        // ADR-0206: only verify judges on a day; render and export still end at a value that is not delivered.
        "render and export end with KSTEP-N-015 and write no file".config(timeout = 180.seconds) {
            File(workDir, SKELETON_FILE).writeText(skeletonJson())
            val script = valuesScript("unverified.kstep.kts", skeletonCall())
            script.writeText(script.readText().replace(VALUES_USE, SKELETON_USE))
            for ((command, flag, out) in listOf(
                Triple("render", "-o", "unverified.txt"),
                Triple("export", "--out", "unverified.step"),
            )) {
                val result = runner.run(command, script.name, flag, out)
                result.exitCode shouldBe 1
                (result.stdout + result.stderr) shouldContain "KSTEP-N-015"
                File(workDir, out).exists() shouldBe false
            }
        }

        "a values file that cannot be loaded ends render and export with exit 1, no file".config(
            timeout = 180.seconds,
        ) {
            val script = valuesScript("load.kstep.kts", "")
            for (command in listOf(listOf("render", "-o", "load.txt"), listOf("export", "--out", "load.step"))) {
                val result =
                    runner.run(
                        command[0],
                        script.name,
                        command[1],
                        command[2],
                        "--standard-values",
                        "absent-values.json",
                        "--output",
                        "json",
                    )
                result.exitCode shouldBe 1
                result.stdout shouldContain "KSTEP-N-002"
                (result.stdout + result.stderr).contains("absent-values") shouldBe false
                File(workDir, command[2]).exists() shouldBe false
            }
        }
    })
