package dev.kstep.tests

import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.PreparationOutcome
import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleSpec
import dev.kstep.express.validation.WhereRuleValidator
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private const val BOOL_LOCALS = "found : BOOLEAN := FALSE;"

private fun repeatFn(
    body: String,
    locals: String = BOOL_LOCALS,
    name: String = "f",
): String = fnDecl(name, body, locals = locals)

private fun holds(
    lib: dev.kstep.express.validation.SchemaFunctionLibrary,
    n: Long,
): Boolean = ruleHolds("f(SELF.n)", nAttr(n), lib)

private fun buildError(
    body: String,
    locals: String = BOOL_LOCALS,
): String = fnUnsupported("f(SELF.n)", functionLibrary(repeatFn(body, locals)))

/** REPEAT / ESCAPE / SKIP / CASE in user FUNCTIONs (ADR-0128). */
class WhereRuleRepeatCaseTest :
    StringSpec({
        "an increment REPEAT visits every value of its range" {
            val lib =
                functionLibrary(
                    repeatFn("REPEAT i := 1 TO 5; IF i = x THEN found := TRUE; END_IF; END_REPEAT; RETURN (found);"),
                )
            holds(lib, 3) shouldBe true
            holds(lib, 5) shouldBe true
            holds(lib, 9) shouldBe false
        }

        "BY steps the variable and a negative increment counts down" {
            val up =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 1 TO 9 BY 2; IF i = x THEN found := TRUE; END_IF; END_REPEAT; RETURN (found);",
                    ),
                )
            holds(up, 5) shouldBe true
            holds(up, 4) shouldBe false
            val down =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 5 TO 1 BY -1; IF i = x THEN found := TRUE; END_IF; END_REPEAT; RETURN (found);",
                    ),
                )
            holds(down, 2) shouldBe true
            holds(down, 7) shouldBe false
        }

        "an empty range runs the body zero times" {
            val lib = functionLibrary(repeatFn("REPEAT i := 5 TO 1; found := TRUE; END_REPEAT; RETURN (found);"))
            holds(lib, 1) shouldBe false
        }

        "a bound may come from SIZEOF of an aggregate parameter" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "g",
                        "REPEAT i := 1 TO SIZEOF(QUERY(e <* xs | TRUE)); IF i = 3 THEN found := TRUE; END_IF; END_REPEAT; RETURN (found);",
                        params = "xs : LIST OF INTEGER",
                        locals = BOOL_LOCALS,
                    ),
                )
            ruleHolds("g(SELF.l)", mapOf("l" to intList(1, 2, 3)), lib) shouldBe true
            ruleHolds("g(SELF.l)", mapOf("l" to intList(1, 2)), lib) shouldBe false
        }

        "WHILE is checked before every iteration, UNTIL after it" {
            val whileFirst =
                functionLibrary(
                    repeatFn(
                        "REPEAT WHILE go; go := FALSE; hits := TRUE; END_REPEAT; RETURN (hits);",
                        locals = "go : BOOLEAN := TRUE; hits : BOOLEAN := FALSE;",
                    ),
                )
            holds(whileFirst, 1) shouldBe true
            val neverRuns =
                functionLibrary(
                    repeatFn(
                        "REPEAT WHILE go; hits := TRUE; END_REPEAT; RETURN (hits);",
                        locals = "go : BOOLEAN := FALSE; hits : BOOLEAN := FALSE;",
                    ),
                )
            holds(neverRuns, 1) shouldBe false
            val onceOnly =
                functionLibrary(
                    repeatFn(
                        "REPEAT UNTIL TRUE; IF seen THEN twice := TRUE; END_IF; seen := TRUE; END_REPEAT; RETURN (NOT twice);",
                        locals = "seen : BOOLEAN := FALSE; twice : BOOLEAN := FALSE;",
                    ),
                )
            holds(onceOnly, 1) shouldBe true
        }

        "increment, WHILE and UNTIL combine in the order bound-check, WHILE, body, UNTIL" {
            val locals = "last : INTEGER;"
            val untilStops =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 1 TO 10 WHILE i < 4 UNTIL i = 2; last := i; END_REPEAT; RETURN (last = 2);",
                        locals,
                    ),
                )
            holds(untilStops, 1) shouldBe true
            val whileStops =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 1 TO 10 WHILE i < 2 UNTIL i = 5; last := i; END_REPEAT; RETURN (last = 1);",
                        locals,
                    ),
                )
            holds(whileStops, 1) shouldBe true
        }

        "RETURN inside a loop leaves the function" {
            val lib =
                functionLibrary(
                    repeatFn("REPEAT i := 1 TO 5; IF i = x THEN RETURN (TRUE); END_IF; END_REPEAT; RETURN (FALSE);"),
                )
            holds(lib, 4) shouldBe true
            holds(lib, 8) shouldBe false
        }

        "ESCAPE leaves the loop without evaluating UNTIL, SKIP does evaluate it" {
            val locals = "never_set : BOOLEAN;"
            val escape = functionLibrary(repeatFn("REPEAT UNTIL never_set; ESCAPE; END_REPEAT; RETURN (TRUE);", locals))
            holds(escape, 1) shouldBe true
            val skip = functionLibrary(repeatFn("REPEAT UNTIL never_set; SKIP; END_REPEAT; RETURN (TRUE);", locals))
            fnEvalError("f(SELF.n)", nAttr(1), skip) shouldContain "never assigned"
        }

        "SKIP skips the rest of the body" {
            val lib =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 1 TO 3; IF i = 2 THEN SKIP; END_IF; " +
                            "IF i = 2 THEN found := TRUE; END_IF; END_REPEAT; " +
                            "RETURN (found);",
                    ),
                )
            holds(lib, 1) shouldBe false
        }

        "ESCAPE of a nested loop leaves only the inner one" {
            val lib =
                functionLibrary(
                    repeatFn(
                        """
                        REPEAT i := 1 TO 3;
                          REPEAT j := 1 TO 3;
                            IF j = 1 THEN ESCAPE; END_IF;
                            leaked := TRUE;
                          END_REPEAT;
                          IF i = 3 THEN reached := TRUE; END_IF;
                        END_REPEAT;
                        RETURN (reached AND NOT leaked);
                        """.trimIndent(),
                        locals = "reached : BOOLEAN := FALSE; leaked : BOOLEAN := FALSE;",
                    ),
                )
            holds(lib, 1) shouldBe true
        }

        "ESCAPE inside a CASE inside a REPEAT leaves the loop" {
            val lib =
                functionLibrary(
                    repeatFn(
                        "REPEAT i := 1 TO 5; CASE i OF 2 : ESCAPE; OTHERWISE : last := i; END_CASE; END_REPEAT; RETURN (last = 1);",
                        locals = "last : INTEGER;",
                    ),
                )
            holds(lib, 1) shouldBe true
        }

        "REPEAT build errors: read-only variable, collisions, scope, stray ESCAPE/SKIP" {
            buildError("REPEAT i := 1 TO 3; i := 2; END_REPEAT; RETURN (TRUE);") shouldContain "read-only"
            buildError("REPEAT found := 1 TO 3; ; END_REPEAT; RETURN (TRUE);") shouldContain "collides"
            buildError("REPEAT x := 1 TO 3; ; END_REPEAT; RETURN (TRUE);") shouldContain "collides"
            buildError("REPEAT i := 1 TO 3; REPEAT i := 1 TO 2; ; END_REPEAT; END_REPEAT; RETURN (TRUE);") shouldContain
                "collides"
            buildError("REPEAT i := 1 TO 3; ; END_REPEAT; RETURN (i = 1);") shouldContain "unknown identifier 'i'"
            buildError("ESCAPE; RETURN (TRUE);") shouldContain "ESCAPE outside a REPEAT"
            buildError("SKIP; RETURN (TRUE);") shouldContain "SKIP outside a REPEAT"
            buildError("ALIAS a FOR found; ; END_ALIAS; RETURN (TRUE);") shouldContain "ALIAS"
        }

        "REPEAT evaluation errors: zero increment, REAL bound, non-boolean WHILE/UNTIL" {
            fun err(body: String) = fnEvalError("f(SELF.n)", nAttr(1), functionLibrary(repeatFn(body)))
            err("REPEAT i := 1 TO 3 BY 0; ; END_REPEAT; RETURN (TRUE);") shouldContain "increment must not be 0"
            err("REPEAT i := 1 TO 2.5; ; END_REPEAT; RETURN (TRUE);") shouldContain "must be an INTEGER"
            err("REPEAT WHILE x; ; END_REPEAT; RETURN (TRUE);") shouldContain "WHILE condition must be boolean"
            err("REPEAT UNTIL x; ; END_REPEAT; RETURN (TRUE);") shouldContain "UNTIL condition must be boolean"
        }

        "endless loops end in a budget error, never in a verdict or a hang".config(timeout = 30.seconds) {
            fun err(
                body: String,
                limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
            ) = fnEvalError("f(SELF.n)", nAttr(1), functionLibrary(repeatFn(body), limits = limits))
            err("REPEAT WHILE TRUE; ; END_REPEAT; RETURN (TRUE);") shouldContain "exceeds"
            err(
                "REPEAT WHILE TRUE; ; END_REPEAT; RETURN (TRUE);",
                FunctionEvaluationLimits(maxSteps = 50),
            ) shouldContain
                "exceeds 50 steps"
            err("REPEAT; ; END_REPEAT; RETURN (TRUE);") shouldContain "exceeds"
            err("REPEAT i := 1 TO 9223372036854775807; ; END_REPEAT; RETURN (TRUE);") shouldContain "exceeds"
            err(
                "REPEAT a := 1 TO 1000; REPEAT b := 1 TO 1000; REPEAT c := 1 TO 1000; ; " +
                    "END_REPEAT; END_REPEAT; END_REPEAT; " +
                    "RETURN (TRUE);",
            ) shouldContain "exceeds"
        }

        "the Long boundaries end the loop exactly, without overflow" {
            fun iterations(
                range: String,
                verdict: String,
            ): Boolean {
                // Iteration 1 sets `first`, iteration 2 sets `second`, iteration 3 would set `third`.
                val body =
                    "REPEAT i := $range; IF second THEN third := TRUE; END_IF; IF first THEN second := TRUE; END_IF; " +
                        "first := TRUE; END_REPEAT; RETURN ($verdict);"
                val locals = "first : BOOLEAN := FALSE; second : BOOLEAN := FALSE; third : BOOLEAN := FALSE;"
                return holds(functionLibrary(repeatFn(body, locals)), 1)
            }
            val exactlyTwo = "second AND NOT third"
            val exactlyOne = "first AND NOT second"
            iterations("9223372036854775806 TO 9223372036854775807", exactlyTwo) shouldBe true
            iterations("1 TO 9223372036854775807 BY 9223372036854775807", exactlyOne) shouldBe true
            iterations("-1 TO 9223372036854775807 BY 9223372036854775807", exactlyTwo) shouldBe true
            iterations("-9223372036854775807 TO -9223372036854775807 BY -9223372036854775807", exactlyOne) shouldBe true
            iterations("-9223372036854775806 TO -9223372036854775807 BY -1", exactlyTwo) shouldBe true
        }

        "every iteration is charged to the step budget" {
            val body = "REPEAT i := 1 TO @@; ; END_REPEAT; RETURN (TRUE);"
            val limits = FunctionEvaluationLimits(maxSteps = 60)
            holds(functionLibrary(repeatFn(body.replace("@@", "10")), limits = limits), 1) shouldBe true
            fnEvalError(
                "f(SELF.n)",
                nAttr(1),
                functionLibrary(repeatFn(body.replace("@@", "1000")), limits = limits),
            ) shouldContain
                "exceeds 60 steps"
        }

        "a budget error from a loop propagates through graph preparation, it is not a violation" {
            val lib = functionLibrary(repeatFn("REPEAT; ; END_REPEAT; RETURN (TRUE);"))
            val outcome =
                WhereRuleValidator.prepareForInstanceGraph(
                    WhereRuleSpec("WR1", "f(SELF.n)"),
                    SchemaFunctionIntrinsicSet.NONE,
                    lib,
                )
            (outcome is PreparationOutcome.Prepared) shouldBe true
            shouldThrow<WhereRuleEvaluationException> { ruleHolds("f(SELF.n)", nAttr(1), lib) }
        }

        "CASE picks the matching action, several labels per action, first match wins" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "c",
                        "CASE x OF 1 : r := 10; 2, 3 : r := 20; 2 : r := 99; OTHERWISE : r := 0; END_CASE; RETURN (r);",
                        result = "INTEGER",
                        locals = "r : INTEGER;",
                    ),
                )

            fun value(n: Long) = ruleHolds("c(SELF.n) = 10", nAttr(n), lib)
            value(1) shouldBe true
            ruleHolds("c(SELF.n) = 20", nAttr(2), lib) shouldBe true
            ruleHolds("c(SELF.n) = 20", nAttr(3), lib) shouldBe true
            ruleHolds("c(SELF.n) = 0", nAttr(7), lib) shouldBe true
        }

        "CASE without a match and without OTHERWISE does nothing" {
            val lib =
                functionLibrary(
                    fnDecl("c", "CASE x OF 1 : r := TRUE; END_CASE; RETURN (NOT r);", locals = "r : BOOLEAN := FALSE;"),
                )
            ruleHolds("c(SELF.n)", nAttr(5), lib) shouldBe true
            ruleHolds("c(SELF.n)", nAttr(1), lib) shouldBe false
        }

        "CASE compares STRING, BOOLEAN and mixed INTEGER/REAL selectors" {
            val str =
                functionLibrary(
                    fnDecl(
                        "s",
                        "CASE t OF 'a' : RETURN (TRUE); OTHERWISE : RETURN (FALSE); END_CASE;",
                        params = "t : STRING",
                    ),
                )
            ruleHolds("s('a')", emptyMap(), str) shouldBe true
            ruleHolds("s('b')", emptyMap(), str) shouldBe false
            val bool =
                functionLibrary(
                    fnDecl(
                        "b",
                        "CASE v OF TRUE : RETURN (TRUE); OTHERWISE : RETURN (FALSE); END_CASE;",
                        params = "v : BOOLEAN",
                    ),
                )
            ruleHolds("b(TRUE)", emptyMap(), bool) shouldBe true
            ruleHolds("b(FALSE)", emptyMap(), bool) shouldBe false
            val mixed =
                functionLibrary(
                    fnDecl("m", "CASE x OF 2.0 : RETURN (TRUE); OTHERWISE : RETURN (FALSE); END_CASE;"),
                )
            ruleHolds("m(SELF.n)", nAttr(2), mixed) shouldBe true
        }

        "CASE labels are evaluated lazily" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "c",
                        "CASE x OF 1 : RETURN (TRUE); never_set : RETURN (FALSE); END_CASE; RETURN (FALSE);",
                        locals = "never_set : INTEGER;",
                    ),
                )
            ruleHolds("c(SELF.n)", nAttr(1), lib) shouldBe true
            fnEvalError("c(SELF.n)", nAttr(2), lib) shouldContain "never assigned"
        }

        "CASE with incomparable kinds is an evaluation error" {
            val lib =
                functionLibrary(fnDecl("c", "CASE x OF 'a' : RETURN (TRUE); END_CASE; RETURN (FALSE);"))
            fnEvalError("c(SELF.n)", nAttr(1), lib) shouldContain "cannot compare"
            val agg =
                functionLibrary(
                    fnDecl(
                        "a",
                        "CASE xs OF 1 : RETURN (TRUE); END_CASE; RETURN (FALSE);",
                        params = "xs : LIST OF INTEGER",
                    ),
                )
            fnEvalError("a(SELF.l)", mapOf("l" to intList(1)), agg) shouldContain "cannot compare"
        }

        "many CASE labels inside a loop run into the step budget" {
            val labels = (1..40).joinToString(", ")
            val lib =
                functionLibrary(
                    repeatFn("REPEAT i := 1 TO 1000; CASE 0 OF $labels : ; END_CASE; END_REPEAT; RETURN (TRUE);"),
                    limits = FunctionEvaluationLimits(maxSteps = 5_000),
                )
            fnEvalError("f(SELF.n)", nAttr(1), lib) shouldContain "exceeds 5000 steps"
        }
    })
