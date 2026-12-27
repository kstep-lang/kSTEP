package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration.Companion.seconds

/**
 * Subprocess coverage of `kstep drawing <file.step>` (ADR-0167): the supervised drawing worker, assemblies, hostile
 * inputs and limits. The class name carries `Occt` for the CI skip gate.
 */
class CliDrawingStepOcctIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-drawing-step-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 240.seconds

        fun fixture(
            resource: String,
            target: String = resource,
        ): File {
            val file = File(workDir, target)
            requireNotNull(CliDrawingStepOcctIntegrationTest::class.java.getResourceAsStream("/$resource")).use { i ->
                file.outputStream().use { o -> i.copyTo(o) }
            }
            return file
        }

        fun json(text: String) = Json.parseToJsonElement(text.trim()).jsonObject

        fun parse(file: File): org.w3c.dom.Document {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = true
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            return f.newDocumentBuilder().parse(file)
        }

        fun groupIds(doc: org.w3c.dom.Document): List<String> {
            val gs = doc.getElementsByTagName("g")
            return (0 until gs.length).mapNotNull {
                (gs.item(it) as org.w3c.dom.Element).getAttribute("id").takeIf { id -> id.isNotEmpty() }
            }
        }

        /** minX, maxX, minY, maxY of all path coordinates of a view group. */
        fun box(
            doc: org.w3c.dom.Document,
            id: String,
        ): DoubleArray {
            val gs = doc.getElementsByTagName("g")
            val g = (0 until gs.length).map { gs.item(it) as org.w3c.dom.Element }.first { it.getAttribute("id") == id }
            val xs = mutableListOf<Double>()
            val ys = mutableListOf<Double>()
            val paths = g.getElementsByTagName("path")
            for (i in 0 until paths.length) {
                Regex("[ML]([-0-9.eE]+) ([-0-9.eE]+)")
                    .findAll((paths.item(i) as org.w3c.dom.Element).getAttribute("d"))
                    .forEach {
                        xs += it.groupValues[1].toDouble()
                        ys += it.groupValues[2].toDouble()
                    }
            }
            return doubleArrayOf(xs.min(), xs.max(), ys.min(), ys.max())
        }

        fun drawingHeader(): String =
            requireNotNull(
                CliDrawingStepOcctIntegrationTest::class.java.getResourceAsStream(
                    "/export-golden-placed-assembly.kstep.kts",
                ),
            ).use { String(it.readBytes()) }
                .substringBefore("stepFile(")

        "a STEP file yields the default three views with one instance".config(enabled = available, timeout = timeout) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "box.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", step.name, "--out", out.name)
            r.exitCode shouldBe 0
            val j = json(r.stdout)
            j["status"]?.jsonPrimitive?.content shouldBe "ok"
            j["instances"]?.jsonPrimitive?.int shouldBe 1
            j["views"]!!.jsonArray.map { it.jsonObject["view"]?.jsonPrimitive?.content } shouldBe
                listOf("front", "top", "side")
            j["bytes"]?.jsonPrimitive?.int shouldBe out.length().toInt()
            groupIds(parse(out)) shouldBe listOf("view-front", "view-top", "view-side")
        }

        "a STEP assembly is drawn with all four placed instances".config(enabled = available, timeout = timeout) {
            val step = fixture("export-golden-placed-assembly.step")
            val out = File(workDir, "asm.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", step.name, "--out", out.name, "--views", "front")
            r.exitCode shouldBe 0
            json(r.stdout)["instances"]?.jsonPrimitive?.int shouldBe 4
            val b = box(parse(out), "view-front")
            (b[1] - b[0]).shouldBe(40.0.plusOrMinus(0.05))
            (b[3] - b[2]).shouldBe(22.0.plusOrMinus(0.05))
        }

        "the STEP file and the script it came from give the same views".config(enabled = available, timeout = timeout) {
            val script = fixture("export-golden-placed-assembly.kstep.kts")
            val step = fixture("export-golden-placed-assembly.step")
            val fromScript = File(workDir, "rt-script.svg").apply { delete() }
            val fromStep = File(workDir, "rt-step.svg").apply { delete() }
            val a = runner.run("drawing", "--output", "json", script.name, "--out", fromScript.name)
            val b = runner.run("drawing", "--output", "json", step.name, "--out", fromStep.name)
            a.exitCode shouldBe 0
            b.exitCode shouldBe 0
            json(a.stdout)["instances"]?.jsonPrimitive?.int shouldBe json(b.stdout)["instances"]?.jsonPrimitive?.int
            val docA = parse(fromScript)
            val docB = parse(fromStep)
            for (id in listOf("view-front", "view-top", "view-side")) {
                val ba = box(docA, id)
                val bb = box(docB, id)
                for (k in 0..3) ba[k].shouldBe(bb[k].plusOrMinus(0.01))
            }
        }

        "a missing file is file_not_found and nothing is written".config(enabled = available, timeout = timeout) {
            val out = File(workDir, "none.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", "does-not-exist.step", "--out", out.name)
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "file_not_found"
            json(r.stdout)["command"]?.jsonPrimitive?.content shouldBe "drawing"
            out.exists() shouldBe false
        }

        "hostile STEP inputs are rejected by their kind".config(enabled = available, timeout = timeout) {
            fun kindOf(
                input: String,
                out: String,
            ): String {
                File(workDir, out).delete()
                val r = runner.run("drawing", "--output", "json", input, "--out", out)
                r.exitCode shouldBe 1
                File(workDir, out).exists() shouldBe false
                return json(r.stdout)["kind"]!!.jsonPrimitive.content
            }
            File(workDir, "junk.step").writeText("this is not a STEP file at all\n")
            kindOf("junk.step", "junk.svg") shouldBe "not_step"
            File(workDir, "empty.step").writeBytes(ByteArray(0))
            kindOf("empty.step", "empty.svg") shouldBe "empty_file"
            File(workDir, "folder.step").apply { mkdirs() }
            kindOf("folder.step", "folder.svg") shouldBe "not_a_regular_file"
            fixture("import/external-ref.step", "extref.step")
            kindOf("extref.step", "extref.svg") shouldBe "external_reference"
            val target = fixture("export-golden-box.step", "link-target.step")
            val link = File(workDir, "link.step")
            link.delete()
            val linked =
                try {
                    Files.createSymbolicLink(link.toPath(), target.toPath())
                    true
                } catch (e: IOException) {
                    false
                } catch (e: UnsupportedOperationException) {
                    false
                }
            if (linked) kindOf("link.step", "link.svg") shouldBe "symlink_rejected"
        }

        "a timeout of the worker is limit_exceeded and leaves no file or temp file".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-placed-assembly.step")
            val dir = File(workDir, "timeout-out").apply { deleteRecursively() }
            dir.mkdirs()
            val r =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.absolutePath,
                    "--out",
                    File(dir, "t.svg").absolutePath,
                    jvmArgs = listOf("-Dkstep.import.timeoutMillis=1"),
                )
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "limit_exceeded"
            dir.listFiles().orEmpty().toList() shouldBe emptyList()
        }

        "more than 512 instances of a script are drawing_limit_exceeded".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = File(workDir, "many.kstep.kts")
            script.writeText(
                drawingHeader() +
                    """
                    val asm = part("ASM-X", "A")
                    val comp = part("CMP-X", "C")
                    val usages = (0 until 513).map { usage("N-${'$'}it", asm, comp) }
                    stepFile(fileName = "many.step") {
                        roots(*usages.toTypedArray())
                        shape(comp, OcctKernel.makeBox(1.0, 1.0, 1.0))
                        usages.forEachIndexed { i, u -> place(u, translation = vec(i * 3.0, 0.0, 0.0)) }
                    }
                    """.trimIndent(),
            )
            val out = File(workDir, "many.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "drawing_limit_exceeded"
            out.exists() shouldBe false
        }

        "a STEP assembly over the face limit is drawing_limit_exceeded".config(enabled = available, timeout = timeout) {
            val script = File(workDir, "faces.kstep.kts")
            script.writeText(
                drawingHeader() +
                    """
                    val asm = part("ASM-F", "A")
                    val comp = part("CMP-F", "C")
                    val usages = (0 until 16).map { usage("N-${'$'}it", asm, comp) }
                    val profile = (0 until 127).map {
                        val a = 2.0 * Math.PI * it / 127
                        dev.kstep.geometry.ProfilePoint(10.0 * Math.cos(a), 10.0 * Math.sin(a))
                    }
                    stepFile(fileName = "faces.step") {
                        roots(*usages.toTypedArray())
                        shape(comp, OcctKernel.extrudeProfile(profile, 5.0))
                        usages.forEachIndexed { i, u -> place(u, translation = vec(i * 30.0, 0.0, 0.0)) }
                    }
                    """.trimIndent(),
            )
            val step = File(workDir, "faces.step").apply { delete() }
            runner.run("export", script.name, "--out", step.name).exitCode shouldBe 0
            val out = File(workDir, "faces.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", step.name, "--out", out.name)
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "drawing_limit_exceeded"
            json(r.stdout)["message"]?.jsonPrimitive?.content shouldContain "faces"
            out.exists() shouldBe false
        }

        "--out as a link or a folder is rejected before the worker starts".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val victim = File(workDir, "step-victim.svg").apply { writeText("keep") }
            val link = File(workDir, "step-link.svg")
            link.delete()
            val linked =
                try {
                    Files.createSymbolicLink(link.toPath(), victim.toPath())
                    true
                } catch (e: IOException) {
                    false
                } catch (e: UnsupportedOperationException) {
                    false
                }
            if (linked) {
                val r = runner.run("drawing", "--output", "json", step.name, "--out", link.name)
                r.exitCode shouldBe 1
                json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "invalid_request"
                victim.readText() shouldBe "keep"
            }
            val dir = File(workDir, "step-folder.svg").apply { mkdirs() }
            val r2 = runner.run("drawing", "--output", "json", step.name, "--out", dir.name)
            r2.exitCode shouldBe 1
            json(r2.stdout)["kind"]?.jsonPrimitive?.content shouldBe "invalid_request"
            // The input can never be the output: --out must end in .svg, a STEP file does not.
            runner.run("drawing", step.name, "--out", step.name).exitCode shouldBe 2
        }

        "drawing of a STEP file fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val r = runner.run("drawing", "--output", "json", step.name, "--out", "na.svg")
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "geometry_unavailable"
        }

        "a bridge that cannot be loaded gives geometry_unavailable, not a crash".config(timeout = timeout) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "nobridge.svg").apply { delete() }
            val r =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.name,
                    "--out",
                    out.name,
                    jvmArgs = listOf("-Dkstep.occt.bridge.library=/nonexistent/libkstep-none"),
                )
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "geometry_unavailable"
            out.exists() shouldBe false
        }

        "a STEP file on an A4 sheet gets a frame, the sheet size and the auto scale (SVG and PDF)".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val svg = File(workDir, "sheet.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", step.name, "--out", svg.name, "--sheet", "A4")
            r.exitCode shouldBe 0
            val j = json(r.stdout)
            j["sheet"]?.jsonPrimitive?.content shouldBe "A4 landscape"
            j["scale"]?.jsonPrimitive?.content?.contains(":") shouldBe true
            val text = svg.readText()
            text shouldContain "width=\"297.000mm\" height=\"210.000mm\""
            text shouldContain "<rect id=\"frame\""
            val pdf = File(workDir, "sheet.pdf").apply { delete() }
            val p =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.name,
                    "--out",
                    pdf.name,
                    "--sheet",
                    "A4",
                    "--orientation",
                    "portrait",
                    "--scale",
                    "1:1",
                )
            p.exitCode shouldBe 0
            json(p.stdout)["scale"]?.jsonPrimitive?.content shouldBe "1:1"
            String(pdf.readBytes(), Charsets.ISO_8859_1) shouldContain "/MediaBox [0 0 595.2756 841.8898]"
        }

        "a drawing that does not fit the sheet is drawing_does_not_fit and writes nothing".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "toobig.svg").apply { delete() }
            val r =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.name,
                    "--out",
                    out.name,
                    "--sheet",
                    "A4",
                    "--scale",
                    "50:1",
                )
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "drawing_does_not_fit"
            json(r.stdout)["message"]?.jsonPrimitive?.content shouldContain "would fit"
            out.exists() shouldBe false
        }

        "a STEP file on a sheet gets a title block in SVG and PDF; without a sheet it is ignored with a warning (ADR-0171)"
            .config(enabled = available, timeout = timeout) {
                val step = fixture("export-golden-box.step")
                val svg = File(workDir, "tb.svg").apply { delete() }
                val r =
                    runner.run(
                        "drawing",
                        "--output",
                        "json",
                        step.name,
                        "--out",
                        svg.name,
                        "--sheet",
                        "A4",
                        "--title",
                        "Box <1> & \u00E4",
                        "--drawing-number",
                        "B-1",
                    )
                r.exitCode shouldBe 0
                val text = svg.readText()
                text shouldContain "<g id=\"title-block\">"
                text shouldContain "Box &lt;1&gt; &amp; &#xE4;"
                text.all { it.code < 128 } shouldBe true
                val pdf = File(workDir, "tb.pdf").apply { delete() }
                val p =
                    runner.run(
                        "drawing",
                        "--output",
                        "json",
                        step.name,
                        "--out",
                        pdf.name,
                        "--sheet",
                        "A4",
                        "--title-block",
                        "--title",
                        "\u4E2D",
                    )
                p.exitCode shouldBe 0
                String(pdf.readBytes(), Charsets.ISO_8859_1) shouldContain "/BaseFont /Helvetica"
                withClue(p.stdout + p.stderr) {
                    json(p.stdout)["warnings"].toString() shouldContain "outside WinAnsi"
                }
                val none = File(workDir, "tbnone.svg").apply { delete() }
                val n = runner.run("drawing", "--output", "json", step.name, "--out", none.name, "--title-block")
                n.exitCode shouldBe 0
                json(n.stdout)["warnings"].toString() shouldContain "title block needs a sheet; ignored"
                none.readText() shouldNotContain "title-block"
            }

        "a STEP file gets a section through the supervised worker (ADR-0176)".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "box-section.svg").apply { delete() }
            val r =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.name,
                    "--out",
                    out.name,
                    "--views",
                    "front,top",
                    "--section",
                    "A:y=15",
                )
            r.exitCode shouldBe 0
            val j = json(r.stdout)
            val section = j["sections"]!!.jsonArray.single().jsonObject
            section["name"]?.jsonPrimitive?.content shouldBe "A"
            section["direction"]?.jsonPrimitive?.content shouldBe "front"
            section["parent"]?.jsonPrimitive?.content shouldBe "top"
            section["cutAreaMm2"]!!
                .jsonPrimitive.content
                .toDouble()
                .shouldBe(800.0.plusOrMinus(0.5))
            val ids = groupIds(parse(out))
            (ids.contains("section-A") && ids.contains("cutting-plane-A")) shouldBe true
        }

        "a STEP section whose plane misses the part fails with a clear message and writes nothing".config(
            enabled = available,
            timeout = timeout,
        ) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "box-section-miss.svg").apply { delete() }
            val r =
                runner.run(
                    "drawing",
                    "--output",
                    "json",
                    step.name,
                    "--out",
                    out.name,
                    "--views",
                    "front,top",
                    "--section",
                    "A:y=120",
                )
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "invalid_request"
            json(r.stdout)["message"]?.jsonPrimitive?.content shouldContain
                "section A: the plane y = 120 mm lies outside the part"
            out.exists() shouldBe false
        }
    })
