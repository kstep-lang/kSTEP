package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartException
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

/** A block that only declares: without `result(...)` it ends in `KSTEP-P-013`, so purchase errors come first. */
private fun codeOf(block: PartScope.() -> Unit): PartException =
    shouldThrow<PartException> { stepFile(fileName = "x.step") { part("A", "a", block) } }

private val fields: List<Pair<Int, PartScope.(String) -> Unit>> =
    listOf(
        256 to { value -> purchased(designation = value) },
        128 to { value -> purchased(designation = "Demo screw X-1", supplier = value) },
        128 to { value -> purchased(designation = "Demo screw X-1", orderNumber = value) },
    )

/** Bought parts (ADR-0213) without native geometry. All names and numbers are invented. */
class PurchasedPartTest :
    StringSpec({
        "the length limits themselves are accepted, one more is KSTEP-P-021".config(timeout = limit) {
            for ((max, call) in fields) {
                withClue(max) {
                    codeOf { call("n".repeat(max)) }.code shouldBe KStepPartCodes.MISSING_RESULT
                    codeOf { call("n".repeat(max + 1)) }.code shouldBe KStepPartCodes.INVALID_PURCHASE
                }
            }
        }

        "a bad text in any field is KSTEP-P-021 and is echoed only as printable ASCII".config(timeout = limit) {
            val bad = listOf("", "   ", "a\nb", "a\u0000b", "a\u202eb", "a\u2028b", "a\u2029b", "a\ud800b")
            for ((max, call) in fields) {
                for (value in bad) {
                    withClue("$max ${value.map { it.code }}") {
                        val failure = codeOf { call(value) }
                        failure.code shouldBe KStepPartCodes.INVALID_PURCHASE
                        failure.message!!.all { it in ' '..'~' } shouldBe true
                        (failure.message!!.length < 300) shouldBe true
                    }
                }
            }
        }

        "a second purchased is KSTEP-P-022".config(timeout = limit) {
            codeOf {
                purchased("Demo screw X-1")
                purchased("Demo screw X-2")
            }.code shouldBe KStepPartCodes.SECOND_PURCHASE
        }

        "a failed call leaves the part unmarked".config(timeout = limit) {
            codeOf {
                runCatching { purchased("") }
                runCatching { purchased("Demo screw X-1", supplier = "") }
                runCatching { purchased("Demo screw X-1", orderNumber = "a\nb") }
                purchased("Demo screw X-1", supplier = "Demo Supplier", orderNumber = "DEMO-0001")
            }.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a scope that escaped its block refuses purchased".config(timeout = limit) {
            var escaped: PartScope? = null
            codeOf { escaped = this }
            shouldThrow<PartException> { escaped!!.purchased("Demo screw X-1") }.code shouldBe
                KStepPartCodes.SCOPE_CLOSED
        }

        "the script host reports both codes".config(timeout = limit) {
            for ((call, code) in listOf(
                """purchased("")""" to KStepPartCodes.INVALID_PURCHASE,
                """purchased("a"); purchased("b")""" to KStepPartCodes.SECOND_PURCHASE,
            )) {
                val script = """stepFile(fileName = "x.step") { part("A", "a") { $call } }"""
                val error =
                    KStepScriptHost
                        .eval(script, "p.kstep.kts")
                        .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                error.code shouldBe code
                error.message shouldContain "[$code]"
            }
        }
    })
