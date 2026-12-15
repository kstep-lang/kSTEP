package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private val OPTS = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)

private fun value(
    text: String,
    attributes: Map<String, WhereRuleValue>,
): WhereRuleValue =
    WhereRuleEvaluator.evaluateToValue(
        WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), OPTS),
        attributes,
    )

private fun bin(bits: String) = WhereRuleValue.BinaryValue.of(bits)

private fun b(bits: String = "1011") = mapOf<String, WhereRuleValue>("b" to bin(bits))

private fun truth(
    text: String,
    attributes: Map<String, WhereRuleValue> = b(),
) = (value(text, attributes) as WhereRuleValue.BooleanValue).value

private fun error(
    text: String,
    attributes: Map<String, WhereRuleValue> = b(),
): String = shouldThrow<WhereRuleEvaluationException> { value(text, attributes) }.message.orEmpty()

/** BINARY indexing `b[i]` and `b[a:b]` (ADR-0161). */
class WhereRuleBinaryIndexingTest :
    StringSpec({
        "b[i] is a BINARY of one bit, counted from 1 from the left" {
            truth("SELF.b[1] = %1") shouldBe true
            truth("SELF.b[2] = %0") shouldBe true
            truth("SELF.b[4] = %1") shouldBe true
            truth("BLENGTH(SELF.b[3]) = 1") shouldBe true
        }

        "b[a:b] includes both ends and keeps leading zeros" {
            truth("SELF.b[2:3] = %01") shouldBe true
            truth("SELF.b[1:4] = %1011") shouldBe true
            truth("SELF.b[4:4] = %1") shouldBe true
            truth("BLENGTH(SELF.b[1:3]) = 3", b("0001")) shouldBe true
            truth("SELF.b[1:3] = %000", b("0001")) shouldBe true
        }

        "out of range, reversed and non-INTEGER indices are errors" {
            for (index in listOf("0", "5", "9223372036854775807", "-1")) {
                error("SELF.b[$index] = %1") shouldContain "out of bounds 1..4"
            }
            for (range in listOf("0:1", "1:5", "-1:2", "1:9223372036854775807", "5:9223372036854775807")) {
                error("SELF.b[$range] = %1") shouldContain "out of bounds 1..4"
            }
            error("SELF.b[3:2] = %1") shouldContain "reversed"
            error("SELF.b[1.0] = %1") shouldContain "must be an INTEGER"
            error("SELF.b['1'] = %1") shouldContain "must be an INTEGER"
            error("SELF.b[1:2.0] = %1") shouldContain "must be an INTEGER"
            error("SELF.b[SELF.i] = %1", b() + ("i" to WhereRuleValue.Unset)) shouldContain "is Unset"
            error("SELF.b[1] = %1", mapOf("b" to WhereRuleValue.Unset)) shouldContain "is Unset"
            error("SELF.b[1:2] = %1", mapOf("b" to WhereRuleValue.Unset)) shouldContain "is Unset"
        }

        "BINARY locals, parameters and results can be indexed, also as CASE selector" {
            val lib =
                functionLibrary(
                    fnDecl("head", "RETURN (v[1:2]);", params = "v : BINARY", result = "BINARY"),
                    fnDecl("loc", "s := v[2]; RETURN (s = %0);", params = "v : BINARY", locals = "s : BINARY;"),
                    fnDecl("res", "RETURN (head(v) = %10);", params = "v : BINARY"),
                    fnDecl("unset", "s := u[1]; RETURN (TRUE);", locals = "u : BINARY; s : BINARY;"),
                    fnDecl(
                        "sel",
                        "CASE v[1] OF %1 : RETURN (TRUE); OTHERWISE : RETURN (FALSE); END_CASE;",
                        params = "v : BINARY",
                    ),
                )
            ruleHolds("loc(SELF.b)", b(), lib) shouldBe true
            ruleHolds("res(SELF.b)", b(), lib) shouldBe true
            ruleHolds("sel(SELF.b)", b(), lib) shouldBe true
            ruleHolds("sel(SELF.b)", b("01"), lib) shouldBe false
            fnEvalError("unset(SELF.n)", nAttr(1), lib) shouldContain "u"
        }

        "slicing a long value is charged to the step budget".config(timeout = 30.seconds) {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 100000; s := v[1:100000]; END_REPEAT; RETURN (TRUE);",
                        params = "v : BINARY",
                        locals = "s : BINARY;",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 1_000),
                )
            fnEvalError("f(SELF.b)", b("1".repeat(100_000)), lib) shouldContain "exceeds 1000 steps"
        }

        "without allowArithmetic indexing stays unsupported" {
            shouldThrow<UnsupportedWhereExpressionException> {
                WhereRuleExpressionBuilder.build(
                    ExpressParserFactory.parseExpression("SELF.b[1] = SELF.b"),
                    WhereRuleExpressionBuilder.BuildOptions(),
                )
            }
        }

        "chained indices stay unsupported" {
            shouldThrow<UnsupportedWhereExpressionException> { value("SELF.b[1:2][1]", b()) }.message shouldContain
                "chained index"
        }
    })
