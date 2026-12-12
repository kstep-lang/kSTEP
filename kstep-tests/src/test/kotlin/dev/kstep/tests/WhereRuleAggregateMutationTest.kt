package dev.kstep.tests

import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.SchemaFunctionLibrary
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private const val L = "l : LIST OF INTEGER := [10, 20, 30];"

private fun body(
    statements: String,
    check: String,
    locals: String = L,
): String = fnDecl("f", "$statements RETURN ($check);", locals = locals)

private fun holds(
    lib: SchemaFunctionLibrary,
    call: String = "f(SELF.n)",
) = ruleHolds(call, nAttr(1), lib)

private fun failure(
    lib: SchemaFunctionLibrary,
    call: String = "f(SELF.n)",
) = fnEvalError(call, nAttr(1), lib)

/** INSERT and REMOVE on LIST variables (ADR-0141). */
class WhereRuleAggregateMutationTest :
    StringSpec({
        "INSERT at the start, in the middle and at the end" {
            holds(functionLibrary(body("INSERT(l, 5, 0);", "(l[1] = 5) AND (l[2] = 10) AND (SIZEOF(l) = 4)"))) shouldBe
                true
            holds(
                functionLibrary(body("INSERT(l, 15, 1);", "(l[2] = 15) AND (l[3] = 20) AND (SIZEOF(l) = 4)")),
            ) shouldBe
                true
            holds(
                functionLibrary(body("INSERT(l, 99, 3);", "(l[4] = 99) AND (l[3] = 30) AND (SIZEOF(l) = 4)")),
            ) shouldBe
                true
        }

        "REMOVE first, middle and last" {
            holds(functionLibrary(body("REMOVE(l, 1);", "(l[1] = 20) AND (SIZEOF(l) = 2)"))) shouldBe true
            holds(functionLibrary(body("REMOVE(l, 2);", "(l[2] = 30) AND (SIZEOF(l) = 2)"))) shouldBe true
            holds(functionLibrary(body("REMOVE(l, 3);", "(l[2] = 20) AND (SIZEOF(l) = 2)"))) shouldBe true
        }

        "a list is built in a REPEAT loop and emptied again" {
            val build =
                body(
                    "REPEAT i := 1 TO 5; INSERT(l, i * i, SIZEOF(l)); END_REPEAT;",
                    "(SIZEOF(l) = 5) AND (l[3] = 9) AND (l[5] = 25)",
                    "l : LIST OF INTEGER := [];",
                )
            holds(functionLibrary(build)) shouldBe true
            val drain =
                body(
                    "REPEAT WHILE SIZEOF(l) > 0; REMOVE(l, 1); END_REPEAT;",
                    "SIZEOF(l) = 0",
                )
            holds(functionLibrary(drain)) shouldBe true
        }

        "a VAR parameter is mutated with copy-out visible to the caller" {
            val add = procDecl("add_one", "INSERT(v, 1, SIZEOF(v));", params = "VAR v : LIST OF INTEGER")
            val caller = body("add_one(l); add_one(l);", "(SIZEOF(l) = 5) AND (l[5] = 1)")
            holds(functionLibrary(add, caller)) shouldBe true
        }

        "values are copy-on-write: an alias is not changed" {
            val lib =
                functionLibrary(
                    body(
                        "b := l; INSERT(l, 1, 0); REMOVE(b, 1);",
                        "(SIZEOF(l) = 4) AND (SIZEOF(b) = 2) AND (b[1] = 20)",
                        "l : LIST OF INTEGER := [10, 20, 30]; b : LIST OF INTEGER;",
                    ),
                )
            holds(lib) shouldBe true
        }

        "positions out of range are errors" {
            failure(functionLibrary(body("INSERT(l, 1, -1);", "TRUE"))) shouldContain "outside 0..3"
            failure(functionLibrary(body("INSERT(l, 1, 4);", "TRUE"))) shouldContain "outside 0..3"
            failure(functionLibrary(body("REMOVE(l, 0);", "TRUE"))) shouldContain "outside 1..3"
            failure(functionLibrary(body("REMOVE(l, 4);", "TRUE"))) shouldContain "outside 1..3"
            failure(functionLibrary(body("REMOVE(l, 1);", "TRUE", "l : LIST OF INTEGER := [];"))) shouldContain
                "outside 1..0"
        }

        "a position that is not an INTEGER is an error" {
            failure(functionLibrary(body("INSERT(l, 1, 1.5);", "TRUE"))) shouldContain "must be an INTEGER"
        }

        "an element of the wrong type is an error" {
            failure(functionLibrary(body("INSERT(l, 'x', 0);", "TRUE"))) shouldContain "does not fit"
        }

        "an unset aggregate cannot be mutated" {
            failure(functionLibrary(body("INSERT(l, 1, 0);", "TRUE", "l : LIST OF INTEGER;"))) shouldContain "unset"
        }

        "growth beyond maxAggregateSize is an error" {
            val lib =
                functionLibrary(
                    body("INSERT(l, 1, 0);", "TRUE", "l : LIST OF INTEGER := [1, 2, 3];"),
                    limits = FunctionEvaluationLimits(maxAggregateSize = 3),
                )
            failure(lib) shouldContain "maxAggregateSize 3"
        }

        "INSERT loops are bounded by the step budget through the copy charge" {
            val lib =
                functionLibrary(
                    body(
                        "REPEAT i := 1 TO 500; INSERT(l, i, 0); END_REPEAT;",
                        "TRUE",
                        "l : LIST OF INTEGER := [];",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 2_000),
                )
            failure(lib) shouldContain "exceeds 2000 steps"
        }

        "a REPEAT loop of INSERT at maxAggregateSize ends with a limit error, never an out-of-memory".config(
            timeout = 60.seconds,
        ) {
            val lib =
                functionLibrary(
                    body(
                        "REPEAT i := 1 TO 1000000; INSERT(l, i, SIZEOF(l)); END_REPEAT;",
                        "TRUE",
                        "l : LIST OF INTEGER := [];",
                    ),
                    limits = FunctionEvaluationLimits(maxAggregateSize = 100),
                )
            failure(lib).let { (it.contains("maxAggregateSize 100") || it.contains("steps")) shouldBe true }
            val drain =
                functionLibrary(
                    body(
                        "REPEAT i := 1 TO 1000000; INSERT(l, i, 0); REMOVE(l, 1); END_REPEAT;",
                        "TRUE",
                        "l : LIST OF INTEGER := [1];",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 10_000),
                )
            failure(drain) shouldContain "exceeds 10000 steps"
        }

        "INSERT of a wrong-kind element into a VAR parameter is an error" {
            val add = procDecl("add_text", "INSERT(v, 'x', 0);", params = "VAR v : LIST OF INTEGER")
            failure(functionLibrary(add, body("add_text(l);", "TRUE"))) shouldContain "does not fit"
        }

        "two VAR parameters are copied out independently" {
            val both =
                procDecl(
                    "both",
                    "INSERT(a, 1, 0); INSERT(b, 2, 0); INSERT(b, 3, 0);",
                    params = "VAR a : LIST OF INTEGER; VAR b : LIST OF INTEGER",
                )
            val lib =
                functionLibrary(
                    both,
                    body(
                        "both(l, m);",
                        "(SIZEOF(l) = 4) AND (l[1] = 1) AND (SIZEOF(m) = 2) AND (m[1] = 3) AND (m[2] = 2)",
                        "l : LIST OF INTEGER := [10, 20, 30]; m : LIST OF INTEGER := [];",
                    ),
                )
            holds(lib) shouldBe true
        }

        "build-time misuse" {
            val params = "x : INTEGER"

            fun build(text: String) = fnUnsupported("f(SELF.n)", functionLibrary(text))
            build(fnDecl("f", "INSERT(x, x, 1); RETURN (TRUE);")) shouldContain "INSERT"
            build(body("INSERT(l[1], 1, 0);", "TRUE")) shouldContain "plain variable"
            build(body("INSERT((l), 1, 0);", "TRUE")) shouldContain "plain variable"
            build(body("INSERT(l, 1);", "TRUE")) shouldContain "expects 3 arguments"
            build(body("REMOVE(l, 1, 2);", "TRUE")) shouldContain "expects 2 arguments"
            build(body("INSERT(s, 1, 0);", "TRUE", "s : SET OF INTEGER;")) shouldContain "LIST"
            build(body("INSERT(s, 1, 0);", "TRUE", "s : BAG OF INTEGER;")) shouldContain "LIST"
            build(body("REPEAT i := 1 TO 2; INSERT(i, 1, 0); END_REPEAT;", "TRUE")) shouldContain "REPEAT variable"
            build(body("INSERT(l, 1, 0);", "TRUE", "n : INTEGER;")) shouldContain "must be a LOCAL"
            params shouldBe "x : INTEGER"
        }

        "a non-VAR parameter cannot be mutated" {
            val proc = procDecl("p", "REMOVE(v, 1);", params = "v : LIST OF INTEGER")
            val caller = body("p(l);", "TRUE")
            fnUnsupported("f(SELF.n)", functionLibrary(proc, caller)) shouldContain "REMOVE"
        }
    })
