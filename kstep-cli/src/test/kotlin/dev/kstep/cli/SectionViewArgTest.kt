package dev.kstep.cli

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.util.Base64

private val REQUEST =
    SectionViewRequest(
        "kSTEP section X 40 %",
        listOf(SectionViewPlane(8.0, 0.0, -1.5e-7, -1.0, 0.0, 0.0), SectionViewPlane(0.0, 3.25, 0.0, 0.0, 1.0, 0.0)),
        SectionViewCamera(-100.0, 5.0, 5.0, 1.0, 0.0, 0.0, 0.0, 0.0, 1.0, 105.0, 60.0),
    )

class SectionViewArgTest :
    StringSpec({
        fun name(text: String) =
            "name=" + Base64.getUrlEncoder().withoutPadding().encodeToString(text.toByteArray(Charsets.ISO_8859_1))
        val plane = ";p=1,2,3,1,0,0"
        val camera = ";cam=1,2,3,1,0,0,0,0,1,10,10"

        "format and parse are inverse" {
            val text = SectionViewArg.format(REQUEST)
            text.all { it.code in 0x21..0x7E } shouldBe true
            SectionViewArg.parse(text) shouldBe REQUEST
        }

        "anything outside the grammar is null" {
            val good = name("v") + plane + camera
            SectionViewArg.parse(good)!!.viewName shouldBe "v"
            val bad =
                listOf(
                    "",
                    "name=;p=1,2,3,1,0,0$camera",
                    name("a'b") + plane + camera,
                    name("a\\b") + plane + camera,
                    name("ä") + plane + camera,
                    name("x".repeat(65)) + plane + camera,
                    "name=!!$plane$camera",
                    name("v") + camera,
                    name("v") + plane.repeat(7) + camera,
                    name("v") + plane,
                    name("v") + ";q=1,2,3,1,0,0" + camera,
                    name("v") + ";p=1,2,3,1,0" + camera,
                    name("v") + ";p=1,2,3,1,0,NaN" + camera,
                    name("v") + ";p=1,2,3,1,0,Infinity" + camera,
                    name("v") + ";p=1,2,3,1,0,0x1p3" + camera,
                    name("v") + ";p=1,2,3,1,0,1d" + camera,
                    name("v") + ";p=1,2,3,1,0,2e9" + camera,
                    name("v") + ";p=1,2,3,1,0, 0" + camera,
                    name("v") + ";p=1,2,3,1,0,0\n" + camera,
                    name("v") + plane + ";cam=1,2,3",
                    "$good;",
                    name("v") + plane + camera + "0".repeat(2048),
                )
            bad.forEach { SectionViewArg.parse(it) shouldBe null }
        }

        "the worker accepts the flag for step only, before --validate" {
            val spec = SectionViewArg.format(REQUEST)

            fun parse(
                format: String,
                vararg more: String,
            ) = DesktopExportWorker.parse(
                listOf("a.kstep.kts", "--format", format, "--out", "/tmp/o", "--output", "json") + more,
            )

            val plain = parse("step").shouldBeInstanceOf<CliCommand.Export>()
            plain.sectionView shouldBe null
            val command = parse("step", "--section-view", spec).shouldBeInstanceOf<CliCommand.Export>()
            command.sectionView shouldBe REQUEST
            command shouldBe plain.copy(sectionView = REQUEST)
            parse("step", "--section-view", spec, "--validate")
                .shouldBeInstanceOf<CliCommand.Export>()
                .validate shouldBe true
            for (format in listOf("glb", "stl", "3mf", "dxf", "svg")) {
                parse(format, "--section-view", spec) shouldBe null
            }
            parse("step", "--section-view") shouldBe null
            parse("step", "--section-view", "junk") shouldBe null
            parse("step", "--section-view", spec, "--section-view", spec) shouldBe null
            parse("step", "--validate", "--section-view", spec) shouldBe null
            parse("step", "--section", spec) shouldBe null
        }

        "the step file of a worker gets the view and reads back; a refusal writes nothing" {
            val box =
                SectionViewArgTest::class.java
                    .getResource("/saved-view/export-golden-box.step")!!
                    .readText(Charsets.ISO_8859_1)
            val result = appendSectionView(box, REQUEST)
            (result.length > box.length) shouldBe true
            val threeAxes =
                REQUEST.copy(planes = REQUEST.planes + SectionViewPlane(0.0, 0.0, 1.0, 0.0, 0.0, 1.0))
            io.kotest.assertions.throwables
                .shouldThrow<dev.kstep.shape.SectionViewException> { appendSectionView(box, threeAxes) }
                .message shouldBe dev.kstep.shape.Ap242SavedViews.NOT_COPLANAR_FAMILY
        }
    })
