package dev.kstep.tests

import dev.kstep.rules.report.RequirementText
import dev.kstep.rules.report.RuleStatus
import dev.kstep.script.KStepModel
import dev.kstep.script.KStepModelBuilder
import dev.kstep.script.KStepRequirementCodes
import dev.kstep.script.RequirementException
import dev.kstep.script.stepFile
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain

/** ADR-0197: `requirement(...)` on the builder, without a shape and therefore without OCCT. */
class RequirementScriptTest :
    FunSpec({
        fun model(block: KStepModelBuilder.() -> Unit): KStepModel = stepFile(fileName = "x.step", block = block)

        fun code(block: KStepModelBuilder.() -> Unit): String = shouldThrow<RequirementException> { model(block) }.code

        test("an empty block and notMeasurable are not_checked") {
            val results =
                model {
                    requirement("R-1", "one") {}
                    requirement("R-2", "two") { notMeasurable("needs a test rig") }
                    requirement("R-3", "three") { volume() lessOrEqual 1.0 }
                }.ruleResults
            results.map { it.status } shouldBe List(3) { RuleStatus.NOT_CHECKED }
            results.map { it.rule } shouldBe listOf("local#R-1", "local#R-2", "local#R-3")
            results[0].subject.kind shouldBe "model"
            results[1].reason shouldBe "needs a test rig"
        }

        test("the text hash ignores the line ending") {
            val ref = model { requirement("R", "a\r\nb") {} }.ruleResults.single().requirement!!
            ref.textHash shouldBe RequirementText.hash("a\nb")
        }

        test("a script without requirements has no results") {
            model {}.ruleResults.shouldBeEmpty()
        }

        test("a duplicate id is KSTEP-Q-001") {
            code {
                requirement("R", "a") {}
                requirement("R", "b") {}
            } shouldBe KStepRequirementCodes.DUPLICATE_ID
        }

        test("the limits are KSTEP-Q-003") {
            model { repeat(256) { requirement("R$it", "t") {} } }.ruleResults.size shouldBe 256
            code { repeat(257) { requirement("R$it", "t") {} } } shouldBe KStepRequirementCodes.LIMIT
            code {
                requirement("R", "t") { repeat(17) { volume() lessOrEqual 1.0 } }
            } shouldBe KStepRequirementCodes.LIMIT
        }

        test("bad values are KSTEP-Q-002") {
            val bad: List<KStepModelBuilder.() -> Unit> =
                listOf(
                    { requirement("x".repeat(201), "t") {} },
                    { requirement("expectShape/x", "t") {} },
                    { requirement("expectShape/1/valid", "t") {} },
                    { requirement(" ", "t") {} },
                    { requirement("R", "x".repeat(4097)) {} },
                    { requirement("R", "t", source = "x".repeat(1025)) {} },
                    { requirement("R", "t", source = "/tmp/spec") {} },
                    { requirement("R", "t") { volume() lessOrEqual Double.NaN } },
                    { requirement("R", "t") { area() between 2.0..1.0 } },
                    { requirement("R", "t") { centroidNear(0.0, 0.0, 0.0, -1.0) } },
                    { requirement("R", "t") { notMeasurable(" ") } },
                    { requirement("R", "t") { notMeasurable("a\u202eb") } },
                    {
                        val builder = this
                        requirement("R", "t") { builder.requirement("S", "t") {} }
                    },
                )
            for (block in bad) code(block) shouldBe KStepRequirementCodes.INVALID
        }

        test("only the exact prefix expectShape/ is reserved") {
            model { requirement("expectShapeX", "t") {} }.ruleResults.single().rule shouldBe "local#expectShapeX"
        }

        // ADR-0198: what a caught error left unevaluated shows up as not_checked. A part without result(...) fails
        // without OCCT.
        test("a caught part failure leaves its requirement and a marker as not_checked") {
            val results =
                model { runCatching { part("A", "A") { requirement("R", "t") {} } } }.ruleResults
            results.map { it.rule } shouldBe listOf("local#R", "kstep#failedPart/1")
            results.map { it.status } shouldBe List(2) { RuleStatus.NOT_CHECKED }
            results[0].subject.id shouldBe "R"
            results[0].requirement!!.id shouldBe "R"
            results[1].subject.kind shouldBe "part"
            results[1].subject.id shouldBe "A"
        }

        test("a caught part failure without a requirement leaves one marker") {
            val results = model { runCatching { part("A", "A") {} } }.ruleResults
            results.map { it.rule } shouldBe listOf("kstep#failedPart/1")
            results.single().status shouldBe RuleStatus.NOT_CHECKED
        }

        test("a caught invalid part call and a nested part call are markers") {
            model { runCatching { part(" ", "A") {} } }.ruleResults.map { it.rule } shouldBe
                listOf("kstep#failedPart/1")
            val nested =
                model {
                    val builder = this
                    runCatching {
                        part("A", "A") { runCatching { builder.part("B", "B") {} } }
                    }
                }.ruleResults
            nested.map { it.subject.id } shouldBe listOf("B", "A")
        }

        test("a caught invalid or duplicate declaration is a rejected declaration") {
            val invalid = model { runCatching { requirement(" ", "t") {} } }.ruleResults
            invalid.map { it.rule } shouldBe listOf("kstep#rejectedDeclaration")
            invalid.single().status shouldBe RuleStatus.NOT_CHECKED
            val duplicate =
                model {
                    requirement("R", "a") {}
                    runCatching { requirement("R", "b") {} }
                }.ruleResults
            duplicate.map { it.rule } shouldBe listOf("local#R", "kstep#rejectedDeclaration")
        }

        test("a success never clears the marker of another part number that only looks alike") {
            val pairs = listOf(" " to "part", "A\n" to "A", "A\u200b" to "A")
            for ((failed, succeeding) in pairs) {
                val results =
                    model {
                        runCatching { part(failed, "x") { requirement("R", "t") {} } }
                        runCatching { part(succeeding, "") {} }
                        runCatching { part(failed, "x") {} }
                    }.ruleResults
                results.map { it.rule }.filter { it.startsWith("kstep#failedPart/") }.size shouldBe 2
                results.all { it.status == RuleStatus.NOT_CHECKED } shouldBe true
            }
        }

        test("messages do not quote the text") {
            val error = shouldThrow<RequirementException> { model { requirement("R", "SECRET\u202e") {} } }
            error.message.orEmpty() shouldNotContain "SECRET"
        }
    })
