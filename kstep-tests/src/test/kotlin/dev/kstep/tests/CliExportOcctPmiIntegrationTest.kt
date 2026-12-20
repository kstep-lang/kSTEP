package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.shape.pmi.Ap242Pmi
import dev.kstep.shape.pmi.PmiDatumToleranceKind
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiRead
import dev.kstep.shape.pmi.PmiSizeKind
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.File

/**
 * Subprocess-level coverage of semantic PMI in `kstep export` (ADR-0164). The class name carries `Occt` so the CI skip
 * gate covers these tests.
 */
class CliExportOcctPmiIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-export-pmi-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val available = OcctKernel.availability() is OcctAvailability.Available

        fun copyFixture(name: String): File {
            val target = File(workDir, name)
            val resource =
                requireNotNull(CliExportOcctPmiIntegrationTest::class.java.getResourceAsStream("/$name")) { name }
            target.writeText(resource.use { String(it.readBytes(), Charsets.UTF_8) })
            return target
        }

        "kstep export writes datums and a distance that read back from the file".config(enabled = available) {
            val script = copyFixture("export-pmi-datums-distance.kstep.kts")
            val out = File(workDir, "pmi.step").apply { delete() }
            runner.run("export", script.name, "--out", out.name).exitCode shouldBe 0
            val read = Ap242Pmi.read(out.readText())
            read.filterIsInstance<PmiRead.Datum>().map { it.label }.sorted() shouldBe listOf("A", "B")
            val distance = read.filterIsInstance<PmiRead.LinearDistance>().single()
            distance.nominal shouldBe (10.0 plusOrMinus 1e-9)
            distance.lower shouldBe (-0.1 plusOrMinus 1e-12)
            distance.upper shouldBe (0.1 plusOrMinus 1e-12)
        }

        "an ambiguous PMI face fails with KSTEP-S-011 and writes no file".config(enabled = available) {
            val script = copyFixture("export-pmi-ambiguous.kstep.kts")
            val out = File(workDir, "ambiguous.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            (result.exitCode != 0) shouldBe true
            (result.stdout + result.stderr) shouldContain "KSTEP-S-011"
            out.exists() shouldBe false
        }

        "kstep export writes PMI on persistent face names that follow a fillet and a translation".config(
            enabled = available,
        ) {
            val script = copyFixture("export-pmi-persistent-names.kstep.kts")
            val out = File(workDir, "pmi-named.step").apply { delete() }
            runner.run("export", script.name, "--out", out.name).exitCode shouldBe 0
            val read = Ap242Pmi.read(out.readText())
            read.filterIsInstance<PmiRead.Datum>().map { it.label }.sorted() shouldBe listOf("A", "B")
            val distance = read.filterIsInstance<PmiRead.LinearDistance>().single()
            distance.nominal shouldBe (10.0 plusOrMinus 1e-9)
        }

        "a merged face name fails with KSTEP-S-011 and writes no file".config(enabled = available) {
            val script = copyFixture("export-pmi-merged-name.kstep.kts")
            val out = File(workDir, "merged.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            (result.exitCode != 0) shouldBe true
            (result.stdout + result.stderr) shouldContain "KSTEP-S-011"
            out.exists() shouldBe false
        }

        "kstep export writes a diameter and a width that read back from the file".config(enabled = available) {
            val script = copyFixture("export-pmi-sizes.kstep.kts")
            val out = File(workDir, "pmi-sizes.step").apply { delete() }
            runner.run("export", script.name, "--out", out.name).exitCode shouldBe 0
            val sizes = Ap242Pmi.read(out.readText()).filterIsInstance<PmiRead.Size>()
            sizes.size shouldBe 2
            sizes.single { it.kind == PmiSizeKind.DIAMETER }.nominal shouldBe (8.0 plusOrMinus 1e-9)
            sizes.single { it.kind == PmiSizeKind.WIDTH }.nominal shouldBe (40.0 plusOrMinus 1e-9)
        }

        "a diameter on a planar face fails with KSTEP-S-019 and writes no file".config(enabled = available) {
            val script = copyFixture("export-pmi-size-on-plane.kstep.kts")
            val out = File(workDir, "size-plane.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            (result.exitCode != 0) shouldBe true
            (result.stdout + result.stderr) shouldContain "KSTEP-S-019"
            out.exists() shouldBe false
        }

        "kstep export writes form tolerances that read back from the file".config(enabled = available) {
            val script = copyFixture("export-pmi-forms.kstep.kts")
            val out = File(workDir, "pmi-forms.step").apply { delete() }
            runner.run("export", script.name, "--out", out.name).exitCode shouldBe 0
            val forms = Ap242Pmi.read(out.readText()).filterIsInstance<PmiRead.FormTolerance>()
            forms.size shouldBe 3
            forms.single { it.kind == PmiFormKind.FLATNESS }.zone shouldBe (0.05 plusOrMinus 1e-12)
            forms.single { it.kind == PmiFormKind.CYLINDRICITY }.zone shouldBe (0.02 plusOrMinus 1e-12)
            forms.single { it.kind == PmiFormKind.STRAIGHTNESS }.zone shouldBe (0.01 plusOrMinus 1e-12)
        }

        "a cylindricity on a planar face fails with KSTEP-S-019 and writes no file".config(enabled = available) {
            val script = copyFixture("export-pmi-form-on-wrong-face.kstep.kts")
            val out = File(workDir, "form-plane.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            (result.exitCode != 0) shouldBe true
            (result.stdout + result.stderr) shouldContain "KSTEP-S-019"
            out.exists() shouldBe false
        }

        "kstep export writes datum tolerances that read back from the file".config(enabled = available) {
            val script = copyFixture("export-pmi-datum-tolerances.kstep.kts")
            val out = File(workDir, "pmi-systems.step").apply { delete() }
            runner.run("export", script.name, "--out", out.name).exitCode shouldBe 0
            val read = Ap242Pmi.read(out.readText())
            read.filterIsInstance<PmiRead.Datum>().map { it.label }.sorted() shouldBe listOf("A", "B", "C")
            val systems = read.filterIsInstance<PmiRead.DatumTolerance>().associateBy { it.kind }
            systems.size shouldBe 3
            systems.getValue(PmiDatumToleranceKind.PARALLELISM).zone shouldBe (0.05 plusOrMinus 1e-12)
            systems.getValue(PmiDatumToleranceKind.PERPENDICULARITY).datums shouldBe listOf("A")
            systems.getValue(PmiDatumToleranceKind.POSITION).datums shouldBe listOf("A", "B", "C")
        }

        "an unknown datum fails the script with KSTEP-S-019 and writes no file".config(enabled = available) {
            val script = copyFixture("export-pmi-unknown-datum.kstep.kts")
            val out = File(workDir, "unknown-datum.step").apply { delete() }
            val result = runner.run("export", script.name, "--out", out.name, "--output", "json")
            (result.exitCode != 0) shouldBe true
            (result.stdout + result.stderr) shouldContain "KSTEP-S-019"
            // refused while the script is evaluated, so it is a runtime error and not a failed geometry merge
            (result.stdout + result.stderr) shouldContain "runtime_error"
            out.exists() shouldBe false
        }
    })
