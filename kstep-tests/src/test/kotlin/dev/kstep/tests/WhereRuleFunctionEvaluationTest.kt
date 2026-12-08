package dev.kstep.tests

import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.PreparationOutcome
import dev.kstep.express.validation.SchemaFunctionIntrinsicSet
import dev.kstep.express.validation.UnsupportedWhereExpressionException
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleSpec
import dev.kstep.express.validation.WhereRuleValidator
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

private fun fn(
    name: String,
    body: String,
    params: String = "x : INTEGER",
    result: String = "BOOLEAN",
    locals: String = "",
): String {
    val localBlock = if (locals.isEmpty()) "" else "LOCAL $locals END_LOCAL;\n"
    return "FUNCTION $name($params) : $result;\n$localBlock$body\nEND_FUNCTION;"
}

private fun evalError(
    text: String,
    attributes: Map<String, WhereRuleValue>,
    library: dev.kstep.express.validation.SchemaFunctionLibrary,
): String = shouldThrow<WhereRuleEvaluationException> { ruleHolds(text, attributes, library) }.message.orEmpty()

/** Evaluation of user-declared FUNCTIONs in WHERE rules (ADR-0127). */
class WhereRuleFunctionEvaluationTest :
    StringSpec({
        "a function verdict decides the rule, both ways" {
            val lib = functionLibrary(fn("is_pos", "RETURN (x > 0);"))
            ruleHolds("is_pos(SELF.n)", mapOf("n" to intValue(3)), lib) shouldBe true
            ruleHolds("is_pos(SELF.n)", mapOf("n" to intValue(-3)), lib) shouldBe false
            ruleHolds("NOT is_pos(SELF.n)", mapOf("n" to intValue(-3)), lib) shouldBe true
        }

        "IF/ELSE takes the right branch" {
            val lib =
                functionLibrary(
                    fn("pick", "IF x > 10 THEN RETURN (2); ELSE RETURN (1); END_IF;", result = "INTEGER"),
                )
            ruleHolds("pick(SELF.n) = 2", mapOf("n" to intValue(11)), lib) shouldBe true
            ruleHolds("pick(SELF.n) = 1", mapOf("n" to intValue(11)), lib) shouldBe false
            ruleHolds("pick(SELF.n) = 1", mapOf("n" to intValue(5)), lib) shouldBe true
        }

        "locals are assigned, then returned; an initializer may use a parameter" {
            val lib =
                functionLibrary(
                    fn(
                        "bump",
                        "IF x > 0 THEN base := 100; END_IF; RETURN (base + 0);",
                        result = "INTEGER",
                        locals = "base : INTEGER := x;",
                    ).replace("base + 0", "base"),
                )
            ruleHolds("bump(SELF.n) = 100", mapOf("n" to intValue(4)), lib) shouldBe true
            ruleHolds("bump(SELF.n) = -4", mapOf("n" to intValue(-4)), lib) shouldBe true
        }

        "nested calls f calling g" {
            val lib =
                functionLibrary(
                    fn("inner", "RETURN (x > 5);"),
                    fn("outer", "IF inner(x) THEN RETURN (TRUE); ELSE RETURN (FALSE); END_IF;"),
                )
            ruleHolds("outer(SELF.n)", mapOf("n" to intValue(9)), lib) shouldBe true
            ruleHolds("outer(SELF.n)", mapOf("n" to intValue(1)), lib) shouldBe false
        }

        "recursion that terminates via a boolean parameter" {
            val lib =
                functionLibrary(
                    fn(
                        "f",
                        "IF b THEN RETURN (f(FALSE)); ELSE RETURN (TRUE); END_IF;",
                        params = "b : BOOLEAN",
                    ),
                )
            ruleHolds("f(SELF.flag)", mapOf("flag" to WhereRuleValue.BooleanValue(true)), lib) shouldBe true
        }

        "INTEGER is accepted for a REAL and a NUMBER parameter" {
            val lib =
                functionLibrary(
                    fn("big", "RETURN (r > 1.5);", params = "r : REAL"),
                    fn("num", "RETURN (r > 1.5);", params = "r : NUMBER"),
                )
            ruleHolds("big(SELF.n)", mapOf("n" to intValue(2)), lib) shouldBe true
            ruleHolds("num(SELF.n)", mapOf("n" to intValue(2)), lib) shouldBe true
            ruleHolds("big(1)", emptyMap(), lib) shouldBe false
        }

        "unbounded recursion hits the call-depth limit, also on a small stack" {
            val lib = functionLibrary(fn("loop", "RETURN (loop(x));"))
            evalError("loop(SELF.n)", mapOf("n" to intValue(1)), lib) shouldContain "call depth"

            val small =
                functionLibrary(fn("loop", "RETURN (loop(x));"), limits = FunctionEvaluationLimits(maxCallDepth = 4))
            evalError("loop(SELF.n)", mapOf("n" to intValue(1)), small) shouldContain "call depth exceeds 4"

            var failure: Throwable? = null
            val thread =
                Thread(null, {
                    failure =
                        runCatching { ruleHolds("loop(SELF.n)", mapOf("n" to intValue(1)), lib) }.exceptionOrNull()
                }, "small-stack", 512L * 1024)
            thread.start()
            thread.join(60_000)
            (failure is WhereRuleEvaluationException) shouldBe true
        }

        "the step budget is exhausted into an exception, never into a verdict" {
            val body =
                (1..10).joinToString(" ") { "a := $it;" } + " RETURN (v > 0);"
            val lib =
                functionLibrary(
                    fn("work", body, params = "v : INTEGER", locals = "a : INTEGER := 0;"),
                    limits = FunctionEvaluationLimits(maxSteps = 50),
                )
            val items = intList(*LongArray(100) { it + 1L })
            val message =
                evalError("SIZEOF(QUERY(x <* SELF.items | work(x))) = 100", mapOf("items" to items), lib)
            message shouldContain "exceeds 50 steps"
        }

        "argument type mismatches name the argument and the parameter" {
            val lib =
                functionLibrary(
                    fn("takes_int", "RETURN (x > 0);"),
                    fn("takes_set", "RETURN (SIZEOF(QUERY(v <* s | v > 0)) > 0);", params = "s : SET OF INTEGER"),
                )
            evalError("takes_int(SELF.s)", mapOf("s" to WhereRuleValue.StringValue("a")), lib) shouldContain
                "argument 1 of 'takes_int' (x : INTEGER)"
            evalError("takes_set(SELF.l)", mapOf("l" to intList(1, 2)), lib) shouldContain "argument 1 of 'takes_set'"
            ruleHolds("takes_set(SELF.l)", mapOf("l" to intList(1, 2, kind = AggregateKind.SET)), lib) shouldBe true
            shouldThrow<WhereRuleEvaluationException> {
                ruleHolds("takes_int(SELF.u)", mapOf("u" to WhereRuleValue.Unset), lib)
            }
        }

        "return type mismatches and a missing RETURN are evaluation errors" {
            val lib =
                functionLibrary(
                    fn("wrong", "RETURN ('text');", result = "INTEGER"),
                    fn("none", "IF x > 0 THEN RETURN (TRUE); END_IF;"),
                )
            evalError("wrong(1) = 1", emptyMap(), lib) shouldContain "must return INTEGER"
            evalError("none(0)", emptyMap(), lib) shouldContain "ended without RETURN"
        }

        "an unassigned local and a non-boolean IF condition are evaluation errors" {
            val lib =
                functionLibrary(
                    fn("unset", "RETURN (v = 1);", locals = "v : INTEGER;"),
                    fn("badif", "IF x THEN RETURN (TRUE); END_IF; RETURN (FALSE);"),
                )
            evalError("unset(1)", emptyMap(), lib) shouldContain "never assigned"
            evalError("badif(1)", emptyMap(), lib) shouldContain "IF condition"
        }

        "parameters, locals and QUERY variables shadow attributes; a function name is not an attribute" {
            val lib =
                functionLibrary(
                    fn("g", "RETURN (count > 10);", params = "count : INTEGER"),
                    fn("h", "RETURN (level = 3);", locals = "level : INTEGER := 3;"),
                    fn("total", "RETURN (x > 0);"),
                    fn("inc", "RETURN (x > 1);"),
                )
            val attrs = mapOf("count" to intValue(5), "level" to intValue(99), "total" to intValue(7))
            ruleHolds("g(20)", attrs, lib) shouldBe true
            ruleHolds("g(SELF.count)", attrs, lib) shouldBe false
            ruleHolds("h(0)", attrs, lib) shouldBe true
            ruleHolds("(total(SELF.total)) AND (total = 7)", attrs, lib) shouldBe true
            val items = mapOf("items" to intList(1, 2, 3))
            ruleHolds("SIZEOF(QUERY(x <* SELF.items | inc(x))) = 2", items, lib) shouldBe true
        }

        "QUERY inside a function body over an aggregate parameter" {
            val lib =
                functionLibrary(
                    fn(
                        "positives",
                        "RETURN (SIZEOF(QUERY(v <* xs | v > 0)) = 2);",
                        params = "xs : LIST OF INTEGER",
                    ),
                )
            ruleHolds("positives(SELF.items)", mapOf("items" to intList(1, -2, 3)), lib) shouldBe true
            ruleHolds("positives(SELF.items)", mapOf("items" to intList(1, 2, 3)), lib) shouldBe false
        }

        "the QUERY iteration budget still applies inside a function" {
            val lib =
                functionLibrary(
                    fn("always", "RETURN (TRUE);"),
                    fn("scan", "RETURN (SIZEOF(QUERY(v <* xs | always(v))) > 0);", params = "xs : LIST OF INTEGER"),
                    limits = FunctionEvaluationLimits(maxSteps = 5),
                )
            val items = mapOf("items" to intList(*LongArray(20) { it.toLong() }))
            evalError("scan(SELF.items)", items, lib) shouldContain "steps"
        }

        "aggregate argument type checks are charged to the step budget" {
            val lib =
                functionLibrary(
                    fn("takes", "RETURN (TRUE);", params = "xs : LIST OF INTEGER"),
                    limits = FunctionEvaluationLimits(maxSteps = 50),
                )
            val items = mapOf("items" to intList(*LongArray(200) { it.toLong() }))
            evalError("takes(SELF.items)", items, lib) shouldContain "exceeds 50 steps"
        }

        "a body that fails to compile with a runtime error breaks the function on every build" {
            val lib =
                functionLibrary(
                    "FUNCTION huge(x : INTEGER) : BOOLEAN;\n  RETURN (x > 99999999999999999999);\nEND_FUNCTION;",
                )
            repeat(2) {
                shouldThrow<UnsupportedWhereExpressionException> { fnExpr("huge(SELF.n)", lib) }
            }
        }

        "a QUERY variable bound to an instance cannot be passed as an argument" {
            val lib = functionLibrary(fn("takes", "RETURN (TRUE);"))
            val owner = GNode("owner_e")
            val item = GNode("item").ref("base_item", "parent", owner)
            val role = "usedin_test.base_item.parent"
            val rule = WhereRuleSpec("WR1", "SIZEOF(QUERY(u <* USEDIN(SELF, '$role') | takes(u))) = 1")
            val report =
                shouldThrow<WhereRuleEvaluationException> {
                    WhereRuleValidator.validate("e", listOf(rule), emptyMap(), usedInContext(owner, item), lib)
                }
            report.message.orEmpty() shouldContain "bound to an instance"
        }

        "the graph path prepares and evaluates function rules" {
            val lib = functionLibrary(fn("is_pos", "RETURN (x > 0);"))
            val spec = WhereRuleSpec("WR1", "is_pos(SELF.n)")
            val outcome = WhereRuleValidator.prepareForInstanceGraph(spec, SchemaFunctionIntrinsicSet.NONE, lib)
            outcome as PreparationOutcome.Prepared
            outcome.rule.requiresInstanceGraph shouldBe false
            val owner = GNode("owner_e")
            val report =
                WhereRuleValidator.validatePrepared(
                    "e",
                    listOf(outcome.rule),
                    mapOf("n" to intValue(-1)),
                    usedInContext(owner),
                )
            report.violations.size shouldBe 1
        }

        "an unsupported function makes graph preparation report Unsupported, not fail later" {
            val lib = functionLibrary(fn("bad", "ESCAPE; RETURN (TRUE);"))
            val outcome =
                WhereRuleValidator.prepareForInstanceGraph(
                    WhereRuleSpec("WR1", "bad(SELF.n)"),
                    SchemaFunctionIntrinsicSet.NONE,
                    lib,
                )
            (outcome as PreparationOutcome.Unsupported).reason shouldContain "ESCAPE"
        }
    })
