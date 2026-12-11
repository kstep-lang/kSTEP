package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.ArithmeticOperator
import dev.kstep.express.validation.ComparisonOperator
import dev.kstep.express.validation.DerivedAttributeEvaluator
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val ARITH = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)

private fun arith(text: String): WhereRuleExpression =
    WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), ARITH)

private fun plain(text: String): WhereRuleExpression =
    WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text))

private fun arithUnsupported(text: String): String =
    shouldThrow<UnsupportedWhereExpressionException> { arith(text) }.message.orEmpty()

private fun int(value: Long) = WhereRuleExpression.IntegerLiteral(value)

private fun a(
    op: ArithmeticOperator,
    l: WhereRuleExpression,
    r: WhereRuleExpression,
) = WhereRuleExpression.Arithmetic(op, l, r)

/** Builder side of ADR-0131: arithmetic and indexing behind the allowArithmetic opt-in. */
class WhereRuleArithmeticBuilderTest :
    StringSpec({
        "each binary operator builds the matching Arithmetic node" {
            val expected =
                mapOf(
                    "+" to ArithmeticOperator.ADD,
                    "-" to ArithmeticOperator.SUBTRACT,
                    "*" to ArithmeticOperator.MULTIPLY,
                    "/" to ArithmeticOperator.REAL_DIVIDE,
                    "DIV" to ArithmeticOperator.INTEGER_DIVIDE,
                    "MOD" to ArithmeticOperator.MODULO,
                    "**" to ArithmeticOperator.POWER,
                )
            for ((symbol, operator) in expected) {
                arith("SELF.a $symbol SELF.b") shouldBe
                    a(operator, WhereRuleExpression.SelfAttribute("a"), WhereRuleExpression.SelfAttribute("b"))
            }
        }

        "multiplication binds tighter than addition" {
            arith("1 + 2 * 3") shouldBe
                a(ArithmeticOperator.ADD, int(1), a(ArithmeticOperator.MULTIPLY, int(2), int(3)))
        }

        "subtraction is left associative" {
            arith("10 - 3 - 2") shouldBe
                a(ArithmeticOperator.SUBTRACT, a(ArithmeticOperator.SUBTRACT, int(10), int(3)), int(2))
        }

        "a unary minus binds to the simple factor, so -2 ** 2 is (-2) ** 2" {
            arith("-2 ** 2") shouldBe a(ArithmeticOperator.POWER, int(-2), int(2))
        }

        "a comparison over a parenthesized sum builds" {
            arith("(SELF.a + SELF.b) > SELF.c") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.GREATER_THAN,
                    a(
                        ArithmeticOperator.ADD,
                        WhereRuleExpression.SelfAttribute("a"),
                        WhereRuleExpression.SelfAttribute("b"),
                    ),
                    WhereRuleExpression.SelfAttribute("c"),
                )
        }

        "arithmetic mixes with OR in one simple expression" {
            arith("(SELF.a > 0) OR (SELF.b + 1 > 2)").let { it is WhereRuleExpression.Or } shouldBe true
        }

        "unary minus on a non-literal operand builds UnaryArithmetic, literals still fold" {
            arith("-SELF.a") shouldBe WhereRuleExpression.UnaryArithmetic(true, WhereRuleExpression.SelfAttribute("a"))
            arith("+SELF.a") shouldBe WhereRuleExpression.UnaryArithmetic(false, WhereRuleExpression.SelfAttribute("a"))
            arith("-(SELF.a + 1)").let { it is WhereRuleExpression.UnaryArithmetic } shouldBe true
            arith("-5") shouldBe int(-5)
        }

        "without the opt-in every arithmetic form stays unsupported" {
            listOf(
                "SELF.a + SELF.b",
                "SELF.a - SELF.b",
                "SELF.a * SELF.b",
                "SELF.a / SELF.b",
                "SELF.a DIV SELF.b",
                "SELF.a MOD SELF.b",
                "SELF.a ** SELF.b",
                "-SELF.a",
                "SELF.a[1]",
                "SELF.a > SELF.b[1]",
            ).forEach { text -> shouldThrow<UnsupportedWhereExpressionException> { plain(text) } }
        }

        "DERIVE evaluation still refuses arithmetic and indexing" {
            val values = mapOf("a" to WhereRuleValue.IntegerValue(1))
            shouldThrow<UnsupportedWhereExpressionException> {
                DerivedAttributeEvaluator.evaluate(
                    "SELF.a + 1",
                    values,
                )
            }
            shouldThrow<UnsupportedWhereExpressionException> { DerivedAttributeEvaluator.evaluate("SELF.a[1]", values) }
        }

        "the string-concatenation operator || is unsupported even with the opt-in" {
            arithUnsupported("SELF.a || SELF.b") shouldContain "||"
        }

        "single-index references build Index nodes over attributes" {
            arith("SELF.xs[2] > 0") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.GREATER_THAN,
                    WhereRuleExpression.Index(WhereRuleExpression.SelfAttribute("xs"), int(2)),
                    int(0),
                )
            arith("xs[2] > 0") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.GREATER_THAN,
                    WhereRuleExpression.Index(WhereRuleExpression.SelfAttribute("xs"), int(2)),
                    int(0),
                )
            arith("SELF.xs[SELF.n + 1] = 1").let { it is WhereRuleExpression.Comparison } shouldBe true
        }

        "chained indices and an index on a call result are unsupported; ranges build a Substring" {
            (
                (
                    arith(
                        "SELF.xs[1:2] = 1",
                    ) as WhereRuleExpression.Comparison
                ).left is WhereRuleExpression.Substring
            ) shouldBe
                true
            arithUnsupported("SELF.xs[1][2] = 1") shouldContain "index"
            arithUnsupported("SELF[1] = 1") shouldContain "SELF"
            shouldThrow<UnsupportedWhereExpressionException> { arith("EXISTS(SELF.a)[1]") }
        }

        "indexing a QUERY variable stays unsupported" {
            val text = "SIZEOF(QUERY(q <* SELF.xs | q[1] > 0)) = 0"
            shouldThrow<UnsupportedWhereExpressionException> {
                WhereRuleExpressionBuilder.build(
                    ExpressParserFactory.parseExpression(text),
                    WhereRuleExpressionBuilder.BuildOptions(allowQuery = true, allowArithmetic = true),
                )
            }
        }

        "SIZEOF over an aggregate attribute needs the opt-in" {
            arith("SIZEOF(SELF.xs) >= 1") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.GREATER_THAN_OR_EQUAL,
                    WhereRuleExpression.SizeOf(WhereRuleExpression.SelfAttribute("xs")),
                    int(1),
                )
            shouldThrow<UnsupportedWhereExpressionException> { plain("SIZEOF(SELF.xs) >= 1") }
        }

        "integer literals outside the Long range are unsupported, the Long minimum folds" {
            arithUnsupported("SELF.a = 9223372036854775808") shouldContain "out of range"
            shouldThrow<UnsupportedWhereExpressionException> { plain("SELF.a = 9223372036854775808") }
            arith("SELF.a = -9223372036854775808") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.EQUAL,
                    WhereRuleExpression.SelfAttribute("a"),
                    int(Long.MIN_VALUE),
                )
            arithUnsupported("SELF.a = -9223372036854775809") shouldContain "out of range"
        }

        "a real literal that is not finite is unsupported" {
            arithUnsupported("SELF.a = 1.0E999") shouldContain "out of range"
            shouldThrow<UnsupportedWhereExpressionException> { plain("SELF.a = 1.0E999") }
        }

        "a very long operator chain is unsupported instead of building an unbounded tree" {
            val chain = (1..200).joinToString(" + ") { "1" }
            shouldThrow<UnsupportedWhereExpressionException> { arith("$chain > 0") }
            val shortChain = (1..60).joinToString(" + ") { "1" }
            arith("$shortChain > 0").let { it is WhereRuleExpression.Comparison } shouldBe true
        }

        "deeply nested parenthesized arithmetic is unsupported, never a stack overflow" {
            val nested = "(".repeat(200) + "1" + " + 1)".repeat(200)
            shouldThrow<UnsupportedWhereExpressionException> { arith("$nested > 0") }
        }
    })
