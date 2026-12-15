package dev.kstep.tests

import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.SchemaFunctionLibrary
import dev.kstep.express.validation.WhereRuleExpression
import dev.kstep.express.validation.requiresInstanceGraph
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private const val IS_POS =
    "FUNCTION is_pos(x : INTEGER) : BOOLEAN;\n  RETURN (x > 0);\nEND_FUNCTION;"

private fun fn(
    name: String,
    body: String,
    params: String = "x : INTEGER",
    result: String = "BOOLEAN",
    locals: String = "",
): String {
    val head = if (params.isEmpty()) "FUNCTION $name : $result;" else "FUNCTION $name($params) : $result;"
    val localBlock = if (locals.isEmpty()) "" else "LOCAL $locals END_LOCAL;\n"
    return "$head\n$localBlock$body\nEND_FUNCTION;"
}

/** Builder behaviour for user-declared FUNCTION calls (ADR-0127). */
class WhereRuleFunctionBuilderTest :
    StringSpec({
        "a call of a declared function builds a FunctionCall, case-insensitively" {
            val lib = functionLibrary(IS_POS)
            val call = fnExpr("is_pos(SELF.count)", lib)
            call as WhereRuleExpression.FunctionCall
            call.name shouldBe "is_pos"
            call.arguments shouldBe listOf(WhereRuleExpression.SelfAttribute("count"))
            (fnExpr("IS_POS(SELF.count)", lib) as WhereRuleExpression.FunctionCall).name shouldBe "is_pos"
            call.requiresInstanceGraph() shouldBe false
        }

        "bodies with LOCAL initializer, IF/ELSE, assignment and BEGIN/END compile" {
            val lib =
                functionLibrary(
                    fn(
                        "classify",
                        """
                        IF x > 10 THEN
                          r := 2;
                        ELSE
                          BEGIN
                            r := 1;
                          END;
                        END_IF;
                        ;
                        RETURN (r);
                        """.trimIndent(),
                        result = "INTEGER",
                        locals = "r : INTEGER := 0;",
                    ),
                )
            fnExpr("classify(SELF.n) = 2", lib) shouldBe fnExpr("classify(SELF.n) = 2", lib)
        }

        "an unknown function is unsupported and the message names the declared ones" {
            val lib = functionLibrary(IS_POS)
            val message = fnUnsupported("foo(SELF.a)", lib)
            message shouldContain "foo"
            message shouldContain "is_pos"
            fnUnsupported("is_pos(SELF.a)", null) shouldContain "is_pos"
            fnUnsupported("is_pos(SELF.a)", SchemaFunctionLibrary.EMPTY) shouldContain "undeclared function"
        }

        "arity mismatches are build-time errors" {
            val lib = functionLibrary(IS_POS)
            fnUnsupported("is_pos(SELF.a, SELF.b)", lib) shouldContain "expects 1 arguments but got 2"
            fnUnsupported("is_pos()", lib) shouldContain "expects 1 arguments but got 0"
        }

        "constructs outside the subset are refused with a specific message" {
            val cases =
                mapOf(
                    "ALIAS" to fn("f", "ALIAS a FOR x; ; END_ALIAS; RETURN (TRUE);"),
                    "INSERT" to fn("f", "INSERT(x, x, 1); RETURN (TRUE);"),
                    "ESCAPE" to fn("f", "ESCAPE; RETURN (TRUE);"),
                    "SKIP" to fn("f", "SKIP; RETURN (TRUE);"),
                    "procedure call" to fn("f", "proc(x); RETURN (TRUE);"),
                    "RETURN without a value" to fn("f", "RETURN;"),
                    "LOGICAL" to fn("f", "RETURN (TRUE);", params = "b : LOGICAL"),
                    "named TYPE" to fn("f", "RETURN (TRUE);", params = "b : label"),
                    "STRING with a width specification" to fn("f", "RETURN (TRUE);", params = "b : STRING(10)"),
                    "LIST with UNIQUE" to fn("f", "RETURN (TRUE);", params = "b : LIST [1:3] OF UNIQUE INTEGER"),
                    "non-negative integer literal" to fn("f", "RETURN (TRUE);", params = "b : LIST [1:n] OF INTEGER"),
                    "SELF inside" to fn("f", "RETURN (SELF.a > 0);"),
                    "unknown identifier" to fn("f", "RETURN (attr > 0);"),
                    "not a declared LOCAL" to fn("f", "x := 3; RETURN (TRUE);"),
                    "nested declarations" to
                        fn("f", "RETURN (TRUE);", locals = "").replace(
                            "BOOLEAN;\n",
                            "BOOLEAN;\nFUNCTION g : BOOLEAN; RETURN (TRUE); END_FUNCTION;\n",
                        ),
                    "interval expression" to fn("f", "RETURN ({1 <= x <= 2});"),
                )
            for ((expected, text) in cases) {
                val lib = functionLibrary(text)
                val message = fnUnsupported("f(SELF.n)", lib)
                withClue(expected, message) { message shouldContain expected }
            }
        }

        "an unsupported function that is never called does not break other calls" {
            val lib = functionLibrary(IS_POS, fn("bad", "ALIAS a FOR x; ; END_ALIAS; RETURN (TRUE);"))
            (fnExpr("is_pos(SELF.n)", lib) is WhereRuleExpression.FunctionCall) shouldBe true
        }

        "a supported function calling an unsupported one is refused when the rule is built, naming the chain" {
            val lib =
                functionLibrary(
                    fn("bad", "ESCAPE; RETURN (TRUE);"),
                    fn("mid", "RETURN (bad(x));"),
                    fn("top", "RETURN (mid(x));"),
                )
            val message = fnUnsupported("top(SELF.n)", lib)
            message shouldContain "'top'"
            message shouldContain "'bad'"
            message shouldContain "top -> mid -> bad"
        }

        "recursive and mutually recursive functions compile without looping" {
            val lib =
                functionLibrary(
                    fn("selfcall", "RETURN (selfcall(x));"),
                    fn("ping", "RETURN (pong(x));"),
                    fn("pong", "RETURN (ping(x));"),
                )
            (fnExpr("selfcall(SELF.n)", lib) is WhereRuleExpression.FunctionCall) shouldBe true
            (fnExpr("ping(SELF.n)", lib) is WhereRuleExpression.FunctionCall) shouldBe true
        }

        "an intrinsic name declared in the schema is never executed" {
            val lib = functionLibrary(fn("get_name_value", "RETURN (TRUE);", params = "x : STRING"))
            fnExpr("get_name_value(SELF)", lib, SchemaFunctionIntrinsicSet.AP242) shouldBe
                WhereRuleExpression.GetAttributeValue("get_name_value")
            fnUnsupported("get_name_value(SELF.a)", lib) shouldContain "fixed intrinsic"
        }

        "duplicate function names are rejected, case-insensitively" {
            val e =
                shouldThrow<IllegalArgumentException> {
                    functionLibrary(IS_POS, IS_POS.replace("is_pos", "IS_POS"))
                }
            e.message.orEmpty() shouldContain "declared twice"
        }

        "TRUE and FALSE need a library; UNKNOWN is always rejected" {
            val lib = functionLibrary(IS_POS)
            fnExpr("SELF.flag = TRUE", lib) shouldBe
                WhereRuleExpression.Comparison(
                    dev.kstep.express.validation.ComparisonOperator.EQUAL,
                    WhereRuleExpression.SelfAttribute("flag"),
                    WhereRuleExpression.BooleanLiteral(true),
                )
            fnUnsupported("SELF.flag = TRUE", null) shouldContain "logical literal 'TRUE' (TRUE/FALSE/UNKNOWN)"
            fnUnsupported("SELF.flag = UNKNOWN", lib) shouldContain "UNKNOWN"
        }

        "scoping is lexical: a function body cannot see the caller's QUERY variable" {
            val lib = functionLibrary(fn("f", "RETURN ((x > 0) AND (y > 0));"))
            val message = fnUnsupported("SIZEOF(QUERY(y <* SELF.items | f(y))) = 0", lib)
            message shouldContain "unknown identifier 'y'"
        }

        "without a library a WHERE rule calling a declared function stays unsupported" {
            fnUnsupported("is_pos(SELF.a)", null) shouldContain "function call or entity constructor"
        }
    })

private inline fun withClue(
    clue: String,
    actual: String,
    block: () -> Unit,
) {
    try {
        block()
    } catch (e: AssertionError) {
        throw AssertionError("[$clue] unexpected message: $actual\n${e.message}")
    }
}
