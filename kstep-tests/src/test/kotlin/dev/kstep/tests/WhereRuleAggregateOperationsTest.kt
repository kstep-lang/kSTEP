package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.FunctionEvaluationLimits
import dev.kstep.express.validation.WhereRuleEvaluationException
import dev.kstep.express.validation.WhereRuleEvaluator
import dev.kstep.express.validation.WhereRuleExpressionBuilder
import dev.kstep.express.validation.WhereRuleValue
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlin.time.Duration.Companion.seconds

private val OPTS = WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true)

private fun limited(
    maxSteps: Int = FunctionEvaluationLimits.DEFAULT_MAX_STEPS,
    maxAggregateSize: Int = FunctionEvaluationLimits.DEFAULT_MAX_AGGREGATE_SIZE,
) = WhereRuleExpressionBuilder.BuildOptions(
    allowArithmetic = true,
    functions =
        functionLibrary(
            limits = FunctionEvaluationLimits(maxSteps = maxSteps, maxAggregateSize = maxAggregateSize),
        ),
)

private fun value(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): WhereRuleValue =
    WhereRuleEvaluator.evaluateToValue(
        WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options),
        attributes,
    )

private fun error(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
    options: WhereRuleExpressionBuilder.BuildOptions = OPTS,
): String = shouldThrow<WhereRuleEvaluationException> { value(text, attributes, options) }.message.orEmpty()

private fun truth(
    text: String,
    attributes: Map<String, WhereRuleValue> = emptyMap(),
): Boolean = (value(text, attributes) as WhereRuleValue.BooleanValue).value

private fun ints(
    kind: AggregateKind,
    vararg v: Long,
) = intList(*v, kind = kind)

private fun strs(
    kind: AggregateKind,
    vararg v: String,
) = WhereRuleValue.ValueAggregate.of(kind, v.map { WhereRuleValue.StringValue(it) })

private fun num(vararg v: Number) =
    v.map { if (it is Double) WhereRuleValue.RealValue(it) else WhereRuleValue.IntegerValue(it.toLong()) }

private fun shape(v: WhereRuleValue): Pair<AggregateKind, List<WhereRuleValue>> {
    val a = v as WhereRuleValue.ValueAggregate
    return a.kind to a.elements
}

private fun shape2(v: WhereRuleValue) = shape(v)

private fun expected(
    kind: AggregateKind,
    vararg v: Long,
) = kind to v.map { WhereRuleValue.IntegerValue(it) }

private val L = AggregateKind.LIST
private val B = AggregateKind.BAG
private val S = AggregateKind.SET

private fun bag(vararg v: Long) = ints(B, *v)

private fun set(vararg v: Long) = ints(S, *v)

private fun list(vararg v: Long) = ints(L, *v)

private fun at(vararg pairs: Pair<String, WhereRuleValue>) = mapOf(*pairs)

/** ADR-0146: `+ - *`, `<=`/`>=`, `IN`, HIINDEX/LOINDEX on BAG/SET/LIST values. */
class WhereRuleAggregateOperationsTest :
    StringSpec({
        "+ on LISTs appends in order" {
            val a = at("a" to list(1, 2), "b" to list(2, 3))
            shape(value("SELF.a + SELF.b", a)) shouldBe expected(L, 1, 2, 2, 3)
            shape(value("SELF.a + 9", a)) shouldBe expected(L, 1, 2, 9)
            shape(value("9 + SELF.a", a)) shouldBe expected(L, 9, 1, 2)
        }

        "+ on BAGs keeps duplicates, the left kind wins for BAG and SET" {
            val a = at("b" to bag(1, 1), "s" to set(1, 2))
            shape(value("SELF.b + SELF.b", a)) shouldBe expected(B, 1, 1, 1, 1)
            shape(value("SELF.b + SELF.s", a)) shouldBe expected(B, 1, 1, 1, 2)
            shape(value("SELF.s + SELF.b", a)) shouldBe expected(S, 1, 2)
            shape(value("SELF.s + SELF.s", a)) shouldBe expected(S, 1, 2)
            shape(value("SELF.b + 5", a)) shouldBe expected(B, 1, 1, 5)
            shape(value("5 + SELF.b", a)) shouldBe expected(B, 5, 1, 1)
        }

        "+ on a SET adds an element only when missing" {
            val a = at("s" to set(1, 2))
            shape(value("SELF.s + 2", a)) shouldBe expected(S, 1, 2)
            shape(value("SELF.s + 3", a)) shouldBe expected(S, 1, 2, 3)
            shape(value("3 + SELF.s", a)) shouldBe expected(S, 3, 1, 2)
        }

        "+ never mixes a LIST with a BAG or SET" {
            val a = at("l" to list(1), "b" to bag(1), "s" to set(1))
            error("SELF.l + SELF.b", a) shouldContain "LIST"
            error("SELF.s + SELF.l", a) shouldContain "LIST"
        }

        "- on BAGs removes one occurrence per right element" {
            val a = at("b" to bag(1, 1, 2, 3), "c" to bag(1, 3, 3), "s" to set(1, 2))
            shape(value("SELF.b - SELF.c", a)) shouldBe expected(B, 1, 2)
            shape(value("SELF.b - SELF.s", a)) shouldBe expected(B, 1, 3)
            shape(value("SELF.b - 1", a)) shouldBe expected(B, 1, 2, 3)
            shape(value("SELF.b - 9", a)) shouldBe expected(B, 1, 1, 2, 3)
        }

        "- on SETs removes every matching element" {
            val a = at("s" to set(1, 2, 3), "b" to bag(1, 1, 3))
            shape(value("SELF.s - SELF.b", a)) shouldBe expected(S, 2)
            shape(value("SELF.s - 2", a)) shouldBe expected(S, 1, 3)
            shape(value("SELF.s - SELF.s", a)) shouldBe expected(S)
        }

        "- rejects element minus aggregate and LISTs" {
            val a = at("s" to set(1), "l" to list(1))
            error("1 - SELF.s", a) shouldContain "element - aggregate"
            error("SELF.l - SELF.l", a) shouldContain "LIST"
            error("SELF.s - SELF.l", a) shouldContain "LIST"
            error("SELF.l - 1", a) shouldContain "LIST"
        }

        "* intersects: minimal multiplicity for BAG*BAG, SET otherwise" {
            val a = at("b" to bag(1, 1, 2, 2), "c" to bag(1, 2, 2, 2, 5), "s" to set(2, 1, 7))
            shape(value("SELF.b * SELF.c", a)) shouldBe expected(B, 1, 2, 2)
            shape(value("SELF.b * SELF.s", a)) shouldBe expected(S, 1, 2)
            shape(value("SELF.s * SELF.b", a)) shouldBe expected(S, 2, 1)
            shape(value("SELF.s * SELF.s", a)) shouldBe expected(S, 2, 1, 7)
        }

        "* rejects an element operand and LISTs" {
            val a = at("s" to set(1), "l" to list(1))
            error("SELF.s * 1", a) shouldContain "two aggregate operands"
            error("SELF.l * SELF.s", a) shouldContain "LIST"
        }

        "<= and >= are subset and superset" {
            val a = at("a" to set(1, 2), "b" to set(1, 2, 3), "x" to bag(1, 1), "y" to bag(1), "e" to set())
            truth("SELF.a <= SELF.b", a) shouldBe true
            truth("SELF.b <= SELF.a", a) shouldBe false
            truth("SELF.b >= SELF.a", a) shouldBe true
            truth("SELF.a >= SELF.b", a) shouldBe false
            truth("SELF.a <= SELF.a", a) shouldBe true
            truth("SELF.x <= SELF.y", a) shouldBe false
            truth("SELF.y <= SELF.x", a) shouldBe true
            truth("SELF.x >= SELF.y", a) shouldBe true
            truth("SELF.x <= SELF.b", a) shouldBe false
            truth("SELF.y <= SELF.b", a) shouldBe true
            truth("SELF.b >= SELF.x", a) shouldBe false
            truth("SELF.e <= SELF.a", a) shouldBe true
            truth("SELF.e >= SELF.a", a) shouldBe false
            truth("SELF.e <= SELF.e", a) shouldBe true
        }

        "<= and >= reject LISTs and non-aggregates; other comparisons give a precise message" {
            val a = at("l" to list(1), "s" to set(1))
            error("SELF.l <= SELF.l", a) shouldContain "LIST"
            error("SELF.s <= 1", a) shouldContain "two aggregate operands"
            error("SELF.s < SELF.s", a) shouldContain "'<' is not defined for aggregates"
            error("SELF.s > SELF.s", a) shouldContain "'>' is not defined for aggregates"
            error("SELF.s = SELF.s", a) shouldContain "aggregate '=' and '<>' are not supported"
            error("SELF.s <> SELF.s", a) shouldContain "'<>'"
        }

        "IN tests membership over any aggregate kind" {
            val a =
                at(
                    "l" to list(1, 2),
                    "s" to set(5),
                    "t" to strs(B, "a", "b"),
                    "r" to WhereRuleValue.ValueAggregate.of(L, num(1.0, 2.5)),
                    "e" to list(),
                )
            truth("1 IN SELF.l", a) shouldBe true
            truth("3 IN SELF.l", a) shouldBe false
            truth("5 IN SELF.s", a) shouldBe true
            truth("'b' IN SELF.t", a) shouldBe true
            truth("'c' IN SELF.t", a) shouldBe false
            truth("1 IN SELF.r", a) shouldBe true
            truth("2.5 IN SELF.r", a) shouldBe true
            truth("2 IN SELF.r", a) shouldBe false
            truth("1 IN SELF.e", a) shouldBe false
            truth("'x' IN SELF.e", a) shouldBe false
            truth("2 IN [1, 2, 3]", a) shouldBe true
            truth("SELF.f IN [SELF.f, SELF.f]", at("f" to WhereRuleValue.BooleanValue(true))) shouldBe true
        }

        "IN rejects sort conflicts, nested aggregates and non-aggregates" {
            val a = at("l" to list(1, 2), "n" to WhereRuleValue.IntegerValue(3))
            error("'a' IN SELF.l", a) shouldContain "STRING"
            error("[1] IN SELF.l", a) shouldContain "nested aggregates"
            error("1 IN SELF.n", a) shouldContain "requires an aggregate"
            error("1 IN [1, 'a']", a) shouldContain "NUMBER"
        }

        "HIINDEX and LOINDEX" {
            val a = at("l" to list(4, 5, 6), "b" to bag(1), "e" to set())
            value("HIINDEX(SELF.l)", a) shouldBe WhereRuleValue.IntegerValue(3)
            value("LOINDEX(SELF.l)", a) shouldBe WhereRuleValue.IntegerValue(1)
            value("HIINDEX(SELF.b)", a) shouldBe WhereRuleValue.IntegerValue(1)
            value("HIINDEX(SELF.e)", a) shouldBe WhereRuleValue.IntegerValue(0)
            value("LOINDEX(SELF.e)", a) shouldBe WhereRuleValue.IntegerValue(1)
            error("HIINDEX(SELF.n)", at("n" to WhereRuleValue.IntegerValue(1))) shouldContain "requires an aggregate"
        }

        "SIZEOF works over an aggregate expression" {
            val a = at("a" to bag(1, 2), "b" to bag(2, 3))
            value("SIZEOF(SELF.a + SELF.b)", a) shouldBe WhereRuleValue.IntegerValue(4)
            value("SIZEOF(SELF.a * SELF.b)", a) shouldBe WhereRuleValue.IntegerValue(1)
            value("SIZEOF(SELF.a - SELF.b)", a) shouldBe WhereRuleValue.IntegerValue(1)
            truth("SIZEOF(SELF.a * SELF.b) = 0", a) shouldBe false
        }

        "element equality promotes INTEGER and REAL and treats -0.0 as 0.0" {
            val a =
                at(
                    "s" to set(1),
                    "r" to WhereRuleValue.ValueAggregate.of(S, num(1.0)),
                    "z" to WhereRuleValue.ValueAggregate.of(S, num(0.0)),
                    "m" to WhereRuleValue.ValueAggregate.of(S, num(-0.0)),
                )
            val union = shape(value("SELF.s + SELF.r", a))
            union shouldBe expected(S, 1)
            shape(value("SELF.z + SELF.m", a)).second.size shouldBe 1
            truth("SELF.s <= SELF.r", a) shouldBe true
        }

        "INTEGER beyond 2^53 is refused next to REAL elements but exact among INTEGERs" {
            val big = 9007199254740993L
            val a =
                at(
                    "i" to set(big),
                    "j" to set(big - 1),
                    "r" to WhereRuleValue.ValueAggregate.of(S, num(1.0)),
                )
            error("SELF.i + SELF.r", a) shouldContain "2^53"
            shape(value("SELF.i + SELF.j", a)).second.size shouldBe 2
            truth("SELF.i <= SELF.j", a) shouldBe false
        }

        "literals adopt the kind of the other operand" {
            val a = at("s" to set(1, 2), "b" to bag(1))
            shape(value("SELF.s + [3]", a)) shouldBe expected(S, 1, 2, 3)
            shape(value("[3] + SELF.s", a)) shouldBe expected(S, 3, 1, 2)
            shape(value("SELF.b + [1, 1]", a)) shouldBe expected(B, 1, 1, 1)
            shape(value("SELF.s - [1]", a)) shouldBe expected(S, 2)
            truth("[1] <= SELF.s", a) shouldBe true
            truth("SELF.s >= [1, 2]", a) shouldBe true
            // a duplicate-carrying literal cannot become a SET
            error("SELF.s + [1, 1]", a) shouldContain "duplicate"
        }

        "two literals concatenate under + and stay literals; the other operators refuse them" {
            shape(value("[1, 2] + [2]")) shouldBe expected(L, 1, 2, 2)
            shape(value("[1] + 2")) shouldBe expected(L, 1, 2)
            error("[1] - [1]") shouldContain "two literals"
            error("[1] * [1]") shouldContain "two literals"
            error("[1] <= [1]") shouldContain "two literals"
            error("[1] - 1") shouldContain "two literals"
        }

        "+ with a STRING element reaches the aggregate operation, not string concatenation" {
            val a = at("t" to strs(B, "a"), "l" to strs(L, "a"), "s" to strs(S, "a"))
            val x = WhereRuleValue.StringValue("x")
            shape2(value("SELF.t + 'x'", a)) shouldBe (B to listOf(WhereRuleValue.StringValue("a"), x))
            shape2(value("'x' + SELF.t", a)) shouldBe (B to listOf(x, WhereRuleValue.StringValue("a")))
            shape2(value("SELF.l + 'x'", a)) shouldBe (L to listOf(WhereRuleValue.StringValue("a"), x))
            shape2(value("SELF.s + 'x'", a)) shouldBe (S to listOf(WhereRuleValue.StringValue("a"), x))
            shape2(value("['a'] + 'b'")) shouldBe
                (L to listOf(WhereRuleValue.StringValue("a"), WhereRuleValue.StringValue("b")))
            value("SIZEOF(SELF.t + 'x')", a) shouldBe WhereRuleValue.IntegerValue(2)
        }

        "operand and element errors" {
            val a = at("l" to list(1), "s" to set(1), "t" to strs(B, "a"), "u" to WhereRuleValue.Unset)
            error("SELF.s + 'x'", a) shouldContain "combines NUMBER and STRING"
            error("SELF.s + SELF.t", a) shouldContain "STRING"
            val withUnsetElement =
                at(
                    "x" to
                        WhereRuleValue.ValueAggregate.of(
                            B,
                            listOf(WhereRuleValue.IntegerValue(1), WhereRuleValue.Unset),
                        ),
                    "s" to set(1),
                )
            error("SELF.x + SELF.s", withUnsetElement) shouldContain "indeterminate"
            error("SELF.s + SELF.x", withUnsetElement) shouldContain "indeterminate"
            error("1 IN SELF.x", withUnsetElement) shouldContain "indeterminate"
            val duplicateSet = at("d" to WhereRuleValue.ValueAggregate.of(S, num(1, 1)), "s" to set(2))
            error("SELF.d + SELF.s", duplicateSet) shouldContain "duplicate"
        }

        "/ DIV MOD ** on aggregates give a clear error" {
            val a = at("s" to set(1))
            error("SELF.s / 2", a) shouldContain "not defined for aggregates"
            error("SELF.s DIV 2", a) shouldContain "not defined for aggregates"
            error("SELF.s MOD 2", a) shouldContain "not defined for aggregates"
            error("SELF.s ** 2", a) shouldContain "not defined for aggregates"
        }

        "empty aggregates work with every operator" {
            val a = at("e" to set(), "f" to bag(), "s" to set(1))
            shape(value("SELF.e + SELF.f", a)) shouldBe expected(S)
            shape(value("SELF.s - SELF.e", a)) shouldBe expected(S, 1)
            shape(value("SELF.e - SELF.s", a)) shouldBe expected(S)
            shape(value("SELF.e * SELF.s", a)) shouldBe expected(S)
            truth("SELF.e <= SELF.f", a) shouldBe true
        }

        "instance aggregates are refused by the operators but HIINDEX works" {
            val owner = GNode("owner_e")
            val item = GNode("item").ref("base_item", "parent", owner)
            val context = usedInContext(owner, item)
            val options =
                WhereRuleExpressionBuilder.BuildOptions(allowArithmetic = true, allowInstanceGraphFunctions = true)

            fun run(text: String) =
                WhereRuleEvaluator.evaluateToValue(
                    WhereRuleExpressionBuilder.build(ExpressParserFactory.parseExpression(text), options),
                    emptyMap(),
                    context,
                )

            fun fails(text: String) = shouldThrow<WhereRuleEvaluationException> { run(text) }.message.orEmpty()
            fails("USEDIN(SELF, '') + 1") shouldContain "instances"
            fails("USEDIN(SELF, '') - USEDIN(SELF, '')") shouldContain "instances"
            fails("USEDIN(SELF, '') * USEDIN(SELF, '')") shouldContain "instances"
            fails("USEDIN(SELF, '') <= USEDIN(SELF, '')") shouldContain "instances"
            fails("1 IN USEDIN(SELF, '')") shouldContain "instances"
            run("HIINDEX(USEDIN(SELF, ''))") shouldBe WhereRuleValue.IntegerValue(1)
        }

        "operators work inside functions over LOCAL and VAR parameters" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 10; acc := acc + (i MOD 4); END_REPEAT; RETURN (SIZEOF(acc));",
                        params = "x : INTEGER",
                        result = "INTEGER",
                        locals = "acc : SET OF INTEGER := [];",
                    ),
                    fnDecl(
                        "g",
                        "IF (xs <= ys) AND (1 IN xs) AND (HIINDEX(ys) = 3) THEN RETURN (TRUE); END_IF; RETURN (FALSE);",
                        params = "xs : SET OF INTEGER; ys : SET OF INTEGER",
                    ),
                    procDecl("grow", "v := v * w;", params = "VAR v : BAG OF INTEGER; w : BAG OF INTEGER"),
                    fnDecl(
                        "h",
                        "grow(b, c); RETURN (SIZEOF(b) = 2);",
                        locals = "b : BAG OF INTEGER := [1, 1, 2]; c : BAG OF INTEGER := [1, 2];",
                    ),
                )
            ruleHolds("f(SELF.n) = 4", nAttr(0), lib) shouldBe true
            ruleHolds("g(SELF.a, SELF.b)", at("a" to set(1, 2), "b" to set(1, 2, 3)), lib) shouldBe true
            ruleHolds("g(SELF.a, SELF.b)", at("a" to set(1, 9), "b" to set(1, 2, 3)), lib) shouldBe false
            ruleHolds("h(SELF.n)", nAttr(0), lib) shouldBe true
        }

        "assigning a BAG result to a LIST local is a boundary error" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "l := b + b; RETURN (TRUE);",
                        params = "b : BAG OF INTEGER",
                        locals = "l : LIST OF INTEGER;",
                    ),
                )
            fnEvalError("f(SELF.b)", at("b" to bag(1)), lib).isNotEmpty() shouldBe true
        }

        "a result above maxAggregateSize is refused before it is built" {
            val big = ints(L, *LongArray(60) { it.toLong() })
            val opts = limited(maxAggregateSize = 100)
            error("SELF.a + SELF.a", at("a" to big), opts) shouldContain "maxAggregateSize 100"
            val sets = ints(S, *LongArray(60) { it.toLong() })
            val other = ints(S, *LongArray(60) { it.toLong() + 100 })
            error("SELF.a + SELF.b", at("a" to sets, "b" to other), opts) shouldContain "maxAggregateSize 100"
            shape(value("SELF.a + SELF.a", at("a" to sets), opts)).second.size shouldBe 60
        }

        "a doubling loop ends with a limit error, never an out-of-memory".config(timeout = 60.seconds) {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 1000; l := l + l; END_REPEAT; RETURN (TRUE);",
                        locals = "l : LIST OF INTEGER := [1];",
                    ),
                )
            fnEvalError("f(SELF.n)", nAttr(0), lib).let {
                (it.contains("maxAggregateSize") || it.contains("steps")) shouldBe true
            }
        }

        "a growth loop is bounded by maxSteps".config(timeout = 60.seconds) {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 1000000; acc := acc + i; END_REPEAT; RETURN (TRUE);",
                        locals = "acc : SET OF INTEGER := [];",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 5_000),
                )
            fnEvalError("f(SELF.n)", nAttr(0), lib) shouldContain "steps"
        }

        "work is charged before hashing: a large intersection with a tiny budget is refused".config(
            timeout = 60.seconds,
        ) {
            val left = ints(B, *LongArray(200_000) { it.toLong() })
            val right = ints(B, *LongArray(200_000) { it.toLong() })
            val opts = limited(maxSteps = 100)
            error("SELF.a * SELF.b", at("a" to left, "b" to right), opts) shouldContain "steps"
            error("SELF.a <= SELF.b", at("a" to left, "b" to right), opts) shouldContain "steps"
            error("1 IN SELF.a", at("a" to left), opts) shouldContain "steps"
        }

        "large operands are processed in linear time".config(timeout = 60.seconds) {
            val left = ints(B, *LongArray(100_000) { it.toLong() })
            val right = ints(B, *LongArray(100_000) { (it + 50_000).toLong() })
            val opts = limited(maxSteps = 1_000_000, maxAggregateSize = 1_000_000)
            (shape(value("SELF.a * SELF.b", at("a" to left, "b" to right), opts)).second.size) shouldBe 50_000
            (shape(value("SELF.a - SELF.b", at("a" to left, "b" to right), opts)).second.size) shouldBe 50_000
        }

        "long string elements are clipped in messages" {
            val long = "x".repeat(5_000)
            val a = at("s" to strs(S, long), "n" to set(1))
            (error("SELF.s + SELF.n", a).length < 1_000) shouldBe true
        }
    })
