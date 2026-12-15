package dev.kstep.express.validation

/**
 * The AST of the supported WHERE-rule expression subset — comparisons, `SELF.attribute`
 * references, `AND`/`OR`/`NOT` boolean combinators, string/integer/real literals, and the
 * single-argument `EXISTS(<attribute>)` presence check (kSTEP M2 Welle 10), and — only when
 * [WhereRuleExpressionBuilder.BuildOptions.allowInstanceGraphFunctions] is set — the
 * instance-graph form `SIZEOF(USEDIN(SELF, '<role>'))` (ADR-0022) — plus, behind their own opt-in
 * options, multi-hop `SELF\a.x\b.y` chains and the fixed AP242 schema-function intrinsics (ADR-0023). This is deliberately not a
 * general EXPRESS expression AST: constructs outside this subset (other built-in functions,
 * other aggregate operations, ...) never reach this type — `QUERY` only with the opt-in
 * [WhereRuleExpressionBuilder.BuildOptions.allowQuery] (ADR-0126), calls of user-declared schema
 * `FUNCTION`s only with [WhereRuleExpressionBuilder.BuildOptions.functions] (ADR-0127) —
 * [WhereRuleExpressionBuilder] throws [UnsupportedWhereExpressionException] for them instead of
 * modeling them.
 */
sealed interface WhereRuleExpression {
    data class Comparison(
        val operator: ComparisonOperator,
        val left: WhereRuleExpression,
        val right: WhereRuleExpression,
    ) : WhereRuleExpression {
        /**
         * ADR-0146: non-null only when built with allowArithmetic; enables `<=`/`>=` as BAG/SET subset/superset and `=`/`<>` equality (ADR-0146, ADR-0151).
         * Deliberately outside the primary constructor: equality, hashCode and toString stay identical with and
         * without allowArithmetic (VendoredRuleArithmeticRegressionTest, DERIVE `weight >= count`), and DERIVE
         * (which never builds with allowArithmetic) keeps rejecting aggregate comparisons. `copy()` drops it on
         * purpose.
         */
        internal var aggregateLimits: FunctionEvaluationLimits? = null
            private set

        internal fun withAggregateOperators(limits: FunctionEvaluationLimits): Comparison =
            Comparison(operator, left, right).also { it.aggregateLimits = limits }
    }

    data class And(
        val left: WhereRuleExpression,
        val right: WhereRuleExpression,
    ) : WhereRuleExpression

    data class Or(
        val left: WhereRuleExpression,
        val right: WhereRuleExpression,
    ) : WhereRuleExpression

    data class Not(
        val operand: WhereRuleExpression,
    ) : WhereRuleExpression

    /** `SELF.attributeName`, or the equivalent bare `attributeName` (see grammar-ambiguity note in the builder). */
    data class SelfAttribute(
        val name: String,
    ) : WhereRuleExpression

    /**
     * `SELF\entity.attributeName` -- only produced when
     * [WhereRuleExpressionBuilder.BuildOptions.allowGroupQualifiedSelf] is set (DERIVE initializers, ADR-0021); plain WHERE rules never see it. [WhereRuleEvaluator]
     * resolves it by [name] alone, exactly like [SelfAttribute]: whether [entity] really is the
     * current entity or one of its supertypes is a static schema check done by the codegen, not an
     * evaluation-time concern.
     */
    data class QualifiedSelfAttribute(
        val entity: String,
        val name: String,
    ) : WhereRuleExpression

    /**
     * `EXISTS(attributeName)` / `EXISTS(SELF.attributeName)` — true iff the referenced OPTIONAL
     * attribute currently has a value ([WhereRuleValue.Unset] evaluates to `false` here and
     * nowhere else; every other use of an `Unset` attribute value is a
     * [WhereRuleEvaluationException]). The only `EXISTS()` shape kSTEP supports is a single,
     * direct attribute reference as the sole argument — `EXISTS(a.b)`, `EXISTS(f())`, or a
     * multi-argument call all remain outside the supported subset.
     */
    data class Exists(
        val attribute: String,
    ) : WhereRuleExpression

    /** The whole-instance `SELF` — only ever produced as the first argument of `USEDIN`. */
    data object SelfInstance : WhereRuleExpression

    /**
     * `USEDIN(SELF, '<role>')` — a BAG of the usages of the current instance in [roleText]
     * (`SCHEMA.ENTITY.ATTRIBUTE`, or `''` for any role). Needs an instance-graph context to evaluate.
     */
    data class UsedIn(
        val target: WhereRuleExpression,
        val roleText: String,
    ) : WhereRuleExpression

    /** `SIZEOF(aggregate)` — in the supported subset the operand is a [UsedIn] or (ADR-0126) a [Query]. */
    data class SizeOf(
        val operand: WhereRuleExpression,
    ) : WhereRuleExpression

    /**
     * `QUERY(variable <* source | condition)` — only with [WhereRuleExpressionBuilder.BuildOptions.allowQuery]
     * (ADR-0126). Yields the elements of [source] for which [condition] holds, in source order.
     */
    data class Query(
        val variable: String,
        val source: WhereRuleExpression,
        val condition: WhereRuleExpression,
    ) : WhereRuleExpression

    /** A reference to the innermost enclosing [Query] variable called [name] (lower-case normalised). */
    data class VariableRef(
        val name: String,
    ) : WhereRuleExpression

    /** One hop of a [QualifiedChain]: narrow the current value to [group] (when non-null), then read [attribute]. */
    data class ChainLink(
        val group: String?,
        val attribute: String,
    )

    /**
     * `SELF\a.x\b.y` (ADR-0023, only with
     * [WhereRuleExpressionBuilder.BuildOptions.allowGroupQualifiedSelf]): follows the entity- or
     * SELECT-typed attribute `x` of SELF (declared by `a`), narrows the value to entity `b`, reads its
     * attribute `y`. The result is EXPRESS `?` ([WhereRuleValue.Unset]) when the value is not an
     * instance of `b`. Always exactly the pairs of (group qualifier, attribute qualifier), in order.
     */
    data class QualifiedChain(
        val links: List<ChainLink>,
    ) : WhereRuleExpression

    /**
     * `get_name_value(SELF)` / `get_description_value(SELF)` / `get_id_value(SELF)` — only with
     * [WhereRuleExpressionBuilder.BuildOptions.schemaFunctionIntrinsics] [SchemaFunctionIntrinsicSet.AP242].
     * [function] is the lower-case function name, a key of [SchemaFunctionIntrinsics.ATTRIBUTE_VALUE_FUNCTIONS].
     */
    data class GetAttributeValue(
        val function: String,
    ) : WhereRuleExpression

    /**
     * The exact AP242 form `acyclic_product_definition_relationship(SELF,
     * [SELF\product_definition_relationship.related_product_definition], '<specificRelation>')` — only
     * with [SchemaFunctionIntrinsicSet.AP242]. [specificRelation] is the verbatim `SCHEMA.ENTITY` text.
     */
    data class AcyclicCall(
        val specificRelation: String,
    ) : WhereRuleExpression

    /**
     * A call of a user-declared schema `FUNCTION` (ADR-0127); only with
     * [WhereRuleExpressionBuilder.BuildOptions.functions]. [name] is the function name as written.
     * Identity-free on purpose: equality and hashing look at [name] and [arguments] only, never at the
     * (possibly recursive) function body.
     */
    class FunctionCall internal constructor(
        internal val function: UserFunction,
        val name: String,
        val arguments: List<WhereRuleExpression>,
    ) : WhereRuleExpression {
        override fun equals(other: Any?): Boolean =
            other is FunctionCall && other.name == name && other.arguments == arguments

        override fun hashCode(): Int = 31 * name.hashCode() + arguments.hashCode()

        override fun toString(): String = "FunctionCall($name, $arguments)"
    }

    /** A parameter or `LOCAL` variable of the enclosing `FUNCTION` ([name] lower-case); only inside function bodies. */
    data class LocalRef(
        val name: String,
    ) : WhereRuleExpression

    /** `TRUE` / `FALSE` — only with [WhereRuleExpressionBuilder.BuildOptions.functions] (`UNKNOWN` stays unsupported). */
    data class BooleanLiteral(
        val value: Boolean,
    ) : WhereRuleExpression

    /** Binary `+ - * / DIV MOD **` (ADR-0131); only with [WhereRuleExpressionBuilder.BuildOptions.allowArithmetic]. */
    data class Arithmetic(
        val operator: ArithmeticOperator,
        val left: WhereRuleExpression,
        val right: WhereRuleExpression,
        val limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
    ) : WhereRuleExpression

    /** Unary `+x` / `-x` on a non-literal operand (literal folding stays as before); ADR-0131. */
    data class UnaryArithmetic(
        val negate: Boolean,
        val operand: WhereRuleExpression,
    ) : WhereRuleExpression

    /**
     * `aggregate[index]` (single index; 1-based LIST, STRING or BINARY, or ARRAY over its
     * declared range, at evaluation time); ADR-0131, ADR-0145, ADR-0147, ADR-0161.
     */
    data class Index(
        val aggregate: WhereRuleExpression,
        val index: WhereRuleExpression,
        val limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
    ) : WhereRuleExpression

    /**
     * `value[from:to]` (1-based, both ends inclusive; code points of a STRING or bits of a BINARY at evaluation
     * time); ADR-0145, ADR-0161.
     */
    data class Substring(
        val aggregate: WhereRuleExpression,
        val from: WhereRuleExpression,
        val to: WhereRuleExpression,
        val limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
    ) : WhereRuleExpression

    /** `LENGTH(string)` in code points; only with allowArithmetic (ADR-0145). */
    data class StringLength(
        val operand: WhereRuleExpression,
        val limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
    ) : WhereRuleExpression

    /**
     * An aggregate initializer `[e1, e2:n, ...]` (ADR-0141). Evaluates to a LIST-kind literal value that adopts
     * the kind of the typed boundary it reaches. [limits] are captured at build time so that a plain WHERE rule
     * (no function frame) is bounded as well.
     */
    data class AggregateLiteral(
        val elements: List<LiteralElement>,
        val limits: FunctionEvaluationLimits,
    ) : WhereRuleExpression

    /** One `expression` or `expression : repetition` entry of an [AggregateLiteral]. */
    data class LiteralElement(
        val value: WhereRuleExpression,
        val repetition: WhereRuleExpression?,
    )

    /** `element IN aggregate` (ADR-0146); only with allowArithmetic. */
    data class Membership(
        val element: WhereRuleExpression,
        val aggregate: WhereRuleExpression,
        val limits: FunctionEvaluationLimits = FunctionEvaluationLimits(),
    ) : WhereRuleExpression

    /**
     * `HIINDEX`/`LOINDEX` (ADR-0146: number of elements / 1 for LIST, BAG, SET) and `HIBOUND`/`LOBOUND` (ADR-0147:
     * the index bounds of an ARRAY value); only with allowArithmetic.
     */
    data class AggregateIndexBound(
        val function: IndexBoundFunction,
        val operand: WhereRuleExpression,
    ) : WhereRuleExpression

    /** A BINARY literal `%0101` (ADR-0147); only with allowArithmetic. [bits] holds `0`/`1` characters only. */
    data class BinaryLiteral(
        val value: WhereRuleValue.BinaryValue,
    ) : WhereRuleExpression {
        val bits: String get() = value.bits
    }

    /** `BLENGTH(binary)`: the number of bits of a BINARY value, leading zeros included (ADR-0147). */
    data class BinaryLength(
        val operand: WhereRuleExpression,
    ) : WhereRuleExpression

    data class StringLiteral(
        val value: String,
    ) : WhereRuleExpression

    data class IntegerLiteral(
        val value: Long,
    ) : WhereRuleExpression

    data class RealLiteral(
        val value: Double,
    ) : WhereRuleExpression
}

enum class ArithmeticOperator {
    ADD,
    SUBTRACT,
    MULTIPLY,
    REAL_DIVIDE,
    INTEGER_DIVIDE,
    MODULO,
    POWER,
}

enum class IndexBoundFunction {
    HIINDEX,
    LOINDEX,
    HIBOUND,
    LOBOUND,
}

enum class ComparisonOperator {
    LESS_THAN,
    LESS_THAN_OR_EQUAL,
    GREATER_THAN,
    GREATER_THAN_OR_EQUAL,
    EQUAL,
    NOT_EQUAL,
}

/**
 * `true` iff evaluating this expression needs an instance graph (it contains [WhereRuleExpression.UsedIn]
 * or a [WhereRuleExpression.SizeOf] over one; a [WhereRuleExpression.Query] needs it iff its source or condition does).
 * Recursion is bounded by the builder's nesting limit.
 */
fun WhereRuleExpression.requiresInstanceGraph(): Boolean = requiresInstanceGraph(0)

private const val MAX_REQUIRES_GRAPH_DEPTH = 512

private fun WhereRuleExpression.requiresInstanceGraph(depth: Int): Boolean {
    if (depth > MAX_REQUIRES_GRAPH_DEPTH) {
        throw UnsupportedWhereExpressionException("expression nesting exceeds $MAX_REQUIRES_GRAPH_DEPTH levels")
    }
    return when (this) {
        is WhereRuleExpression.UsedIn,
        is WhereRuleExpression.SelfInstance,
        is WhereRuleExpression.QualifiedChain,
        is WhereRuleExpression.GetAttributeValue,
        is WhereRuleExpression.AcyclicCall,
        -> true
        is WhereRuleExpression.Comparison ->
            left.requiresInstanceGraph(depth + 1) ||
                right.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.And -> left.requiresInstanceGraph(depth + 1) || right.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Or -> left.requiresInstanceGraph(depth + 1) || right.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Not -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.SizeOf -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Arithmetic ->
            left.requiresInstanceGraph(depth + 1) ||
                right.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.UnaryArithmetic -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Index ->
            aggregate.requiresInstanceGraph(depth + 1) ||
                index.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Substring ->
            aggregate.requiresInstanceGraph(depth + 1) ||
                from.requiresInstanceGraph(depth + 1) ||
                to.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.StringLength -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.Membership ->
            element.requiresInstanceGraph(depth + 1) ||
                aggregate.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.AggregateIndexBound -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.BinaryLength -> operand.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.AggregateLiteral ->
            elements.any {
                it.value.requiresInstanceGraph(depth + 1) || it.repetition?.requiresInstanceGraph(depth + 1) == true
            }
        is WhereRuleExpression.Query ->
            source.requiresInstanceGraph(depth + 1) || condition.requiresInstanceGraph(depth + 1)
        is WhereRuleExpression.FunctionCall -> arguments.any { it.requiresInstanceGraph(depth + 1) }
        is WhereRuleExpression.LocalRef,
        is WhereRuleExpression.BooleanLiteral,
        is WhereRuleExpression.VariableRef,
        is WhereRuleExpression.SelfAttribute,
        is WhereRuleExpression.QualifiedSelfAttribute,
        is WhereRuleExpression.Exists,
        is WhereRuleExpression.StringLiteral,
        is WhereRuleExpression.IntegerLiteral,
        is WhereRuleExpression.RealLiteral,
        is WhereRuleExpression.BinaryLiteral,
        -> false
    }
}
