package dev.kstep.tests

import dev.kstep.express.ExpressParserFactory
import dev.kstep.express.codegen.CodeGenException
import dev.kstep.express.codegen.CodeGenOptions
import dev.kstep.express.codegen.DerivedAttributeMode
import dev.kstep.express.codegen.ExpressKotlinCodeGenerator
import dev.kstep.express.semantic.ExpressSemanticModelBuilder
import dev.kstep.express.validation.AggregateKind
import dev.kstep.express.validation.DerivedAttributeEvaluator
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
private val PLAIN = WhereRuleExpressionBuilder.BuildOptions()

private fun limited(maxSteps: Int) =
    WhereRuleExpressionBuilder.BuildOptions(
        allowArithmetic = true,
        functions = functionLibrary(limits = FunctionEvaluationLimits(maxSteps = maxSteps)),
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

private val L = AggregateKind.LIST
private val B = AggregateKind.BAG
private val S = AggregateKind.SET

private fun ints(
    kind: AggregateKind,
    vararg v: Long,
) = intList(*v, kind = kind)

private fun mixed(
    kind: AggregateKind,
    vararg v: Number,
) = WhereRuleValue.ValueAggregate.of(
    kind,
    v.map { if (it is Double) WhereRuleValue.RealValue(it) else WhereRuleValue.IntegerValue(it.toLong()) },
)

private fun strs(
    kind: AggregateKind,
    vararg v: String,
) = WhereRuleValue.ValueAggregate.of(kind, v.map { WhereRuleValue.StringValue(it) })

private fun at(vararg pairs: Pair<String, WhereRuleValue>) = mapOf(*pairs)

/** ADR-0151: `=`/`<>` value equality of LIST/BAG/SET values. */
class WhereRuleAggregateEqualityTest :
    StringSpec({
        "equal LIST, BAG and SET values are equal, <> negates" {
            val a = at("a" to ints(L, 1, 2, 3), "b" to ints(L, 1, 2, 3))
            truth("SELF.a = SELF.b", a) shouldBe true
            truth("SELF.a <> SELF.b", a) shouldBe false
            val bags = at("a" to ints(B, 1, 1, 2), "b" to ints(B, 1, 2, 1))
            truth("SELF.a = SELF.b", bags) shouldBe true
            truth("SELF.a <> SELF.b", bags) shouldBe false
            val sets = at("a" to ints(S, 1, 2), "b" to ints(S, 2, 1))
            truth("SELF.a = SELF.b", sets) shouldBe true
            truth("SELF.a <> SELF.b", sets) shouldBe false
        }

        "empty aggregates are equal to each other" {
            for (k in listOf(L, B, S)) {
                val a = at("a" to ints(k), "b" to ints(k))
                truth("SELF.a = SELF.b", a) shouldBe true
                truth("SELF.a <> SELF.b", a) shouldBe false
            }
        }

        "strings and booleans compare by value" {
            val s = at("a" to strs(L, "x", "y"), "b" to strs(L, "x", "y"), "c" to strs(L, "y", "x"))
            truth("SELF.a = SELF.b", s) shouldBe true
            truth("SELF.a = SELF.c", s) shouldBe false
            truth("SELF.a <> SELF.c", s) shouldBe true
            val bool =
                WhereRuleValue.ValueAggregate.of(
                    B,
                    listOf(WhereRuleValue.BooleanValue(true), WhereRuleValue.BooleanValue(false)),
                )
            val flipped =
                WhereRuleValue.ValueAggregate.of(
                    B,
                    listOf(WhereRuleValue.BooleanValue(false), WhereRuleValue.BooleanValue(true)),
                )
            truth("SELF.a = SELF.b", at("a" to bool, "b" to flipped)) shouldBe true
        }

        "a LIST is ordered, a BAG counts multiplicity" {
            truth("SELF.a = SELF.b", at("a" to ints(L, 1, 2), "b" to ints(L, 2, 1))) shouldBe false
            truth("SELF.a <> SELF.b", at("a" to ints(L, 1, 2), "b" to ints(L, 2, 1))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to ints(B, 1, 1, 2), "b" to ints(B, 1, 2, 2))) shouldBe false
            truth("SELF.a = SELF.b", at("a" to ints(B, 1, 1), "b" to ints(B, 1))) shouldBe false
            truth("SELF.a = SELF.b", at("a" to ints(L, 1, 2), "b" to ints(L, 1, 2, 3))) shouldBe false
        }

        "a BAG may be compared with a SET" {
            truth("SELF.a = SELF.b", at("a" to ints(B, 1, 2), "b" to ints(S, 1, 2))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to ints(S, 1, 2), "b" to ints(B, 2, 1))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to ints(B, 1, 1), "b" to ints(S, 1))) shouldBe false
            truth("SELF.a <> SELF.b", at("a" to ints(B, 1, 1), "b" to ints(S, 1))) shouldBe true
        }

        "A = B is the same as A <= B and A >= B" {
            val samples =
                listOf(
                    ints(B),
                    ints(B, 1),
                    ints(B, 1, 1),
                    ints(B, 1, 2),
                    ints(S, 1, 2),
                    ints(S, 2),
                    ints(B, 2, 1, 1),
                )
            for (x in samples) {
                for (y in samples) {
                    val a = at("a" to x, "b" to y)
                    val both = truth("SELF.a <= SELF.b", a) && truth("SELF.a >= SELF.b", a)
                    truth("SELF.a = SELF.b", a) shouldBe both
                }
            }
        }

        "a literal adopts the kind of the other operand" {
            val a = at("l" to ints(L, 1, 2), "s" to ints(S, 1, 2), "b" to ints(B, 1, 1))
            truth("SELF.l = [1, 2]", a) shouldBe true
            truth("SELF.l = [2, 1]", a) shouldBe false
            truth("[1, 2] = SELF.l", a) shouldBe true
            truth("SELF.s = [2, 1]", a) shouldBe true
            truth("SELF.b = [1, 1]", a) shouldBe true
            truth("SELF.b <> [1]", a) shouldBe true
            error("SELF.s = [1, 1]", a) shouldContain "duplicate elements"
        }

        "two literals have no determinable kind" {
            error("[1] = [1]") shouldContain "kind of two literals"
            error("[1] <> [2]") shouldContain "kind of two literals"
        }

        "INTEGER and REAL elements compare by promotion" {
            truth("SELF.a = SELF.b", at("a" to mixed(L, 1), "b" to mixed(L, 1.0))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to mixed(B, 1, 2.0), "b" to mixed(B, 2, 1.0))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to mixed(L, -0.0), "b" to mixed(L, 0.0))) shouldBe true
            truth("SELF.a = SELF.b", at("a" to mixed(L, 1), "b" to mixed(L, 1.5))) shouldBe false
        }

        "INTEGER beyond 2^53 is refused next to REAL but exact on its own" {
            val big = (1L shl 53) + 1
            error("SELF.a = SELF.b", at("a" to mixed(L, big), "b" to mixed(L, 1.0))) shouldContain "beyond 2^53"
            val a = at("a" to ints(L, big), "b" to ints(L, 1L shl 53))
            truth("SELF.a <> SELF.b", a) shouldBe true
            truth("SELF.a = SELF.a", a) shouldBe true
        }

        "an unset element is an error, also when the lengths differ" {
            val unset = WhereRuleValue.Unset
            val withUnset = WhereRuleValue.ValueAggregate.of(L, listOf(unset))
            for (k in listOf(L, B, S)) {
                val u = WhereRuleValue.ValueAggregate.of(k, listOf(unset))
                error("SELF.a = SELF.b", at("a" to u, "b" to ints(k, 1, 2))) shouldContain "indeterminate (?) element"
                error("SELF.a <> SELF.b", at("a" to u, "b" to ints(k, 1))) shouldContain "indeterminate (?) element"
            }
            error("SELF.a = SELF.b", at("a" to withUnset, "b" to withUnset)) shouldContain "indeterminate (?) element"
        }

        "an unset operand is an error" {
            error("SELF.a = SELF.b", at("a" to WhereRuleValue.Unset, "b" to ints(L, 1))) shouldContain "Unset"
            error("SELF.b <> SELF.a", at("a" to WhereRuleValue.Unset, "b" to ints(L, 1))) shouldContain "Unset"
        }

        "unsupported combinations are refused with a precise message" {
            val a = at("l" to ints(L, 1), "b" to ints(B, 1), "s" to ints(S, 1), "n" to WhereRuleValue.IntegerValue(1))
            error("SELF.l = SELF.b", a) shouldContain "cannot compare a LIST with a BAG/SET"
            error("SELF.s <> SELF.l", a) shouldContain "cannot compare a LIST with a BAG/SET"
            error("SELF.l = SELF.n", a) shouldContain "two aggregate operands"
            error("SELF.n = SELF.l", a) shouldContain "two aggregate operands"
            error("SELF.b <> 1", a) shouldContain "two aggregate operands"
            error("SELF.a = SELF.b", at("a" to strs(L, "x"), "b" to ints(L, 1))) shouldContain "combines"
        }

        "ARRAY values stay refused" {
            val arr = WhereRuleValue.ArrayValue.of(1, listOf(intValue(1)))
            val a = at("a" to arr, "b" to arr, "l" to ints(L, 1))
            error("SELF.a = SELF.b", a) shouldContain "not defined for ARRAY values"
            error("SELF.a <> SELF.b", a) shouldContain "not defined for ARRAY values"
            error("SELF.a = SELF.l", a) shouldContain "not defined for ARRAY values"
            error("SELF.l = SELF.a", a) shouldContain "not defined for ARRAY values"
        }

        "< and > stay refused with the updated message" {
            val a = at("s" to ints(S, 1))
            error("SELF.s < SELF.s", a) shouldContain "'<' is not defined for aggregates"
            error("SELF.s > SELF.s", a) shouldContain "'>' is not defined for aggregates"
            error("SELF.s < SELF.s", a) shouldContain "ADR-0151"
        }

        "without allowArithmetic the old message stays" {
            val a = at("a" to ints(S, 1), "b" to ints(S, 1))
            error("SELF.a = SELF.b", a, PLAIN) shouldContain "use SIZEOF()"
            error("SELF.a <> SELF.b", a, PLAIN) shouldContain "use SIZEOF()"
        }

        "work is charged as 1 + n + m before any hashing" {
            val a = at("a" to ints(B, *LongArray(60) { it.toLong() }), "b" to ints(B, *LongArray(60) { it.toLong() }))
            error("SELF.a = SELF.b", a, limited(100)) shouldContain "exceeds 100 steps"
            error("SELF.a <> SELF.b", a, limited(100)) shouldContain "exceeds 100 steps"
            // The comparison itself needs 121 steps; the surrounding evaluation may add a few, so give headroom.
            (value("SELF.a = SELF.b", a, limited(1_000)) as WhereRuleValue.BooleanValue).value shouldBe true
        }

        "huge operands against the default limit end with a step error".config(timeout = 60.seconds) {
            val big = ints(B, *LongArray(1_000_000) { it.toLong() })
            val a = at("a" to big, "b" to big)
            error("SELF.a = SELF.b", a) shouldContain "steps"
            error("SELF.a <> SELF.b", a) shouldContain "steps"
        }

        "a loop comparing large BAGs repeatedly ends with a step error".config(timeout = 60.seconds) {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "REPEAT i := 1 TO 1000000; IF a = b THEN n := n + 1; END_IF; END_REPEAT; RETURN (TRUE);",
                        params = "a : BAG OF INTEGER; b : BAG OF INTEGER",
                        locals = "n : INTEGER := 0;",
                    ),
                    limits = FunctionEvaluationLimits(maxSteps = 50_000),
                )
            val big = ints(B, *LongArray(2_000) { it.toLong() })
            fnEvalError("f(SELF.a, SELF.b)", at("a" to big, "b" to big), lib) shouldContain "steps"
        }

        "deeply nested comparisons end in the depth limit" {
            val text = "(".repeat(5_000) + "SELF.a = SELF.a" + ")".repeat(5_000)
            val failure = runCatching { value(text, at("a" to ints(L, 1))) }.exceptionOrNull()
            (failure != null) shouldBe true
        }

        "equality works inside a FUNCTION body with typed LOCALs" {
            val lib =
                functionLibrary(
                    fnDecl(
                        "f",
                        "IF (l = [1, 2]) AND (b = [2, 1, 1]) THEN RETURN (TRUE); END_IF; RETURN (FALSE);",
                        locals = "l : LIST OF INTEGER := [1, 2]; b : BAG OF INTEGER := [1, 1, 2];",
                    ),
                    fnDecl(
                        "g",
                        "IF a <> b THEN RETURN (TRUE); END_IF; RETURN (FALSE);",
                        params = "a : LIST OF INTEGER; b : LIST OF INTEGER",
                    ),
                )
            ruleHolds("f(SELF.n)", nAttr(0), lib) shouldBe true
            ruleHolds("g(SELF.a, SELF.b)", at("a" to ints(L, 1), "b" to ints(L, 2)), lib) shouldBe true
            ruleHolds("g(SELF.a, SELF.b)", at("a" to ints(L, 1), "b" to ints(L, 1)), lib) shouldBe false
        }

        "DERIVE evaluation keeps refusing aggregate equality" {
            val a = ints(B, 1)
            shouldThrow<WhereRuleEvaluationException> {
                DerivedAttributeEvaluator.evaluate("SELF.a = SELF.b", at("a" to a, "b" to a))
            }.message.orEmpty() shouldContain "use SIZEOF()"
        }

        "DERIVE code generation refuses aggregate equality" {
            val options = CodeGenOptions(derivedAttributeMode = DerivedAttributeMode.STRICT)
            val body =
                "ENTITY thing;\n  a : LIST OF INTEGER;\n  b : LIST OF INTEGER;\nDERIVE\n  same : BOOLEAN := a = b;\n" +
                    "END_ENTITY;"
            val schema = ExpressSemanticModelBuilder.build("SCHEMA t;\n$body\nEND_SCHEMA;").schemas.single()
            shouldThrow<CodeGenException> {
                ExpressKotlinCodeGenerator.generateFileWithReport(
                    schema,
                    "dev.kstep.generated.eqtest",
                    options = options,
                )
            }.message!! shouldContain "cannot compare"
        }
    })
