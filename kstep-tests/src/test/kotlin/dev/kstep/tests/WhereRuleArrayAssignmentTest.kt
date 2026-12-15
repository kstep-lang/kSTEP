package dev.kstep.tests

import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun fn(
    statements: String,
    check: String,
    locals: String = A3,
): String = fnDecl("f", "$statements RETURN ($check);", locals = locals)

private fun holds(vararg declarations: String) = ruleHolds("f(SELF.n)", nAttr(1), functionLibrary(*declarations))

private fun fails(
    vararg declarations: String,
    limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
) = fnEvalError("f(SELF.n)", nAttr(1), functionLibrary(*declarations, limits = limits))

private fun refusedAtPrepare(vararg declarations: String): String =
    shouldThrow<UnsupportedWhereExpressionException> {
        ruleHolds("f(SELF.n)", nAttr(1), functionLibrary(*declarations))
    }.message.orEmpty()

private const val A3 = "a : ARRAY [1:3] OF INTEGER := [1, 2, 3];"

/** `a[i] := v` on ARRAY variables (ADR-0162). */
class WhereRuleArrayAssignmentTest :
    StringSpec({
        "an element is replaced and the others are kept" {
            holds(fn("a[2] := 20;", "(a[1] = 1) AND (a[2] = 20) AND (a[3] = 3) AND (a[1] + a[2] + a[3] = 24)")) shouldBe
                true
        }

        "non-one-based bounds are honoured" {
            val locals = "a : ARRAY [-1:1] OF INTEGER := [0, 0, 0];"
            val check = "(a[-1] = 5) AND (a[0] = 6) AND (a[1] = 7) AND (LOINDEX(a) = -1) AND (HIINDEX(a) = 1)"
            holds(fn("a[-1] := 5; a[0] := 6; a[1] := 7;", check, locals)) shouldBe true
        }

        "a REPEAT loop fills an array" {
            val statements = "REPEAT i := 1 TO 3; a[i] := i * i; END_REPEAT;"
            holds(fn(statements, "(a[1] = 1) AND (a[2] = 4) AND (a[3] = 9) AND (HIINDEX(a) = 3)")) shouldBe true
        }

        "REAL, STRING and BOOLEAN elements" {
            holds(
                fn("a[1] := 2.5;", "a[1] = 2.5", "a : ARRAY [1:2] OF REAL := [1.0, 2.0];"),
            ) shouldBe true
            holds(fn("a[2] := 'x';", "a[2] = 'x'", "a : ARRAY [1:2] OF STRING := ['p', 'q'];")) shouldBe true
            holds(fn("a[1] := FALSE;", "NOT a[1]", "a : ARRAY [1:2] OF BOOLEAN := [TRUE, TRUE];")) shouldBe true
            // INTEGER into a REAL element follows the existing type check of assignments (ADR-0147).
            holds(fn("a[1] := 3;", "a[1] = 3", "a : ARRAY [1:2] OF REAL := [1.0, 2.0];")) shouldBe true
        }

        "an OPTIONAL array takes ordinary values, and an unset source is an error" {
            val optional = "a : ARRAY [1:2] OF OPTIONAL INTEGER := [1, 2]; u : INTEGER;"
            holds(fn("a[2] := 5;", "(a[1] = 1) AND (a[2] = 5)", optional)) shouldBe true
            // `?` cannot be written in a function body and an unset variable cannot be read (ADR-0162).
            fails(fn("a[2] := u;", "TRUE", optional)) shouldContain "never assigned"
        }

        "a VAR parameter element assignment is visible in the caller" {
            val setTwo = procDecl("set_two", "v[2] := 99;", params = "VAR v : ARRAY [1:3] OF INTEGER")
            holds(setTwo, fn("set_two(a);", "(a[2] = 99) AND (a[1] = 1)")) shouldBe true
        }

        "a generic ARRAY OF VAR parameter uses the bounds of the value" {
            val setLast = procDecl("set_last", "v[HIINDEX(v)] := 77;", params = "VAR v : ARRAY OF INTEGER")
            val locals = "a : ARRAY [10:12] OF INTEGER := [1, 2, 3];"
            holds(setLast, fn("set_last(a);", "(a[12] = 77) AND (a[10] = 1)", locals)) shouldBe true
        }

        "an assignment copies: the other variable keeps its value" {
            val locals = "$A3 b : ARRAY [1:3] OF INTEGER;"
            holds(fn("b := a; a[1] := 99;", "(b[1] = 1) AND (a[1] = 99)", locals)) shouldBe true
            holds(fn("b := a; b[1] := 99;", "(a[1] = 1) AND (b[1] = 99)", locals)) shouldBe true
        }

        "a parameter's array is not changed by the callee's own copy" {
            val callee =
                fnDecl(
                    "g",
                    "q := p; q[1] := 0; RETURN (q[1] = 0);",
                    params = "p : ARRAY [1:3] OF INTEGER",
                    locals = "q : ARRAY [1:3] OF INTEGER;",
                )
            holds(callee, fn("", "g(a) AND (a[1] = 1)")) shouldBe true
        }

        "a procedure that fails does not leave a half-changed array in the caller" {
            val bad = procDecl("bad", "v[1] := 50; v[9] := 1;", params = "VAR v : ARRAY [1:3] OF INTEGER")
            fails(bad, fn("bad(a);", "TRUE")) shouldContain "index 9 out of bounds 1..3"
        }

        "indices next to the bounds fail" {
            fails(fn("a[0] := 1;", "TRUE")) shouldContain "index 0 out of bounds 1..3"
            fails(fn("a[4] := 1;", "TRUE")) shouldContain "index 4 out of bounds 1..3"
            fails(fn("a[9223372036854775807] := 1;", "TRUE")) shouldContain "out of bounds"
            fails(fn("a[-9223372036854775807 - 1] := 1;", "TRUE")) shouldContain "out of bounds"
            val high = "a : ARRAY [9223372036854775805:9223372036854775807] OF INTEGER := [1, 2, 3];"
            holds(fn("a[9223372036854775807] := 9;", "a[9223372036854775807] = 9", high)) shouldBe true
            fails(fn("a[0] := 9;", "TRUE", high)) shouldContain "out of bounds"
        }

        "an index that is not an INTEGER fails" {
            fails(fn("a[1.5] := 1;", "TRUE")) shouldContain "index must be an INTEGER"
            fails(fn("a['x'] := 1;", "TRUE")) shouldContain "index must be an INTEGER"
            fails(fn("a[u] := 1;", "TRUE", "$A3 u : INTEGER;")) shouldContain "never assigned"
        }

        "a value of the wrong type fails" {
            fails(fn("a[1] := 'x';", "TRUE")) shouldContain "cannot assign"
            fails(fn("a[1] := 1.5;", "TRUE")) shouldContain "cannot assign"
        }

        "an unset array cannot be assigned into" {
            fails(fn("a[1] := 1;", "TRUE", "a : ARRAY [1:3] OF INTEGER;")) shouldContain "unset"
        }

        "unsupported targets are refused when the function is prepared" {
            refusedAtPrepare(fn("l[1] := 1;", "TRUE", "l : LIST OF INTEGER := [1, 2];")) shouldContain "not an ARRAY"
            refusedAtPrepare(fn("s[1] := 'x';", "TRUE", "s : STRING := 'ab';")) shouldContain "not an ARRAY"
            refusedAtPrepare(fn("s[1] := %1;", "TRUE", "s : BINARY := %10;")) shouldContain "not an ARRAY"
            refusedAtPrepare(fn("a[1:2] := 1;", "TRUE")) shouldContain "qualified target"
            refusedAtPrepare(fn("a[1][2] := 1;", "TRUE")) shouldContain "nested or chained index"
            refusedAtPrepare(fn("a.x := 1;", "TRUE")) shouldContain "qualified target"
            refusedAtPrepare(fn("REPEAT i := 1 TO 2; i[1] := 1; END_REPEAT;", "TRUE")) shouldContain "REPEAT"
            refusedAtPrepare(fn("x[1] := 1;", "TRUE")) shouldContain "not a declared LOCAL"
            refusedAtPrepare(fn("zz[1] := 1;", "TRUE")) shouldContain "not a declared LOCAL"
        }

        "the copy of every element assignment is charged to the step budget" {
            val loop = "REPEAT i := 1 TO 600; a[1] := i; END_REPEAT;"
            val small = "a : ARRAY [1:3] OF INTEGER := [1, 2, 3];"
            val bigLiteral = (1..1000).joinToString(", ", "[", "]")
            val big = "a : ARRAY [1:1000] OF INTEGER := $bigLiteral;"
            val limits = FunctionEvaluationLimits(maxSteps = 3_000, maxAggregateSize = 100_000)
            // Same statements: the small array fits the budget, the big one does not (4 steps per copy).
            holds(fn(loop, "a[1] = 600", small)) shouldBe true
            ruleHolds("f(SELF.n)", nAttr(1), functionLibrary(fn(loop, "a[1] = 600", small), limits = limits)) shouldBe
                true
            fails(fn(loop, "TRUE", big), limits = limits) shouldContain "steps"
        }
    })
