package dev.kstep.tests

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.time.Duration.Companion.seconds

// Prepended to every fixture script below that builds a product/product_definition: as of kSTEP
// M2 Welle 10 both need a real context, kstep-core no longer invents one (see
// docs/adr/ADR-0004-core-on-generated-types.adoc).
private const val CONTEXT_PRELUDE =
    """
    val appCtx = applicationContext { application = "config control" }.getOrThrow()
    val prodCtx = productContext { name = "engineering"; frameOfReference = appCtx; disciplineType = "mechanical" }.getOrThrow()
    val defCtx = productDefinitionContext { name = "engineering"; frameOfReference = appCtx; lifeCycleStage = "design" }.getOrThrow()
    """

/**
 * Subprocess-level, out-of-process integration coverage for `kstep export` (`kstep-cli`'s
 * `Main.kt`) -- deliberately run as a genuine child `java` process rather than calling `main()`
 * in this test JVM, since `main()`'s error path calls `exitProcess`, which would tear down the
 * whole test JVM (see [CliMainTest]'s own KDoc for why that class only exercises
 * `resolveCommand`). Reuses *this* test JVM's own `java.class.path` system property as the
 * child's `-cp`, so no `installDist`/distribution build step is a precondition for these tests --
 * every dependency `kstep export` needs (kstep-script's scripting host, kstep-step21's
 * Part21Writer, kotlinx-serialization-json) is already on this module's own test runtime
 * classpath.
 *
 * [CliMainTest] only covers the pure `resolveCommand`/`resolveExportCommand` argument-parsing
 * branch, and [KStepScriptExportTest] drives `KStepScriptHost` + `Part21Writer` directly,
 * bypassing `Main.kt` entirely -- neither exercises `Main.kt`'s own `--out` path-derivation
 * logic (`deriveOutputPath`), its human-readable text rendering (`errorText`)/the success
 * `println`, its `--output json` document shape (`errorJson`/the success JSON object), or the
 * `Part21WriteException`/`Part21EncodingException` -> `RuntimeError` conversion branch in
 * `writeExport`. This class closes that gap.
 *
 * `Part21LimitExceededException` (the third exception `writeExport` converts) is deliberately
 * not exercised end-to-end here: it only trips at a reachability-walk depth of 64, and the twelve
 * `kstep-core` AP242 entity types have a true max chain depth of 6 (see `Part21Writer`'s own KDoc)
 * -- there is no way to reach it through a genuine script without directly faking the writer's
 * internals, which would defeat the point of a black-box subprocess test. The three `catch`
 * branches in `writeExport` are structurally identical (`printError(jsonOutput,
 * e.toRuntimeError())`), so the `Part21WriteException`/`Part21EncodingException` coverage below
 * already exercises that shared conversion path.
 */
class CliExportIntegrationTest :
    StringSpec({
        val workDir = File("build/cli-integration-test").apply { mkdirs() }
        val runner = CliProcessRunner(workDir)

        fun runCli(vararg args: String): CliInvocationResult = runner.run(*args)

        "a --set outside the range exits 1 with code and parameter and writes nothing" {
            val script = File(workDir, "param-range.kstep.kts")
            script.writeText(
                """
                stepFile(fileName = "x.step") {
                    part("PLT-001", "plate") {
                        val width by param(80.0, range = 10.0..200.0)
                        error("not reached with a bad override: " + width)
                    }
                }
                """.trimIndent(),
            )

            val result = runCli("export", script.name, "--set", "PLT-001.width=500", "--output", "json")

            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["code"]!!.jsonPrimitive.content shouldBe "KSTEP-P-003"
            json["parameter"]!!.jsonPrimitive.content shouldBe "PLT-001.width"
            File(workDir, "param-range.step").exists() shouldBe false
        }

        "export with no --out derives the output path from the script name and prints human-readable success" {
            val script = File(workDir, "bracket-default-out.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val bracket = product("BRK-001") { name = "Bracket"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val bracketFormation = productDefinitionFormation("BRK-001-F") { ofProduct = bracket }.getOrThrow()
                    val definition = productDefinition("BRK-001-D") { formation = bracketFormation; frameOfReference = defCtx }.getOrThrow()

                    stepFile(fileName = "bracket.step") {
                        root(definition)
                    }
                    """.trimIndent(),
            )

            val result = runCli("export", script.name)

            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Exported 1 root(s) to bracket-default-out.step"
            File(workDir, "bracket-default-out.step").exists() shouldBe true
            // ADR-0184: the output is written atomically, no temporary file is left behind.
            workDir.list().orEmpty().none { it.startsWith(".kstep-") } shouldBe true
        }

        "\"--out\" overrides the derived output path" {
            val script = File(workDir, "bracket-explicit-out.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val bracket = product("BRK-002") { name = "Bracket"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val bracketFormation = productDefinitionFormation("BRK-002-F") { ofProduct = bracket }.getOrThrow()
                    val definition = productDefinition("BRK-002-D") { formation = bracketFormation; frameOfReference = defCtx }.getOrThrow()

                    stepFile(fileName = "bracket.step") {
                        root(definition)
                    }
                    """.trimIndent(),
            )

            val result = runCli("export", script.name, "--out", "custom-name.step")

            result.exitCode shouldBe 0
            result.stdout.trim() shouldBe "Exported 1 root(s) to custom-name.step"
            File(workDir, "custom-name.step").exists() shouldBe true
        }

        "\"--output json\" renders the success document with status/outPath/rootCount" {
            val script = File(workDir, "bracket-json-success.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val bracket = product("BRK-003") { name = "Bracket"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val bracketFormation = productDefinitionFormation("BRK-003-F") { ofProduct = bracket }.getOrThrow()
                    val definition = productDefinition("BRK-003-D") { formation = bracketFormation; frameOfReference = defCtx }.getOrThrow()

                    stepFile(fileName = "bracket.step") {
                        root(definition)
                    }
                    """.trimIndent(),
            )

            val result = runCli("export", "--output", "json", script.name)

            result.exitCode shouldBe 0
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "success"
            json["outPath"]?.jsonPrimitive?.content shouldBe "bracket-json-success.step"
            json["rootCount"]?.jsonPrimitive?.int shouldBe 1
        }

        "a WHERE-rule violation renders as \"--output json\"'s validation_failed document" {
            val script = File(workDir, "invalid-empty-id.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    stepFile(fileName = "invalid.step") {
                        root(product(id = "") { name = "Nameless"; frameOfReference = setOf(prodCtx) })
                    }
                    """.trimIndent(),
            )

            val result = runCli("export", "--output", "json", script.name)

            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "validation_failed"
            val violations = json["violations"]?.jsonArray
            violations?.size shouldBe 1
            violations!![0].jsonObject["code"]?.jsonPrimitive?.content shouldBe "KSTEP-W-001"
        }

        "a script that fails to compile renders human-readable text starting with \"Script failed to compile:\"" {
            val script = File(workDir, "does-not-compile.kstep.kts")
            script.writeText("this is not valid kotlin {{{")

            val result = runCli("export", script.name)

            result.exitCode shouldBe 1
            result.stdout shouldContain "Script failed to compile:"
        }

        "a root that is not one of the sixteen supported entity types renders Part21WriteException as a runtime_error" {
            val script = File(workDir, "unsupported-root-type.kstep.kts")
            script.writeText(
                """
                stepFile(fileName = "unsupported.step") {
                    root("just a plain string, not a kstep-core entity")
                }
                """.trimIndent(),
            )

            val result = runCli("export", "--output", "json", script.name)

            result.exitCode shouldBe 1
            val json = Json.parseToJsonElement(result.stdout.trim()).jsonObject
            json["status"]?.jsonPrimitive?.content shouldBe "error"
            json["errorKind"]?.jsonPrimitive?.content shouldBe "runtime_error"
            json["exceptionClass"]?.jsonPrimitive?.content shouldBe "dev.kstep.step21.Part21WriteException"
            json["message"]?.jsonPrimitive?.content shouldContain "not one of the sixteen supported"
        }

        "a control character in a field value renders Part21EncodingException as human-readable runtime-error text" {
            val script = File(workDir, "non-ascii-name.kstep.kts")
            script.writeText(
                CONTEXT_PRELUDE +
                    """
                    val bracket = product("BRK-004") { name = "Br\u001Bcket"; frameOfReference = setOf(prodCtx) }.getOrThrow()

                    stepFile(fileName = "non-ascii.step") {
                        root(bracket)
                    }
                    """.trimIndent(),
            )

            val result = runCli("export", script.name)

            result.exitCode shouldBe 1
            result.stdout shouldContain "Script export failed (dev.kstep.step21.Part21EncodingException):"
            result.stdout shouldContain "unsupported code point"
        }

        // ADR-0203. No geometry: the script has only product structure, so no OCCT is needed.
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

        "export names the standard value in text and JSON and judges no day".config(timeout = 180.seconds) {
            val script = valuesScript("values.kstep.kts", standardCall())

            val text = runCli("export", script.name, "--out", "values.step")
            text.exitCode shouldBe 0
            text.stdout shouldContain
                "Standard value demo-values@2026-03#demo-holes row size=A1, fit=loose column diameter: 12.5 mm"
            text.stdout shouldContain "validity was not checked"

            val json = runCli("export", script.name, "--out", "values.step", "--output", "json")
            val standards =
                Json.parseToJsonElement(json.stdout.trim()).jsonObject["standards"]!!.jsonObject
            standards["deviationCount"]!!.jsonPrimitive.content shouldBe "0"
            val value = standards["values"]!!.jsonArray.single().jsonObject
            value["package"]!!.jsonPrimitive.content shouldBe "demo-values"
            value["applies"]!!.jsonPrimitive.content shouldBe "false"
            value["row"]!!.jsonObject["size"]!!.jsonPrimitive.content shouldBe "A1"
        }

        "export without standard(...) has no standards field or line".config(timeout = 180.seconds) {
            val script = valuesScript("plain.kstep.kts", "")

            val result = runCli("export", script.name, "--out", "plain.step", "--output", "json")

            result.exitCode shouldBe 0
            Json.parseToJsonElement(result.stdout.trim()).jsonObject["standards"] shouldBe null
            runCli("export", script.name, "--out", "plain.step").stdout shouldNotContain "Standard value"
        }

        "a failed lookup ends export with exit 1 and writes no file".config(timeout = 180.seconds) {
            val script = valuesScript("lookup.kstep.kts", standardCall(size = "Z9"))

            val result = runCli("export", script.name, "--out", "lookup.step", "--output", "json")

            result.exitCode shouldBe 1
            result.stdout shouldContain "KSTEP-N-011"
            File(workDir, "lookup.step").exists() shouldBe false
        }
    })
