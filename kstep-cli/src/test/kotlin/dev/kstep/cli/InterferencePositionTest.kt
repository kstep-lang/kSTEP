package dev.kstep.cli

import dev.kstep.core.ap242.applicationContext
import dev.kstep.core.ap242.nextAssemblyUsageOccurrence
import dev.kstep.core.ap242.product
import dev.kstep.core.ap242.productContext
import dev.kstep.core.ap242.productDefinition
import dev.kstep.core.ap242.productDefinitionContext
import dev.kstep.core.ap242.productDefinitionFormation
import dev.kstep.core.getOrThrow
import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.shape.Vec3
import dev.kstep.shape.kinematics.Joint
import dev.kstep.shape.kinematics.JointKind
import dev.kstep.shape.kinematics.JointPosition
import dev.kstep.shape.kinematics.Link
import dev.kstep.shape.kinematics.Mechanism
import dev.kstep.shape.kinematics.MechanismSolver
import dev.kstep.shape.kinematics.SolvedPosition
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject

private fun solved(value: Double): SolvedPosition {
    val app = applicationContext { application = "config control" }.getOrThrow()
    val prod =
        productContext {
            name = "engineering"
            frameOfReference = app
            disciplineType = "mechanical"
        }.getOrThrow()
    val def =
        productDefinitionContext {
            name = "engineering"
            frameOfReference = app
            lifeCycleStage = "design"
        }.getOrThrow()

    fun part(id: String): ProductDefinition {
        val p =
            product(id) {
                name = id
                frameOfReference = setOf(prod)
            }.getOrThrow()
        val f = productDefinitionFormation("$id-F") { ofProduct = p }.getOrThrow()
        return productDefinition("$id-D") {
            formation = f
            frameOfReference = def
        }.getOrThrow()
    }
    val asm = part("ASM")
    val child = part("P")

    fun usage(id: String): NextAssemblyUsageOccurrence =
        nextAssemblyUsageOccurrence(id) {
            name = id
            relatingProductDefinition = asm
            relatedProductDefinition = child
        }.getOrThrow()
    val ground = Link("ground", listOf(usage("G")), true)
    val car = Link("car", listOf(usage("C")), false)
    val slide = Joint("slide", JointKind.PRISMATIC, ground, car, Vec3.ZERO, Vec3.X, null, null)
    val mechanism = Mechanism(asm, "X axis", listOf(ground, car), listOf(slide), emptyList())
    return MechanismSolver.solve(mechanism, JointPosition("slide", value))
}

private val plain =
    InterferenceResult(0.0, listOf(ReportInstance("U-A", "A")), emptyList(), 0, 10.0, emptyList())

/** `kstep interference --at` (ADR-0218): arguments, report and the judge of the worker result. */
class InterferencePositionTest :
    StringSpec({
        "--at is parsed once and only in its form" {
            val command = resolveCommand(arrayOf("interference", "s", "--at", "slide=2.5"))
            command shouldBe CliCommand.Interference("s", 0.0, false, JointPosition("slide", 2.5))
            for (args in listOf(
                arrayOf("--at"),
                arrayOf("--at", "x"),
                arrayOf("--at", "x=NaN"),
                arrayOf("--at", "x=1", "--at", "x=1"),
            )) {
                (resolveCommand(arrayOf("interference", "s", *args)) is CliCommand.UsageError) shouldBe true
            }
        }

        "the worker takes seven or nine arguments, also in exponent notation" {
            val good = listOf("s", "--clearance", "0.5", "--format", "json", "--out", "r")
            val argument = positionArgument(JointPosition("slide", 1.0E-5))
            argument shouldBe "slide=1.0E-5"
            InterferenceWorker.parse(good + listOf("--at", argument))!!.first.at shouldBe
                JointPosition("slide", 1.0E-5)
            InterferenceWorker.parse(good)!!.first.at shouldBe null
            InterferenceWorker.parse(good + "--at") shouldBe null
            InterferenceWorker.parse(good + listOf("--to", argument)) shouldBe null
            InterferenceWorker.parse(good + listOf("--at", "slide")) shouldBe null
        }

        "the report names the position only with one" {
            val positioned = plain.at(solved(250.0), "X axis")
            val json = Json.parseToJsonElement(interferenceJson(positioned)).jsonObject
            json.keys.toList().indexOf("position") shouldBe json.keys.toList().indexOf("contactToleranceMm") + 1
            json["position"].toString() shouldBe
                """{"mechanism":"X axis","joint":"slide","value":250.0,"unit":"mm",""" +
                """"joints":[{"id":"slide","value":250.0,"unit":"mm"}]}"""
            interferenceText(positioned).lines()[1] shouldContain "Position (mechanism 'X axis'): slide = 250.0 mm"
            ("position" in Json.parseToJsonElement(interferenceJson(plain)).jsonObject) shouldBe false
            (estimatedReportLength(positioned, true) > estimatedReportLength(plain, true)) shouldBe true
        }

        "a wrong, missing or unexpected position is never a report" {
            val dir = tempdirPath()
            val status = """{"command":"interference","status":"success","verdict":"clear"%s}"""
            val named = ""","position":"slide=250.0""""
            val document = """{"schema":"interference-report/0","verdict":"clear"%s}"""
            val inReport = ""","position":{"joint":"slide","value":250.0}"""

            fun exit(
                statusPosition: String,
                reportPosition: String,
                at: JointPosition?,
            ): Int {
                val report = dir.resolve("report.json")
                java.nio.file.Files
                    .writeString(report, document.format(reportPosition))
                val line = status.format(statusPosition).toByteArray()
                val outcome = WorkerOutcome.Exited(1L, 0, line, ByteArray(0))
                return judgeInterferenceWorker(outcome, report, true, at).exitCode
            }
            val at = JointPosition("slide", 250.0)
            exit(named, inReport, at) shouldBe 0
            exit("", inReport, at) shouldBe 1
            exit(named, "", at) shouldBe 1
            exit(""","position":"slide=0.0"""", inReport, at) shouldBe 1
            exit(named, ""","position":{"joint":"slide","value":0.0}""", at) shouldBe 1
            exit(named, ""","position":{"joint":"nut","value":250.0}""", at) shouldBe 1
            exit(named, ""","position":{"joint":"slide","value":"250.0"}""", at) shouldBe 1
            exit(named, "", null) shouldBe 1
            exit("", inReport, null) shouldBe 1
            exit("", "", null) shouldBe 0
        }
    })

private fun tempdirPath(): java.nio.file.Path =
    java.nio.file.Files
        .createTempDirectory("kstep-position-test")
        .also { it.toFile().deleteOnExit() }
