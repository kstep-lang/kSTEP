package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleSpec
import dev.kstep.express.validation.WhereRuleValidator
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun qExpr(text: String): WhereRuleExpression =
    WhereRuleExpressionBuilder.build(
        ExpressParserFactory.parseExpression(text),
        WhereRuleExpressionBuilder.BuildOptions(allowQuery = true, allowInstanceGraphFunctions = true),
    )

private fun ints(
    kind: AggregateKind,
    vararg values: Long,
) = WhereRuleValue.ValueAggregate.of(kind, values.map { WhereRuleValue.IntegerValue(it) })

private fun check(
    text: String,
    attributes: Map<String, WhereRuleValue>,
): Boolean = WhereRuleEvaluator.evaluate(qExpr(text), attributes)

private fun queryValue(
    text: String,
    attributes: Map<String, WhereRuleValue>,
): WhereRuleValue = WhereRuleEvaluator.evaluateToValue(qExpr(text), attributes)

/** Evaluation of `QUERY` over value and instance aggregates (ADR-0126). */
class WhereRuleQueryEvaluationTest :
    StringSpec({
        "QUERY filters a LIST, SET and BAG and keeps kind and order" {
            for (kind in AggregateKind.entries) {
                val attrs = mapOf("items" to ints(kind, 5, -1, 3, 0, 7))
                val result = queryValue("QUERY(x <* SELF.items | x > 0)", attrs)
                result as WhereRuleValue.ValueAggregate
                result.kind shouldBe kind
                result.elements shouldBe
                    listOf(5L, 3L, 7L).map { WhereRuleValue.IntegerValue(it) }
            }
        }

        "SIZEOF(QUERY) counts matching elements" {
            val attrs = mapOf("items" to ints(AggregateKind.LIST, 5, -1, 3))
            check("SIZEOF(QUERY(x <* SELF.items | x > 0)) = 2", attrs) shouldBe true
            check("SIZEOF(QUERY(x <* SELF.items | x < 0)) = 0", attrs) shouldBe false
        }

        "an empty aggregate yields zero and never evaluates the condition" {
            val attrs = mapOf("items" to ints(AggregateKind.LIST))
            // The condition would throw (Boolean-vs-integer comparison) if it were ever evaluated.
            check("SIZEOF(QUERY(x <* SELF.items | x = 's')) = 0", attrs) shouldBe true
        }

        "integer and real compare numerically inside the condition" {
            val attrs =
                mapOf(
                    "items" to
                        WhereRuleValue.ValueAggregate.of(
                            AggregateKind.LIST,
                            listOf(WhereRuleValue.RealValue(1.5), WhereRuleValue.IntegerValue(2)),
                        ),
                )
            check("SIZEOF(QUERY(x <* SELF.items | x > 1)) = 2", attrs) shouldBe true
            check("SIZEOF(QUERY(x <* SELF.items | x > 1.7)) = 1", attrs) shouldBe true
        }

        "a condition independent of the variable counts all or none" {
            val attrs = mapOf("items" to ints(AggregateKind.BAG, 1, 2, 3))
            check("SIZEOF(QUERY(x <* SELF.items | 1 = 1)) = 3", attrs) shouldBe true
            check("SIZEOF(QUERY(x <* SELF.items | 1 = 2)) = 0", attrs) shouldBe true
        }

        "the condition may compare against another attribute" {
            val attrs = mapOf("items" to ints(AggregateKind.LIST, 1, 5, 9), "limit" to WhereRuleValue.IntegerValue(5))
            check("SIZEOF(QUERY(x <* SELF.items | x > SELF.limit)) = 1", attrs) shouldBe true
        }

        "nested QUERY with the same name: the inner binding wins, the outer one is restored afterwards" {
            val attrs = mapOf("a" to ints(AggregateKind.LIST, 1, 2), "b" to ints(AggregateKind.LIST, 10, 20))
            // inner x ranges over b (10, 20); after the inner query the outer x (1 or 2) is bound again.
            val text =
                "SIZEOF(QUERY(x <* SELF.a | (SIZEOF(QUERY(x <* SELF.b | x > 15)) = 1) AND (x = 2))) = 1"
            check(text, attrs) shouldBe true
        }

        "an inner QUERY may iterate over an outer query variable's source attribute" {
            val attrs = mapOf("a" to ints(AggregateKind.LIST, 1, 2, 3))
            val text = "SIZEOF(QUERY(x <* SELF.a | SIZEOF(QUERY(y <* SELF.a | y > x)) = 1)) = 1"
            check(text, attrs) shouldBe true
        }

        "a non-aggregate source is an evaluation error" {
            val attrs = mapOf("name" to WhereRuleValue.StringValue("abc"))
            shouldThrow<WhereRuleEvaluationException> { check("SIZEOF(QUERY(x <* SELF.name | 1 = 1)) = 0", attrs) }
                .message shouldContain "aggregate"
        }

        "an Unset element read by the condition is an evaluation error naming its position" {
            val attrs =
                mapOf(
                    "items" to
                        WhereRuleValue.ValueAggregate.of(
                            AggregateKind.LIST,
                            listOf(WhereRuleValue.IntegerValue(1), WhereRuleValue.Unset),
                        ),
                )
            shouldThrow<WhereRuleEvaluationException> { check("SIZEOF(QUERY(x <* SELF.items | x > 0)) = 1", attrs) }
                .message shouldContain "element 1"
        }

        "an Unset element the condition never reads is harmless" {
            val attrs =
                mapOf(
                    "items" to
                        WhereRuleValue.ValueAggregate.of(
                            AggregateKind.LIST,
                            listOf(WhereRuleValue.Unset, WhereRuleValue.IntegerValue(1)),
                        ),
                )
            check("SIZEOF(QUERY(x <* SELF.items | 1 = 1)) = 2", attrs) shouldBe true
        }

        "an Unset source attribute is the existing evaluation error" {
            val attrs = mapOf("items" to WhereRuleValue.Unset)
            shouldThrow<WhereRuleEvaluationException> { check("SIZEOF(QUERY(x <* SELF.items | 1 = 1)) = 0", attrs) }
                .message shouldContain "Unset"
        }

        "a non-boolean condition is an evaluation error" {
            val attrs = mapOf("items" to ints(AggregateKind.LIST, 1))
            shouldThrow<WhereRuleEvaluationException> { check("SIZEOF(QUERY(x <* SELF.items | x)) = 1", attrs) }
                .message shouldContain "boolean"
        }

        "comparing a QUERY result as a value is an evaluation error" {
            val attrs = mapOf("items" to ints(AggregateKind.LIST, 1))
            shouldThrow<WhereRuleEvaluationException> { check("QUERY(x <* SELF.items | x > 0) = 0", attrs) }
                .message shouldContain "SIZEOF"
        }

        "ValueAggregate.of rejects a nested aggregate element" {
            shouldThrow<IllegalArgumentException> {
                WhereRuleValue.ValueAggregate.of(
                    AggregateKind.LIST,
                    listOf(ints(AggregateKind.LIST, 1)),
                )
            }
        }

        "the iteration budget stops runaway nested queries" {
            val big = ints(AggregateKind.LIST, *LongArray(1001) { it.toLong() })
            val attrs = mapOf("a" to big, "b" to big)
            val text = "SIZEOF(QUERY(x <* SELF.a | SIZEOF(QUERY(y <* SELF.b | y = x)) > 0)) = 0"
            shouldThrow<WhereRuleEvaluationException> { check(text, attrs) }.message shouldContain "iterations"
        }

        "a QUERY over USEDIN filters instance aggregates, and instance elements cannot be compared" {
            val owner = GNode("owner_e")
            val one = GNode("item").ref("base_item", "parent", owner)
            val two = GNode("other_item").ref("base_item", "parent", owner)
            val context = usedInContext(owner, one, two)
            val role = "usedin_test.base_item.parent"
            val countAll = qExpr("SIZEOF(QUERY(x <* USEDIN(SELF, '$role') | 1 = 1)) = 2")
            WhereRuleEvaluator.evaluate(countAll, emptyMap(), context, "WR").value shouldBe true
            val countNone = qExpr("SIZEOF(QUERY(x <* USEDIN(SELF, '$role') | 1 = 2)) = 0")
            WhereRuleEvaluator.evaluate(countNone, emptyMap(), context, "WR").value shouldBe true
            val compare = qExpr("SIZEOF(QUERY(x <* USEDIN(SELF, '$role') | x = 1)) = 0")
            shouldThrow<WhereRuleEvaluationException> {
                WhereRuleEvaluator.evaluate(compare, emptyMap(), context, "WR")
            }.message shouldContain "instance"
        }

        "WhereRuleValidator evaluates QUERY rules end to end" {
            val rules = listOf(WhereRuleSpec("wr1", "SIZEOF(QUERY(x <* SELF.items | x < 0)) = 0", 7))
            WhereRuleValidator
                .validate("widget", rules, mapOf("items" to ints(AggregateKind.LIST, 1, 2)))
                .shouldHaveSize(0)
            val violations =
                WhereRuleValidator.validate("widget", rules, mapOf("items" to ints(AggregateKind.LIST, 1, -2)))
            violations shouldHaveSize 1
            violations.single().ruleLabel shouldBe "wr1"
        }

        "WhereRuleValidator graph preparation accepts QUERY rules" {
            val prepared =
                WhereRuleValidator.prepareForInstanceGraph(
                    WhereRuleSpec("wr1", "SIZEOF(QUERY(x <* SELF.items | x < 0)) = 0", 1),
                )
            (prepared is dev.kstep.express.validation.PreparationOutcome.Prepared) shouldBe true
        }
    })
