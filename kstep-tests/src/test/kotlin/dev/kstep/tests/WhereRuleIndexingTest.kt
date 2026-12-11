package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val LIB = functionLibrary()

private fun xs(vararg v: Long) = mapOf("xs" to intList(*v))

private fun err(
    rule: String,
    attributes: Map<String, WhereRuleValue>,
) = fnEvalError(rule, attributes, LIB)

private fun evalOnly(
    text: String,
    attributes: Map<String, WhereRuleValue>,
): Boolean =
    WhereRuleEvaluator.evaluate(
        WhereRuleExpressionBuilder.build(
            ExpressParserFactory.parseExpression(text),
            WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true),
        ),
        attributes,
    )

/** ADR-0131: LIST indexing, SIZEOF over aggregate values, and the interpreter budgets. */
class WhereRuleIndexingTest :
    StringSpec({
        "a LIST is indexed 1-based" {
            ruleHolds("SELF.xs[1] = 10", xs(10, 20, 30), LIB) shouldBe true
            ruleHolds("SELF.xs[3] = 30", xs(10, 20, 30), LIB) shouldBe true
            ruleHolds("SELF.xs[2] > 0", xs(10, 20, 30), LIB) shouldBe true
            ruleHolds("xs[2] = 20", xs(10, 20, 30), LIB) shouldBe true
            ruleHolds("SELF.xs[SIZEOF(SELF.xs)] = 30", xs(10, 20, 30), LIB) shouldBe true
            ruleHolds("SELF.xs[1 + 1] = 20", xs(10, 20, 30), LIB) shouldBe true
        }

        "an out-of-range index is an evaluation error" {
            err("SELF.xs[0] = 1", xs(1, 2)) shouldContain "out of bounds 1..2"
            err("SELF.xs[3] = 1", xs(1, 2)) shouldContain "out of bounds"
            err("SELF.xs[-1] = 1", xs(1, 2)) shouldContain "out of bounds"
            err("SELF.xs[9223372036854775807] = 1", xs(1, 2)) shouldContain "out of bounds"
        }

        "a REAL index is an evaluation error" {
            err("SELF.xs[1.0] = 1", xs(1, 2)) shouldContain "INTEGER"
        }

        "BAG and SET cannot be indexed" {
            err("SELF.xs[1] = 1", mapOf("xs" to intList(1, 2, kind = AggregateKind.BAG))) shouldContain "order"
            err("SELF.xs[1] = 1", mapOf("xs" to intList(1, 2, kind = AggregateKind.SET))) shouldContain "order"
        }

        "a Unset element is an evaluation error" {
            val list =
                WhereRuleValue.ValueAggregate.of(
                    AggregateKind.LIST,
                    listOf(WhereRuleValue.IntegerValue(1), WhereRuleValue.Unset),
                )
            err("SELF.xs[2] = 1", mapOf("xs" to list)) shouldContain "`?`"
        }

        "an INTEGER is not indexable (a STRING is, since ADR-0145)" {
            ruleHolds("SELF.s[1] = 'a'", mapOf("s" to WhereRuleValue.StringValue("abc")), LIB) shouldBe true
            err("SELF.n[1] = 1", mapOf("n" to intValue(5))) shouldContain "LIST"
        }

        "SIZEOF counts the elements of an aggregate attribute" {
            ruleHolds("SIZEOF(SELF.xs) = 3", xs(1, 2, 3), LIB) shouldBe true
            ruleHolds("SIZEOF(SELF.xs) >= 1", mapOf("xs" to intList(1, kind = AggregateKind.SET)), LIB) shouldBe true
            shouldThrow<UnsupportedWhereExpressionException> {
                WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression("SIZEOF(SELF.xs) = 3"))
            }
        }

        "a function sums a LIST with a REPEAT over SIZEOF and an index" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "total",
                        "REPEAT i := 1 TO SIZEOF(xs); s := s + xs[i]; END_REPEAT; RETURN (s);",
                        params = "xs : LIST OF INTEGER",
                        result = "INTEGER",
                        locals = "s : INTEGER := 0;",
                    ),
                )
            ruleHolds("total(SELF.xs) = 60", xs(10, 20, 30), lib) shouldBe true
            ruleHolds("total(SELF.xs) = 0", xs(), lib) shouldBe true
        }

        "a recursive function and arithmetic in REPEAT bounds work" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "fact",
                        "IF n <= 1 THEN RETURN (1); END_IF; RETURN (n * fact(n - 1));",
                        params = "n : INTEGER",
                        result = "INTEGER",
                    ),
                    fnDecl(
                        "count",
                        "REPEAT i := 1 TO n - 1; c := c + 1; END_REPEAT; RETURN (c);",
                        params = "n : INTEGER",
                        result = "INTEGER",
                        locals = "c : INTEGER := 0;",
                    ),
                )
            ruleHolds("fact(SELF.n) = 120", nAttr(5), lib) shouldBe true
            ruleHolds("count(SELF.n) = 4", nAttr(5), lib) shouldBe true
        }

        "an infinite loop ends with the step budget, not a verdict" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "spin",
                        "REPEAT WHILE TRUE; n := n + 1; END_REPEAT; RETURN (n);",
                        params = "x : INTEGER",
                        result = "INTEGER",
                        locals = "n : INTEGER := 0;",
                    ),
                )
            fnEvalError("spin(SELF.n) = 1", nAttr(1), lib) shouldContain "step"
        }

        "unbounded recursion ends with the call-depth budget" {
            val lib =
                functionLibrary(
                    fnDecl("f", "RETURN (f(n + 1));", params = "n : INTEGER", result = "INTEGER"),
                )
            fnEvalError("f(SELF.n) = 1", nAttr(1), lib).lowercase() shouldContain "depth"
        }

        "maxAggregateSize rejects an oversized aggregate argument" {
            val decl =
                fnDecl(
                    "n_of",
                    "RETURN (SIZEOF(xs));",
                    params = "xs : LIST OF INTEGER",
                    result = "INTEGER",
                )
            val small = functionLibrary(decl, limits = FunctionEvaluationLimits(maxAggregateSize = 3))
            ruleHolds("n_of(SELF.xs) = 3", xs(1, 2, 3), small) shouldBe true
            fnEvalError("n_of(SELF.xs) = 4", xs(1, 2, 3, 4), small) shouldContain "maxAggregateSize"
        }

        "FunctionEvaluationLimits validates maxAggregateSize" {
            shouldThrow<IllegalArgumentException> { FunctionEvaluationLimits(maxAggregateSize = 0) }
            shouldThrow<IllegalArgumentException> {
                FunctionEvaluationLimits(maxAggregateSize = FunctionEvaluationLimits.MAX_AGGREGATE_SIZE_CAP + 1)
            }
            FunctionEvaluationLimits().maxAggregateSize shouldBe FunctionEvaluationLimits.DEFAULT_MAX_AGGREGATE_SIZE
        }

        "indexing without a function library evaluates too" {
            evalOnly("SELF.xs[2] = 20", xs(10, 20)) shouldBe true
        }
    })
