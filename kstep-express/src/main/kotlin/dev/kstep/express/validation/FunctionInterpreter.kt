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

        /** [value] is `null` only for the plain `RETURN;` of a PROCEDURE. */
        class Returned(
            val value: WhereRuleValue?,
        ) : Outcome

        /** `ESCAPE;`: leave the innermost REPEAT. */
        data object Escaped : Outcome

        /** `SKIP;`: jump to the end of the current REPEAT iteration. */
        data object Skipped : Outcome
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
            val inner = newFrame(function, arguments, trace, depth, emptySet())
            val body = function.body ?: error("FUNCTION '$shown' was called before it was compiled")
            val outcome = execute(body, inner, trace, depth + 1)
            val returnType = function.returnType ?: error("'$shown' is a PROCEDURE and cannot be called as a FUNCTION")
            val result =
                (outcome as? Outcome.Returned)?.value
                    ?: throw WhereRuleEvaluationException("FUNCTION '$shown' ended without RETURN")
            if (!matches(returnType, result, trace, function.limits)) {
                throw WhereRuleEvaluationException(
                    "FUNCTION '$shown' must return ${describe(returnType)} but returned " +
                        clipForMessage(result.toString()),
                )
            }
            return result
        } finally {
            trace.callDepth--
        }
    }

    // Type-checks the actual arguments and builds the frame of one call (parameters, then LOCALs). A `VAR`
    // parameter whose current value is `?` ([unsetAllowed] holds their names) is passed as it is.
    private fun newFrame(
        function: UserFunction,
        arguments: List<WhereRuleValue>,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
        unsetAllowed: Set<String>,
    ): Frame {
        val shown = clipForMessage(function.name)
        arguments.forEachIndexed { index, argument ->
            val parameter = function.parameters[index]
            val skip = argument is WhereRuleValue.Unset && parameter.name in unsetAllowed
            if (!skip && !matches(parameter.type, argument, trace, function.limits)) {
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
        return inner
    }

    // A PROCEDURE call statement (ADR-0128). VAR parameters are copy-in/copy-out: the caller's current value
    // (even `?`) goes in, the final value is written back once the body ends normally. The build rejects
    // aliasing and non-variable VAR arguments, so this is indistinguishable from reference passing.
    private fun callProcedure(
        statement: FunctionStatement.ProcedureCall,
        caller: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ) {
        val procedure = statement.procedure
        val shown = clipForMessage(procedure.name)
        val arguments =
            statement.arguments.map { argument ->
                when (argument) {
                    is ProcedureArgument.Value ->
                        WhereRuleEvaluator.evaluateValue(
                            argument.expression,
                            emptyMap(),
                            trace,
                            depth + 1,
                            null,
                            caller,
                        )
                    is ProcedureArgument.Variable ->
                        caller.values[argument.name]
                            ?: error("VAR argument '${argument.name}' is not a variable of ${caller.function.name}")
                }
            }
        if (++trace.callDepth > procedure.limits.maxCallDepth) {
            throw WhereRuleEvaluationException(
                "PROCEDURE call depth exceeds ${procedure.limits.maxCallDepth} (recursion in '$shown')",
            )
        }
        try {
            val varNames =
                procedure.parameters
                    .filter { it.isVar }
                    .map { it.name }
                    .toSet()
            val inner = newFrame(procedure, arguments, trace, depth, varNames)
            val body = procedure.body ?: error("PROCEDURE '$shown' was called before it was compiled")
            val outcome = execute(body, inner, trace, depth + 1)
            if (outcome is Outcome.Escaped || outcome is Outcome.Skipped) {
                error("ESCAPE/SKIP left the body of PROCEDURE '$shown'")
            }
            if (outcome is Outcome.Returned && outcome.value != null) error("PROCEDURE '$shown' returned a value")
            statement.arguments.forEachIndexed { index, argument ->
                if (argument !is ProcedureArgument.Variable) return@forEachIndexed
                val value = inner.values[procedure.parameters[index].name] ?: WhereRuleValue.Unset
                val targetType = caller.function.assignable[argument.name]
                if (value !is WhereRuleValue.Unset &&
                    targetType != null &&
                    !matches(targetType, value, trace, procedure.limits)
                ) {
                    throw WhereRuleEvaluationException(
                        "PROCEDURE '$shown' returned ${clipForMessage(value.toString())} in VAR parameter " +
                            "'${procedure.parameters[index].name}', which does not fit '${argument.name}' " +
                            "(${describe(targetType)}) of '${clipForMessage(caller.function.name)}'",
                    )
                }
                caller.values[argument.name] = value
            }
        } finally {
            trace.callDepth--
        }
    }

    private fun charge(
        trace: WhereRuleEvaluator.EvaluationTrace,
        limits: FunctionEvaluationLimits,
    ) {
        if (++trace.functionSteps > limits.maxSteps) {
            throw WhereRuleEvaluationException("FUNCTION evaluation exceeds ${limits.maxSteps} steps")
        }
    }

    private fun evaluate(
        expression: WhereRuleExpression,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): WhereRuleValue = WhereRuleEvaluator.evaluateValue(expression, emptyMap(), trace, depth + 1, null, frame)

    private fun requireInteger(
        value: WhereRuleValue,
        what: String,
    ): Long =
        (value as? WhereRuleValue.IntegerValue)?.value
            ?: throw WhereRuleEvaluationException(
                "$what must be an INTEGER but got ${clipForMessage(value.toString())}",
            )

    private fun requireBoolean(
        value: WhereRuleValue,
        what: String,
    ): Boolean =
        (value as? WhereRuleValue.BooleanValue)?.value
            ?: throw WhereRuleEvaluationException(
                "$what must be boolean but got ${clipForMessage(value.toString())}",
            )

    // ISO 10303-11 section 13.9: bounds and increment are evaluated once; every iteration is charged to the
    // step budget, so no REPEAT (empty control, huge range, nesting) can run unbounded.
    private fun executeRepeat(
        statement: FunctionStatement.Repeat,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): Outcome {
        val limits = frame.function.limits
        val control = statement.increment
        var current = 0L
        var end = 0L
        var step = 1L
        if (control != null) {
            current = requireInteger(evaluate(control.from, frame, trace, depth), "REPEAT start bound")
            end = requireInteger(evaluate(control.to, frame, trace, depth), "REPEAT end bound")
            step =
                control.by?.let { requireInteger(evaluate(it, frame, trace, depth), "REPEAT increment") } ?: 1L
            if (step == 0L) throw WhereRuleEvaluationException("REPEAT increment must not be 0")
        }
        try {
            while (true) {
                if (control != null) {
                    if ((step > 0 && current > end) || (step < 0 && current < end)) break
                    frame.values[control.variable] = WhereRuleValue.IntegerValue(current)
                }
                charge(trace, limits)
                statement.whileCondition?.let {
                    if (!requireBoolean(evaluate(it, frame, trace, depth), "WHILE condition")) break
                }
                val outcome = execute(statement.body, frame, trace, depth + 1)
                if (outcome is Outcome.Returned) return outcome
                if (outcome is Outcome.Escaped) break
                statement.untilCondition?.let {
                    if (requireBoolean(evaluate(it, frame, trace, depth), "UNTIL condition")) break
                }
                if (control != null) {
                    // Overflow means the next value would lie beyond the bound anyway: the loop ends.
                    if (step > 0 && current > Long.MAX_VALUE - step) break
                    if (step < 0 && current < Long.MIN_VALUE - step) break
                    current += step
                }
            }
        } finally {
            if (control != null) frame.values.remove(control.variable)
        }
        return Outcome.Continue
    }

    private fun executeCase(
        statement: FunctionStatement.Case,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): Outcome {
        val limits = frame.function.limits
        val selector = evaluate(statement.selector, frame, trace, depth)
        var chosen: FunctionStatement? = null
        search@ for (action in statement.actions) {
            for (label in action.labels) {
                // Labels are evaluated lazily, first match wins; each one is charged.
                charge(trace, limits)
                if (WhereRuleEvaluator.valuesEqual(selector, evaluate(label, frame, trace, depth))) {
                    chosen = action.statement
                    break@search
                }
            }
        }
        val target = chosen ?: statement.otherwise ?: return Outcome.Continue
        return execute(listOf(target), frame, trace, depth + 1)
    }

    private fun execute(
        statements: List<FunctionStatement>,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ): Outcome {
        val limits = frame.function.limits
        for (statement in statements) {
            charge(trace, limits)
            val outcome = executeOne(statement, frame, trace, depth)
            if (outcome !is Outcome.Continue) return outcome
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
                Outcome.Returned(statement.value?.let { evaluate(it, frame, trace, depth) })
            is FunctionStatement.Assign -> {
                val value = WhereRuleEvaluator.evaluateValue(statement.value, emptyMap(), trace, depth + 1, null, frame)
                val type =
                    frame.function.assignable[statement.local]
                        ?: error("assignment target '${statement.local}' is not assignable")
                if (!matches(type, value, trace, frame.function.limits)) {
                    throw WhereRuleEvaluationException(
                        "cannot assign ${clipForMessage(value.toString())} to local '${statement.local}' " +
                            "(${describe(type)}) of '${clipForMessage(frame.function.name)}'",
                    )
                }
                frame.values[statement.local] = value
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
            is FunctionStatement.Repeat -> executeRepeat(statement, frame, trace, depth)
            is FunctionStatement.Case -> executeCase(statement, frame, trace, depth)
            FunctionStatement.Escape -> Outcome.Escaped
            FunctionStatement.Skip -> Outcome.Skipped
            is FunctionStatement.ProcedureCall -> {
                callProcedure(statement, frame, trace, depth)
                Outcome.Continue
            }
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
                    checkAggregateSize(value, limits) &&
                    value.elements.all {
                        // Every element visit is charged to the step budget: a hostile model must not be able
                        // to turn repeated type checks of huge aggregates into unbounded work.
                        charge(trace, limits)
                        matches(type.element, it, trace, limits)
                    }
        }

    // Hard cap on aggregate values crossing a function boundary (ADR-0131); a budget failure, never a verdict.
    private fun checkAggregateSize(
        value: WhereRuleValue.ValueAggregate,
        limits: FunctionEvaluationLimits,
    ): Boolean {
        if (value.size > limits.maxAggregateSize) {
            throw WhereRuleEvaluationException(
                "aggregate of ${value.size} elements exceeds maxAggregateSize ${limits.maxAggregateSize}",
            )
        }
        return true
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
