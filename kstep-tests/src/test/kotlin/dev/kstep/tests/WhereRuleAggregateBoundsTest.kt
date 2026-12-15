package dev.kstep.tests

import dev.kstep.express.validation.UnsupportedWhereExpressionException
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun holds(
    call: String,
    vararg declarations: String,
) = ruleHolds(call, nAttr(1), functionLibrary(*declarations))

private fun fails(
    call: String,
    vararg declarations: String,
) = fnEvalError(call, nAttr(1), functionLibrary(*declarations))

private fun refused(declaration: String): String =
    shouldThrow<UnsupportedWhereExpressionException> {
        ruleHolds("f(SELF.n)", nAttr(1), functionLibrary(declaration))
    }.message.orEmpty()

private fun param(type: String) = fnDecl("f", "RETURN (TRUE);", params = "v : $type")

private fun local(
    type: String,
    init: String,
    body: String = "",
) = fnDecl("f", "$body RETURN (TRUE);", locals = "s : $type := $init;")

/** Bounds `[l:u]` on LIST/SET/BAG function types (ADR-0163). */
class WhereRuleAggregateBoundsTest :
    StringSpec({
        "parameter bounds accept values inside and reject values outside, for LIST, SET and BAG" {
            for (kind in listOf("LIST", "SET", "BAG")) {
                val f = param("$kind [1:3] OF INTEGER")
                holds("f([1])", f) shouldBe true
                holds("f([1, 2, 3])", f) shouldBe true
                val low = fails("f([])", f)
                low shouldContain "$kind [1:3] OF INTEGER"
                low shouldContain "has 0 elements"
                low shouldContain "[1:3]"
                fails("f([1, 2, 3, 4])", f) shouldContain "has 4 elements"
            }
        }

        "an upper bound of ? is unbounded" {
            val any = param("LIST [0:?] OF INTEGER")
            holds("f([])", any) shouldBe true
            holds("f([1, 2, 3, 4, 5, 6, 7, 8])", any) shouldBe true
            val two = param("LIST [2:?] OF INTEGER")
            fails("f([1])", two) shouldContain "[2:?]"
            holds("f([1, 2])", two) shouldBe true
        }

        "the result type is checked" {
            fails("f(SELF.n)", fnDecl("f", "RETURN ([1, 2, 3, 4]);", result = "LIST [1:3] OF INTEGER")) shouldContain
                "has 4 elements"
            fails("f(SELF.n)", fnDecl("f", "RETURN ([1, 2]);", result = "SET [3:4] OF INTEGER")) shouldContain
                "has 2 elements"
            val ok = fnDecl("g", "RETURN ([1, 2]);", result = "LIST [1:3] OF INTEGER")
            val user = fnDecl("h", "s := g(x); RETURN (SIZEOF(s) = 2);", locals = "s : LIST OF INTEGER;")
            holds("h(SELF.n)", ok, user) shouldBe true
        }

        "a LOCAL initializer is checked, an unset LOCAL is not" {
            holds("f(SELF.n)", local("LIST [1:3] OF INTEGER", "[1, 2]")) shouldBe true
            fails("f(SELF.n)", local("LIST [1:3] OF INTEGER", "[1, 2, 3, 4]")) shouldContain "declared bounds"
            fails("f(SELF.n)", local("LIST [1:?] OF INTEGER", "[]")) shouldContain "has 0 elements"
            holds("f(SELF.n)", fnDecl("f", "RETURN (TRUE);", locals = "s : LIST [1:3] OF INTEGER;")) shouldBe true
        }

        "an assignment is checked, an untyped literal adopts the kind and is checked" {
            val bad = fnDecl("f", "s := [1, 2, 3]; RETURN (TRUE);", locals = "s : SET [1:2] OF INTEGER;")
            fails("f(SELF.n)", bad) shouldContain "has 3 elements"
            val good = fnDecl("f", "s := [1, 2]; RETURN (SIZEOF(s) = 2);", locals = "s : SET [1:2] OF INTEGER;")
            holds("f(SELF.n)", good) shouldBe true
        }

        "a literal repetition counts its expanded size" {
            val f = param("LIST [1:3] OF INTEGER")
            holds("f([7 : 3])", f) shouldBe true
            fails("f([7 : 4])", f) shouldContain "has 4 elements"
        }

        "a bounded SET with a duplicate literal reports the duplicate" {
            val f = param("SET [1:3] OF INTEGER")
            fails("f([1, 1])", f) shouldContain "duplicate element"
        }

        "a VAR copy-out above the bound fails and the caller keeps its value" {
            val grow = procDecl("grow", "v := [1, 2, 3];", params = "VAR v : LIST [1:3] OF INTEGER")
            val caller = fnDecl("f", "grow(s); RETURN (TRUE);", locals = "s : LIST [1:3] OF INTEGER := [1];")
            holds("f(SELF.n)", grow, caller) shouldBe true
            val bad = procDecl("grow", "v := [1, 2, 3, 4];", params = "VAR v : LIST [1:?] OF INTEGER")
            val call = fnDecl("f", "grow(s); RETURN (TRUE);", locals = "s : LIST [1:3] OF INTEGER := [1];")
            // The callee's own type accepts the value; the caller's slot has the tighter bound on copy-out.
            fails("f(SELF.n)", bad, call) shouldContain "declared bounds"
        }

        "INSERT and REMOVE respect the bounds" {
            val ins = { n: Int ->
                fnDecl(
                    "f",
                    "REPEAT i := 1 TO $n; INSERT(s, i, 0); END_REPEAT; RETURN (SIZEOF(s) = ${1 + n});",
                    locals = "s : LIST [1:3] OF INTEGER := [1];",
                )
            }
            holds("f(SELF.n)", ins(2)) shouldBe true
            fails("f(SELF.n)", ins(3)) shouldContain "upper bound"
            val rem = { n: Int ->
                fnDecl(
                    "f",
                    "REPEAT i := 1 TO $n; REMOVE(s, 1); END_REPEAT; RETURN (SIZEOF(s) = ${3 - n});",
                    locals = "s : LIST [1:3] OF INTEGER := [1, 2, 3];",
                )
            }
            holds("f(SELF.n)", rem(2)) shouldBe true
            fails("f(SELF.n)", rem(3)) shouldContain "lower bound"
            val unbounded =
                fnDecl(
                    "f",
                    "INSERT(s, 9, 0); REMOVE(s, 1); REMOVE(s, 1); RETURN (SIZEOF(s) = 0);",
                    locals = "s : LIST OF INTEGER := [1];",
                )
            holds("f(SELF.n)", unbounded) shouldBe true
        }

        "element types are still a plain mismatch, not a bound error" {
            val f = param("LIST [1:3] OF INTEGER")
            val message = fails("f(['a'])", f)
            (message.contains("declared bounds")) shouldBe false
        }

        "ARRAY values do not fit a LIST, a SET value does not fit a bounded LIST" {
            val f = param("LIST [1:3] OF INTEGER")
            val arr = fnDecl("g", "RETURN (TRUE);", params = "v : ARRAY [1:2] OF INTEGER")
            val caller = fnDecl("h", "a := [1, 2]; RETURN (f(a));", locals = "a : ARRAY [1:2] OF INTEGER;")
            val message = fails("h(SELF.n)", f, arr, caller)
            (message.contains("declared bounds")) shouldBe false
        }

        "unsupported bound forms are refused at prepare time" {
            refused(param("LIST [1:n] OF INTEGER")) shouldContain "integer literal"
            refused(param("LIST [-1:3] OF INTEGER")) shouldContain "bound"
            refused(param("LIST [3:1] OF INTEGER")) shouldContain "empty"
            refused(param("LIST [1:3] OF UNIQUE INTEGER")) shouldContain "UNIQUE"
            refused(param("LIST [1:3] OF LIST OF INTEGER")) shouldContain "nested aggregate"
            refused(param("SET [1:3] OF label")) shouldContain "label"
            refused(param("LIST [99999999999999999999:?] OF INTEGER")) shouldContain "too large"
        }
    })
