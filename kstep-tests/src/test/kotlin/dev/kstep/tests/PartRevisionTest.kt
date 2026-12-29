package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartException
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import dev.kstep.shape.RevisionStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds

private val limit = 60.seconds

/** A block that only declares: without `result(...)` it ends in `KSTEP-P-013`, so revision errors come first. */
private fun codeOf(block: PartScope.() -> Unit): PartException =
    shouldThrow<PartException> { stepFile(fileName = "x.step") { part("A", "a", block) } }

private val fields: List<Pair<Int, PartScope.(String) -> Unit>> =
    listOf(
        64 to { value -> revision(id = value) },
        256 to { value -> revision(id = "B", description = value) },
    )

/** Revisions of parts (ADR-0232) without native geometry. */
class PartRevisionTest :
    StringSpec({
        "the length limits themselves are accepted, one more is KSTEP-P-023".config(timeout = limit) {
            for ((max, call) in fields) {
                withClue(max) {
                    codeOf { call("n".repeat(max)) }.code shouldBe KStepPartCodes.MISSING_RESULT
                    codeOf { call("n".repeat(max + 1)) }.code shouldBe KStepPartCodes.INVALID_REVISION
                }
            }
        }

        "a bad text is KSTEP-P-023 and is echoed only as printable ASCII".config(timeout = limit) {
            val bad = listOf("", "   ", "a\nb", "a\u0000b", "a\u202eb", "a\u2028b", "a\u2029b", "a\ud800b")
            for ((max, call) in fields) {
                for (value in bad) {
                    withClue("$max ${value.map { it.code }}") {
                        val failure = codeOf { call(value) }
                        failure.code shouldBe KStepPartCodes.INVALID_REVISION
                        failure.message!!.all { it in ' '..'~' } shouldBe true
                        (failure.message!!.length < 300) shouldBe true
                    }
                }
            }
        }

        "the placeholder of the part is reserved, that of another part is not".config(timeout = limit) {
            codeOf { revision("A-F") }.code shouldBe KStepPartCodes.INVALID_REVISION
            codeOf { revision("B-F") }.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a second revision is KSTEP-P-024".config(timeout = limit) {
            codeOf {
                revision("A")
                revision("B", status = RevisionStatus.APPROVED)
            }.code shouldBe KStepPartCodes.SECOND_REVISION
        }

        "a failed call leaves the part without a revision".config(timeout = limit) {
            codeOf {
                runCatching { revision("") }
                runCatching { revision("A-F") }
                runCatching { revision("B", description = "") }
                revision("B")
            }.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "a scope that escaped its block refuses revision".config(timeout = limit) {
            var escaped: PartScope? = null
            codeOf { escaped = this }
            shouldThrow<PartException> { escaped!!.revision("B") }.code shouldBe KStepPartCodes.SCOPE_CLOSED
        }

        "the script host reports both codes and needs no import for the status".config(timeout = limit) {
            for ((call, code) in listOf(
                """revision("", status = RevisionStatus.APPROVED)""" to KStepPartCodes.INVALID_REVISION,
                """revision("a"); revision("b")""" to KStepPartCodes.SECOND_REVISION,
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
