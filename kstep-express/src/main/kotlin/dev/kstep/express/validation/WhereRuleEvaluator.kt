package dev.kstep.express.validation

/**
 * Evaluates a [WhereRuleExpression] AST against a bag of instance attribute values. Purely
 * a tree-walking interpreter over the already-built, already-restricted-to-the-supported-
 * subset AST — [WhereRuleExpressionBuilder] is what rejects unsupported constructs, this
 * object only ever sees expressions it can fully evaluate (or reports a data problem for,
 * via [WhereRuleEvaluationException]: a missing attribute, a non-boolean top-level result,
 * or an incompatible-type comparison).
 */
object WhereRuleEvaluator {
    /**
     * Total nesting of one evaluation, *including* user FUNCTION calls and statements (ADR-0127): a call
     * body is evaluated one level deeper than its call site and the counter is never reset, so stack
     * safety holds by construction. Pure WHERE expressions are capped at 128 by the builder anyway.
     */
    private const val MAX_TOTAL_EVALUATION_DEPTH = 512

    /** Total number of `QUERY` element iterations per evaluation (ADR-0126), bounding nested queries. */
    private const val MAX_QUERY_ITERATIONS = 1_000_000
    private const val BITS_PER_STEP = 256L

    /** Evaluates [expression], requiring the top-level result to be boolean (as any WHERE-rule domainRule must be). */
    fun evaluate(
        expression: WhereRuleExpression,
        attributeValues: Map<String, WhereRuleValue>,
    ): Boolean = evaluate(expression, attributeValues, null).value

    /**
     * As [evaluate], but with an optional instance-graph [context] enabling `SIZEOF(USEDIN(...))`
     * (ADR-0022) and returning the assumptions made on the way (an unmodelled-entity `USEDIN`
     * evaluated as the empty set). Without a [context], an expression containing `USEDIN` fails
     * loudly. [ruleLabel] only labels the reported assumptions.
     */
    fun evaluate(
        expression: WhereRuleExpression,
        attributeValues: Map<String, WhereRuleValue>,
        context: InstanceEvaluationContext?,
        ruleLabel: String? = null,
    ): WhereRuleEvaluationResult {
        val trace = EvaluationTrace(context, ruleLabel)
        val result = evaluateValue(expression, attributeValues, trace, 0, null, null)
        val booleanResult =
            result as? WhereRuleValue.BooleanValue
                ?: throw WhereRuleEvaluationException(
                    "a WHERE-rule domain rule must evaluate to a boolean, but evaluated to $result",
                )
        return WhereRuleEvaluationResult(
            value = booleanResult.value,
            assumptions = trace.assumptions.toList(),
            indeterminate = trace.indeterminate,
            details = trace.details.toList(),
            cycleFound = trace.cycleFound,
        )
    }

    /**
     * Evaluates [expression] to its raw [WhereRuleValue], without [evaluate]'s top-level
     * boolean requirement — a DERIVE initializer's result is a value (string/integer/real/
     * boolean), not a domain-rule pass/fail. Reuses the same private tree-walk [evaluate]
     * itself uses, seeded at depth 0 exactly like [evaluate] does; this is a thin additional
     * public entry point, not a second interpreter.
     */
    fun evaluateToValue(
        expression: WhereRuleExpression,
        attributeValues: Map<String, WhereRuleValue>,
    ): WhereRuleValue = evaluateToValue(expression, attributeValues, null)

    fun evaluateToValue(
        expression: WhereRuleExpression,
        attributeValues: Map<String, WhereRuleValue>,
        context: InstanceEvaluationContext?,
    ): WhereRuleValue = evaluateValue(expression, attributeValues, EvaluationTrace(context, null), 0, null, null)

    // Per-call, never shared: holds the optional graph context and collects assumptions.
    internal class EvaluationTrace(
        val context: InstanceEvaluationContext?,
        val ruleLabel: String?,
    ) {
        val assumptions = mutableListOf<AppliedAssumption>()
        var indeterminate = false
        var cycleFound = false
        val details = mutableListOf<String>()
        var queryIterations = 0

        // User FUNCTION budgets (ADR-0127): statements executed in total and the current call nesting.
        var functionSteps = 0
        var callDepth = 0
    }

    // An immutable chain of QUERY variable bindings; the innermost (first) match wins. The value is a
    // WhereRuleValue or an InstanceReference; [position] is the element index, for messages only.
    internal class Binding(
        val name: String,
        val value: Any,
        val position: Int,
        val parent: Binding?,
    )

    internal fun evaluateValue(
        expression: WhereRuleExpression,
        attributeValues: Map<String, WhereRuleValue>,
        trace: EvaluationTrace,
        depth: Int,
        bindings: Binding?,
        frame: Frame?,
    ): WhereRuleValue {
        checkDepth(depth)
        val sub = { e: WhereRuleExpression -> evaluateValue(e, attributeValues, trace, depth + 1, bindings, frame) }
        return when (expression) {
            is WhereRuleExpression.Comparison -> {
                val left = sub(expression.left)
                val right = sub(expression.right)
                val aggregateLimits = expression.aggregateLimits
                if (left is WhereRuleValue.BinaryValue || right is WhereRuleValue.BinaryValue) {
                    if (aggregateLimits == null) {
                        throw WhereRuleEvaluationException("BINARY comparison requires allowArithmetic (ADR-0147)")
                    }
                    WhereRuleValue.BooleanValue(
                        evaluateComparison(
                            expression.operator,
                            left,
                            right,
                        ) { chargeSteps(trace, aggregateLimits, it) },
                    )
                } else if (aggregateLimits != null && (isAggregate(left) || isAggregate(right))) {
                    WhereRuleValue.BooleanValue(
                        evaluateAggregateComparison(expression.operator, left, right) {
                            chargeSteps(trace, aggregateLimits, it)
                        },
                    )
                } else {
                    WhereRuleValue.BooleanValue(evaluateComparison(expression.operator, left, right))
                }
            }
            is WhereRuleExpression.And -> {
                val left =
                    requireBoolean(sub(expression.left))
                val right =
                    requireBoolean(sub(expression.right))
                WhereRuleValue.BooleanValue(left && right)
            }
            is WhereRuleExpression.Or -> {
                val left =
                    requireBoolean(sub(expression.left))
                val right =
                    requireBoolean(sub(expression.right))
                WhereRuleValue.BooleanValue(left || right)
            }
            is WhereRuleExpression.Not -> {
                val operand =
                    requireBoolean(
                        sub(expression.operand),
                    )
                WhereRuleValue.BooleanValue(!operand)
            }
            is WhereRuleExpression.SelfAttribute -> lookupSelfAttribute(expression.name, attributeValues)
            is WhereRuleExpression.QualifiedSelfAttribute -> lookupSelfAttribute(expression.name, attributeValues)
            is WhereRuleExpression.Exists -> {
                val value =
                    attributeValues[expression.attribute]
                        ?: throw WhereRuleEvaluationException(
                            "attribute '${expression.attribute}' referenced by EXISTS() is not present in the " +
                                "supplied value bag",
                        )
                WhereRuleValue.BooleanValue(value !is WhereRuleValue.Unset)
            }
            is WhereRuleExpression.StringLiteral -> WhereRuleValue.StringValue(expression.value)
            is WhereRuleExpression.IntegerLiteral -> WhereRuleValue.IntegerValue(expression.value)
            is WhereRuleExpression.RealLiteral -> WhereRuleValue.RealValue(expression.value)
            is WhereRuleExpression.SelfInstance ->
                throw WhereRuleEvaluationException("a bare SELF instance is only valid as the first USEDIN() argument")
            is WhereRuleExpression.UsedIn -> evaluateUsedIn(expression, trace)
            is WhereRuleExpression.GetAttributeValue -> evaluateGetAttributeValue(expression, trace)
            is WhereRuleExpression.AcyclicCall -> evaluateAcyclic(expression, trace)
            is WhereRuleExpression.QualifiedChain -> evaluateChain(expression, trace)
            is WhereRuleExpression.SizeOf -> {
                val operand = sub(expression.operand)
                val size =
                    when (operand) {
                        is WhereRuleValue.InstanceAggregate -> operand.size
                        is WhereRuleValue.ValueAggregate -> operand.size
                        is WhereRuleValue.ArrayValue -> operand.size
                        else -> throw WhereRuleEvaluationException("SIZEOF() requires an aggregate but got $operand")
                    }
                WhereRuleValue.IntegerValue(size.toLong())
            }
            is WhereRuleExpression.Arithmetic -> {
                val left = sub(expression.left)
                val right = sub(expression.right)
                if (isAggregate(left) || isAggregate(right)) {
                    ExpressAggregates.binary(expression.operator, left, right, expression.limits) {
                        chargeSteps(trace, expression.limits, it)
                    }
                } else if (expression.operator == ArithmeticOperator.ADD &&
                    (left is WhereRuleValue.StringValue || right is WhereRuleValue.StringValue)
                ) {
                    ExpressArithmetic.addStrings(left, right, expression.limits) {
                        chargeSteps(trace, expression.limits, it)
                    }
                } else {
                    ExpressArithmetic.binary(expression.operator, left, right)
                }
            }
            is WhereRuleExpression.UnaryArithmetic ->
                ExpressArithmetic.unary(
                    expression.negate,
                    sub(expression.operand),
                )
            is WhereRuleExpression.Index -> {
                val aggregate = sub(expression.aggregate)
                val index = sub(expression.index)
                ExpressArithmetic.index(aggregate, index) { chargeSteps(trace, expression.limits, it) }
            }
            is WhereRuleExpression.Substring -> {
                val aggregate = sub(expression.aggregate)
                val from = sub(expression.from)
                val to = sub(expression.to)
                ExpressArithmetic.substring(aggregate, from, to) { chargeSteps(trace, expression.limits, it) }
            }
            is WhereRuleExpression.StringLength ->
                ExpressArithmetic.length(sub(expression.operand)) { chargeSteps(trace, expression.limits, it) }
            is WhereRuleExpression.Membership -> {
                val element = sub(expression.element)
                val aggregate = sub(expression.aggregate)
                WhereRuleValue.BooleanValue(
                    ExpressAggregates.membership(element, aggregate) { chargeSteps(trace, expression.limits, it) },
                )
            }
            is WhereRuleExpression.AggregateIndexBound ->
                ExpressAggregates.indexBound(expression.function, sub(expression.operand))
            is WhereRuleExpression.BinaryLiteral -> expression.value
            is WhereRuleExpression.BinaryLength -> {
                val operand = sub(expression.operand)
                val binary =
                    operand as? WhereRuleValue.BinaryValue
                        ?: throw WhereRuleEvaluationException(
                            "BLENGTH() requires a BINARY but got ${clipForMessage(operand.toString())}",
                        )
                WhereRuleValue.IntegerValue(binary.bitLength.toLong())
            }
            is WhereRuleExpression.AggregateLiteral -> evaluateAggregateLiteral(expression, sub, trace)
            is WhereRuleExpression.Query -> evaluateQuery(expression, attributeValues, trace, depth, bindings, frame)
            is WhereRuleExpression.VariableRef -> lookupVariable(expression.name, bindings)
            is WhereRuleExpression.BooleanLiteral -> WhereRuleValue.BooleanValue(expression.value)
            is WhereRuleExpression.LocalRef -> lookupLocal(expression.name, frame)
            is WhereRuleExpression.FunctionCall ->
                FunctionInterpreter.call(expression, attributeValues, trace, depth, bindings, frame)
        }
    }

    /** Charges [count] steps of the user-FUNCTION budget (ADR-0127/0141); a budget failure is never a verdict. */
    internal fun chargeSteps(
        trace: EvaluationTrace,
        limits: FunctionEvaluationLimits,
        count: Long,
    ) {
        if (count > limits.maxSteps - trace.functionSteps.toLong()) {
            trace.functionSteps = limits.maxSteps
            throw WhereRuleEvaluationException("FUNCTION evaluation exceeds ${limits.maxSteps} steps")
        }
        trace.functionSteps += count.toInt()
    }

    // `[e1, e2 : n, ...]` (ADR-0141): elements and repetitions are evaluated left to right (element first, then its
    // repetition); every produced element is charged one step and the running size is checked before allocating.
    private fun evaluateAggregateLiteral(
        expression: WhereRuleExpression.AggregateLiteral,
        sub: (WhereRuleExpression) -> WhereRuleValue,
        trace: EvaluationTrace,
    ): WhereRuleValue {
        val limits = expression.limits
        val result = ArrayList<WhereRuleValue>()
        for (entry in expression.elements) {
            val value = sub(entry.value)
            val count =
                entry.repetition?.let {
                    val repetition = sub(it)
                    val n =
                        (repetition as? WhereRuleValue.IntegerValue)?.value
                            ?: throw WhereRuleEvaluationException(
                                "aggregate literal repetition must be an INTEGER but got " +
                                    clipForMessage(repetition.toString()),
                            )
                    if (n <
                        0
                    ) {
                        throw WhereRuleEvaluationException("aggregate literal repetition must not be negative ($n)")
                    }
                    n
                } ?: 1L
            if (count > limits.maxAggregateSize.toLong() - result.size) {
                throw WhereRuleEvaluationException(
                    "aggregate literal exceeds maxAggregateSize ${limits.maxAggregateSize}",
                )
            }
            chargeSteps(trace, limits, maxOf(count, 1L))
            repeat(count.toInt()) { result.add(value) }
        }
        return try {
            WhereRuleValue.ValueAggregate.literalOf(result)
        } catch (e: IllegalArgumentException) {
            throw WhereRuleEvaluationException(
                "aggregate literal elements must be primitive values: ${clipForMessage(e.message ?: "")}",
            )
        }
    }

    private fun checkDepth(depth: Int) {
        if (depth > MAX_TOTAL_EVALUATION_DEPTH) {
            throw WhereRuleEvaluationException(
                "WHERE-rule evaluation exceeds $MAX_TOTAL_EVALUATION_DEPTH levels of nesting " +
                    "(including FUNCTION calls)",
            )
        }
    }

    private fun lookupLocal(
        name: String,
        frame: Frame?,
    ): WhereRuleValue {
        val current = frame ?: error("function-local reference '$name' evaluated outside a FUNCTION call")
        val value =
            current.values[name]
                ?: error("function-local reference '$name' is not a parameter or LOCAL of ${current.function.name}")
        if (value is WhereRuleValue.Unset) {
            throw WhereRuleEvaluationException(
                "local '${clipForMessage(name)}' of ${current.function.kind.keyword} " +
                    "${clipForMessage(current.function.name)} is `?` " +
                    "(never assigned)",
            )
        }
        return value
    }

    // QUERY(v <* source | condition): the elements of source for which condition holds, in source order,
    // as an aggregate of the same kind and element sort. The condition is evaluated lazily per element.
    private fun evaluateQuery(
        expression: WhereRuleExpression.Query,
        attributeValues: Map<String, WhereRuleValue>,
        trace: EvaluationTrace,
        depth: Int,
        bindings: Binding?,
        frame: Frame?,
    ): WhereRuleValue {
        val source = evaluateValue(expression.source, attributeValues, trace, depth + 1, bindings, frame)
        val variable = clipForMessage(expression.variable)
        val (kind, elements) =
            when (source) {
                is WhereRuleValue.ValueAggregate -> source.kind to source.elements
                is WhereRuleValue.InstanceAggregate -> source.kind to source.elements
                is WhereRuleValue.ArrayValue ->
                    throw WhereRuleEvaluationException("QUERY over an ARRAY is not supported (ADR-0147)")
                else -> throw WhereRuleEvaluationException(
                    "QUERY source must be an aggregate but got ${clipForMessage(source.toString())}",
                )
            }
        val kept = mutableListOf<Any>()
        elements.forEachIndexed { position, element ->
            if (++trace.queryIterations > MAX_QUERY_ITERATIONS) {
                throw WhereRuleEvaluationException(
                    "QUERY evaluation exceeds $MAX_QUERY_ITERATIONS element iterations",
                )
            }
            val inner = Binding(expression.variable, element, position, bindings)
            val outcome = evaluateValue(expression.condition, attributeValues, trace, depth + 1, inner, frame)
            val holds =
                (outcome as? WhereRuleValue.BooleanValue)?.value
                    ?: throw WhereRuleEvaluationException(
                        "QUERY condition for variable '$variable' must be boolean but got " +
                            clipForMessage(outcome.toString()),
                    )
            if (holds) kept += element
        }
        @Suppress("UNCHECKED_CAST")
        return when (source) {
            is WhereRuleValue.ValueAggregate ->
                WhereRuleValue.ValueAggregate.of(kind, kept as List<WhereRuleValue>)
            else -> WhereRuleValue.InstanceAggregate(kind, kept as List<InstanceReference>)
        }
    }

    private fun lookupVariable(
        name: String,
        bindings: Binding?,
    ): WhereRuleValue {
        var binding = bindings
        while (binding != null && binding.name != name) binding = binding.parent
        val shown = clipForMessage(name)
        if (binding == null) throw WhereRuleEvaluationException("unbound QUERY variable '$shown'")
        return when (val value = binding.value) {
            is WhereRuleValue.Unset ->
                throw WhereRuleEvaluationException(
                    "QUERY variable '$shown' is Unset (element ${binding.position} is `?`) and cannot be used " +
                        "in a condition",
                )
            is WhereRuleValue -> value
            else ->
                throw WhereRuleEvaluationException(
                    "QUERY variable '$shown' is bound to an instance; instances cannot be used as values " +
                        "(navigation over elements is not supported)",
                )
        }
    }

    private fun requireContext(
        trace: EvaluationTrace,
        construct: String,
    ): InstanceEvaluationContext =
        trace.context
            ?: throw WhereRuleEvaluationException("$construct requires an instance-graph context; none was supplied")

    // get_*_value(SELF): the attribute_value of the single *_attribute instance naming SELF, else
    // EXPRESS `?` (Unset). An incomplete population throws IndeterminateDerivedValueException.
    private fun evaluateGetAttributeValue(
        expression: WhereRuleExpression.GetAttributeValue,
        trace: EvaluationTrace,
    ): WhereRuleValue {
        val context = requireContext(trace, "${expression.function}(SELF)")
        val function =
            SchemaFunctionIntrinsics.ATTRIBUTE_VALUE_FUNCTIONS[expression.function]
                ?: throw WhereRuleEvaluationException(
                    "unknown schema function '${clipForMessage(expression.function)}'",
                )
        val value =
            SchemaFunctionIntrinsics.getAttributeValue(
                context.scope,
                context.self,
                function.attributeEntity,
                function.roleAttribute,
            )
        return if (value == null) WhereRuleValue.Unset else WhereRuleValue.StringValue(value)
    }

    private fun evaluateAcyclic(
        expression: WhereRuleExpression.AcyclicCall,
        trace: EvaluationTrace,
    ): WhereRuleValue {
        val context = requireContext(trace, "${SchemaFunctionIntrinsics.ACYCLIC_FUNCTION}(SELF, ...)")
        val specific = context.roleResolver.resolveEntityName(expression.specificRelation)
        return when (val outcome = AcyclicRelationshipEvaluator.evaluate(context, specific)) {
            AcyclicRelationshipEvaluator.Outcome.Acyclic -> WhereRuleValue.BooleanValue(true)
            is AcyclicRelationshipEvaluator.Outcome.Cycle -> {
                trace.cycleFound = true
                trace.details += "cycle: " + AcyclicRelationshipEvaluator.describePath(outcome.path, context.index)
                WhereRuleValue.BooleanValue(false)
            }
            is AcyclicRelationshipEvaluator.Outcome.Indeterminate -> {
                trace.indeterminate = true
                trace.details += "indeterminate: ${clipForMessage(outcome.reason)}"
                WhereRuleValue.BooleanValue(true)
            }
        }
    }

    // SELF\a.x\b.y: navigation over entity references with a type test at every hop after the first.
    // The result is Unset (EXPRESS `?`) when a reference is unset or an instance is not of the narrowed type.
    private fun evaluateChain(
        expression: WhereRuleExpression.QualifiedChain,
        trace: EvaluationTrace,
    ): WhereRuleValue {
        val context = requireContext(trace, "a multi-hop SELF chain")
        var current: Any = context.self
        expression.links.forEachIndexed { position, link ->
            val description =
                context.index.describe(current)
                    ?: throw WhereRuleEvaluationException("chain instance is not part of the population")
            if (position > 0 &&
                link.group != null &&
                !context.roleResolver.isSubtypeOrSelf(description.entityName, link.group)
            ) {
                return WhereRuleValue.Unset
            }
            val attribute = link.attribute.lowercase()
            if (position == expression.links.lastIndex) {
                return description.attributeValues[link.attribute] ?: description.attributeValues[attribute]
                    ?: throw WhereRuleEvaluationException(
                        "chain attribute '${clipForMessage(link.attribute)}' of " +
                            "'${clipForMessage(description.entityName)}' is not a value attribute",
                    )
            }
            val reference = description.references.firstOrNull { it.attribute.lowercase() == attribute }
            if (reference == null) {
                if (description.attributeValues.containsKey(link.attribute)) {
                    throw WhereRuleEvaluationException(
                        "chain attribute '${clipForMessage(link.attribute)}' is not an entity reference",
                    )
                }
                return WhereRuleValue.Unset
            }
            current = reference.targets.singleOrNull() ?: return WhereRuleValue.Unset
        }
        return WhereRuleValue.Unset
    }

    private fun evaluateUsedIn(
        expression: WhereRuleExpression.UsedIn,
        trace: EvaluationTrace,
    ): WhereRuleValue {
        val roleShown = clipForMessage(expression.roleText)
        val context =
            trace.context
                ?: throw WhereRuleEvaluationException(
                    "USEDIN(SELF, '$roleShown') requires an instance-graph context; none was supplied",
                )
        return when (val role = context.roleResolver.resolve(expression.roleText)) {
            is ResolvedUsedInRole.AnyRole ->
                WhereRuleValue.InstanceAggregate(AggregateKind.BAG, context.index.incoming(context.self))
            is ResolvedUsedInRole.Modelled ->
                WhereRuleValue.InstanceAggregate(
                    AggregateKind.BAG,
                    context.index.usedIn(context.self, role.declaringEntity, role.attribute),
                )
            is ResolvedUsedInRole.KnownUnmodelled -> {
                trace.assumptions +=
                    AppliedAssumption(
                        entityName = context.selfEntity,
                        ruleLabel = trace.ruleLabel,
                        roleText = clipForMessage(role.roleText),
                        reason = role.reason,
                    )
                WhereRuleValue.InstanceAggregate(AggregateKind.BAG, emptyList())
            }
        }
    }

    private fun lookupSelfAttribute(
        name: String,
        attributeValues: Map<String, WhereRuleValue>,
    ): WhereRuleValue {
        val value =
            attributeValues[name]
                ?: throw WhereRuleEvaluationException(
                    "attribute '$name' referenced by SELF is not present in the supplied value bag",
                )
        if (value is WhereRuleValue.Unset) {
            throw WhereRuleEvaluationException(
                "attribute '$name' is Unset (an EXPRESS-optional attribute that was never " +
                    "set) and cannot be used directly in a WHERE-rule expression — only " +
                    "EXISTS($name) may reference an Unset attribute",
            )
        }
        return value
    }

    private fun requireBoolean(value: WhereRuleValue): Boolean =
        (value as? WhereRuleValue.BooleanValue)?.value
            ?: throw WhereRuleEvaluationException("expected a boolean operand for AND/OR/NOT but got $value")

    private fun evaluateComparison(
        operator: ComparisonOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit = {},
    ): Boolean {
        chargeBinary(left, right, charge)
        val comparison = compareValues(left, right)
        return when (operator) {
            ComparisonOperator.LESS_THAN -> comparison < 0
            ComparisonOperator.LESS_THAN_OR_EQUAL -> comparison <= 0
            ComparisonOperator.GREATER_THAN -> comparison > 0
            ComparisonOperator.GREATER_THAN_OR_EQUAL -> comparison >= 0
            ComparisonOperator.EQUAL -> comparison == 0
            ComparisonOperator.NOT_EQUAL -> comparison != 0
        }
    }

    // EXPRESS permits comparing INTEGER and REAL values numerically (INTEGER is, for
    // comparison purposes, a subtype of REAL) — promote instead of type-erroring on a
    // mixed-numeric-kind comparison, even though none of the ap242-subset fixture's own
    // rules currently need it.

    /** `=` semantics of two values (numeric promotion; aggregates and mixed kinds throw); used by CASE (ADR-0128). */
    internal fun valuesEqual(
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit = {},
    ): Boolean {
        chargeBinary(left, right, charge)
        return compareValues(left, right) == 0
    }

    // Comparing two BINARY values costs time proportional to their length (ADR-0147): charge it before comparing.
    private fun chargeBinary(
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit,
    ) {
        if (left is WhereRuleValue.BinaryValue && right is WhereRuleValue.BinaryValue) {
            charge(1L + maxOf(left.bitLength, right.bitLength) / BITS_PER_STEP)
        }
    }

    private fun compareValues(
        left: WhereRuleValue,
        right: WhereRuleValue,
    ): Int =
        when {
            isAggregate(left) || isAggregate(right) ->
                throw WhereRuleEvaluationException(
                    "cannot compare aggregate ${clipForMessage(
                        left.toString(),
                    )} with ${clipForMessage(right.toString())} " +
                        "— use SIZEOF()",
                )
            left is WhereRuleValue.StringValue && right is WhereRuleValue.StringValue ->
                left.value.compareTo(
                    right.value,
                )
            left is WhereRuleValue.BooleanValue && right is WhereRuleValue.BooleanValue ->
                left.value.compareTo(
                    right.value,
                )
            // Bit by bit from the left; a proper prefix is the smaller value (ADR-0147).
            left is WhereRuleValue.BinaryValue && right is WhereRuleValue.BinaryValue ->
                left.bits.compareTo(right.bits).coerceIn(-1, 1)
            // INTEGER vs INTEGER is compared exactly (a Double loses precision above 2^53); every other numeric
            // pair is promoted to REAL, where -0.0 equals 0.0 (ADR-0131).
            left is WhereRuleValue.IntegerValue && right is WhereRuleValue.IntegerValue ->
                left.value.compareTo(right.value)
            isNumeric(left) && isNumeric(right) -> compareNumeric(asDouble(left), asDouble(right))
            else ->
                throw WhereRuleEvaluationException(
                    "cannot compare ${clipForMessage(left.toString())} with ${clipForMessage(right.toString())} — " +
                        "incompatible value kinds",
                )
        }

    // `<=`/`>=` are subset/superset of BAG/SET values, `=`/`<>` value equality (ADR-0146, ADR-0151); `<`/`>` are refused.
    private fun evaluateAggregateComparison(
        operator: ComparisonOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit,
    ): Boolean =
        when (operator) {
            ComparisonOperator.LESS_THAN_OR_EQUAL,
            ComparisonOperator.GREATER_THAN_OR_EQUAL,
            -> ExpressAggregates.subset(operator, left, right, charge)
            ComparisonOperator.EQUAL,
            ComparisonOperator.NOT_EQUAL,
            -> ExpressAggregates.equality(operator, left, right, charge)
            else ->
                throw WhereRuleEvaluationException(
                    "'${operatorSymbol(operator)}' is not defined for aggregates; '<=' and '>=' test " +
                        "subset/superset on BAG/SET and '=' and '<>' value equality (ADR-0146, ADR-0151); " +
                        "use SIZEOF() to compare sizes",
                )
        }

    private fun operatorSymbol(operator: ComparisonOperator): String =
        when (operator) {
            ComparisonOperator.LESS_THAN -> "<"
            ComparisonOperator.LESS_THAN_OR_EQUAL -> "<="
            ComparisonOperator.GREATER_THAN -> ">"
            ComparisonOperator.GREATER_THAN_OR_EQUAL -> ">="
            ComparisonOperator.EQUAL -> "="
            ComparisonOperator.NOT_EQUAL -> "<>"
        }

    private fun compareNumeric(
        a: Double,
        b: Double,
    ): Int = if (a == b) 0 else a.compareTo(b)

    private fun isAggregate(value: WhereRuleValue): Boolean = ExpressAggregates.isAggregate(value)

    private fun isNumeric(value: WhereRuleValue): Boolean =
        value is WhereRuleValue.IntegerValue || value is WhereRuleValue.RealValue

    private fun asDouble(value: WhereRuleValue): Double =
        when (value) {
            is WhereRuleValue.IntegerValue -> value.value.toDouble()
            is WhereRuleValue.RealValue -> value.value
            else -> error("asDouble called with a non-numeric value $value")
        }
}
