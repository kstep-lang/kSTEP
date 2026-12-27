package dev.kstep.tests

import dev.kstep.rules.report.Measurement
import dev.kstep.rules.report.RuleResult
import dev.kstep.rules.report.RuleStatus
import dev.kstep.rules.report.ToolInfo
import dev.kstep.rules.report.VerifyReport
import dev.kstep.rules.report.VerifyReportFormat
import dev.kstep.script.FitKind
import dev.kstep.script.KStepModelBuilder
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.KStepScriptHost
import dev.kstep.script.KStepScriptOutcome
import dev.kstep.script.RequirementCondition
import dev.kstep.script.RequirementEvaluator
import dev.kstep.script.RequirementException
import dev.kstep.script.RequirementScope
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.time.LocalDate
import kotlin.time.Duration.Companion.seconds

/** ADR-0214: `fit(...)` in a requirement, without OCCT. All numbers and symbols are invented. */
class FitRequirementTest :
    StringSpec({
        val limit = 180.seconds
        val suffix = "; hole 'demo-A', shaft 'demo-b' as stated, not checked against a standard"

        fun results(block: KStepModelBuilder.() -> Unit): List<RuleResult> =
            stepFile(fileName = "x.step", block = block).ruleResults

        fun RequirementScope.demoFit(
            holeLower: Double,
            holeUpper: Double,
            shaftLower: Double,
            shaftUpper: Double,
            required: FitKind,
            nominal: Double = 20.0,
        ) = fit(
            nominal = nominal,
            hole = deviations("demo-A", holeLower, holeUpper),
            shaft = deviations("demo-b", shaftLower, shaftUpper),
            required = required,
        )

        fun one(
            holeLower: Double,
            holeUpper: Double,
            shaftLower: Double,
            shaftUpper: Double,
            required: FitKind,
        ): RuleResult =
            results {
                requirement("FIT-1", "t") { demoFit(holeLower, holeUpper, shaftLower, shaftUpper, required) }
            }.single()

        fun values(
            value: Double,
            margin: Double,
        ) = Measurement.Values(value = value, limit = 0.0, margin = margin, unit = "mm")

        "a clearance fit, fulfilled and violated".config(timeout = limit) {
            val ok = one(0.010, 0.030, -0.040, -0.020, FitKind.CLEARANCE)
            ok.status shouldBe RuleStatus.SATISFIED
            ok.domain shouldBe "requirement"
            ok.reason shouldBe "clearance fit, clearance 0.03 to 0.07 mm$suffix"
            ok.measurement shouldBe values(0.03, 0.03)
            val bad = one(0.010, 0.030, -0.040, -0.020, FitKind.INTERFERENCE)
            bad.status shouldBe RuleStatus.VIOLATED
            bad.reason shouldBe
                "an interference fit is required, but it is a clearance fit, clearance 0.03 to 0.07 mm$suffix"
            bad.measurement shouldBe values(0.07, -0.07)
        }

        "a transition fit, fulfilled and violated".config(timeout = limit) {
            val ok = one(0.0, 0.02, -0.01, 0.01, FitKind.TRANSITION)
            ok.status shouldBe RuleStatus.SATISFIED
            ok.reason shouldBe "transition fit, interference up to 0.01 mm, clearance up to 0.03 mm$suffix"
            ok.measurement.shouldBeNull()
            val bad = one(0.0, 0.02, -0.01, 0.01, FitKind.CLEARANCE)
            bad.status shouldBe RuleStatus.VIOLATED
            bad.reason shouldBe
                "a clearance fit is required, but it is a transition fit, " +
                "interference up to 0.01 mm, clearance up to 0.03 mm$suffix"
            bad.measurement shouldBe values(-0.01, -0.01)
        }

        "an interference fit, fulfilled and violated".config(timeout = limit) {
            val ok = one(0.0, 0.02, 0.03, 0.05, FitKind.INTERFERENCE)
            ok.status shouldBe RuleStatus.SATISFIED
            ok.reason shouldBe "interference fit, interference 0.01 to 0.05 mm$suffix"
            ok.measurement shouldBe values(-0.01, 0.01)
            val bad = one(0.0, 0.02, 0.03, 0.05, FitKind.TRANSITION)
            bad.status shouldBe RuleStatus.VIOLATED
            bad.reason shouldBe
                "a transition fit is required, but it is an interference fit, interference 0.01 to 0.05 mm$suffix"
            bad.measurement.shouldBeNull()
        }

        "a minimum clearance of zero is clearance, a maximum of zero is interference".config(timeout = limit) {
            val clearance = one(0.3, 0.5, 0.1, 0.3, FitKind.CLEARANCE)
            clearance.status shouldBe RuleStatus.SATISFIED
            clearance.reason shouldBe "clearance fit, clearance 0.0 to 0.4 mm$suffix"
            val interference = one(0.1, 0.3, 0.3, 0.5, FitKind.INTERFERENCE)
            interference.status shouldBe RuleStatus.SATISFIED
            interference.reason shouldBe "interference fit, interference 0.0 to 0.4 mm$suffix"
            interference.measurement shouldBe values(0.0, 0.0)
            (interference.measurement as Measurement.Values).margin.toString() shouldBe "0.0"
        }

        "the numbers are the decimal differences".config(timeout = limit) {
            // 0.1 - (-0.2) is 0.30000000000000004 in double arithmetic.
            val result = one(0.0, 0.1, -0.2, -0.1, FitKind.CLEARANCE)
            result.reason shouldBe "clearance fit, clearance 0.1 to 0.3 mm$suffix"
        }

        "inconsistent statements are KSTEP-Q-002 and name no number".config(timeout = limit) {
            fun fail(
                nominal: Double = 20.0,
                hole: Pair<Double, Double> = 0.0 to 0.017,
                shaft: Pair<Double, Double> = -0.033 to -0.0071,
                symbol: String = "demo-A",
            ): RequirementException =
                shouldThrow {
                    results {
                        requirement("FIT-1", "t") {
                            fit(
                                nominal,
                                deviations(symbol, hole.first, hole.second),
                                deviations("demo-b", shaft.first, shaft.second),
                                FitKind.CLEARANCE,
                            )
                        }
                    }
                }

            val cases =
                listOf(
                    "equal hole" to { fail(hole = 0.017 to 0.017) },
                    "equal shaft" to { fail(shaft = -0.033 to -0.033) },
                    "reversed hole" to { fail(hole = 0.017 to 0.0) },
                    "reversed shaft" to { fail(shaft = -0.0071 to -0.033) },
                    "NaN" to { fail(hole = Double.NaN to 0.017) },
                    "infinity" to { fail(shaft = -0.033 to Double.POSITIVE_INFINITY) },
                    "nominal zero" to { fail(nominal = 0.0) },
                    "nominal negative" to { fail(nominal = -20.0) },
                    "nominal NaN" to { fail(nominal = Double.NaN) },
                    "nominal infinite" to { fail(nominal = Double.POSITIVE_INFINITY) },
                    "upper reaches the nominal size" to { fail(nominal = 17.0, hole = 0.0 to 17.0) },
                    "lower reaches the nominal size" to { fail(nominal = 33.0, shaft = -33.0 to -0.0071) },
                    "symbol empty" to { fail(symbol = "") },
                    "symbol blank" to { fail(symbol = "   ") },
                    "symbol too long" to { fail(symbol = "x".repeat(65)) },
                    "symbol with line break" to { fail(symbol = "demo\nA") },
                    "symbol with tab" to { fail(symbol = "demo\tA") },
                    "symbol with direction override" to { fail(symbol = "demo\u202eA") },
                    "symbol with line separator" to { fail(symbol = "demo\u2028A") },
                    "symbol with lone surrogate" to { fail(symbol = "demo\uD800A") },
                    "symbol with escape" to { fail(symbol = "demo\u001bA") },
                )
            for ((name, run) in cases) {
                withClue(name) {
                    val error = run()
                    error.code shouldBe KStepRequirementCodes.INVALID
                    val message = error.message!!
                    message shouldContain "requirement 'FIT-1': "
                    for (number in listOf("0.017", "0.033", "0.0071", "20.0", "17.0", "33.0", "NaN", "Infinity")) {
                        message shouldNotContain number
                    }
                    message.all { it in ' '..'~' } shouldBe true
                }
            }
            fail(hole = 17.0 to 0.0).message!! shouldContain "hole 'demo-A': the lower deviation must be below"
            fail(shaft = -33.0 to 0.0).message!! shouldContain "shaft 'demo-b': a deviation is not smaller"
            results {
                requirement("FIT-1", "t") {
                    fit(
                        20.0,
                        deviations("x".repeat(64), 0.0, 0.1),
                        deviations("demo \uD83D\uDD29", -0.2, -0.1),
                        FitKind.CLEARANCE,
                    )
                }
            }.single().status shouldBe RuleStatus.SATISFIED
        }

        "a seventeenth condition is KSTEP-Q-003".config(timeout = limit) {
            results {
                requirement("R", "t") { repeat(16) { demoFit(0.0, 0.1, -0.2, -0.1, FitKind.CLEARANCE) } }
            }.single().status shouldBe RuleStatus.SATISFIED
            val error =
                shouldThrow<RequirementException> {
                    results {
                        requirement(
                            "R",
                            "t",
                        ) { repeat(17) { demoFit(0.0, 0.1, -0.2, -0.1, FitKind.CLEARANCE) } }
                    }
                }
            error.code shouldBe KStepRequirementCodes.LIMIT
        }

        "a fit with notMeasurable stays not_checked and cannot be attested".config(timeout = limit) {
            val folder = Files.createTempDirectory("kstep-fit").toFile()
            try {
                val evidence = File(folder, "evidence.txt").apply { writeText("checked") }
                val hash =
                    MessageDigest.getInstance("SHA-256").digest(evidence.readBytes()).joinToString("") {
                        "%02x".format(it)
                    }
                val source =
                    """
                    stepFile(fileName = "x.step") {
                        requirement("R", "t") {
                            fit(20.0, deviations("demo-A", 0.0, 0.1), deviations("demo-b", -0.2, -0.1), FitKind.CLEARANCE)
                            notMeasurable("by eye")
                        }
                        attest("local#R", "me", "2026-05-01", "evidence.txt", "$hash")
                    }
                    """.trimIndent()
                val model =
                    KStepScriptHost
                        .evalRecording(source, "v.kstep.kts", folder, emptyMap(), LocalDate.of(2026, 6, 1))
                        .outcome
                        .shouldBeInstanceOf<KStepScriptOutcome.Success>()
                        .model
                val own = model.ruleResults.single { it.rule == "local#R" }
                own.status shouldBe RuleStatus.NOT_CHECKED
                own.reason shouldBe "by eye"
                own.attestation.shouldBeNull()
                model.ruleResults.single { it.rule.startsWith("kstep#unusedAttestation/") }.status shouldBe
                    RuleStatus.NOT_CHECKED
            } finally {
                folder.deleteRecursively()
            }
        }

        "a waiver does not turn a violated fit".config(timeout = limit) {
            val model =
                results {
                    requirement("R", "t") { demoFit(0.0, 0.1, -0.2, -0.1, FitKind.INTERFERENCE) }
                    waive("local#R", "accepted", "me", "2026-05-01")
                }
            val own = model.single { it.rule == "local#R" }
            own.status shouldBe RuleStatus.VIOLATED
            own.waiver!!.reason shouldBe "accepted"
        }

        "two fits have no measurement, and only the failed one gives the reason".config(timeout = limit) {
            val good =
                results {
                    requirement("R", "t") {
                        demoFit(0.010, 0.030, -0.040, -0.020, FitKind.CLEARANCE)
                        demoFit(0.0, 0.02, 0.03, 0.05, FitKind.INTERFERENCE)
                    }
                }.single()
            good.status shouldBe RuleStatus.SATISFIED
            good.measurement.shouldBeNull()
            good.reason shouldBe
                "clearance fit, clearance 0.03 to 0.07 mm$suffix; " +
                "interference fit, interference 0.01 to 0.05 mm$suffix"
            val mixed =
                results {
                    requirement("R", "t") {
                        demoFit(0.010, 0.030, -0.040, -0.020, FitKind.CLEARANCE)
                        demoFit(0.0, 0.02, 0.03, 0.05, FitKind.CLEARANCE)
                    }
                }.single()
            mixed.status shouldBe RuleStatus.VIOLATED
            mixed.measurement.shouldBeNull()
            mixed.reason shouldBe
                "a clearance fit is required, but it is an interference fit, interference 0.01 to 0.05 mm$suffix"
        }

        "a satisfied result with a reason survives the report format".config(timeout = limit) {
            val results =
                results { requirement("FIT-1", "t") { demoFit(0.010, 0.030, -0.040, -0.020, FitKind.CLEARANCE) } }
            val report = VerifyReport.of(ToolInfo("kstep", "test"), LocalDate.of(2026, 6, 1), results = results)
            val decoded = VerifyReportFormat.decode(VerifyReportFormat.encode(report))
            decoded shouldBe report
            decoded.results.single().reason shouldContain "clearance fit"
        }

        "no toString of a fit shows a number".config(timeout = limit) {
            var shown = ""
            var condition: Any? = null
            val results =
                results {
                    requirement("R", "t") {
                        val hole = deviations("demo-A", 0.010, 0.030)
                        shown = hole.toString()
                        fit(20.0, hole, deviations("demo-b", -0.040, -0.020), FitKind.CLEARANCE)
                        // The conditions of a scope are internal.
                        val field = RequirementScope::class.java.getDeclaredField("conditions")
                        field.isAccessible = true
                        condition = (field.get(this) as List<*>).single()
                    }
                }
            shown shouldBe "FitDeviations(demo-A)"
            val fit = condition.shouldBeInstanceOf<RequirementCondition.Fit>()
            fit.toString() shouldBe "Fit(required=CLEARANCE)"
            val own = results.single()
            val evaluated =
                RequirementEvaluator.evaluate(own.requirement!!, own.subject, listOf(fit), null, null, null)
            evaluated.status shouldBe RuleStatus.SATISFIED
            evaluated.domain shouldBe "requirement"
        }
    })
