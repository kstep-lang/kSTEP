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
            return adopt(returnType, result, trace, function.limits)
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
        val adopted = ArrayList<WhereRuleValue>(arguments.size)
        arguments.forEachIndexed { index, argument ->
            val parameter = function.parameters[index]
            val skip = argument is WhereRuleValue.Unset && parameter.name in unsetAllowed
            if (!skip && !matches(parameter.type, argument, trace, function.limits)) {
                throw WhereRuleEvaluationException(
                    "argument ${index + 1} of '$shown' (${parameter.name} : ${describe(parameter.type)}) " +
                        "has incompatible value ${clipForMessage(argument.toString())}",
                )
            }
            adopted += if (skip) argument else adopt(parameter.type, argument, trace, function.limits)
        }
        val values = HashMap<String, WhereRuleValue>()
        function.parameters.forEachIndexed { index, parameter -> values[parameter.name] = adopted[index] }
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
            values[local.name] =
                if (initial is WhereRuleValue.Unset) initial else adopt(local.type, initial, trace, function.limits)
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
                caller.values[argument.name] =
                    if (value is WhereRuleValue.Unset || targetType == null) {
                        value
                    } else {
                        adopt(targetType, value, trace, procedure.limits)
                    }
            }
        } finally {
            trace.callDepth--
        }
    }

    private fun charge(
        trace: WhereRuleEvaluator.EvaluationTrace,
        limits: FunctionEvaluationLimits,
    ) = WhereRuleEvaluator.chargeSteps(trace, limits, 1L)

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
                val labelValue = evaluate(label, frame, trace, depth)
                val matched =
                    WhereRuleEvaluator.valuesEqual(selector, labelValue) {
                        WhereRuleEvaluator.chargeSteps(trace, limits, it)
                    }
                if (matched) {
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
                if (statement.index != null) {
                    assignElement(statement, value, type, frame, trace, depth)
                    return Outcome.Continue
                }
                if (!matches(type, value, trace, frame.function.limits)) {
                    throw WhereRuleEvaluationException(
                        "cannot assign ${clipForMessage(value.toString())} to local '${statement.local}' " +
                            "(${describe(type)}) of '${clipForMessage(frame.function.name)}'",
                    )
                }
                frame.values[statement.local] = adopt(type, value, trace, frame.function.limits)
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
            is FunctionStatement.AggregateMutation -> {
                mutate(statement, frame, trace, depth)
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
            FunctionValueType.Binary -> value is WhereRuleValue.BinaryValue
            is FunctionValueType.Aggregate ->
                when (value) {
                    // An ARRAY value is accepted by `AGGREGATE OF` only (ADR-0147).
                    is WhereRuleValue.ArrayValue ->
                        type.kind == null &&
                            checkAggregateSize(value.size, limits) &&
                            value.elements.all {
                                charge(trace, limits)
                                matches(type.element, it, trace, limits)
                            }
                    is WhereRuleValue.ValueAggregate ->
                        (type.kind == null || value.literal || type.kind == value.kind) &&
                            requireBounds(type, value.size) &&
                            checkAggregateSize(value.size, limits) &&
                            value.elements.all {
                                // Every element visit is charged to the step budget: a hostile model must not be
                                // able to turn repeated type checks of huge aggregates into unbounded work.
                                charge(trace, limits)
                                matches(type.element, it, trace, limits)
                            }
                    else -> false
                }
            is FunctionValueType.ArrayOf -> matchesArray(type, value, trace, limits)
        }

    // `ARRAY [l:u] OF T` (ADR-0147). An ARRAY value must have exactly the declared bounds; an aggregate literal
    // is accepted if it has exactly the declared number of elements. A wrong shape is a precise failure, not a
    // plain mismatch, because the rule author needs to know which bound is wrong. The declared size is checked
    // against maxAggregateSize before any element is visited.
    private fun matchesArray(
        type: FunctionValueType.ArrayOf,
        value: WhereRuleValue,
        trace: WhereRuleEvaluator.EvaluationTrace,
        limits: FunctionEvaluationLimits,
    ): Boolean {
        val lower = type.lower
        val upper = type.upper
        val elements: List<WhereRuleValue>
        when {
            value is WhereRuleValue.ArrayValue -> {
                if (lower != null && (value.lowerIndex != lower || value.upperIndex != upper)) {
                    throw WhereRuleEvaluationException(
                        "ARRAY bounds [${value.lowerIndex}:${value.upperIndex}] do not match declared [$lower:$upper]",
                    )
                }
                elements = value.elements
            }
            value is WhereRuleValue.ValueAggregate && value.literal -> {
                if (lower == null || upper == null) {
                    throw WhereRuleEvaluationException(
                        "an aggregate literal needs declared ARRAY bounds; a generic ARRAY OF parameter takes " +
                            "an ARRAY value only (ADR-0147)",
                    )
                }
                val declared = upper - lower + 1L
                if (declared > limits.maxAggregateSize.toLong()) {
                    throw WhereRuleEvaluationException(
                        "ARRAY [$lower:$upper] has $declared elements, which exceeds maxAggregateSize " +
                            limits.maxAggregateSize,
                    )
                }
                if (value.size.toLong() != declared) {
                    throw WhereRuleEvaluationException(
                        "ARRAY [$lower:$upper] expects $declared elements but the literal has ${value.size}",
                    )
                }
                elements = value.elements
            }
            else -> return false
        }
        checkAggregateSize(elements.size, limits)
        return elements.all {
            charge(trace, limits)
            if (it is WhereRuleValue.Unset) type.optional else matches(type.element, it, trace, limits)
        }
    }

    // A literal `[...]` (ADR-0141) that passed [matches] takes the kind of its target type; for SET the elements must
    // be pairwise distinct under `=` (so `1` and `1.0` are duplicates; ADR-0161). Other values are returned as they are.
    private fun adopt(
        type: FunctionValueType,
        value: WhereRuleValue,
        trace: WhereRuleEvaluator.EvaluationTrace,
        limits: FunctionEvaluationLimits,
    ): WhereRuleValue {
        if (type is FunctionValueType.ArrayOf && value is WhereRuleValue.ValueAggregate && value.literal) {
            // matches() has already checked that the bounds are declared and the size is exact.
            val lower = type.lower ?: error("a literal reached a generic ARRAY OF parameter")
            return try {
                WhereRuleValue.ArrayValue.of(lower, value.elements)
            } catch (e: IllegalArgumentException) {
                throw WhereRuleEvaluationException("invalid ARRAY value: ${clipForMessage(e.message ?: "")}")
            }
        }
        if (type !is FunctionValueType.Aggregate || value !is WhereRuleValue.ValueAggregate || !value.literal) {
            return value
        }
        val kind = type.kind ?: AggregateKind.LIST
        if (kind == AggregateKind.SET) {
            ExpressAggregates.requireDistinctSetLiteral(value.elements) { charge(trace, limits) }
        }
        return WhereRuleValue.ValueAggregate.of(kind, value.elements)
    }

    // `a[i] := v` (ADR-0162). Order: value, index, then the element type, then the bounds. ArrayValue is
    // immutable, so a new array is stored in the frame; nothing that holds the old one can see the change.
    private fun assignElement(
        statement: FunctionStatement.Assign,
        value: WhereRuleValue,
        type: FunctionValueType,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ) {
        val limits = frame.function.limits
        val name = clipForMessage(statement.local)
        val index =
            WhereRuleEvaluator.evaluateValue(
                statement.index ?: error("no index"),
                emptyMap(),
                trace,
                depth + 1,
                null,
                frame,
            )
        val array = frame.values[statement.local]
        if (array !is WhereRuleValue.ArrayValue || type !is FunctionValueType.ArrayOf) {
            throw WhereRuleEvaluationException("cannot assign element of '$name': the ARRAY is unset (?)")
        }
        if (value is WhereRuleValue.Unset) {
            if (!type.optional) {
                throw WhereRuleEvaluationException(
                    "cannot assign ? to element of '$name' (${describe(type)} is not OPTIONAL)",
                )
            }
        } else if (!matches(type.element, value, trace, limits)) {
            throw WhereRuleEvaluationException(
                "cannot assign ${clipForMessage(value.toString())} to element of '$name' " +
                    "(${describe(type)}) of '${clipForMessage(frame.function.name)}'",
            )
        }
        frame.values[statement.local] =
            ExpressArithmetic.replaceArrayElement(array, index, value) {
                WhereRuleEvaluator.chargeSteps(trace, limits, it)
            }
    }

    // INSERT(v, e, p) / REMOVE(v, p) on a LIST variable (ADR-0141). Copy-on-write: values are shared by aliasing,
    // so a new aggregate is stored, never the old one changed. The copy is charged 1 + size steps. Order of
    // evaluation: the element, then the position.
    private fun mutate(
        statement: FunctionStatement.AggregateMutation,
        frame: Frame,
        trace: WhereRuleEvaluator.EvaluationTrace,
        depth: Int,
    ) {
        val limits = frame.function.limits
        val keyword = statement.kind.name
        val name = clipForMessage(statement.variable)
        val element = statement.element?.let { evaluate(it, frame, trace, depth) }
        val position = requireInteger(evaluate(statement.position, frame, trace, depth), "$keyword position")
        val current =
            frame.values[statement.variable]
                ?: error("$keyword target '${statement.variable}' is not a variable of ${frame.function.name}")
        if (current is WhereRuleValue.Unset) {
            throw WhereRuleEvaluationException("$keyword on an unset (?) aggregate '$name'")
        }
        val list =
            (current as? WhereRuleValue.ValueAggregate)?.takeIf { it.kind == AggregateKind.LIST }
                ?: throw WhereRuleEvaluationException(
                    "$keyword requires a LIST but '$name' holds ${clipForMessage(current.toString())}",
                )
        val size = list.size
        val declared =
            frame.function.assignable[statement.variable] as? FunctionValueType.Aggregate
                ?: error("$keyword target '${statement.variable}' has no aggregate type")
        WhereRuleEvaluator.chargeSteps(trace, limits, 1L + size)
        val updated = ArrayList<WhereRuleValue>(size + 1)
        if (statement.kind == MutationKind.INSERT) {
            if (position < 0 || position > size) {
                throw WhereRuleEvaluationException("INSERT position $position is outside 0..$size for '$name'")
            }
            val elementType = declared.element
            val value = element ?: error("INSERT without an element")
            if (!matches(elementType, value, trace, limits)) {
                throw WhereRuleEvaluationException(
                    "INSERT element ${clipForMessage(value.toString())} does not fit ${describe(elementType)} " +
                        "elements of '$name'",
                )
            }
            val upper = declared.bounds?.upper
            if (upper != null && size + 1 > upper) {
                throw WhereRuleEvaluationException(
                    "INSERT would grow '$name' beyond its declared upper bound ${describe(declared)}",
                )
            }
            if (size + 1 > limits.maxAggregateSize) {
                throw WhereRuleEvaluationException(
                    "INSERT would grow '$name' beyond maxAggregateSize ${limits.maxAggregateSize}",
                )
            }
            val at = position.toInt()
            updated.addAll(list.elements.subList(0, at))
            updated.add(value)
            updated.addAll(list.elements.subList(at, size))
        } else {
            if (position < 1 || position > size) {
                throw WhereRuleEvaluationException("REMOVE position $position is outside 1..$size for '$name'")
            }
            val lower = declared.bounds?.lower
            if (lower != null && size - 1 < lower) {
                throw WhereRuleEvaluationException(
                    "REMOVE would shrink '$name' below its declared lower bound ${describe(declared)}",
                )
            }
            val at = position.toInt() - 1
            updated.addAll(list.elements.subList(0, at))
            updated.addAll(list.elements.subList(at + 1, size))
        }
        frame.values[statement.variable] =
            try {
                WhereRuleValue.ValueAggregate.of(AggregateKind.LIST, updated)
            } catch (e: IllegalArgumentException) {
                throw WhereRuleEvaluationException(
                    "${statement.kind.name} produced an invalid aggregate: ${clipForMessage(e.message ?: "")}",
                )
            }
    }

    // A declared LIST/SET/BAG bound violation is an evaluation error, never a plain mismatch or UNKNOWN (ADR-0163).
    private fun requireBounds(
        type: FunctionValueType.Aggregate,
        size: Int,
    ): Boolean {
        val bounds = type.bounds ?: return true
        if (size < bounds.lower || (bounds.upper != null && size > bounds.upper)) {
            throw WhereRuleEvaluationException(
                "${describe(type)} has $size elements, declared bounds [${bounds.lower}:${bounds.upper ?: "?"}]",
            )
        }
        return true
    }

    // Hard cap on aggregate values crossing a function boundary (ADR-0131); a budget failure, never a verdict.
    private fun checkAggregateSize(
        size: Int,
        limits: FunctionEvaluationLimits,
    ): Boolean {
        if (size > limits.maxAggregateSize) {
            throw WhereRuleEvaluationException(
                "aggregate of $size elements exceeds maxAggregateSize ${limits.maxAggregateSize}",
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
            FunctionValueType.Binary -> "BINARY"
            is FunctionValueType.Aggregate -> {
                val bounds = type.bounds?.let { " [${it.lower}:${it.upper ?: "?"}]" } ?: ""
                "${type.kind?.name ?: "AGGREGATE"}$bounds OF ${describe(type.element)}"
            }
            is FunctionValueType.ArrayOf -> {
                val bounds = if (type.lower != null) " [${type.lower}:${type.upper}]" else ""
                "ARRAY$bounds OF ${if (type.optional) "OPTIONAL " else ""}${describe(type.element)}"
            }
        }
}
