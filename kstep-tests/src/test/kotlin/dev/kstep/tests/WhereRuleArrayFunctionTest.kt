package dev.kstep.tests

import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.SchemaFunctionLibrary
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun body(
    statements: String,
    check: String,
    locals: String,
    name: String = "f",
): String = fnDecl(name, "$statements RETURN ($check);", locals = locals)

private fun holds(
    lib: SchemaFunctionLibrary,
    call: String = "f(SELF.n)",
) = ruleHolds(call, nAttr(1), lib)

private fun failure(
    lib: SchemaFunctionLibrary,
    call: String = "f(SELF.n)",
) = fnEvalError(call, nAttr(1), lib)

private fun refused(vararg declarations: String): String {
    val library = functionLibrary(*declarations)
    return shouldThrow<UnsupportedWhereExpressionException> { ruleHolds("f(SELF.n)", nAttr(1), library) }
        .message
        .orEmpty()
}

private const val A = "a : ARRAY [1:3] OF INTEGER := [10, 20, 30];"

/** ARRAY [l:u] OF T values in FUNCTIONs (ADR-0147). */
class WhereRuleArrayFunctionTest :
    StringSpec({
        "element access, SIZEOF and the four index/bound functions of a one-based array" {
            val check =
                "(a[1] = 10) AND (a[3] = 30) AND (SIZEOF(a) = 3) AND (HIINDEX(a) = 3) AND (LOINDEX(a) = 1) " +
                    "AND (HIBOUND(a) = 3) AND (LOBOUND(a) = 1)"
            holds(functionLibrary(body("", check, A))) shouldBe true
        }

        "a negative lower bound is honoured" {
            val locals = "a : ARRAY [-2:0] OF INTEGER := [7, 8, 9];"
            val check = "(a[-2] = 7) AND (a[0] = 9) AND (LOINDEX(a) = -2) AND (HIINDEX(a) = 0) AND (SIZEOF(a) = 3)"
            holds(functionLibrary(body("", check, locals))) shouldBe true
        }

        "a single-element array has equal bounds and rejects the neighbours" {
            val locals = "a : ARRAY [5:5] OF INTEGER := [42];"
            holds(functionLibrary(body("", "(a[5] = 42) AND (LOBOUND(a) = HIBOUND(a))", locals))) shouldBe true
            failure(functionLibrary(body("", "a[4] = 1", locals))) shouldContain "index 4 out of bounds 5..5"
            failure(functionLibrary(body("", "a[6] = 1", locals))) shouldContain "index 6 out of bounds 5..5"
        }

        "indices outside the bounds are a failure that names the bounds" {
            for (index in listOf("0", "4", "-9223372036854775807 - 1", "9223372036854775807")) {
                failure(functionLibrary(body("", "a[$index] = 1", A))) shouldContain "out of bounds 1..3"
            }
        }

        "an index that is not an INTEGER is a failure" {
            failure(functionLibrary(body("", "a[1.5] = 1", A))) shouldContain "index must be an INTEGER"
            failure(functionLibrary(body("", "a['x'] = 1", A))) shouldContain "index must be an INTEGER"
        }

        "a literal of the wrong size is a precise failure" {
            failure(functionLibrary(body("", "TRUE", "a : ARRAY [1:3] OF INTEGER := [1, 2];"))) shouldContain
                "expects 3 elements but the literal has 2"
            failure(functionLibrary(body("", "TRUE", "a : ARRAY [1:1] OF INTEGER := [];"))) shouldContain
                "expects 1 elements but the literal has 0"
        }

        "an array parameter must have exactly the declared bounds" {
            val take = fnDecl("take", "RETURN (a[2] = 20);", params = "a : ARRAY [1:3] OF INTEGER")
            val same = body("", "take(a)", A)
            holds(functionLibrary(take, same)) shouldBe true
            val other = body("", "take(a)", "a : ARRAY [0:2] OF INTEGER := [10, 20, 30];")
            failure(functionLibrary(take, other)) shouldContain "do not match declared [1:3]"
        }

        "AGGREGATE OF accepts an array, LIST OF does not, and a LIST does not fit an array parameter" {
            val agg = fnDecl("agg", "RETURN (HIBOUND(a) = 3);", params = "a : AGGREGATE OF INTEGER")
            holds(functionLibrary(agg, body("", "agg(a)", A))) shouldBe true
            val list = fnDecl("lst", "RETURN (TRUE);", params = "a : LIST OF INTEGER")
            failure(functionLibrary(list, body("", "lst(a)", A))) shouldContain "incompatible value"
            val arr = fnDecl("arr", "RETURN (TRUE);", params = "a : ARRAY [1:3] OF INTEGER")
            val caller = body("", "arr(l)", "l : LIST OF INTEGER := [1, 2, 3];")
            failure(functionLibrary(arr, caller)) shouldContain "incompatible value"
        }

        "a generic ARRAY OF parameter takes an array of any bounds but no literal" {
            val gen = fnDecl("gen", "RETURN (HIBOUND(a) - LOBOUND(a) = 2);", params = "a : ARRAY OF INTEGER")
            holds(functionLibrary(gen, body("", "gen(a)", A))) shouldBe true
            holds(functionLibrary(gen, body("", "gen(a)", "a : ARRAY [10:12] OF INTEGER := [1, 2, 3];"))) shouldBe
                true
            failure(functionLibrary(gen, body("", "gen([1, 2, 3])", A))) shouldContain "needs declared ARRAY bounds"
        }

        "an array is returned, with INTEGER elements allowed in a REAL array" {
            val make =
                fnDecl(
                    "make",
                    "RETURN ([1, 2.5]);",
                    params = "x : INTEGER",
                    result = "ARRAY [3:4] OF REAL",
                )
            val use =
                body("", "(r[3] = 1) AND (r[4] = 2.5) AND (HIBOUND(r) = 4)", "r : ARRAY [3:4] OF REAL := make(1);")
            holds(functionLibrary(make, use)) shouldBe true
        }

        "OPTIONAL elements may be ? and are refused on access, plain elements may not be ?" {
            val withUnset = WhereRuleValue.ArrayValue.of(1, listOf(intValue(1), WhereRuleValue.Unset, intValue(3)))
            val attributes = mapOf("a" to withUnset)
            val optional =
                functionLibrary(
                    fnDecl("f", "RETURN (a[3] = 3);", params = "a : ARRAY [1:3] OF OPTIONAL INTEGER"),
                    fnDecl("g", "RETURN (a[2] = 3);", params = "a : ARRAY [1:3] OF OPTIONAL INTEGER"),
                )
            ruleHolds("f(SELF.a)", attributes, optional) shouldBe true
            fnEvalError("g(SELF.a)", attributes, optional) shouldContain "element 2 of the ARRAY is `?`"
            val plain = functionLibrary(fnDecl("f", "RETURN (TRUE);", params = "a : ARRAY [1:3] OF INTEGER"))
            fnEvalError("f(SELF.a)", attributes, plain) shouldContain "incompatible value"
        }

        "an array is passed recursively" {
            val rec =
                fnDecl(
                    "rec",
                    "IF n <= 0 THEN RETURN (a[1]); END_IF; RETURN (rec(n - 1, a));",
                    params = "n : INTEGER; a : ARRAY [1:2] OF INTEGER",
                    result = "INTEGER",
                )
            val call = body("", "rec(3, a) = 5", "a : ARRAY [1:2] OF INTEGER := [5, 6];")
            holds(functionLibrary(rec, call)) shouldBe true
        }

        "operators that are not defined for ARRAY fail clearly instead of producing a verdict" {
            val checks =
                listOf(
                    "SIZEOF(a + a) = 0",
                    "SIZEOF(a - [1]) = 0",
                    "SIZEOF(a * a) = 0",
                    "1 IN a",
                    "a = a",
                    "a <> a",
                    "a <= a",
                    "a < a",
                    "SIZEOF(QUERY(x <* a | x > 1)) = 0",
                )
            for (check in checks) {
                val message = failure(functionLibrary(body("", check, A)))
                (message.contains("ARRAY") || message.contains("aggregate")) shouldBe true
            }
        }

        "INSERT and REMOVE cannot change an array" {
            refused(body("INSERT(a, 1, 0);", "TRUE", A)) shouldContain "LIST"
            refused(body("REMOVE(a, 1);", "TRUE", A)) shouldContain "LIST"
            // Element assignment `a[i] := v` is supported since ADR-0162 (see WhereRuleArrayAssignmentTest).
            holds(functionLibrary(body("a[1] := 5;", "a[1] = 5", A))) shouldBe true
        }

        "unsupported array declarations are refused when the function is prepared" {
            refused(body("", "TRUE", "a : ARRAY [1:0] OF INTEGER;")) shouldContain "empty"
            refused(body("", "TRUE", "a : ARRAY [1:n] OF INTEGER;")) shouldContain "integer literal"
            refused(body("", "TRUE", "a : ARRAY [1:?] OF INTEGER;")) shouldContain "integer literal"
            refused(body("", "TRUE", "a : ARRAY [1:3] OF UNIQUE INTEGER;")) shouldContain "UNIQUE"
            refused(body("", "TRUE", "a : ARRAY [1:2] OF LIST OF INTEGER;")) shouldContain "nested aggregate"
            refused(body("", "TRUE", "a : ARRAY OF INTEGER;")) shouldContain "without bounds"
            refused(body("", "TRUE", "a : ARRAY [1:2+1] OF INTEGER;")) shouldContain "integer literal"
        }

        "a huge declared array that is never filled allocates nothing" {
            val locals = "a : ARRAY [1:2000000000] OF INTEGER;"
            holds(functionLibrary(body("", "TRUE", locals))) shouldBe true
        }

        "a literal for a huge declared array hits the aggregate budget before any element is visited" {
            val locals = "a : ARRAY [1:2000000000] OF INTEGER := [1, 2, 3];"
            failure(functionLibrary(body("", "TRUE", locals))) shouldContain "maxAggregateSize"
        }

        "bounds whose size overflows are refused when the function is prepared" {
            val locals = "a : ARRAY [-9223372036854775808:9223372036854775807] OF INTEGER;"
            refused(body("", "TRUE", locals)) shouldContain "too large"
        }

        "a small step budget stops repeated array passing" {
            val take = fnDecl("take", "RETURN (TRUE);", params = "a : ARRAY [1:3] OF INTEGER")
            val loop = body("REPEAT i := 1 TO 1000; ok := take(a); END_REPEAT;", "ok", "$A ok : BOOLEAN;")
            val lib = functionLibrary(take, loop, limits = FunctionEvaluationLimits(maxSteps = 200))
            failure(lib) shouldContain "exceeds 200 steps"
        }

        "an array attribute value is read by a WHERE rule through the public factory" {
            val array = WhereRuleValue.ArrayValue.of(-1, listOf(intValue(4), intValue(5)))
            val lib = functionLibrary()
            ruleHolds("(SELF.a[-1] = 4) AND (HIBOUND(SELF.a) = 0) AND (SIZEOF(SELF.a) = 2)", mapOf("a" to array), lib)
                .shouldBe(true)
        }
    })
