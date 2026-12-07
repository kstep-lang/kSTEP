package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.ComparisonOperator
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.requiresInstanceGraph
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val QUERY_ONLY = WhereRuleExpressionBuilder.BuildOptions(allowQuery = true)
private val QUERY_AND_GRAPH =
    WhereRuleExpressionBuilder.BuildOptions(allowQuery = true, allowInstanceGraphFunctions = true)

private fun queryExpr(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = QUERY_ONLY,
): WhereRuleExpression = WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options)

private fun unsupportedMessage(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = QUERY_ONLY,
): String = shouldThrow<UnsupportedWhereExpressionException> { queryExpr(text, options) }.message.orEmpty()

private fun var1(name: String = "x") = WhereRuleExpression.VariableRef(name)

/** Builder behaviour for `QUERY` behind `allowQuery` (ADR-0126). */
class WhereRuleExpressionBuilderQueryTest :
    StringSpec({
        "without allowQuery QUERY stays unsupported, with or without the graph opt-in" {
            shouldThrow<UnsupportedWhereExpressionException> {
                queryExpr("SIZEOF(QUERY(x <* SELF.items | x > 0)) = 0", WhereRuleExpressionBuilder.BuildOptions())
            }
            shouldThrow<UnsupportedWhereExpressionException> {
                queryExpr(
                    "SIZEOF(QUERY(x <* SELF.items | x > 0)) = 0",
                    WhereRuleExpressionBuilder.BuildOptions(allowInstanceGraphFunctions = true),
                )
            }
        }

        "QUERY builds Query with a VariableRef in the condition" {
            queryExpr("SIZEOF(QUERY(x <* SELF.items | x > 0)) = 0") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.EQUAL,
                    WhereRuleExpression.SizeOf(
                        WhereRuleExpression.Query(
                            "x",
                            WhereRuleExpression.SelfAttribute("items"),
                            WhereRuleExpression.Comparison(
                                ComparisonOperator.GREATER_THAN,
                                var1(),
                                WhereRuleExpression.IntegerLiteral(0),
                            ),
                        ),
                    ),
                    WhereRuleExpression.IntegerLiteral(0),
                )
        }

        "SIZEOF(QUERY) needs no graph opt-in and does not require an instance graph" {
            queryExpr("SIZEOF(QUERY(x <* items | x = 1)) = 0").requiresInstanceGraph() shouldBe false
        }

        "the tokens parse without whitespace around <* and |" {
            queryExpr("SIZEOF(QUERY(x<*SELF.items|x>0))=0").requiresInstanceGraph() shouldBe false
        }

        "variable names are case-insensitive and normalised to lower case" {
            val built = queryExpr("SIZEOF(QUERY(X <* items | x = 1)) = 0")
            (
                ((built as WhereRuleExpression.Comparison).left as WhereRuleExpression.SizeOf).operand
                    as WhereRuleExpression.Query
            ).let {
                it.variable shouldBe "x"
                (it.condition as WhereRuleExpression.Comparison).left shouldBe var1("x")
            }
        }

        "a bound variable shadows a same-named attribute, SELF.name stays the attribute" {
            val query =
                (
                    queryExpr("SIZEOF(QUERY(name <* SELF.items | (name = 'a') AND (SELF.name = 'b'))) = 0")
                        as WhereRuleExpression.Comparison
                ).left.let { (it as WhereRuleExpression.SizeOf).operand as WhereRuleExpression.Query }
            val condition = query.condition as WhereRuleExpression.And
            (condition.left as WhereRuleExpression.Comparison).left shouldBe var1("name")
            (condition.right as WhereRuleExpression.Comparison).left shouldBe
                WhereRuleExpression.SelfAttribute("name")
        }

        "outside its QUERY the name is a plain attribute again" {
            val built = queryExpr("(SIZEOF(QUERY(x <* items | x = 1)) = 0) AND (x = 2)") as WhereRuleExpression.And
            (built.right as WhereRuleExpression.Comparison).left shouldBe WhereRuleExpression.SelfAttribute("x")
        }

        "the innermost binding wins in nested QUERYs of the same name" {
            val outer =
                (
                    queryExpr(
                        "SIZEOF(QUERY(x <* a | SIZEOF(QUERY(x <* b | x = 1)) > 0)) = 0",
                    ) as WhereRuleExpression.Comparison
                ).left.let { (it as WhereRuleExpression.SizeOf).operand as WhereRuleExpression.Query }
            val inner =
                ((outer.condition as WhereRuleExpression.Comparison).left as WhereRuleExpression.SizeOf)
                    .operand as WhereRuleExpression.Query
            inner.source shouldBe WhereRuleExpression.SelfAttribute("b")
            (inner.condition as WhereRuleExpression.Comparison).left shouldBe var1("x")
        }

        "the source of an inner QUERY is built in the outer scope" {
            val outer =
                (
                    queryExpr("SIZEOF(QUERY(x <* a | SIZEOF(QUERY(y <* x | y = 1)) > 0)) = 0")
                        as WhereRuleExpression.Comparison
                ).left.let { (it as WhereRuleExpression.SizeOf).operand as WhereRuleExpression.Query }
            val inner =
                ((outer.condition as WhereRuleExpression.Comparison).left as WhereRuleExpression.SizeOf)
                    .operand as WhereRuleExpression.Query
            inner.source shouldBe var1("x")
        }

        "a source naming the variable itself refers to the attribute (source is outer scope)" {
            val comparison = queryExpr("SIZEOF(QUERY(x <* x | x = 1)) = 0") as WhereRuleExpression.Comparison
            val query = (comparison.left as WhereRuleExpression.SizeOf).operand as WhereRuleExpression.Query
            query.source shouldBe WhereRuleExpression.SelfAttribute("x")
        }

        "USEDIN is a valid source only with the graph opt-in" {
            val built = queryExpr("SIZEOF(QUERY(x <* USEDIN(SELF, 'S.E.A') | 1 = 1)) = 0", QUERY_AND_GRAPH)
            built.requiresInstanceGraph() shouldBe true
            shouldThrow<UnsupportedWhereExpressionException> {
                queryExpr("SIZEOF(QUERY(x <* USEDIN(SELF, 'S.E.A') | 1 = 1)) = 0")
            }
        }

        "SIZEOF(USEDIN) keeps working next to QUERY with the graph opt-in, and stays unsupported without it" {
            queryExpr("SIZEOF(USEDIN(SELF, 'S.E.A')) <= 1", QUERY_AND_GRAPH).requiresInstanceGraph() shouldBe true
            shouldThrow<UnsupportedWhereExpressionException> {
                queryExpr("SIZEOF(USEDIN(SELF, 'S.E.A')) <= 1")
            }
        }

        "navigation and indexing on the variable are unsupported with a specific message" {
            for (shape in listOf("x.attr = 1", "x[1] = 1", "x\\e.a = 1")) {
                val message = unsupportedMessage("SIZEOF(QUERY(x <* items | $shape)) = 0")
                message shouldContain "navigation on QUERY variable"
            }
        }

        "EXISTS on the variable is unsupported" {
            unsupportedMessage("SIZEOF(QUERY(x <* items | EXISTS(x))) = 0") shouldContain "QUERY variable"
        }

        "sources other than attributes, variables or USEDIN are unsupported" {
            for (source in listOf("[1, 2]", "'abc'", "f(SELF)", "(a = b)")) {
                unsupportedMessage("SIZEOF(QUERY(x <* $source | x = 1)) = 0") shouldContain "QUERY"
            }
        }

        "SIZEOF over a non-QUERY operand stays unsupported" {
            unsupportedMessage("SIZEOF(SELF.items) = 0") shouldContain "SIZEOF"
        }

        "QUERY nested deeper than the limit is unsupported" {
            val deep =
                "QUERY(x <* a | ".repeat(130) + "x = 1" + ")".repeat(130)
            shouldThrow<UnsupportedWhereExpressionException> { queryExpr("SIZEOF($deep) = 0") }
        }
    })
