package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.ArithmeticOperator
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private val OPTIONS = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)

private fun build(text: String): WhereRuleExpression =
    WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), OPTIONS)

private fun value(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
): WhereRuleValue = WhereRuleEvaluator.evaluateToValue(build(text), attributes)

private fun holds(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
): Boolean = WhereRuleEvaluator.evaluate(build(text), attributes)

private fun error(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
): String = shouldThrow<WhereRuleEvaluationException> { value(text, attributes) }.message.orEmpty()

private fun int(v: Long) = WhereRuleValue.IntegerValue(v)

private fun real(v: Double) = WhereRuleValue.RealValue(v)

private fun attrs(vararg pairs: Pair<String, WhereRuleValue>) = mapOf(*pairs)

/** ADR-0131: evaluation semantics of the arithmetic operators. */
class WhereRuleArithmeticEvaluationTest :
    StringSpec({
        "INTEGER operands stay INTEGER, mixed operands promote to REAL" {
            value("2 + 3") shouldBe int(5)
            value("2 - 3 * 4") shouldBe int(-10)
            value("2 + 1.5") shouldBe real(3.5)
            value("2.0 * 2") shouldBe real(4.0)
        }

        "the real division yields REAL even for two INTEGER operands" {
            value("7 / 2") shouldBe real(3.5)
            value("6 / 3") shouldBe real(2.0)
        }

        "DIV truncates towards zero and MOD takes the sign of the divisor (ADR-0131 F2)" {
            value("7 DIV 2") shouldBe int(3)
            value("-7 DIV 2") shouldBe int(-3)
            value("7 DIV -2") shouldBe int(-3)
            value("-7 DIV -2") shouldBe int(3)
            value("7 MOD 2") shouldBe int(1)
            value("-7 MOD 2") shouldBe int(1)
            value("7 MOD -2") shouldBe int(-1)
            value("-7 MOD -2") shouldBe int(-1)
        }

        "DIV and MOD reject REAL operands" {
            error("7.0 DIV 2") shouldContain "INTEGER"
            error("7 MOD 2.0") shouldContain "INTEGER"
        }

        "exponentiation: exact for INTEGER, REAL otherwise" {
            value("2 ** 10") shouldBe int(1024)
            value("(-2) ** 3") shouldBe int(-8)
            value("5 ** 0") shouldBe int(1)
            value("2 ** -1") shouldBe real(0.5)
            value("4.0 ** 0.5") shouldBe real(2.0)
        }

        "unary minus and plus work on attributes" {
            value("-SELF.a", attrs("a" to int(4))) shouldBe int(-4)
            value("+SELF.a", attrs("a" to real(1.5))) shouldBe real(1.5)
            value("-SELF.a", attrs("a" to real(1.5))) shouldBe real(-1.5)
        }

        "NaN ordering matches Double.compareTo in both operand positions (parity with generated DERIVE code)" {
            val nan = attrs("w" to real(Double.NaN))
            holds("2.5 < SELF.w", nan) shouldBe true
            holds("SELF.w < 2.5", nan) shouldBe false
            holds("SELF.w > 2.5", nan) shouldBe true
            holds("SELF.w = SELF.w", nan) shouldBe true
            holds("SELF.w >= SELF.w", nan) shouldBe true
        }

        "division by zero is an evaluation error, never a verdict" {
            error("1 / 0") shouldContain "division by zero"
            error("1 / 0.0") shouldContain "division by zero"
            error("1 / (-0.0)") shouldContain "division by zero"
            error("1 DIV 0") shouldContain "division by zero"
            error("1 MOD 0") shouldContain "division by zero"
        }

        "INTEGER overflow is an evaluation error" {
            error("SELF.a + 1", attrs("a" to int(Long.MAX_VALUE))) shouldContain "overflow"
            error("SELF.a - 1", attrs("a" to int(Long.MIN_VALUE))) shouldContain "overflow"
            error("SELF.a * 2", attrs("a" to int(Long.MAX_VALUE))) shouldContain "overflow"
            error("SELF.a DIV (-1)", attrs("a" to int(Long.MIN_VALUE))) shouldContain "overflow"
            error("-SELF.a", attrs("a" to int(Long.MIN_VALUE))) shouldContain "overflow"
            error("2 ** 63") shouldContain "overflow"
            error("3 ** 100") shouldContain "overflow"
        }

        "REAL results must be finite" {
            error("SELF.a * 10.0", attrs("a" to real(1e308))) shouldContain "not finite"
            error("(-8.0) ** 0.5") shouldContain "not finite"
        }

        "0 ** 0 and 0 ** negative are undefined" {
            error("0 ** 0") shouldContain "undefined"
            error("0 ** -1") shouldContain "undefined"
            error("0.0 ** 0.0") shouldContain "undefined"
        }

        "operands of the wrong kind are rejected with a hint" {
            value("SELF.s + 'x'", attrs("s" to WhereRuleValue.StringValue("a"))) shouldBe
                WhereRuleValue.StringValue("ax")
            error("SELF.s + 1", attrs("s" to WhereRuleValue.StringValue("a"))) shouldContain "STRING and INTEGER"
            error("SELF.b + 1", attrs("b" to WhereRuleValue.BooleanValue(true))) shouldContain "INTEGER or REAL"
            value("SELF.xs + 1", attrs("xs" to intList(1, 2))).let {
                (it as WhereRuleValue.ValueAggregate).elements shouldBe
                    listOf(int(1), int(2), int(1))
            }
            error("SELF.xs / 1", attrs("xs" to intList(1, 2))) shouldContain "aggregate"
            error("-SELF.s", attrs("s" to WhereRuleValue.StringValue("a"))) shouldContain "INTEGER or REAL"
        }

        "an Unset operand is an evaluation error" {
            error("SELF.a + 1", attrs("a" to WhereRuleValue.Unset)) shouldContain "Unset"
        }

        "INTEGER comparison is exact beyond 2^53" {
            holds("(SELF.a + 0) > 9007199254740992", attrs("a" to int(9007199254740993))) shouldBe true
            holds("SELF.a = 9007199254740992", attrs("a" to int(9007199254740993))) shouldBe false
            holds("(SELF.a + 1) > SELF.a", attrs("a" to int(9007199254740993))) shouldBe true
        }

        "-0.0 equals 0.0 in comparisons and CASE-style equality" {
            holds("SELF.x = -0.0", attrs("x" to real(0.0))) shouldBe true
            holds("(-1.0 * 0.0) = 0.0") shouldBe true
            holds("SELF.x < 0.0", attrs("x" to real(-0.0))) shouldBe false
            value("-1.0 * 0.0") shouldBe real(0.0)
        }

        "arithmetic is well-behaved over a grid of extreme operands: a value or a WhereRuleEvaluationException" {
            val operands =
                listOf<WhereRuleValue>(
                    int(Long.MIN_VALUE),
                    int(Long.MIN_VALUE + 1),
                    int(-1),
                    int(0),
                    int(1),
                    int(Long.MAX_VALUE - 1),
                    int(Long.MAX_VALUE),
                    real(0.0),
                    real(-0.0),
                    real(1e308),
                    real(-1e308),
                    real(Double.MIN_VALUE),
                )
            for (op in ArithmeticOperator.entries) {
                val symbol =
                    mapOf(
                        ArithmeticOperator.ADD to "+",
                        ArithmeticOperator.SUBTRACT to "-",
                        ArithmeticOperator.MULTIPLY to "*",
                        ArithmeticOperator.REAL_DIVIDE to "/",
                        ArithmeticOperator.INTEGER_DIVIDE to "DIV",
                        ArithmeticOperator.MODULO to "MOD",
                        ArithmeticOperator.POWER to "**",
                    ).getValue(op)
                val expression = build("SELF.a $symbol SELF.b")
                for (left in operands) {
                    for (right in operands) {
                        val outcome =
                            try {
                                WhereRuleEvaluator.evaluateToValue(expression, attrs("a" to left, "b" to right))
                            } catch (e: WhereRuleEvaluationException) {
                                e
                            }
                        val ok =
                            outcome is WhereRuleEvaluationException ||
                                (outcome is WhereRuleValue.RealValue && outcome.value.isFinite()) ||
                                outcome is WhereRuleValue.IntegerValue
                        ok shouldBe true
                    }
                }
            }
        }

        "the unary operators over extreme operands never throw anything else" {
            val expression = build("-SELF.a")
            for (v in listOf(int(Long.MIN_VALUE), int(Long.MAX_VALUE), real(-0.0), real(Double.MAX_VALUE))) {
                runCatching { WhereRuleEvaluator.evaluateToValue(expression, attrs("a" to v)) }
                    .exceptionOrNull()
                    .let { it == null || it is WhereRuleEvaluationException } shouldBe true
            }
        }

        "a rule using arithmetic is evaluated by the validator" {
            val lib = functionLibrary()
            ruleHolds("SELF.a + SELF.b = 5", attrs("a" to int(2), "b" to int(3)), lib) shouldBe true
            ruleHolds("SELF.a + SELF.b = 5", attrs("a" to int(2), "b" to int(4)), lib) shouldBe false
            fnEvalError("SELF.a DIV SELF.b = 1", attrs("a" to int(2), "b" to int(0)), lib) shouldContain
                "division by zero"
        }
    })
