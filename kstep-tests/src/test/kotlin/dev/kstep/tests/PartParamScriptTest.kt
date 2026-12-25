package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import dev.kstep.script.PartException
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

private fun partScript(body: String): String =
    """
    stepFile(fileName = "x.step") {
        part("PLT-001", "plate") {
    $body
        }
    }
    """

// A successful part needs a shape and so OCCT. These tests observe the values through error(...) instead.
private val observe =
    partScript(
        """
        val width by param(80.0, range = 10.0..200.0)
        val holes by param(4, range = 1..8)
        error("width=${'$'}width holes=${'$'}holes")
        """,
    )

private val noParts = """stepFile(fileName = "x.step") { }"""

private fun failure(
    script: String,
    parameters: Map<String, Double> = emptyMap(),
): KStepScriptOutcome.RuntimeError =
    KStepScriptHost
        .eval(script, "param.kstep.kts", parameters)
        .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

private fun declare(block: PartScope.() -> Unit): PartException =
    shouldThrow<PartException> {
        stepFile(fileName = "x.step") { part("A", "a", block) }
    }

/** Parameters of `part { }` (ADR-0192) as far as they need no native geometry. */
class PartParamScriptTest :
    StringSpec({
        "without overrides the defaults are used".config(timeout = limit) {
            failure(observe).message shouldBe "width=80.0 holes=4"
        }

        "double and int overrides replace the defaults".config(timeout = limit) {
            failure(observe, mapOf("PLT-001.width" to 120.0, "PLT-001.holes" to 6.0)).message shouldBe
                "width=120.0 holes=6"
        }

        "the range bounds are inclusive".config(timeout = limit) {
            failure(observe, mapOf("PLT-001.width" to 10.0, "PLT-001.holes" to 1.0)).message shouldBe
                "width=10.0 holes=1"
            failure(observe, mapOf("PLT-001.width" to 200.0, "PLT-001.holes" to 8.0)).message shouldBe
                "width=200.0 holes=8"
        }

        "all four host functions pass overrides on".config(timeout = limit) {
            val dir = Files.createTempDirectory("kstep-param").toFile()
            try {
                val file = dir.resolve("p.kstep.kts").apply { writeText(observe) }
                val values = mapOf("PLT-001.width" to 11.0)
                val outcomes =
                    listOf(
                        KStepScriptHost.eval(file, values),
                        KStepScriptHost.eval(observe, "a.kstep.kts", values),
                        KStepScriptHost.evalRecording(file, values).outcome,
                        KStepScriptHost.evalRecording(observe, "b.kstep.kts", dir, values).outcome,
                    )
                for (outcome in outcomes) {
                    outcome.shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>().message shouldBe
                        "width=11.0 holes=4"
                }
            } finally {
                dir.deleteRecursively()
            }
        }

        "a part id with dots is split at the last dot".config(timeout = limit) {
            val script = observe.replace("PLT-001", "PLT.1.a")
            failure(script, mapOf("PLT.1.a.width" to 12.0)).message shouldBe "width=12.0 holes=4"
        }

        "KSTEP-P-001: an override the run does not use".config(timeout = limit) {
            val error = failure(noParts, mapOf("PLT-001.width" to 1.0))
            error.code shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            error.parameter shouldBe "PLT-001.width"
            error.message shouldStartWith "[KSTEP-P-001] parameter 'PLT-001.width'"
            error.message shouldContain "declared parameters: none"
            error.exceptionClass shouldBe "dev.kstep.script.PartException"
        }

        "KSTEP-P-001: also when the script swallowed the failure of the part".config(timeout = limit) {
            val script =
                """
                stepFile(fileName = "x.step") {
                    runCatching { part("A", "a") { val w by param(1.0); error("${'$'}w") } }
                }
                """
            failure(script, mapOf("A.w" to 2.0)).code shouldBe KStepPartCodes.UNKNOWN_PARAMETER
        }

        "a script error wins over an unused override".config(timeout = limit) {
            val error = failure(observe, mapOf("PLT-001.nothing" to 1.0))
            error.code shouldBe KStepScriptOutcomeCodes.RUNTIME_ERROR
            error.message shouldBe "width=80.0 holes=4"
        }

        "KSTEP-P-002: NaN and infinity are refused before compiling".config(timeout = limit) {
            for (value in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
                val error = failure("this does not compile {", mapOf("A.w" to value))
                error.code shouldBe KStepPartCodes.PARAMETER_TYPE
                error.parameter shouldBe "A.w"
            }
        }

        "KSTEP-P-002: a fraction or an overflow for an Int".config(timeout = limit) {
            for (value in listOf(3.5, 3.0e9, -3.0e9, 1.0e300)) {
                withClue(value) {
                    val error = failure(observe, mapOf("PLT-001.holes" to value))
                    error.code shouldBe KStepPartCodes.PARAMETER_TYPE
                    error.parameter shouldBe "PLT-001.holes"
                }
            }
        }

        "KSTEP-P-003: an override outside the range".config(timeout = limit) {
            val error = failure(observe, mapOf("PLT-001.width" to 250.0))
            error.code shouldBe KStepPartCodes.PARAMETER_RANGE
            error.message shouldBe "[KSTEP-P-003] parameter 'PLT-001.width': 250.0 is outside 10.0..200.0"
            failure(observe, mapOf("PLT-001.holes" to 9.0)).code shouldBe KStepPartCodes.PARAMETER_RANGE
        }

        "KSTEP-P-004: the 65th parameter of a part".config(timeout = limit) {
            val accepted = (1..64).joinToString("\n") { "val p$it by param(1.0)" }
            failure(partScript("$accepted\nerror(\"declared\")")).message shouldBe "declared"
            val error = failure(partScript("$accepted\nval p65 by param(1.0)\nerror(\"declared\")"))
            error.code shouldBe KStepPartCodes.PARAMETER_LIMIT
            error.parameter shouldBe "PLT-001.p65"
        }

        "KSTEP-P-004: 513 overrides and a key of 266 characters".config(timeout = limit) {
            failure(noParts, (1..513).associate { "A.p$it" to 1.0 }).code shouldBe KStepPartCodes.PARAMETER_LIMIT
            // 512 are allowed by the limit; they are unused here.
            failure(noParts, (1..512).associate { "A.p$it" to 1.0 }).code shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            val longest = "x".repeat(200) + "." + "p".repeat(64)
            longest.length shouldBe 265
            failure(noParts, mapOf(longest to 1.0)).code shouldBe KStepPartCodes.UNKNOWN_PARAMETER
            val error = failure(noParts, mapOf("x$longest" to 1.0))
            error.code shouldBe KStepPartCodes.PARAMETER_LIMIT
            error.parameter!!.length shouldBe 265
        }

        "KSTEP-P-005: a name declared twice".config(timeout = limit) {
            val error =
                declare {
                    val first = param(1.0).provideDelegate(null, ::limit)
                    param(2.0).provideDelegate(null, ::limit)
                    error("$first")
                }
            error.code shouldBe KStepPartCodes.DUPLICATE_PARAMETER
            error.parameter shouldBe "A.limit"
        }

        "KSTEP-P-006: a key that is not <partId>.<name>".config(timeout = limit) {
            val keys =
                listOf("width", ".width", "A.", "A.1w", "A.w-1", "A\u0007.w", "x".repeat(201) + ".w", "A.ä", "")
            for (key in keys) {
                withClue(key) { failure(noParts, mapOf(key to 1.0)).code shouldBe KStepPartCodes.PARAMETER_KEY }
            }
        }

        "KSTEP-P-007: bad declarations, also when an override is present".config(timeout = limit) {
            val bad =
                listOf(
                    "val w by param(Double.NaN)",
                    "val w by param(1.0, range = 0.0..Double.POSITIVE_INFINITY)",
                    "val w by param(1.0, range = 2.0..1.0)",
                    "val w by param(5.0, range = 1.0..4.0)",
                    "val w by param(1.0, unit = \"u\".repeat(17))",
                    "val w by param(1.0, unit = \"m\\n\")",
                    "val w by param(5, range = 1..4)",
                    "val w by param(1, range = 2..1)",
                    "val `_w` by param(1.0)",
                    "val `a b` by param(1.0)",
                )
            for (line in bad) {
                withClue(line) {
                    val script = partScript("$line\nerror(\"declared\")")
                    failure(script).code shouldBe KStepPartCodes.PARAMETER_DECLARATION
                }
            }
            val script = partScript("val w by param(5.0, range = 1.0..4.0)\nerror(\"declared\")")
            failure(script, mapOf("PLT-001.w" to 2.0)).code shouldBe KStepPartCodes.PARAMETER_DECLARATION
        }

        "a unit of 16 characters and an empty unit are accepted".config(timeout = limit) {
            val body = "val a by param(1.0, unit = \"u\".repeat(16))\nval b by param(1.0, unit = \"\")\nerror(\"ok\")"
            failure(partScript(body)).message shouldBe "ok"
        }

        "param after the block is refused with KSTEP-P-016".config(timeout = limit) {
            var leaked: PartScope? = null
            stepFile(fileName = "x.step") {
                runCatching { part("A", "a") { leaked = this } }
            }
            shouldThrow<PartException> {
                leaked!!.param(1.0).provideDelegate(null, ::limit)
            }.code shouldBe KStepPartCodes.SCOPE_CLOSED
        }

        "overrides do not leak into the next run on the same thread".config(timeout = limit) {
            failure(observe, mapOf("PLT-001.width" to 12.0)).message shouldBe "width=12.0 holes=4"
            failure(observe).message shouldBe "width=80.0 holes=4"
        }

        "a nested run does not inherit the overrides of the outer one".config(timeout = limit) {
            val script =
                """
                val inner = "stepFile(\"x.step\") { part(\"PLT-001\", \"p\") { " +
                    "val width by param(80.0); error(\"w=\" + width) } }"
                val nested = KStepScriptHost.eval(inner, "inner.kstep.kts") as KStepScriptOutcome.RuntimeError
                stepFile(fileName = "x.step") {
                    part("PLT-001", "plate") {
                        val width by param(80.0)
                        error("outer=" + width + " inner " + nested.message)
                    }
                }
                """
            failure(script, mapOf("PLT-001.width" to 33.0)).message shouldBe "outer=33.0 inner w=80.0"
        }

        "messages are shortened to printable ASCII".config(timeout = limit) {
            val unused = "ä".repeat(150) + ".w"
            val control = "\u001b[31m".repeat(30) + ".w"
            for ((key, code) in listOf(
                unused to KStepPartCodes.UNKNOWN_PARAMETER,
                control to KStepPartCodes.PARAMETER_KEY,
            )) {
                val error = failure(noParts, mapOf(key to 1.0))
                error.code shouldBe code
                error.message.all { it in ' '..'~' } shouldBe true
                (error.message.length < 200) shouldBe true
                error.parameter!!.all { it in ' '..'~' } shouldBe true
            }
        }

        "an error without a parameter has none".config(timeout = limit) {
            failure(partScript("")).parameter.shouldBeNull()
        }
    })
