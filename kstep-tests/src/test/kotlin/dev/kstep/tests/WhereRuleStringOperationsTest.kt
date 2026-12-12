package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.ComparisonOperator
import dev.kstep.express.validation.FunctionEvaluationLimits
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

private fun limited(maxStringLength: Int) =
    WhereRuleExpressionBuilder.BuildOptions(
        allowArithmetic = true,
        functions = functionLibrary(limits = FunctionEvaluationLimits(maxStringLength = maxStringLength)),
    )

private fun build(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
) = WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options)

private fun value(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): WhereRuleValue = WhereRuleEvaluator.evaluateToValue(build(text, options), attributes)

private fun error(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): String = shouldThrow<WhereRuleEvaluationException> { value(text, attributes, options) }.message.orEmpty()

private fun str(v: String) = WhereRuleValue.StringValue(v)

private fun s(v: String) = mapOf("s" to str(v))

private fun unsupported(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): String = shouldThrow<UnsupportedWhereExpressionException> { build(text, options) }.message.orEmpty()

private const val EMOJI = "😀"
private const val HIGH = "\uD83D"
private const val LOW = "\uDE00"

private fun strFn(
    body: String,
    locals: String = "s : STRING := 'a';",
    limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
) = functionLibrary(fnDecl("f", body, result = "BOOLEAN", locals = locals), limits = limits)

/** ADR-0145: STRING `+`, `s[i]`, `s[a:b]` and LENGTH. */
class WhereRuleStringOperationsTest :
    StringSpec({
        "concatenation of two strings" {
            value("'a' + 'b'") shouldBe str("ab")
            value("SELF.s + '!'", s("hi")) shouldBe str("hi!")
            value("'a' + 'b' + 'c'") shouldBe str("abc")
            value("'' + ''") shouldBe str("")
            value("'ab' = 'a' + 'b'") shouldBe WhereRuleValue.BooleanValue(true)
        }

        "numeric + is unchanged" {
            value("2 + 3") shouldBe WhereRuleValue.IntegerValue(5)
            value("2 + 1.5") shouldBe WhereRuleValue.RealValue(3.5)
        }

        "a string mixed with another type is rejected" {
            error("'a' + 1") shouldContain "STRING and INTEGER"
            error("1 + 'a'") shouldContain "INTEGER and STRING"
            error("'a' + TRUE", options = limited(100)) shouldContain "STRING"
            error("'a' + SELF.l", mapOf("l" to intList(1))) shouldContain "combines"
            error("'a' - 'b'") shouldContain "requires INTEGER or REAL"
            error("'a' * 2") shouldContain "requires INTEGER or REAL"
        }

        "string indexing is 1-based and bounds-checked" {
            value("SELF.s[1]", s("abc")) shouldBe str("a")
            value("SELF.s[3]", s("abc")) shouldBe str("c")
            value("SELF.s[1 + 1]", s("abc")) shouldBe str("b")
            error("SELF.s[0]", s("abc")) shouldContain "out of bounds 1..3"
            error("SELF.s[-1]", s("abc")) shouldContain "out of bounds 1..3"
            error("SELF.s[4]", s("abc")) shouldContain "out of bounds 1..3"
            error("SELF.s[9223372036854775807]", s("abc")) shouldContain "out of bounds 1..3"
            error("SELF.s[1.5]", s("abc")) shouldContain "INTEGER"
            error("SELF.s[1]", s("")) shouldContain "out of bounds 1..0"
            value("SELF.s[1] + 'x'", s("abc")) shouldBe str("ax")
        }

        "substring ranges" {
            value("SELF.s[2:3]", s("abcd")) shouldBe str("bc")
            value("SELF.s[1:1]", s("abcd")) shouldBe str("a")
            value("SELF.s[1:4]", s("abcd")) shouldBe str("abcd")
            error("SELF.s[3:2]", s("abcd")) shouldContain "reversed"
            error("SELF.s[2:1]", s("abcd")) shouldContain "reversed"
            error("SELF.s[0:2]", s("abcd")) shouldContain "out of bounds 1..4"
            error("SELF.s[1:5]", s("abcd")) shouldContain "out of bounds 1..4"
            error("SELF.s[1:2.0]", s("abcd")) shouldContain "INTEGER"
        }

        "a range on a LIST is a clear error" {
            error("SELF.l[1:2]", mapOf("l" to intList(1, 2))) shouldContain "only defined for STRING"
        }

        "positions are code points, not UTF-16 units" {
            val text = "a${EMOJI}b"
            value("SELF.s[2]", s(text)) shouldBe str(EMOJI)
            value("SELF.s[3]", s(text)) shouldBe str("b")
            value("SELF.s[2:3]", s(text)) shouldBe str("${EMOJI}b")
            value("LENGTH(SELF.s)", s(text)) shouldBe WhereRuleValue.IntegerValue(3)
            error("SELF.s[4]", s(text)) shouldContain "out of bounds 1..3"
        }

        "a lone surrogate counts as one code point and halves re-join" {
            value("SELF.s[1]", s(HIGH)) shouldBe str(HIGH)
            value("LENGTH(SELF.s)", s(HIGH)) shouldBe WhereRuleValue.IntegerValue(1)
            val joined = value("SELF.a + SELF.b", mapOf("a" to str(HIGH), "b" to str(LOW)))
            joined shouldBe str(EMOJI)
            value("LENGTH(SELF.a + SELF.b)", mapOf("a" to str(HIGH), "b" to str(LOW))) shouldBe
                WhereRuleValue.IntegerValue(1)
        }

        "maxStringLength bounds the result of a concatenation" {
            val o = limited(10)
            value("'12345' + '67890'", options = o) shouldBe str("1234567890")
            error("'12345' + '678901'", options = o) shouldContain "maxStringLength 10"
        }

        "maxStringLength is validated" {
            FunctionEvaluationLimits().maxStringLength shouldBe 100_000
            FunctionEvaluationLimits(maxStringLength = 1).maxStringLength shouldBe 1
            FunctionEvaluationLimits(maxStringLength = 1_000_000).maxStringLength shouldBe 1_000_000
            shouldThrow<IllegalArgumentException> { FunctionEvaluationLimits(maxStringLength = 0) }
            shouldThrow<IllegalArgumentException> { FunctionEvaluationLimits(maxStringLength = 1_000_001) }
        }

        "LENGTH" {
            value("LENGTH('abc')") shouldBe WhereRuleValue.IntegerValue(3)
            value("LENGTH('')") shouldBe WhereRuleValue.IntegerValue(0)
            error("LENGTH(1)") shouldContain "LENGTH() requires a STRING"
            unsupported("LENGTH('abc') = 3", WhereRuleExpressionBuilder.BuildOptions()) shouldContain "LENGTH"
        }

        "an Unset operand never reaches + or []" {
            val u = mapOf("s" to WhereRuleValue.Unset)
            error("SELF.s + 'x'", u) shouldContain "Unset"
            error("SELF.s[1]", u) shouldContain "Unset"
        }

        "the doubling loop stops at the cap" {
            val lib = strFn("REPEAT i := 1 TO 100; s := s + s; END_REPEAT; RETURN (TRUE);")
            fnEvalError("f(SELF.n)", nAttr(1), lib) shouldContain "maxStringLength"
        }

        "a growing loop is bounded by the step budget" {
            val lib =
                strFn(
                    "REPEAT i := 1 TO 100000; s := s + 'x'; END_REPEAT; RETURN (TRUE);",
                    limits = FunctionEvaluationLimits(maxSteps = 500),
                )
            fnEvalError("f(SELF.n)", nAttr(1), lib) shouldContain "steps"
        }

        "an oversized attribute cannot be concatenated but can be indexed, and indexing is charged" {
            val big = "x".repeat(1_000_000)
            val lib = strFn("RETURN (TRUE);", limits = FunctionEvaluationLimits(maxStringLength = 1_000_000))
            val rule = "SELF.s + 'y' = 'z'"
            fnEvalError(rule, s(big), lib) shouldContain "maxStringLength"
            ruleHolds("SELF.s[1] = 'x'", s(big), lib) shouldBe true
            val tight = strFn("RETURN (TRUE);", limits = FunctionEvaluationLimits(maxSteps = 10_000))
            fnEvalError(
                "f(1) AND (SELF.s[1] = 'x') AND (SELF.s[2] = 'x') AND (SELF.s[3] = 'x') AND (SELF.s[4] = 'x')",
                s(big),
                tight,
            ) shouldContain "steps"
        }

        "string operations in function bodies" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "g",
                        "t := p + '!'; RETURN (t[1:2] + 'x');",
                        params = "p : STRING",
                        result = "STRING",
                        locals = "t : STRING := '';",
                    ),
                )
            ruleHolds("g(SELF.s) = 'abx'", s("ab"), lib) shouldBe true
            ruleHolds("g(SELF.s) = 'abx'", s("zz"), lib) shouldBe false
        }

        "builder: ranges build Substring nodes, chains and call results stay unsupported" {
            (build("SELF.s[1:2] = 'a'") as WhereRuleExpression.Comparison)
                .left
                .shouldBeInstanceOfSubstring()
            unsupported("SELF.s[1:2][1] = 'a'") shouldContain "index"
            unsupported("SELF.s[1][2] = 'a'") shouldContain "index"
            shouldThrow<UnsupportedWhereExpressionException> { build("EXISTS(SELF.a)[1:2]") }
            unsupported("SELF.a || SELF.b") shouldContain "||"
        }

        "builder: without allowArithmetic the string operations stay unsupported" {
            val plain = WhereRuleExpressionBuilder.BuildOptions()
            shouldThrow<UnsupportedWhereExpressionException> { build("SELF.s[1:2] = 'a'", plain) }
            shouldThrow<UnsupportedWhereExpressionException> { build("SELF.s[1] = 'a'", plain) }
            shouldThrow<UnsupportedWhereExpressionException> { build("'a' + 'b' = 'ab'", plain) }
        }

        "binary literals are built only with allowArithmetic (ADR-0147), encoded strings stay refused" {
            build("SELF.s = %0101") shouldBe
                WhereRuleExpression.Comparison(
                    ComparisonOperator.EQUAL,
                    WhereRuleExpression.SelfAttribute("s"),
                    WhereRuleExpression.BinaryLiteral(WhereRuleValue.BinaryValue.of("0101")),
                )
            shouldThrow<UnsupportedWhereExpressionException> {
                build("SELF.s = %0101", WhereRuleExpressionBuilder.BuildOptions())
            }.message shouldContain "binary literal '%0101'"
            shouldThrow<UnsupportedWhereExpressionException> { build("SELF.s = \"00000041\"") }
        }
    })

private fun WhereRuleExpression.shouldBeInstanceOfSubstring() {
    (this is WhereRuleExpression.Substring) shouldBe true
}
