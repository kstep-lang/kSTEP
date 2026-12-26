package dev.kstep.tests

import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.KStepScriptOutcomeCodes
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0197: `requirement(...)` and the rule results of `expectShape { }` against a real OCCT. */
class OcctScriptRequirementTest :
    StringSpec({
        val available = OcctKernel.availability() is OcctAvailability.Available
        val limit = 180.seconds

        // Volume of the box: 6000 mm3, so 7850 kg/m3 gives 0.0471 kg.
        fun eval(body: String) =
            KStepScriptHost.eval(
                "val box = OcctKernel.makeBox(10.0, 20.0, 30.0)\nstepFile(fileName = \"x.step\") {\n$body\n}\n",
            )

        fun success(body: String) = eval(body).shouldBeInstanceOf<KStepScriptOutcome.Success>().model

        fun failure(body: String) = eval(body).shouldBeInstanceOf<KStepScriptOutcome.RuntimeError>()

        "a mass requirement is satisfied, violated or not checked".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    part("A", "A") {
                        requirement("light", "at most 2 kg") { mass() lessOrEqual 2.0 }
                        requirement("heavy", "at least 1 kg") { mass() greaterOrEqual 1.0 }
                        result(box)
                        material("steel", 7850.0)
                    }
                    part("B", "B") {
                        requirement("unknown", "at most 2 kg") { mass() lessOrEqual 2.0 }
                        result(box)
                    }
                    """,
                )
            model.ruleResults.map { it.status } shouldBe
                listOf(RuleStatus.SATISFIED, RuleStatus.VIOLATED, RuleStatus.NOT_CHECKED)
            val first = model.ruleResults.first()
            first.subject.kind shouldBe "part"
            first.subject.id shouldBe "A"
            (first.measurement as Measurement.Values).unit shouldBe "kg"
            model.ruleResults.last().reason!! shouldContain "no_material"
        }

        "shape conditions work in a part and with an explicit shape".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    part("A", "A") {
                        requirement("in-part", "t") { volume() between 5999.0..6001.0; valid() }
                        requirement("explicit", "t", shape = box) { area() greaterOrEqual 1.0 }
                        result(box)
                    }
                    requirement("outer", "t", shape = box) { boundingBoxWithin(0.0, 0.0, 0.0, 10.0, 20.0, 30.0) }
                    """,
                )
            model.ruleResults.map { it.subject.kind } shouldBe listOf("shape", "part", "shape")
            model.ruleResults.map { it.status } shouldBe List(3) { RuleStatus.SATISFIED }
        }

        "two parts with the same requirement id are KSTEP-Q-001".config(enabled = available, timeout = limit) {
            val outcome =
                failure(
                    """
                    part("A", "A") { requirement("R", "t") {}; result(box) }
                    part("B", "B") { requirement("R", "t") {}; result(box) }
                    """,
                )
            outcome.code shouldBe KStepRequirementCodes.DUPLICATE_ID
        }

        "a failed part leaves nothing behind and frees the id".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    runCatching { part("A", "A") { requirement("R", "t") {} } }
                    part("A", "A") { requirement("R", "again") {}; result(box) }
                    """,
                )
            model.ruleResults.size shouldBe 1
        }

        "a caught second part with the same id stays not_checked".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    part("A", "A") { requirement("R", "t", shape = box) { valid() }; result(box) }
                    runCatching { part("A", "again") { result(box) } }
                    """,
                )
            model.ruleResults.map { it.rule } shouldBe listOf("local#R", "kstep#failedPart/1")
            model.ruleResults.last().status shouldBe RuleStatus.NOT_CHECKED
        }

        "a successful repetition with fewer requirements keeps the lost one".config(
            enabled = available,
            timeout = limit,
        ) {
            val model =
                success(
                    """
                    runCatching { part("A", "A") { requirement("R", "t") {}; requirement("S", "t") {} } }
                    part("A", "A") { requirement("R", "t") { valid() }; result(box) }
                    """,
                )
            model.ruleResults.map { it.rule to it.status } shouldBe
                listOf("local#R" to RuleStatus.SATISFIED, "local#S" to RuleStatus.NOT_CHECKED)
        }

        "a requirement with a shape inside a part has no mass".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    part("A", "A") {
                        material("steel", 7850.0)
                        requirement("R", "t", shape = box) { mass() lessOrEqual 2.0 }
                        result(box)
                    }
                    """,
                )
            model.ruleResults.single().reason shouldBe
                "mass() is only known inside part { }, for a requirement without shape ="
        }

        "a caught expectShape argument error is a rejected declaration".config(enabled = available, timeout = limit) {
            val model = success("runCatching { expectShape(box, \"x\") { centroidNear(0.0, 0.0, 0.0, -1.0) } }")
            model.ruleResults.single().rule shouldBe "kstep#rejectedDeclaration"
            model.ruleResults.single().status shouldBe RuleStatus.NOT_CHECKED
        }

        "passing expectations give one satisfied result per check".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    expectShape(box, "box") { volumeBetween(5999.0, 6001.0); valid() }
                    """,
                )
            model.expectationsChecked shouldBe 2
            model.ruleResults.map { it.rule } shouldBe
                listOf("local#expectShape/1/volume_between", "local#expectShape/1/valid")
            model.ruleResults.map { it.status } shouldBe List(2) { RuleStatus.SATISFIED }
            val subject = model.ruleResults.first().subject
            subject.id shouldBe "expectShape-1"
            subject.name shouldBe "box"
            subject.file shouldBe "inline.kstep.kts"
            subject.line shouldBe 4
        }

        "a failed expectation keeps code and expectations and adds the results".config(
            enabled = available,
            timeout = limit,
        ) {
            val outcome =
                failure(
                    """
                    requirement("R", "t") {}
                    expectShape(box, "box") { volumeBetween(1.0, 2.0); valid() }
                    """,
                )
            outcome.code shouldBe KStepScriptOutcomeCodes.EXPECTATION_FAILED
            outcome.message shouldContain "volume_between of 'box'"
            outcome.expectations!!.single().check shouldBe "volume_between"
            outcome.ruleResults!!.map { it.status } shouldBe
                listOf(RuleStatus.NOT_CHECKED, RuleStatus.VIOLATED, RuleStatus.SATISFIED)
        }

        // ADR-0200.
        "waive inside a part block acts on its requirement".config(enabled = available, timeout = limit) {
            val model =
                success(
                    """
                    val builder = this
                    part("A", "A") {
                        requirement("R", "t") { volume() lessOrEqual 1.0 }
                        builder.waive("local#R", "why", "me", "2026-01-01")
                        result(box)
                    }
                    """,
                )
            model.ruleResults
                .single()
                .waiver!!
                .reason shouldBe "why"
            model.ruleResults.single().status shouldBe RuleStatus.VIOLATED
        }

        "a waiver does not lift a failed expectShape".config(enabled = available, timeout = limit) {
            val outcome =
                failure(
                    """
                    requirement("R", "t", shape = box) { volume() lessOrEqual 1.0 }
                    waive("local#R", "why", "me", "2026-01-01")
                    expectShape(box, "box") { volumeBetween(1.0, 2.0) }
                    """,
                )
            outcome.code shouldBe KStepScriptOutcomeCodes.EXPECTATION_FAILED
            outcome.ruleResults!!
                .first()
                .waiver!!
                .reason shouldBe "why"
        }

        "a closed shape is not_checked".config(enabled = available, timeout = limit) {
            val outcome = failure("box.close()\nexpectShape(box, \"gone\") { valid() }")
            outcome.ruleResults!!.single().status shouldBe RuleStatus.NOT_CHECKED
            val model = success("box.close()\nrequirement(\"R\", \"t\", shape = box) { valid() }")
            model.ruleResults.single().status shouldBe RuleStatus.NOT_CHECKED
        }

        "a hostile label does not break a script".config(enabled = available, timeout = limit) {
            val model =
                success("expectShape(box, \"a\\u202e\\nb\" + \"x\".repeat(1000)) { valid() }")
            val name =
                model.ruleResults
                    .single()
                    .subject.name!!
            name.startsWith("abxx") shouldBe true
            name.length shouldBe 256
            success("expectShape(box, \"\\u202e\") { valid() }")
                .ruleResults
                .single()
                .subject.name
                .shouldBeNull()
            success("expectShape(box) { }").ruleResults.shouldBeEmpty()
        }

        "the results survive a verify-report round trip".config(enabled = available, timeout = limit) {
            val results =
                success(
                    """
                    part("A", "A") {
                        requirement("R", "line one\r\nline two", source = "spec.adoc") { mass() lessOrEqual 2.0 }
                        requirement("M", "t") { notMeasurable("manual\nreview") }
                        result(box)
                        material("steel", 7850.0)
                    }
                    expectShape(box, "box") { volumeBetween(1.0, 1e9) }
                    """,
                ).ruleResults
            val report =
                VerifyReport.of(tool = ToolInfo("kstep", "test"), asOf = LocalDate.of(2026, 1, 1), results = results)
            VerifyReportFormat.decode(VerifyReportFormat.encode(report)).results shouldBe results
        }
    })
