package dev.kstep.express.validation

/** The values of one running user FUNCTION call: its parameters and `LOCAL`s (lower-case names). Per call, never shared. */
internal class Frame(
    val function: UserFunction,
    val values: HashMap<String, WhereRuleValue>,
)

/**
 * Executes the compiled body of a user-declared `FUNCTION` (ADR-0127). A tree-walking interpreter over the
 * statements [FunctionBodyCompiler] produced; it shares the expression evaluator, the evaluation trace and the
 * single nesting counter with [WhereRuleEvaluator], so a call body is always evaluated deeper than its call
 * site. Every limit (call depth, executed statements, total nesting) is a [WhereRuleEvaluationException]:
 * a budget is never converted into a verdict. No exceptions are used for control flow.
 */
internal object FunctionInterpreter {
    private sealed interface Outcome {
        data object Continue : Outcome

        class Returned(
            val value: WhereRuleValue,
        ) : Outcome
    }

    fun call(
        call: WhereRuleExpression.FunctionCall,
        attributeValues: Map<String, WhereRuleValue>,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
        bindings: WhereRuleEvaluator.Binding?,
        frame: Frame?,
    ): WhereRuleValue {
        val function = call.function
        val shown = clipForMessage(function.name)
        val arguments =
            call.arguments.map {
                WhereRuleEvaluator.evaluateValue(
                    it,
                    attributeValues,
                    trace,
                    depth + 1,
                    bindings,
                    frame,
                )
            }
        if (++trace.callDepth > function.limits.maxCallDepth) {
            throw WhereRuleEvaluationException(
                "FUNCTION call depth exceeds ${function.limits.maxCallDepth} (recursion in '$shown')",
            )
        }
        try {
            val body = function.body ?: error("FUNCTION '$shown' was called before it was compiled")
            arguments.forEachIndexed { index, argument ->
                val parameter = function.parameters[index]
                if (!matches(parameter.type, argument, trace, function.limits)) {
                    throw WhereRuleEvaluationException(
                        "argument ${index + 1} of '$shown' (${parameter.name} : ${describe(parameter.type)}) " +
                            "has incompatible value ${clipForMessage(argument.toString())}",
                    )
                }
            }
            val values = HashMap<String, WhereRuleValue>()
            function.parameters.forEachIndexed { index, parameter -> values[parameter.name] = arguments[index] }
            val inner = Frame(function, values)
            for (local in function.locals) {
                // The initializer sees the parameters and the LOCALs initialised before it; never the caller.
                val initial =
                    local.initializer?.let {
                        WhereRuleEvaluator.evaluateValue(it, emptyMap(), trace, depth + 1, null, inner)
                    } ?: WhereRuleValue.Unset
                if (initial !is WhereRuleValue.Unset && !matches(local.type, initial, trace, function.limits)) {
                    throw WhereRuleEvaluationException(
                        "initializer of local '${local.name}' in '$shown' has incompatible value " +
                            clipForMessage(initial.toString()),
                    )
                }
                values[local.name] = initial
            }
            val outcome = execute(body, inner, trace, depth + 1)
            val result =
                (outcome as? Outcome.Returned)?.value
                    ?: throw WhereRuleEvaluationException("FUNCTION '$shown' ended without RETURN")
            if (!matches(function.returnType, result, trace, function.limits)) {
                throw WhereRuleEvaluationException(
                    "FUNCTION '$shown' must return ${describe(function.returnType)} but returned " +
                        clipForMessage(result.toString()),
                )
            }
            return result
        } finally {
            trace.callDepth--
        }
    }

    private fun execute(
        statements: List<FunctionStatement>,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): Outcome {
        val limits = frame.function.limits
        for (statement in statements) {
            if (++trace.functionSteps > limits.maxSteps) {
                throw WhereRuleEvaluationException("FUNCTION evaluation exceeds ${limits.maxSteps} steps")
            }
            val outcome = executeOne(statement, frame, trace, depth)
            if (outcome is Outcome.Returned) return outcome
        }
        return Outcome.Continue
    }

    private fun executeOne(
        statement: FunctionStatement,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): Outcome {
        if (depth > MAX_DEPTH) {
            throw WhereRuleEvaluationException("FUNCTION evaluation exceeds $MAX_DEPTH levels of nesting")
        }
        return when (statement) {
            is FunctionStatement.Return ->
                Outcome.Returned(
                    WhereRuleEvaluator.evaluateValue(statement.value, emptyMap(), trace, depth + 1, null, frame),
                )
            is FunctionStatement.Assign -> {
                val value = WhereRuleEvaluator.evaluateValue(statement.value, emptyMap(), trace, depth + 1, null, frame)
                val local =
                    frame.function.locals.firstOrNull { it.name == statement.local }
                        ?: error("assignment target '${statement.local}' is not a LOCAL")
                if (!matches(local.type, value, trace, frame.function.limits)) {
                    throw WhereRuleEvaluationException(
                        "cannot assign ${clipForMessage(value.toString())} to local '${local.name}' " +
                            "(${describe(local.type)}) of '${clipForMessage(frame.function.name)}'",
                    )
                }
                frame.values[local.name] = value
                Outcome.Continue
            }
            is FunctionStatement.If -> {
                val condition =
                    WhereRuleEvaluator.evaluateValue(
                        statement.condition,
                        emptyMap(),
                        trace,
                        depth + 1,
                        null,
                        frame,
                    )
                val holds =
                    (condition as? WhereRuleValue.BooleanValue)?.value
                        ?: throw WhereRuleEvaluationException(
                            "IF condition in '${clipForMessage(frame.function.name)}' must be boolean but got " +
                                clipForMessage(condition.toString()),
                        )
                execute(if (holds) statement.then else statement.otherwise, frame, trace, depth + 1)
            }
            is FunctionStatement.Block -> execute(statement.statements, frame, trace, depth + 1)
            FunctionStatement.Null -> Outcome.Continue
        }
    }

    private const val MAX_DEPTH = 512

    private fun matches(
        type: FunctionValueType,
        value: WhereRuleValue,
        trace: WhereRuleEvaluator.EvaluationTrace,
        limits: FunctionEvaluationLimits,
    ): Boolean =
        when (type) {
            FunctionValueType.Integer -> value is WhereRuleValue.IntegerValue
            // INTEGER is a subtype of NUMBER and, for parameter passing, assignable to REAL.
            FunctionValueType.Real -> value is WhereRuleValue.RealValue || value is WhereRuleValue.IntegerValue
            FunctionValueType.Number -> value is WhereRuleValue.RealValue || value is WhereRuleValue.IntegerValue
            FunctionValueType.Str -> value is WhereRuleValue.StringValue
            FunctionValueType.Bool -> value is WhereRuleValue.BooleanValue
            is FunctionValueType.Aggregate ->
                value is WhereRuleValue.ValueAggregate &&
                    (type.kind == null || type.kind == value.kind) &&
                    value.elements.all {
                        // Every element visit is charged to the step budget: a hostile model must not be able
                        // to turn repeated type checks of huge aggregates into unbounded work.
                        if (++trace.functionSteps > limits.maxSteps) {
                            throw WhereRuleEvaluationException("FUNCTION evaluation exceeds ${limits.maxSteps} steps")
                        }
                        matches(type.element, it, trace, limits)
                    }
        }

    private fun describe(type: FunctionValueType): String =
        when (type) {
            FunctionValueType.Integer -> "INTEGER"
            FunctionValueType.Real -> "REAL"
            FunctionValueType.Number -> "NUMBER"
            FunctionValueType.Str -> "STRING"
            FunctionValueType.Bool -> "BOOLEAN"
            is FunctionValueType.Aggregate -> "${type.kind?.name ?: "AGGREGATE"} OF ${describe(type.element)}"
        }
}
