package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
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
import kotlin.time.Duration.Companion.seconds

private val OPTS = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)

private fun build(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): WhereRuleExpression = WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options)

private fun value(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): WhereRuleValue = WhereRuleEvaluator.evaluateToValue(build(text, options), attributes)

private fun truth(text: String) = (value(text) as WhereRuleValue.BooleanValue).value

private fun error(text: String): String = shouldThrow<WhereRuleEvaluationException> { value(text) }.message.orEmpty()

private fun refusal(
    text: String,
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): String = shouldThrow<UnsupportedWhereExpressionException> { build(text, options) }.message.orEmpty()

private fun withLimit(maxBinaryLength: Int) =
    WhereRuleExpressionBuilder.BuildOptions(
        allowArithmetic = true,
        functions = functionLibrary(limits = FunctionEvaluationLimits(maxBinaryLength = maxBinaryLength)),
    )

/** BINARY literals and BLENGTH in WHERE rules (ADR-0147). */
class WhereRuleBinaryLiteralTest :
    StringSpec({
        "BLENGTH counts every bit, leading zeros included" {
            for ((literal, length) in listOf("%0" to 1, "%1" to 1, "%0001" to 4, "%1111" to 4, "%00000000" to 8)) {
                (value("BLENGTH($literal)") as WhereRuleValue.IntegerValue).value shouldBe length.toLong()
            }
        }

        "equality compares bits, not numeric value" {
            truth("%01 = %01") shouldBe true
            truth("%0001 = %1") shouldBe false
            truth("%0001 <> %1") shouldBe true
        }

        "ordering is bitwise from the left and a proper prefix is smaller" {
            truth("%01 < %1") shouldBe true
            truth("%0 < %00") shouldBe true
            truth("%1 > %0111") shouldBe true
            truth("%10 >= %10") shouldBe true
            truth("%10 <= %10") shouldBe true
            truth("%11 > %10") shouldBe true
        }

        "BINARY mixed with other kinds, and BINARY operators that are not defined, fail" {
            for (text in listOf("%1 = 1", "%1 = 'x'", "%1 = TRUE", "%1 + %1", "NOT %1", "%1 AND TRUE")) {
                val failure = runCatching { value(text) }.exceptionOrNull()
                (
                    failure is WhereRuleEvaluationException || failure is UnsupportedWhereExpressionException
                ).also { if (!it) throw AssertionError("no refusal for $text: $failure") } shouldBe true
            }
            error("%1 = 1") shouldContain "incompatible"
            error("BLENGTH(1) = 1") shouldContain "requires a BINARY"
        }

        "a literal exactly at maxBinaryLength is accepted, one more bit is refused with a short message" {
            val options = withLimit(64)
            build("%" + "1".repeat(64), options) shouldBe
                WhereRuleExpression.BinaryLiteral(WhereRuleValue.BinaryValue.of("1".repeat(64)))
            val message = refusal("%" + "1".repeat(65), options)
            message shouldContain "65 bits"
            message shouldContain "maxBinaryLength 64"
            (message.length < 300) shouldBe true
        }

        "a million-bit literal is refused with the default limit".config(timeout = 30.seconds) {
            val text = "%" + "1".repeat(1_000_000)
            val message = refusal(text)
            message shouldContain "1000000 bits"
            (message.length < 300) shouldBe true
        }

        "comparing long values is charged to the step budget".config(timeout = 30.seconds) {
            val bits = "1".repeat(20_000)
            val library =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 100000; IF %$bits = %$bits THEN ok := TRUE; END_IF; END_REPEAT; RETURN (ok);",
                        locals = "ok : BOOLEAN := FALSE;",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 1_000),
                )
            fnEvalError("f(SELF.n)", nAttr(1), library) shouldContain "exceeds 1000 steps"
        }

        "evaluating a large literal in a loop is O(1) per evaluation and stops at the step budget".config(
            timeout = 30.seconds,
        ) {
            val bits = "1".repeat(100_000)
            val library =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 20000; held := %$bits; END_REPEAT; RETURN (TRUE);",
                        locals = "held : BINARY := %1;",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 100_000, maxBinaryLength = 100_000),
                )
            ruleHolds("f(SELF.n)", nAttr(1), library) shouldBe true
        }

        "without allowArithmetic the literal and BLENGTH stay refused with the old message" {
            val plain = WhereRuleExpressionBuilder.BuildOptions()
            refusal("SELF.s = %0101", plain) shouldContain "binary literal '%0101'"
            refusal("BLENGTH(SELF.s) = 4", plain) shouldContain "function call"
        }

        "the refusal without allowArithmetic clips a long literal" {
            val message = refusal("SELF.s = %" + "1".repeat(5_000), WhereRuleExpressionBuilder.BuildOptions())
            (message.length < 500) shouldBe true
        }

        "a BINARY attribute value compares only with allowArithmetic" {
            val attributes = mapOf("b" to WhereRuleValue.BinaryValue.of("01"))
            (value("SELF.b = %01", attributes) as WhereRuleValue.BooleanValue).value shouldBe true
            shouldThrow<WhereRuleEvaluationException> {
                value("SELF.b = SELF.b", attributes, WhereRuleExpressionBuilder.BuildOptions())
            }.message shouldContain "requires allowArithmetic"
        }
    })
