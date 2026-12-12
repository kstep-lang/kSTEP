package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.DerivedAttributeEvaluator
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

private val ARITH = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)
private val PLAIN = WhereRuleExpressionBuilder.BuildOptions()

private fun build(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = ARITH,
) = WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options)

private fun unsupported(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = ARITH,
): String = shouldThrow<UnsupportedWhereExpressionException> { build(text, options) }.message.orEmpty()

/** ADR-0146: what the builder produces (and keeps rejecting) for the aggregate operators. */
class WhereRuleAggregateOperationsBuilderTest :
    StringSpec({
        "IN builds a Membership only with allowArithmetic" {
            build("1 IN SELF.xs") shouldBe
                WhereRuleExpression.Membership(
                    WhereRuleExpression.IntegerLiteral(1),
                    WhereRuleExpression.SelfAttribute("xs"),
                )
            unsupported("1 IN SELF.xs", PLAIN) shouldContain "IN"
        }

        "HIINDEX, LOINDEX, HIBOUND and LOBOUND build index-bound nodes (HIBOUND/LOBOUND since ADR-0147)" {
            (build("HIINDEX(SELF.xs)") is WhereRuleExpression.AggregateIndexBound) shouldBe true
            (build("LOINDEX(SELF.xs)") is WhereRuleExpression.AggregateIndexBound) shouldBe true
            (build("HIBOUND(SELF.xs)") is WhereRuleExpression.AggregateIndexBound) shouldBe true
            (build("LOBOUND(SELF.xs)") is WhereRuleExpression.AggregateIndexBound) shouldBe true
            unsupported("HIINDEX(SELF.xs)", PLAIN) shouldContain "function call"
            unsupported("HIBOUND(SELF.xs)", PLAIN) shouldContain "function call"
        }

        "SIZEOF accepts + - * of aggregates only with allowArithmetic" {
            (build("SIZEOF(SELF.a * SELF.b)") is WhereRuleExpression.SizeOf) shouldBe true
            (build("SIZEOF(SELF.a + SELF.b)") is WhereRuleExpression.SizeOf) shouldBe true
            unsupported("SIZEOF(SELF.a * SELF.b)", PLAIN) shouldContain "SIZEOF"
        }

        "Comparison equality is the same with and without allowArithmetic" {
            val with = build("SELF.a <= SELF.b")
            val without = build("SELF.a <= SELF.b", PLAIN)
            with shouldBe without
            with.hashCode() shouldBe without.hashCode()
            with.toString() shouldBe without.toString()
            for (text in listOf("SELF.a = SELF.b", "SELF.a <> SELF.b")) {
                val w = build(text)
                val wo = build(text, PLAIN)
                w shouldBe wo
                w.hashCode() shouldBe wo.hashCode()
                w.toString() shouldBe wo.toString()
            }
        }

        "subset needs the flag: a plain build keeps the old message" {
            val a = WhereRuleValue.ValueAggregate.of(AggregateKind.SET, listOf(WhereRuleValue.IntegerValue(1)))
            val attrs = mapOf("a" to a, "b" to a)
            WhereRuleEvaluator.evaluate(build("SELF.a <= SELF.b"), attrs) shouldBe true
            shouldThrow<WhereRuleEvaluationException> {
                WhereRuleEvaluator.evaluate(build("SELF.a <= SELF.b", PLAIN), attrs)
            }.message.orEmpty() shouldContain "use SIZEOF()"
        }

        "DERIVE evaluation never gets aggregate operators" {
            val bag = WhereRuleValue.ValueAggregate.of(AggregateKind.BAG, listOf(WhereRuleValue.IntegerValue(1)))
            val attrs = mapOf("a" to bag, "b" to bag)
            shouldThrow<WhereRuleEvaluationException> {
                DerivedAttributeEvaluator.evaluate("SELF.a <= SELF.b", attrs)
            }.message.orEmpty() shouldContain "use SIZEOF()"
        }
    })
