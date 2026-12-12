package dev.kstep.tests

import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

/** Evaluation side of ADR-0141: aggregate literals, kind adoption, repetition and limits. */
class WhereRuleAggregateLiteralEvaluationTest :
    StringSpec({
        val none = functionLibrary()

        fun holds(
            rule: String,
            lib: dev.kstep.express.validation.SchemaFunctionLibrary = none,
            attrs: Map<String, WhereRuleValue> = nAttr(3),
        ) = ruleHolds(rule, attrs, lib)

        fun error(
            rule: String,
            lib: dev.kstep.express.validation.SchemaFunctionLibrary = none,
            attrs: Map<String, WhereRuleValue> = nAttr(3),
        ) = fnEvalError(rule, attrs, lib)

        "SIZEOF of literals" {
            holds("SIZEOF([1, 2, 3]) = 3") shouldBe true
            holds("SIZEOF([]) = 0") shouldBe true
            holds("SIZEOF(['a', 'b']) = 2") shouldBe true
            holds("SIZEOF([1.5, 2.5]) = 2") shouldBe true
            holds("SIZEOF([TRUE, FALSE]) = 2") shouldBe true
        }

        "a literal is indexable and a QUERY source" {
            val lib =
                functionLibrary(
                    fnDecl("f", "RETURN (l[2] = 20);", locals = "l : LIST OF INTEGER := [10, 20, 30];"),
                    fnDecl("g", "RETURN (SIZEOF(QUERY(e <* [1, 2, 3, 4] | e > 2)) = 2);"),
                )
            holds("f(SELF.n)", lib) shouldBe true
            holds("g(SELF.n)", lib) shouldBe true
        }

        "elements may be attributes and arithmetic" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "l := [x, x + 1]; RETURN ((l[1] = 3) AND (l[2] = 4));",
                        locals = "l : LIST OF INTEGER;",
                    ),
                )
            holds("f(SELF.n)", lib) shouldBe true
        }

        "repetition expands elements" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "l := [x : 3, 9]; RETURN ((SIZEOF(l) = 4) AND (l[1] = 5) AND (l[4] = 9));",
                        locals = "l : LIST OF INTEGER;",
                    ),
                    fnDecl("zero", "l := [x : 0]; RETURN (SIZEOF(l) = 0);", locals = "l : LIST OF INTEGER;"),
                )
            holds("f(5)", lib) shouldBe true
            holds("zero(5)", lib) shouldBe true
        }

        "repetition errors" {
            error("SIZEOF([1 : -1]) = 0") shouldContain "must not be negative"
            error("SIZEOF([1 : 1.5]) = 0") shouldContain "must be an INTEGER"
            error("SIZEOF([1 : 9223372036854775807]) = 0") shouldContain "maxAggregateSize"
            val small = functionLibrary(limits = FunctionEvaluationLimits(maxAggregateSize = 3))
            error("SIZEOF([1 : 2, 2 : 2]) = 4", small) shouldContain "maxAggregateSize 3"
            error("SIZEOF([1, 2, 3, 4]) = 4", small) shouldContain "maxAggregateSize 3"
            holds("SIZEOF([1, 2, 3]) = 3", small) shouldBe true
        }

        "repetition is charged against the step budget" {
            val tight = functionLibrary(limits = FunctionEvaluationLimits(maxSteps = 5))
            error("SIZEOF([1 : 100]) = 100", tight) shouldContain "exceeds 5 steps"
        }

        "a literal adopts the kind of its target" {
            val lib =
                functionLibrary(
                    fnDecl("as_list", "RETURN (SIZEOF(v) = 2);", params = "v : LIST OF INTEGER"),
                    fnDecl("as_set", "RETURN (SIZEOF(v) = 2);", params = "v : SET OF INTEGER"),
                    fnDecl("as_bag", "RETURN (SIZEOF(v) = 3);", params = "v : BAG OF INTEGER"),
                    fnDecl("as_agg", "RETURN (SIZEOF(v) = 2);", params = "v : AGGREGATE OF INTEGER"),
                    fnDecl("as_real", "RETURN (SIZEOF(v) = 2);", params = "v : LIST OF REAL"),
                    fnDecl("ret", "RETURN ([1, 2]);", result = "SET OF INTEGER"),
                    fnDecl("ret_dup", "RETURN ([1, 1]);", result = "SET OF INTEGER"),
                    fnDecl("size_ret", "s := ret(x); RETURN (SIZEOF(s) = 2);", locals = "s : SET OF INTEGER;"),
                    fnDecl("dup_user", "s := ret_dup(x); RETURN (TRUE);", locals = "s : SET OF INTEGER;"),
                    fnDecl("loc", "s := [4, 5]; RETURN (SIZEOF(s) = 2);", locals = "s : SET OF INTEGER;"),
                )
            holds("as_list([1, 2])", lib) shouldBe true
            holds("as_set([1, 2])", lib) shouldBe true
            holds("as_bag([1, 1, 2])", lib) shouldBe true
            holds("as_agg([1, 2])", lib) shouldBe true
            holds("as_real([1, 2])", lib) shouldBe true
            holds("size_ret(SELF.n)", lib) shouldBe true
            holds("loc(SELF.n)", lib) shouldBe true
            error("dup_user(SELF.n)", lib) shouldContain "duplicate element"
            error("as_set([1, 1])", lib) shouldContain "duplicate element"
        }

        "a SET literal with duplicates fails at every typed boundary" {
            val lib =
                functionLibrary(
                    fnDecl("arg", "RETURN (TRUE);", params = "v : SET OF INTEGER"),
                    fnDecl("loc", "RETURN (TRUE);", locals = "s : SET OF INTEGER := [1, 1];"),
                    fnDecl("asg", "s := [2, 2]; RETURN (TRUE);", locals = "s : SET OF INTEGER;"),
                    fnDecl("ret", "RETURN ([3, 3]);", result = "SET OF INTEGER"),
                    fnDecl("callret", "s := ret(x); RETURN (TRUE);", locals = "s : SET OF INTEGER;"),
                    procDecl("fill", "v := [4, 4];", params = "VAR v : SET OF INTEGER"),
                    fnDecl("copyout", "fill(s); RETURN (TRUE);", locals = "s : SET OF INTEGER;"),
                )
            for (call in listOf("arg([1, 1])", "loc(SELF.n)", "asg(SELF.n)", "callret(SELF.n)", "copyout(SELF.n)")) {
                error(call, lib) shouldContain "duplicate element"
            }
            holds("arg([1, 2])", lib) shouldBe true
        }

        "a SET literal compares elements exactly: 1 and 1.0 are distinct" {
            val lib = functionLibrary(fnDecl("arg", "RETURN (SIZEOF(v) = 2);", params = "v : SET OF NUMBER"))
            holds("arg([1, 1.0])", lib) shouldBe true
        }

        "the repetition count is checked at the maxAggregateSize boundary" {
            val limit = functionLibrary(limits = FunctionEvaluationLimits(maxAggregateSize = 50))
            holds("SIZEOF([1 : 50]) = 50", limit) shouldBe true
            error("SIZEOF([1 : 51]) = 51", limit) shouldContain "maxAggregateSize 50"
            error("SIZEOF([1 : -1]) = 0", limit) shouldContain "must not be negative"
            error("SIZEOF([1 : 'a']) = 0", limit) shouldContain "must be an INTEGER"
            error("SIZEOF([1 : TRUE]) = 0", limit) shouldContain "must be an INTEGER"
        }

        "a loop building literals of 1000 entries is ended by the step budget".config(timeout = 60.seconds) {
            val entries = (1..1000).joinToString(", ")
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 1000000; l := [$entries]; END_REPEAT; RETURN (TRUE);",
                        locals = "l : LIST OF INTEGER;",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 100_000),
                )
            error("f(SELF.n)", lib) shouldContain "exceeds 100000 steps"
        }

        "a heterogeneous literal fails at the first typed boundary" {
            val lib = functionLibrary(fnDecl("as_list", "RETURN (SIZEOF(v) = 2);", params = "v : LIST OF INTEGER"))
            error("as_list([1, 'a'])", lib) shouldContain "incompatible value"
            error("as_list(['a', 'b'])", lib) shouldContain "incompatible value"
        }

        "nested literals are refused at evaluation" {
            error("SIZEOF([[1]]) = 1") shouldContain "primitive"
        }

        "literals are not comparable" {
            error("[1, 2] = [1, 2]") shouldContain "kind of two literals"
        }
    })
