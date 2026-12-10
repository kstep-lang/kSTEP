package dev.kstep.tests

import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.WhereRuleExpression
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** Builder side of ADR-0141: aggregate literals `[...]` behind the allowArithmetic opt-in. */
class WhereRuleAggregateLiteralBuilderTest :
    StringSpec({
        "a literal is refused without allowArithmetic with the unchanged message" {
            fnUnsupported("SIZEOF([1, 2]) = 2", null) shouldContain "aggregate initializer '[...]'"
        }

        "a literal builds with allowArithmetic" {
            val built = fnExpr("SIZEOF([1, 2, 3]) = 3", null, allowArithmetic = true)
            built.shouldBeInstanceOf<WhereRuleExpression.Comparison>()
        }

        "the empty literal and repetition syntax build" {
            fnExpr("SIZEOF([]) = 0", null, allowArithmetic = true)
            val built = fnExpr("SIZEOF([7 : 3, 8]) = 4", null, allowArithmetic = true)
            val sizeOf = (built as WhereRuleExpression.Comparison).left as WhereRuleExpression.SizeOf
            val literal = sizeOf.operand as WhereRuleExpression.AggregateLiteral
            literal.elements.size shouldBe 2
            (literal.elements[0].repetition != null) shouldBe true
            (literal.elements[1].repetition == null) shouldBe true
        }

        "a nested literal builds and is refused only at evaluation" {
            fnExpr("SIZEOF([[1]]) = 1", null, allowArithmetic = true)
        }

        "a literal with more than 1000 elements is refused at build time" {
            val text = "SIZEOF([" + (1..1001).joinToString(",") + "]) > 0"
            val message =
                io.kotest.assertions.throwables
                    .shouldThrow<dev.kstep.express.validation.UnsupportedWhereExpressionException> {
                        fnExpr(text, null, allowArithmetic = true)
                    }.message
                    .orEmpty()
            message shouldContain "more than 1000 elements"
            fnExpr("SIZEOF([" + (1..1000).joinToString(",") + "]) > 0", null, allowArithmetic = true)
        }

        "a deeply nested literal hits the nesting guard" {
            val text = "SIZEOF(" + "[".repeat(400) + "1" + "]".repeat(400) + ") > 0"
            val failure =
                runCatching { fnExpr(text, null, allowArithmetic = true) }.exceptionOrNull()
            (failure is dev.kstep.express.validation.UnsupportedWhereExpressionException) shouldBe true
            failure!!.message.orEmpty() shouldContain "nesting"
        }

        "the AP242 acyclic intrinsic keeps its own [...] handling" {
            val built =
                fnExpr(
                    "acyclic_product_definition_relationship(SELF, " +
                        "[SELF\\product_definition_relationship.related_product_definition], " +
                        "'fn_test.PRODUCT_DEFINITION_USAGE')",
                    null,
                    intrinsics = SchemaFunctionIntrinsicSet.AP242,
                    allowArithmetic = true,
                )
            built.shouldBeInstanceOf<WhereRuleExpression.AcyclicCall>()
        }

        "the limits are captured from the function library" {
            val lib =
                functionLibrary(
                    fnDecl("f", "RETURN (TRUE);"),
                    limits =
                        dev.kstep.express.validation
                            .FunctionEvaluationLimits(maxAggregateSize = 7),
                )
            val built = fnExpr("SIZEOF([1]) = 1", lib, allowArithmetic = true)
            val literal = ((built as WhereRuleExpression.Comparison).left as WhereRuleExpression.SizeOf).operand
            (literal as WhereRuleExpression.AggregateLiteral).limits.maxAggregateSize shouldBe 7
        }
    })
