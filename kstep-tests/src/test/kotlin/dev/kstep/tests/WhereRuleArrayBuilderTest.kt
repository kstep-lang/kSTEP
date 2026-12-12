package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.IndexBoundFunction
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val OPTS = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)
private val PLAIN = WhereRuleExpressionBuilder.BuildOptions()

private fun build(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
) = WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options)

private fun evaluate(
    text: String,
    attributes: Map<String, WhereRuleValue>,
) = WhereRuleEvaluator.evaluateToValue(build(text), attributes)

/** HIBOUND/LOBOUND and ARRAY attribute values at the expression level (ADR-0147). */
class WhereRuleArrayBuilderTest :
    StringSpec({
        "HIBOUND and LOBOUND build index-bound nodes only with allowArithmetic" {
            (build("HIBOUND(SELF.a) = 2") as WhereRuleExpression.Comparison).left shouldBe
                WhereRuleExpression.AggregateIndexBound(
                    IndexBoundFunction.HIBOUND,
                    WhereRuleExpression.SelfAttribute("a"),
                )
            for (text in listOf("HIBOUND(SELF.a) = 2", "LOBOUND(SELF.a) = 1")) {
                shouldThrow<UnsupportedWhereExpressionException> { build(text, PLAIN) }.message shouldContain
                    "function call"
            }
        }

        "an ARRAY attribute value is indexed and measured by a WHERE rule" {
            val array = WhereRuleValue.ArrayValue.of(3, listOf(intValue(7), intValue(8)))
            val attributes = mapOf("a" to array)
            evaluate("SELF.a[3] = 7", attributes) shouldBe WhereRuleValue.BooleanValue(true)
            evaluate("HIBOUND(SELF.a) = 4", attributes) shouldBe WhereRuleValue.BooleanValue(true)
            evaluate("LOBOUND(SELF.a) = 3", attributes) shouldBe WhereRuleValue.BooleanValue(true)
            evaluate("HIINDEX(SELF.a) = 4", attributes) shouldBe WhereRuleValue.BooleanValue(true)
            evaluate("SIZEOF(SELF.a) = 2", attributes) shouldBe WhereRuleValue.BooleanValue(true)
        }

        "HIBOUND of a LIST value fails when evaluated, never with a verdict" {
            val attributes = mapOf("xs" to intList(1, 2, 3))
            shouldThrow<WhereRuleEvaluationException> { evaluate("HIBOUND(SELF.xs) = 3", attributes) }
                .message
                .orEmpty() shouldContain "ARRAY values only"
            shouldThrow<WhereRuleEvaluationException> { evaluate("LOBOUND(SELF.xs) = 1", attributes) }
        }

        "UNIQUE-style keys never see an ARRAY or BINARY: comparing an ARRAY with = fails" {
            val attributes = mapOf("a" to WhereRuleValue.ArrayValue.of(1, listOf(intValue(1))))
            shouldThrow<WhereRuleEvaluationException> { evaluate("SELF.a = SELF.a", attributes) }
        }
    })
