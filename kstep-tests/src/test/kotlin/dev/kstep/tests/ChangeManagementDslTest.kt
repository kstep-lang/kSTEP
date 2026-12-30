package dev.kstep.tests

import dev.kstep.script.KStepPartCodes
import dev.kstep.script.KStepScriptOutcome
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.nio.file.Files
import kotlin.time.Duration.Companion.seconds

private const val REQUEST = """val cr = changeRequest("CR-1", "wider", listOf(plate))"""

/** `changeRequest` / `changeOrder` and `KSTEP-P-030` (ADR-0239). */
class ChangeManagementDslTest :
    StringSpec({
        val limit = 180.seconds
        val workDir = Files.createTempDirectory("kstep-change-dsl").toFile().canonicalFile

        afterSpec { workDir.deleteRecursively() }

        "requests and orders are kept in order, lists are copied, root afterwards is allowed".config(
            timeout = limit,
        ) {
            val script =
                structureScript(
                    """
                    val revisions = mutableListOf(plate)
                    val first = changeRequest("CR-2", "b", revisions)
                    revisions.add(unit)
                    val uSlider = usage("U-SLIDER", unit, slider)
                    val second = changeRequest(
                        "CR-1", "a", listOf(plate, slider),
                        ChangeRequester("p1", "Org", firstName = "F"),
                    )
                    val named = mutableListOf(first)
                    changeOrder("CO-1", named, "do")
                    named.add(second)
                    changeOrder("CO-2", named)
                    root(uSlider)
                    """,
                )
            val model = modelOf(workDir, "ok.kstep.kts", script)
            model.changeRequests.map { it.id } shouldBe listOf("CR-2", "CR-1")
            model.changeRequests[0].revisions.size shouldBe 1
            model.changeRequests[1].requester!!.firstName shouldBe "F"
            model.changeOrders.map { it.id to it.requests.size } shouldBe listOf("CO-1" to 1, "CO-2" to 2)
            model.changeOrders[0].description shouldBe "do"
        }

        "every unacceptable call is KSTEP-P-030".config(timeout = limit) {
            val cases =
                mapOf(
                    "blank id" to "changeRequest(\" \", \"d\", listOf(plate))",
                    "long id" to "changeRequest(\"x\".repeat(65), \"d\", listOf(plate))",
                    "blank description" to "changeRequest(\"I\", \"\", listOf(plate))",
                    "long description" to "changeRequest(\"I\", \"x\".repeat(257), listOf(plate))",
                    "control description" to "changeRequest(\"I\", \"a\\u0007\", listOf(plate))",
                    "no revision" to "changeRequest(\"I\", \"d\", emptyList())",
                    "revision twice" to "changeRequest(\"I\", \"d\", listOf(plate, plate))",
                    "1001 revisions" to "changeRequest(\"I\", \"d\", List(1001) { plate })",
                    "request twice" to "$REQUEST\nchangeRequest(\"CR-1\", \"d\", listOf(plate))",
                    "unreachable revision" to "changeRequest(\"I\", \"d\", listOf(part(\"LOOSE\")))",
                    "blank order id" to "$REQUEST\nchangeOrder(\"\", listOf(cr))",
                    "empty order description" to "$REQUEST\nchangeOrder(\"O\", listOf(cr), \"\")",
                    "no request" to "changeOrder(\"O\", emptyList())",
                    "request twice in order" to "$REQUEST\nchangeOrder(\"O\", listOf(cr, cr))",
                    "order twice" to "$REQUEST\nchangeOrder(\"O\", listOf(cr))\nchangeOrder(\"O\", listOf(cr))",
                    "request of another stepFile" to
                        "var foreign: ChangeRequest? = null\n" +
                        "stepFile(fileName = \"o.step\", timestamp = \"2026-01-01T00:00:00\") {\n" +
                        "    foreign = changeRequest(\"Q\", \"d\", listOf(part(\"Q\").also { root(it) }))\n" +
                        "}\n" +
                        "changeOrder(\"O\", listOf(foreign!!))",
                )
            for ((name, calls) in cases) {
                withClue(name) {
                    val outcome =
                        evaluateScript(workDir, "${name.replace(' ', '-')}.kstep.kts", structureScript(calls))
                            .shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                    outcome.code shouldBe KStepPartCodes.INVALID_CHANGE
                }
            }
        }

        "a requester message never repeats a value".config(timeout = limit) {
            val cases =
                mapOf(
                    "no name" to "ChangeRequester(\"Zq7\", \"Zq7\")",
                    "long person id" to "ChangeRequester(\"Zq7\".repeat(30), \"o\", \"l\")",
                    "control last name" to "ChangeRequester(\"p\", \"o\", \"Zq7\\u0007\")",
                    "blank first name" to "ChangeRequester(\"Zq7\", \"o\", firstName = \" \")",
                    "long organization" to "ChangeRequester(\"p\", \"Zq7\".repeat(50), \"l\")",
                )
            for ((name, requester) in cases) {
                withClue(name) {
                    val outcome =
                        evaluateScript(
                            workDir,
                            "r-${name.replace(' ', '-')}.kstep.kts",
                            structureScript("changeRequest(\"I\", \"d\", listOf(plate), $requester)"),
                        ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
                    outcome.code shouldBe KStepPartCodes.INVALID_CHANGE
                    outcome.message shouldNotContain "Zq7"
                }
            }
        }

        "a message shows the id, cleaned".config(timeout = limit) {
            val outcome =
                evaluateScript(
                    workDir,
                    "shown.kstep.kts",
                    structureScript("changeRequest(\"Zq-\\u00e4\", \"d\", emptyList())"),
                ).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()
            outcome.message shouldContain "Zq-?"
        }
    })
