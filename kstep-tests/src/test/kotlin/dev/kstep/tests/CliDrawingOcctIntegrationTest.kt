package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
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
import java.nio.file.Files
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration.Companion.seconds
import io.kotest.matchers.collections.shouldContain as shouldContainItem

/** Subprocess coverage of `kstep drawing` (ADR-0166). The class name carries `Occt` for the CI skip gate. */
class CliDrawingOcctIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-drawing-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available
        val timeout = 120.seconds

        fun fixture(name: String): File {
            val target = File(workDir, name)
            requireNotNull(CliDrawingOcctIntegrationTest::class.java.getResourceAsStream("/$name")).use { i ->
                target.outputStream().use { o -> i.copyTo(o) }
            }
            return target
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
                (gs.item(it) as org.w3c.dom.Element).getAttribute("id").takeIf { id ->
                    id.isNotEmpty()
                }
            }
        }

        // The smallest sheet y of the first path of a view group (y grows downwards).
        fun firstY(
            doc: org.w3c.dom.Document,
            id: String,
        ): Double {
            val gs = doc.getElementsByTagName("g")
            val g = (0 until gs.length).map { gs.item(it) as org.w3c.dom.Element }.first { it.getAttribute("id") == id }
            val paths = g.getElementsByTagName("path")
            val ys = mutableListOf<Double>()
            for (i in 0 until paths.length) {
                Regex("[ML]([-0-9.]+) ([-0-9.]+)")
                    .findAll((paths.item(i) as org.w3c.dom.Element).getAttribute("d"))
                    .forEach { ys += it.groupValues[2].toDouble() }
            }
            return ys.average()
        }

        "a blind-hole block yields three views plus the declared isometric view, with a dashed path".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val out = File(workDir, "hole.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 0
            val j = json(r.stdout)
            j["status"]?.jsonPrimitive?.content shouldBe "ok"
            j["projection"]?.jsonPrimitive?.content shouldBe "first_angle"
            val views = j["views"]!!.jsonArray.map { it.jsonObject }
            views.map { it["view"]?.jsonPrimitive?.content } shouldBe listOf("front", "top", "side", "isometric")
            (views.first { it["view"]?.jsonPrimitive?.content == "front" }["hidden"]!!.jsonPrimitive.int > 0) shouldBe
                true
            j["bytes"]?.jsonPrimitive?.int shouldBe out.length().toInt()
            val doc = parse(out)
            groupIds(doc) shouldBe listOf("view-front", "view-top", "view-side", "view-isometric")
            out.readText() shouldContain "stroke-dasharray"
        }

        "--projection third puts the top view above the front view".config(enabled = available, timeout = timeout) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val first = File(workDir, "p1.svg").apply { delete() }
            val third = File(workDir, "p3.svg").apply { delete() }
            runner.run("drawing", script.name, "--out", first.name, "--views", "front,top").exitCode shouldBe 0
            runner
                .run("drawing", script.name, "--out", third.name, "--views", "front,top", "--projection", "third")
                .exitCode shouldBe 0
            val d1 = parse(first)
            val d3 = parse(third)
            (firstY(d1, "view-top") > firstY(d1, "view-front")) shouldBe true
            (firstY(d3, "view-top") < firstY(d3, "view-front")) shouldBe true
        }

        "the script's drawing block declares the projection and a flag overrides it".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-third-angle.kstep.kts")
            val out = File(workDir, "decl.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 0
            json(r.stdout)["projection"]?.jsonPrimitive?.content shouldBe "third_angle"
            val r2 = runner.run("drawing", "--output", "json", script.name, "--out", out.name, "--projection", "first")
            r2.exitCode shouldBe 0
            json(r2.stdout)["projection"]?.jsonPrimitive?.content shouldBe "first_angle"
        }

        "text output names the views".config(enabled = available, timeout = timeout) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val r = runner.run("drawing", script.name, "--out", "text.svg")
            r.exitCode shouldBe 0
            r.stdout shouldContain "Wrote text.svg"
            r.stdout shouldContain "front:"
        }

        "--out may not be the input, a link or a folder, and nothing is written".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val same = runner.run("drawing", script.name, "--out", script.name)
            // The extension check rejects a script as --out before anything else: a usage error.
            same.exitCode shouldBe 2
            val victim = File(workDir, "victim.svg").apply { writeText("keep") }
            val link = File(workDir, "link.svg")
            link.delete()
            Files.createSymbolicLink(link.toPath(), victim.toPath())
            val viaLink = runner.run("drawing", "--output", "json", script.name, "--out", link.name)
            viaLink.exitCode shouldBe 1
            json(viaLink.stdout)["kind"]?.jsonPrimitive?.content shouldBe "invalid_request"
            victim.readText() shouldBe "keep"
            val dir = File(workDir, "folder.svg").apply { mkdirs() }
            runner.run("drawing", script.name, "--out", dir.name).exitCode shouldBe 1
        }

        "a script without a shape reports drawing_no_shape".config(enabled = available, timeout = timeout) {
            val script = fixture("drawing-no-shape.kstep.kts")
            val out = File(workDir, "none.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "drawing_no_shape"
            out.exists() shouldBe false
        }

        "drawing fails predictably when the native bridge is unavailable".config(
            enabled = !available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val r = runner.run("drawing", "--output", "json", script.name, "--out", "na.svg")
            r.exitCode shouldBe 1
            json(r.stdout)["kind"]?.jsonPrimitive?.content shouldBe "geometry_unavailable"
        }

        // The xref offsets of a drawing PDF must point at "N 0 obj" (the file is read as ISO-8859-1 text).
        fun assertWellFormedPdf(file: File) {
            val s = String(file.readBytes(), Charsets.ISO_8859_1)
            s.startsWith("%PDF-1.4\n") shouldBe true
            s.endsWith("%%EOF\n") shouldBe true
            val xref = s.substringAfter("startxref\n").substringBefore("\n").toInt()
            val entries =
                s
                    .substring(xref)
                    .lines()
                    .drop(2)
                    .take(5)
            for (n in 1..4) s.substring(entries[n].substring(0, 10).toInt()).startsWith("$n 0 obj") shouldBe true
            s.contains("/Font") shouldBe false
        }

        "the --out extension .pdf writes a vector pdf of a script, with a dashed hidden-line pattern".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val out = File(workDir, "hole.pdf").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 0
            val j = json(r.stdout)
            j["status"]?.jsonPrimitive?.content shouldBe "ok"
            j["bytes"]?.jsonPrimitive?.int shouldBe out.length().toInt()
            assertWellFormedPdf(out)
            String(out.readBytes(), Charsets.ISO_8859_1) shouldContain "[3 0.75] 0 d"
        }

        "a STEP file is drawn as a pdf through the supervised worker".config(enabled = available, timeout = timeout) {
            val step = fixture("export-golden-box.step")
            val out = File(workDir, "box.pdf").apply { delete() }
            val r = runner.run("drawing", "--output", "json", step.name, "--out", out.name, "--views", "front")
            r.exitCode shouldBe 0
            json(r.stdout)["bytes"]?.jsonPrimitive?.int shouldBe out.length().toInt()
            assertWellFormedPdf(out)
        }

        "the same drawing as svg and pdf has the same view statistics".config(enabled = available, timeout = timeout) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val svg = File(workDir, "same.svg").apply { delete() }
            val pdf = File(workDir, "same.PDF").apply { delete() }
            val a = json(runner.run("drawing", "--output", "json", script.name, "--out", svg.name).stdout)
            val b = json(runner.run("drawing", "--output", "json", script.name, "--out", pdf.name).stdout)
            a["views"] shouldBe b["views"]
            assertWellFormedPdf(pdf)
        }

        "a script section: the block's declaration, the flag overriding it, and the section lines in the report (ADR-0176)"
            .config(
                enabled = available,
                timeout = timeout,
            ) {
                val script = fixture("drawing-section-block.kstep.kts")
                val declared = File(workDir, "sec-declared.svg").apply { delete() }
                val a = runner.run("drawing", "--output", "json", script.name, "--out", declared.name)
                a.exitCode shouldBe 0
                val sectionA = json(a.stdout)["sections"]!!.jsonArray.single().jsonObject
                sectionA["name"]?.jsonPrimitive?.content shouldBe "A"
                sectionA["cutAreaMm2"]!!.jsonPrimitive.content.toDouble() shouldBe
                    (1000.0.plusOrMinus(10.0))
                groupIds(parse(declared)) shouldContainItem "section-A"

                val over = File(workDir, "sec-override.svg").apply { delete() }
                val b = runner.run("drawing", "--output", "json", script.name, "--out", over.name, "--section", "B:y=5")
                b.exitCode shouldBe 0
                json(b.stdout)["sections"]!!
                    .jsonArray
                    .single()
                    .jsonObject["name"]
                    ?.jsonPrimitive
                    ?.content shouldBe "B"
                groupIds(parse(over)) shouldContainItem "section-B"

                val text = File(workDir, "sec-text.pdf").apply { delete() }
                val c = runner.run("drawing", script.name, "--out", text.name)
                c.exitCode shouldBe 0
                c.stdout shouldContain "section A-A (front, cut in top)"
            }

        "drawing without a section keeps the report free of section output".config(
            enabled = available,
            timeout = timeout,
        ) {
            val script = fixture("drawing-blind-hole.kstep.kts")
            val out = File(workDir, "nosec.svg").apply { delete() }
            val r = runner.run("drawing", "--output", "json", script.name, "--out", out.name)
            r.exitCode shouldBe 0
            json(r.stdout).containsKey("sections") shouldBe false
            out.readText() shouldNotContain "section-"
        }
    })
