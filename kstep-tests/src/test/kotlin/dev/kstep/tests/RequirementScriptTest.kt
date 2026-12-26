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

        test("messages do not quote the text") {
            val error = shouldThrow<RequirementException> { model { requirement("R", "SECRET\u202e") {} } }
            error.message.orEmpty() shouldNotContain "SECRET"
        }
    })
