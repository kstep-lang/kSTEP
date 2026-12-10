package dev.kstep.tests

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.time.Duration.Companion.seconds

/**
 * Welle L4a (ADR-0134): the generated-face example scripts through the real `kstep export` / `kstep import`, plus the
 * structured failure path (`KSTEP-S-011`). The class name carries `Occt` so that the CI skip gate covers it. Fixtures
 * are copied into `build/`, never written to src/test.
 */
class OcctGeneratedFaceScriptTest :
    StringSpec({
        val workDir = File("build/cli-export-generated-faces-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)
        val occt = OcctKernel.availability() is OcctAvailability.Available
        val both = occt && PlaneGcsSolver.availability() is PlaneGcsAvailability.Available

        fun copyFixture(name: String): File {
            val target = File(workDir, name)
            requireNotNull(OcctGeneratedFaceScriptTest::class.java.getResourceAsStream("/$name")) {
                "test resource /$name not found on classpath"
            }.use { input -> target.outputStream().use { output -> input.copyTo(output) } }
            return target
        }

        fun exportAndImport(name: String) =
            run {
                val script = copyFixture("$name.kstep.kts")
                val out = File(workDir, "$name.step").apply { delete() }
                val export = runner.run("export", script.name, "--out", out.name)
                export.exitCode shouldBe 0
                out.readText() shouldContain "MANIFOLD_SOLID_BREP"
                val imported = runner.run("import", out.name, "--output", "json")
                imported.exitCode shouldBe 0
                Json
                    .parseToJsonElement(imported.stdout.trim())
                    .jsonObject["parts"]!!
                    .jsonArray
                    .single()
                    .jsonObject
            }

        // script, expected volume, expected faces. Hand values: 8000 - 36*16*8 = 3392 (opened plate: 11 faces);
        // 8000 - 20 tan(5 deg) 10^2 / 2 = 7912.511 (6 faces).
        listOf(
            Triple("export-generated-faces-shell", 3392.0, 11),
            Triple("export-generated-faces-draft", 7912.511, 6),
            // ADR-0138: draft, then the shell through the END name; hand estimate 7912.511 - 16 * 283.74 = 3372.5, measured 3372.6805
            Triple("export-generated-faces-draft-shell", 3372.6805, 11),
        ).forEach { (name, volume, faces) ->
            "kstep export of $name re-imports with V = $volume and $faces faces".config(
                enabled = both,
                timeout = 120.seconds,
            ) {
                val part = exportAndImport(name)
                part["volume"]!!.jsonPrimitive.double shouldBe (volume plusOrMinus 1e-2)
                part["topology"]!!.jsonObject["faces"]!!.jsonPrimitive.int shouldBe faces
            }
        }

        "an unresolved generated face exits non-zero with KSTEP-S-011, the candidates and no stack trace".config(
            enabled = occt,
            timeout = 120.seconds,
        ) {
            val script = copyFixture("hello-generated-faces-unresolved.kstep.kts")
            val result = runner.run("export", script.name, "--out", "never.step")
            (result.exitCode != 0) shouldBe true
            val output = result.stdout + result.stderr
            output shouldContain "KSTEP-S-011"
            output shouldContain "no START face"
            output shouldContain "candidate faces"
            output shouldNotContain "\tat "
            File(workDir, "never.step").exists() shouldBe false
        }
    })
