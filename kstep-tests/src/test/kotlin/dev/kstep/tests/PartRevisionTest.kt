package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.PartException
import dev.kstep.script.PartScope
import dev.kstep.script.stepFile
import dev.kstep.shape.RevisionApprover
import dev.kstep.shape.RevisionStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.LocalDate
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

// recognisably fictitious (ADR-0235)
private val erika =
    RevisionApprover(
        personId = "E-17",
        organization = "Example GmbH",
        role = "design release",
        lastName = "Mustermann",
        firstName = "Erika",
    )

private fun approved(
    approver: RevisionApprover? = null,
    date: String? = null,
): PartScope.() -> Unit = { revision("B", status = RevisionStatus.APPROVED, approver = approver, approvalDate = date) }

private val approverFields: List<Pair<Int, (String) -> RevisionApprover>> =
    listOf(
        64 to { v -> erika.copy(personId = v) },
        128 to { v -> erika.copy(lastName = v) },
        128 to { v -> erika.copy(firstName = v) },
        128 to { v -> erika.copy(organization = v) },
        64 to { v -> erika.copy(role = v) },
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

        "approver and date need a status".config(timeout = limit) {
            for (call in listOf<PartScope.() -> Unit>(
                { revision("B", approver = erika) },
                { revision("B", approvalDate = "2026-01-15") },
            )) {
                codeOf(call).code shouldBe KStepPartCodes.INVALID_APPROVAL
            }
            for (status in RevisionStatus.entries) {
                codeOf { revision("B", status = status, approver = erika, approvalDate = "2026-01-15") }.code shouldBe
                    KStepPartCodes.MISSING_RESULT
            }
        }

        "every approver text: the limit is accepted, one more and bad characters are KSTEP-P-026 without the value"
            .config(timeout = limit) {
                for ((index, field) in approverFields.withIndex()) {
                    val (max, make) = field
                    withClue(index) {
                        codeOf(approved(make("n".repeat(max)))).code shouldBe KStepPartCodes.MISSING_RESULT
                        val bad =
                            listOf(
                                "Zq7".repeat(max),
                                "n".repeat(max + 1),
                                "",
                                "  ",
                                "Zq7\nZq7",
                                "Zq7\u202eZq7",
                                "Zq7\u2028Zq7",
                                "Zq7\ud800Zq7",
                            )
                        for (value in bad) {
                            val failure = codeOf(approved(make(value)))
                            failure.code shouldBe KStepPartCodes.INVALID_APPROVAL
                            failure.message!! shouldNotContain "Zq7"
                            failure.message!! shouldNotContain "nnnn"
                            failure.message!!.all { it in ' '..'~' } shouldBe true
                        }
                    }
                }
            }

        "a last name or a first name is required, one of them is enough".config(timeout = limit) {
            val none = codeOf(approved(erika.copy(lastName = null, firstName = null)))
            none.code shouldBe KStepPartCodes.INVALID_APPROVAL
            none.message!! shouldNotContain "E-17"
            none.message!! shouldNotContain "Example"
            codeOf(approved(erika.copy(lastName = null))).code shouldBe KStepPartCodes.MISSING_RESULT
            codeOf(approved(erika.copy(firstName = null))).code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "the date is a real yyyy-MM-dd with a year from 1582".config(timeout = limit) {
            for (good in listOf("1582-01-01", "2024-02-29", "2026-01-15", "9999-12-31")) {
                withClue(good) { codeOf(approved(date = good)).code shouldBe KStepPartCodes.MISSING_RESULT }
            }
            val bad =
                listOf(
                    "today",
                    "",
                    "2026-02-30",
                    "2025-02-29",
                    "2026-13-01",
                    "2026-00-10",
                    "2026-01-00",
                    "0999-12-31",
                    "1000-01-01",
                    "1581-12-31",
                    "+10000-01-01",
                    "-2026-01-15",
                    "26-01-15",
                    "2026-1-15",
                    "2026-01-15T10:00",
                    " 2026-01-15",
                    "2026-01-15\n",
                    "\u0662\u0660\u0662\u0666-01-15",
                )
            for (value in bad) {
                withClue(value.map { it.code }) {
                    val failure = codeOf(approved(date = value))
                    failure.code shouldBe KStepPartCodes.INVALID_APPROVAL
                    failure.message!!.all { it in ' '..'~' } shouldBe true
                    if (value.length > 4) failure.message!! shouldNotContain value
                }
            }
        }

        "a failed approval leaves neither revision nor status".config(timeout = limit) {
            codeOf {
                runCatching { revision("B", status = RevisionStatus.APPROVED, approvalDate = "today") }
                runCatching { revision("B", approver = erika) }
                revision("B")
            }.code shouldBe KStepPartCodes.MISSING_RESULT
        }

        "the script host needs no import for the approver, and the model carries both".config(timeout = limit) {
            val script =
                """
                stepFile(fileName = "x.step") {
                    val appCtx = applicationContext { application = "configuration control" }.getOrThrow()
                    val prodCtx = productContext { name = "e"; frameOfReference = appCtx; disciplineType = "m" }
                        .getOrThrow()
                    val defCtx = productDefinitionContext { name = "e"; frameOfReference = appCtx; lifeCycleStage = "d" }
                        .getOrThrow()
                    val p = product("A") { name = "a"; frameOfReference = setOf(prodCtx) }.getOrThrow()
                    val f = productDefinitionFormation("B") { ofProduct = p }.getOrThrow()
                    val a = productDefinition("A-D") { formation = f; frameOfReference = defCtx }.getOrThrow()
                    root(a)
                    revision(
                        a,
                        RevisionStatus.APPROVED,
                        approver = RevisionApprover("E-17", "Example GmbH", "design release", lastName = "Mustermann"),
                        approvalDate = "2026-01-15",
                    )
                }
                """.trimIndent()
            val model =
                KStepScriptHost
                    .eval(script, "p.kstep.kts")
                    .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                    .model
            val assignment = model.revisionStatuses.single()
            assignment.approvalDate shouldBe LocalDate.of(2026, 1, 15)
            assignment.approver!!.lastName shouldBe "Mustermann"
            val info = model.revisions.single().info
            info.approver shouldBe assignment.approver
            "$info" shouldNotContain "Mustermann"
            "$info" shouldNotContain "E-17"

            val failing =
                KStepScriptHost
                    .eval(script.replace("2026-01-15", "2026-02-30"), "p.kstep.kts")
                    .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            failing.code shouldBe KStepPartCodes.INVALID_APPROVAL
            failing.message shouldNotContain "Mustermann"
        }

        "a sequence is stated with replaces, in any order of the calls (ADR-0236)".config(timeout = limit) {
            // accepted blocks end at the missing result
            val valid: List<PartScope.() -> Unit> =
                listOf(
                    {
                        revision("C", replaces = "B")
                        earlierRevision("B", "thicker flange", replaces = "A")
                        earlierRevision("A")
                    },
                    {
                        earlierRevision("Z")
                        earlierRevision("M", replaces = "Z")
                        revision("A", replaces = "M")
                    },
                    {
                        earlierRevision("x".repeat(64), "y".repeat(256))
                        revision("B", replaces = "x".repeat(64))
                    },
                    {
                        for (i in 1..64) earlierRevision("r$i", replaces = if (i > 1) "r${i - 1}" else null)
                        revision("B", replaces = "r64")
                    },
                )
            for ((index, block) in valid.withIndex()) {
                withClue(index) { codeOf(block).code shouldBe KStepPartCodes.MISSING_RESULT }
            }
        }

        "every broken sequence is KSTEP-P-027".config(timeout = limit) {
            val broken: Map<String, PartScope.() -> Unit> =
                mapOf(
                    "no revision" to { earlierRevision("A") },
                    "replaces without earlier" to { revision("B", replaces = "A") },
                    "replaces itself" to { revision("B", replaces = "B") },
                    "earlier replaces itself" to {
                        revision("B", replaces = "A")
                        earlierRevision("A", replaces = "A")
                    },
                    "named twice" to {
                        earlierRevision("A")
                        earlierRevision("A")
                    },
                    "current named as earlier" to {
                        revision("B", replaces = "B")
                        earlierRevision("B")
                    },
                    "unknown replaced" to {
                        revision("B", replaces = "A")
                        earlierRevision("A", replaces = "Z")
                    },
                    "cycle" to {
                        revision("C", replaces = "B")
                        earlierRevision("B", replaces = "A")
                        earlierRevision("A", replaces = "B")
                    },
                    "earlier replaces the current one" to {
                        revision("C", replaces = "B")
                        earlierRevision("B", replaces = "C")
                    },
                    "no stated order" to {
                        revision("B")
                        earlierRevision("A")
                    },
                    "branch" to {
                        revision("C", replaces = "B")
                        earlierRevision("B", replaces = "A")
                        earlierRevision("B2", replaces = "A")
                        earlierRevision("A")
                    },
                    "detached cycle" to {
                        revision("C", replaces = "B")
                        earlierRevision("B")
                        earlierRevision("X", replaces = "Y")
                        earlierRevision("Y", replaces = "X")
                    },
                    "65 earlier" to { for (i in 1..65) earlierRevision("r$i") },
                )
            for ((name, block) in broken) {
                withClue(name) {
                    val failure = codeOf(block)
                    failure.code shouldBe KStepPartCodes.INVALID_SEQUENCE
                    failure.message!!.all { it in ' '..'~' } shouldBe true
                }
            }
            val echoed =
                codeOf {
                    revision("B", replaces = "\u00e4".repeat(64))
                    earlierRevision("A")
                }
            echoed.code shouldBe KStepPartCodes.INVALID_SEQUENCE
            echoed.message!!.all { it in ' '..'~' } shouldBe true
        }

        "bad texts and the placeholder of an earlier revision are KSTEP-P-023".config(timeout = limit) {
            val bad: List<PartScope.() -> Unit> =
                listOf(
                    { earlierRevision("") },
                    { earlierRevision("x".repeat(65)) },
                    { earlierRevision("a\u202eb") },
                    { earlierRevision("A", "") },
                    { earlierRevision("A", "x".repeat(257)) },
                    { earlierRevision("A", replaces = " ") },
                    { earlierRevision("A-F") },
                    { revision("B", replaces = "x".repeat(65)) },
                )
            for ((index, block) in bad.withIndex()) {
                withClue(index) { codeOf(block).code shouldBe KStepPartCodes.INVALID_REVISION }
            }
        }

        "a refused call changes nothing, a closed scope takes none".config(timeout = limit) {
            codeOf {
                runCatching { revision("B", replaces = "\u0007") }
                runCatching { earlierRevision("A", replaces = "") }
                revision("B", replaces = "A")
                earlierRevision("A")
            }.code shouldBe KStepPartCodes.MISSING_RESULT

            var kept: PartScope? = null
            codeOf { kept = this }.code shouldBe KStepPartCodes.MISSING_RESULT
            shouldThrow<PartException> { kept!!.earlierRevision("A") }.code shouldBe KStepPartCodes.SCOPE_CLOSED
        }
    })
