package dev.kstep.express.validation

/**
 * EXPRESS operators on BAG/SET/LIST values (ADR-0146), ISO 10303-11 section 12.6 in the kSTEP variant without `?`:
 * `+` (union/append), `-` (difference), `*` (intersection), `<=`/`>=` (subset/superset), `IN` and the
 * `HIINDEX`/`LOINDEX` functions, plus `=`/`<>` value equality of two LIST or two BAG/SET values (ADR-0151). Every undefined outcome is a [WhereRuleEvaluationException], never a verdict and
 * never an unchecked JVM exception. Stateless: hash structures are created per call.
 *
 * Cost model: the steps `1 + n + m` are charged BEFORE any hashing or allocation, and the result size is checked
 * against `maxAggregateSize` before (lists/bags) or while (sets) the result is built, so repeated unions in a
 * loop can neither consume unbounded time nor unbounded memory.
 */
internal object ExpressAggregates {
    /** Integers beyond this magnitude are not exactly representable as a Double. */
    private const val MAX_EXACT_DOUBLE_INTEGER = 1L shl 53

    private enum class Sort { STRING, NUMBER, BOOLEAN }

    // One side of an operator: either an aggregate (kind + elements) or a single element.
    private class Operand(
        val kind: AggregateKind?,
        val elements: List<WhereRuleValue>,
        val literal: Boolean,
    ) {
        val isAggregate: Boolean get() = kind != null
    }

    fun isAggregate(value: WhereRuleValue): Boolean =
        value is WhereRuleValue.InstanceAggregate ||
            value is WhereRuleValue.ValueAggregate ||
            value is WhereRuleValue.ArrayValue

    /** `left op right` for `+ - *` where at least one operand is an aggregate. */
    fun binary(
        op: ArithmeticOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
        limits: FunctionEvaluationLimits,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        val symbol = symbol(op)
        if (op != ArithmeticOperator.ADD && op != ArithmeticOperator.SUBTRACT && op != ArithmeticOperator.MULTIPLY) {
            throw WhereRuleEvaluationException("'$symbol' is not defined for aggregates (ADR-0146)")
        }
        val l = operand(symbol, left)
        val r = operand(symbol, right)
        if (!l.isAggregate && !r.isAggregate) {
            throw WhereRuleEvaluationException("'$symbol' on aggregates needs at least one aggregate operand")
        }
        charge(1L + l.elements.size + r.elements.size)
        return when (op) {
            ArithmeticOperator.ADD -> union(l, r, limits)
            ArithmeticOperator.SUBTRACT -> difference(l, r, limits)
            else -> intersection(l, r, limits)
        }
    }

    /** A SET literal must be pairwise distinct under `=` (INTEGER/REAL promotion, -0.0 = 0.0); ADR-0161. */
    fun requireDistinctSetLiteral(
        elements: List<WhereRuleValue>,
        charge: () -> Unit,
    ) {
        val keyer = Keyer(elements)
        val seen = HashSet<Any>()
        for (element in elements) {
            charge()
            if (!seen.add(keyer.key(element))) {
                throw WhereRuleEvaluationException(
                    "SET value built from a literal contains a duplicate element ${clipForMessage(element.toString())}",
                )
            }
        }
    }

    /** `left <= right` (subset) or `left >= right` (superset) of two BAG/SET values. */
    fun subset(
        op: ComparisonOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit,
    ): Boolean {
        val symbol = if (op == ComparisonOperator.LESS_THAN_OR_EQUAL) "<=" else ">="
        val l = operand(symbol, left)
        val r = operand(symbol, right)
        if (!l.isAggregate || !r.isAggregate) {
            throw WhereRuleEvaluationException(
                "'$symbol' on aggregates requires two aggregate operands (BAG or SET) (ADR-0146)",
            )
        }
        val (a, b) = resolveBagOrSet(symbol, l, r)
        charge(1L + a.elements.size + b.elements.size)
        val all = a.elements + b.elements
        checkSort(symbol, all)
        val keyer = Keyer(all)
        requireUniqueSet(symbol, a, keyer)
        requireUniqueSet(symbol, b, keyer)
        val small = if (op == ComparisonOperator.LESS_THAN_OR_EQUAL) a else b
        val large = if (op == ComparisonOperator.LESS_THAN_OR_EQUAL) b else a
        val counts = counts(large, keyer)
        val seen = HashMap<Any, Int>()
        for (element in small.elements) {
            val key = keyer.key(element)
            val needed = if (small.kind == AggregateKind.SET) 1 else (seen.merge(key, 1, Int::plus) ?: 1)
            if ((counts[key] ?: 0) < needed) return false
        }
        return true
    }

    /**
     * `left = right` / `left <> right` of two LIST or two BAG/SET values (ADR-0151); `<>` is the negation (there is
     * no UNKNOWN). Every element is checked before any shortcut so that a `?` element is always an error.
     */
    fun equality(
        op: ComparisonOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
        charge: (Long) -> Unit,
    ): Boolean {
        require(op == ComparisonOperator.EQUAL || op == ComparisonOperator.NOT_EQUAL)
        val symbol = if (op == ComparisonOperator.EQUAL) "=" else "<>"
        val l = operand(symbol, left)
        val r = operand(symbol, right)
        if (!l.isAggregate || !r.isAggregate) {
            throw WhereRuleEvaluationException(
                "'$symbol' on aggregates requires two aggregate operands; use IN or SIZEOF() (ADR-0151)",
            )
        }
        val (a, b) = resolveForEquality(symbol, l, r)
        charge(1L + a.elements.size + b.elements.size)
        val all = a.elements + b.elements
        checkSort(symbol, all)
        val keyer = Keyer(all)
        requireUniqueSet(symbol, a, keyer)
        requireUniqueSet(symbol, b, keyer)
        val equal =
            if (a.kind == AggregateKind.LIST) {
                a.elements.size == b.elements.size &&
                    a.elements.indices.all { keyer.key(a.elements[it]) == keyer.key(b.elements[it]) }
            } else {
                a.elements.size == b.elements.size && counts(a, keyer) == counts(b, keyer)
            }
        return if (op == ComparisonOperator.EQUAL) equal else !equal
    }

    // Both operands are aggregates: a literal adopts the other kind; LIST pairs only with LIST, BAG with BAG/SET.
    private fun resolveForEquality(
        symbol: String,
        left: Operand,
        right: Operand,
    ): Pair<Operand, Operand> {
        if (left.literal && right.literal) throw WhereRuleEvaluationException(literalKindMessage(symbol))
        val a = if (left.literal) adopt(left, right.kind!!) else left
        val b = if (right.literal) adopt(right, left.kind!!) else right
        if ((a.kind == AggregateKind.LIST) != (b.kind == AggregateKind.LIST)) {
            throw WhereRuleEvaluationException("'$symbol' cannot compare a LIST with a BAG/SET (ADR-0151)")
        }
        return a to b
    }

    /** `element IN aggregate`; the aggregate may be of any kind (also a LIST or an unadopted literal). */
    fun membership(
        element: WhereRuleValue,
        aggregate: WhereRuleValue,
        charge: (Long) -> Unit,
    ): Boolean {
        val values =
            when (aggregate) {
                is WhereRuleValue.ValueAggregate -> aggregate.elements
                is WhereRuleValue.ArrayValue ->
                    throw WhereRuleEvaluationException("'IN' is not defined for ARRAY values (ADR-0147)")
                is WhereRuleValue.InstanceAggregate ->
                    throw WhereRuleEvaluationException(
                        "'IN' on an aggregate of entity instances is not supported (instance equality is not " +
                            "modelled) (ADR-0146)",
                    )
                else ->
                    throw WhereRuleEvaluationException(
                        "'IN' requires an aggregate on the right but got ${clipForMessage(aggregate.toString())}",
                    )
            }
        val probe = requireElement("IN", element)
        charge(1L + values.size)
        if (values.isEmpty()) return false
        val all = values + probe
        checkSort("IN", all)
        val keyer = Keyer(all)
        val keys = HashSet<Any>()
        for (v in values) keys.add(keyer.key(v))
        return keyer.key(probe) in keys
    }

    /**
     * `HIINDEX`/`LOINDEX`/`HIBOUND`/`LOBOUND`. For an ARRAY value they are its upper/lower index (ADR-0147). For
     * LIST/BAG/SET, `HIINDEX(a)` is the number of elements and `LOINDEX(a)` is 1 (ADR-0146); `HIBOUND`/`LOBOUND`
     * need declared bounds, which such values do not carry, and are refused.
     */
    fun indexBound(
        function: IndexBoundFunction,
        operand: WhereRuleValue,
    ): WhereRuleValue.IntegerValue {
        if (operand is WhereRuleValue.ArrayValue) {
            val upper = function == IndexBoundFunction.HIINDEX || function == IndexBoundFunction.HIBOUND
            return WhereRuleValue.IntegerValue(if (upper) operand.upperIndex else operand.lowerIndex)
        }
        val size =
            when (operand) {
                is WhereRuleValue.ValueAggregate -> operand.size
                is WhereRuleValue.InstanceAggregate -> operand.size
                else ->
                    throw WhereRuleEvaluationException(
                        "$function() requires an aggregate but got ${clipForMessage(operand.toString())}",
                    )
            }
        if (function == IndexBoundFunction.HIBOUND || function == IndexBoundFunction.LOBOUND) {
            throw WhereRuleEvaluationException(
                "$function() of a LIST/BAG/SET needs declared bounds, which values do not carry; it is defined " +
                    "for ARRAY values only (ADR-0147)",
            )
        }
        return WhereRuleValue.IntegerValue(if (function == IndexBoundFunction.HIINDEX) size.toLong() else 1L)
    }

    // ---- operators -------------------------------------------------------------------------------------------

    private fun union(
        left: Operand,
        right: Operand,
        limits: FunctionEvaluationLimits,
    ): WhereRuleValue {
        val kind: AggregateKind
        val a: Operand
        val b: Operand
        var literalResult = false
        if (left.isAggregate && right.isAggregate) {
            if (left.literal && right.literal) {
                kind = AggregateKind.LIST
                literalResult = true
                a = left
                b = right
            } else if (left.literal || right.literal) {
                val other = if (left.literal) right else left
                kind = other.kind!!
                a = if (left.literal) adopt(left, kind) else left
                b = if (right.literal) adopt(right, kind) else right
            } else {
                if ((left.kind == AggregateKind.LIST) != (right.kind == AggregateKind.LIST)) {
                    val other = if (left.kind == AggregateKind.LIST) right.kind else left.kind
                    throw WhereRuleEvaluationException("'+' cannot combine a LIST with a $other (ADR-0146)")
                }
                kind = left.kind!!
                a = left
                b = right
            }
        } else {
            val agg = if (left.isAggregate) left else right
            kind = agg.kind!!
            literalResult = agg.literal
            a = left
            b = right
        }
        val all = a.elements + b.elements
        checkSort("+", all)
        val total = a.elements.size.toLong() + b.elements.size.toLong()
        val result = ArrayList<WhereRuleValue>()
        if (kind == AggregateKind.SET) {
            val keyer = Keyer(all)
            requireUniqueSet("+", a, keyer)
            requireUniqueSet("+", b, keyer)
            val seen = HashSet<Any>()
            for (v in a.elements + b.elements) {
                if (seen.add(keyer.key(v))) {
                    if (result.size >= limits.maxAggregateSize) throw tooLarge("+", limits)
                    result.add(v)
                }
            }
        } else {
            if (total > limits.maxAggregateSize.toLong()) throw tooLarge("+", limits)
            result.addAll(a.elements)
            result.addAll(b.elements)
        }
        return build(kind, result, literalResult)
    }

    private fun difference(
        left: Operand,
        right: Operand,
        limits: FunctionEvaluationLimits,
    ): WhereRuleValue {
        if (!left.isAggregate) {
            throw WhereRuleEvaluationException(
                "'-' requires an aggregate on the left; 'element - aggregate' is not defined (ADR-0146)",
            )
        }
        val (a, b) =
            if (right.isAggregate) {
                resolveBagOrSet("-", left, right)
            } else {
                if (left.literal) {
                    throw WhereRuleEvaluationException(literalKindMessage("-"))
                }
                if (left.kind == AggregateKind.LIST) listRejected("-")
                left to right
            }
        val all = a.elements + b.elements
        checkSort("-", all)
        val keyer = Keyer(all)
        requireUniqueSet("-", a, keyer)
        requireUniqueSet("-", b, keyer)
        val result = ArrayList<WhereRuleValue>()
        if (a.kind == AggregateKind.BAG) {
            val remaining = counts(b, keyer)
            for (v in a.elements) {
                val key = keyer.key(v)
                val n = remaining[key] ?: 0
                if (n > 0) remaining[key] = n - 1 else result.add(v)
            }
        } else {
            val drop = HashSet<Any>()
            for (v in b.elements) drop.add(keyer.key(v))
            for (v in a.elements) if (keyer.key(v) !in drop) result.add(v)
        }
        if (result.size > limits.maxAggregateSize) throw tooLarge("-", limits)
        return build(a.kind!!, result, false)
    }

    private fun intersection(
        left: Operand,
        right: Operand,
        limits: FunctionEvaluationLimits,
    ): WhereRuleValue {
        if (!left.isAggregate || !right.isAggregate) {
            throw WhereRuleEvaluationException(
                "'*' requires two aggregate operands (BAG or SET) (ADR-0146)",
            )
        }
        val (a, b) = resolveBagOrSet("*", left, right)
        val all = a.elements + b.elements
        checkSort("*", all)
        val keyer = Keyer(all)
        requireUniqueSet("*", a, keyer)
        requireUniqueSet("*", b, keyer)
        val resultKind =
            if (a.kind == AggregateKind.BAG && b.kind == AggregateKind.BAG) AggregateKind.BAG else AggregateKind.SET
        val result = ArrayList<WhereRuleValue>()
        val remaining = counts(b, keyer)
        for (v in a.elements) {
            val key = keyer.key(v)
            val n = remaining[key] ?: 0
            if (n > 0) {
                remaining[key] = if (resultKind == AggregateKind.BAG) n - 1 else 0
                result.add(v)
            }
        }
        if (result.size > limits.maxAggregateSize) throw tooLarge("*", limits)
        return build(resultKind, result, false)
    }

    // ---- operands and literals ---------------------------------------------------------------------------------

    private fun operand(
        symbol: String,
        value: WhereRuleValue,
    ): Operand =
        when (value) {
            is WhereRuleValue.ValueAggregate -> Operand(value.kind, value.elements, value.literal)
            is WhereRuleValue.InstanceAggregate ->
                throw WhereRuleEvaluationException(
                    "'$symbol' on aggregates of entity instances is not supported (instance equality is not " +
                        "modelled) (ADR-0146)",
                )
            is WhereRuleValue.ArrayValue ->
                throw WhereRuleEvaluationException("'$symbol' is not defined for ARRAY values (ADR-0147)")
            is WhereRuleValue.Unset ->
                throw WhereRuleEvaluationException("'$symbol' has an indeterminate (?) operand")
            else -> Operand(null, listOf(requireElement(symbol, value)), false)
        }

    private fun requireElement(
        symbol: String,
        value: WhereRuleValue,
    ): WhereRuleValue =
        when (value) {
            is WhereRuleValue.StringValue,
            is WhereRuleValue.IntegerValue,
            is WhereRuleValue.RealValue,
            is WhereRuleValue.BooleanValue,
            -> value
            is WhereRuleValue.Unset -> throw WhereRuleEvaluationException("'$symbol' has an indeterminate (?) operand")
            is WhereRuleValue.ValueAggregate,
            is WhereRuleValue.InstanceAggregate,
            is WhereRuleValue.ArrayValue,
            -> throw WhereRuleEvaluationException("'$symbol': nested aggregates are not modelled (ADR-0146)")
            else ->
                throw WhereRuleEvaluationException(
                    "'$symbol' cannot use ${clipForMessage(value.toString())} as an aggregate element",
                )
        }

    // Both operands are aggregates and neither may stay a LIST: a literal adopts the other operand's kind.
    private fun resolveBagOrSet(
        symbol: String,
        left: Operand,
        right: Operand,
    ): Pair<Operand, Operand> {
        if (left.literal && right.literal) throw WhereRuleEvaluationException(literalKindMessage(symbol))
        val a = if (left.literal) adopt(left, right.kind!!) else left
        val b = if (right.literal) adopt(right, left.kind!!) else right
        if (a.kind == AggregateKind.LIST || b.kind == AggregateKind.LIST) listRejected(symbol)
        return a to b
    }

    // A literal (a LIST that has not adopted a kind yet) takes the kind of the other operand (ADR-0141, ADR-0146).
    private fun adopt(
        literal: Operand,
        kind: AggregateKind,
    ): Operand = Operand(kind, literal.elements, false)

    private fun listRejected(symbol: String): Nothing =
        throw WhereRuleEvaluationException(
            "'$symbol' is not defined for a LIST; only BAG and SET are supported (ADR-0146)",
        )

    private fun literalKindMessage(symbol: String) =
        "'$symbol': the aggregate kind of two literals cannot be determined; assign one to a typed LOCAL (ADR-0146)"

    // A SET operand with duplicates is faulty caller data: refuse instead of silently deduplicating.
    private fun requireUniqueSet(
        symbol: String,
        operand: Operand,
        keyer: Keyer,
    ) {
        if (operand.kind != AggregateKind.SET) return
        val seen = HashSet<Any>()
        for (v in operand.elements) {
            if (!seen.add(keyer.key(v))) {
                throw WhereRuleEvaluationException("'$symbol' has a SET operand with duplicate elements")
            }
        }
    }

    private fun counts(
        operand: Operand,
        keyer: Keyer,
    ): HashMap<Any, Int> {
        val map = HashMap<Any, Int>()
        for (v in operand.elements) {
            val key = keyer.key(v)
            if (operand.kind == AggregateKind.SET) map[key] = 1 else map.merge(key, 1, Int::plus)
        }
        return map
    }

    private fun build(
        kind: AggregateKind,
        elements: List<WhereRuleValue>,
        literal: Boolean,
    ): WhereRuleValue {
        try {
            return if (literal) {
                WhereRuleValue.ValueAggregate.literalOf(elements)
            } else {
                WhereRuleValue.ValueAggregate.of(kind, elements)
            }
        } catch (e: IllegalArgumentException) {
            val reason = clipForMessage(e.message ?: "")
            throw WhereRuleEvaluationException("aggregate elements must be primitive values: $reason")
        }
    }

    private fun tooLarge(
        symbol: String,
        limits: FunctionEvaluationLimits,
    ) = WhereRuleEvaluationException("'$symbol' result exceeds maxAggregateSize ${limits.maxAggregateSize}")

    // ---- element sort and hashing -------------------------------------------------------------------------------

    private fun sortOf(
        symbol: String,
        value: WhereRuleValue,
    ): Sort =
        when (value) {
            is WhereRuleValue.StringValue -> Sort.STRING
            is WhereRuleValue.IntegerValue,
            is WhereRuleValue.RealValue,
            -> Sort.NUMBER
            is WhereRuleValue.BooleanValue -> Sort.BOOLEAN
            is WhereRuleValue.Unset -> throw WhereRuleEvaluationException("'$symbol' has an indeterminate (?) element")
            else -> throw WhereRuleEvaluationException("'$symbol': nested aggregates are not modelled (ADR-0146)")
        }

    // Every element must be of one sort (an empty list matches every sort); an Unset element is an error.
    private fun checkSort(
        symbol: String,
        values: List<WhereRuleValue>,
    ) {
        var sort: Sort? = null
        for (v in values) {
            val s = sortOf(symbol, v)
            if (sort == null) {
                sort = s
            } else if (sort != s) {
                throw WhereRuleEvaluationException("'$symbol' combines $sort and $s elements (ADR-0146)")
            }
        }
    }

    /**
     * Canonical hash keys following the `=` semantics (INTEGER/REAL promotion, -0.0 = 0.0). If INTEGER and REAL
     * values are mixed, everything is keyed as Double and an INTEGER beyond 2^53 is refused (the promotion through
     * Double is not transitive there); otherwise INTEGERs stay exact Longs.
     */
    private class Keyer(
        values: List<WhereRuleValue>,
    ) {
        private val doubles: Boolean

        init {
            val hasReal = values.any { it is WhereRuleValue.RealValue }
            val hasInt = values.any { it is WhereRuleValue.IntegerValue }
            doubles = hasReal && hasInt
            if (doubles) {
                for (v in values) {
                    if (v is WhereRuleValue.IntegerValue &&
                        (v.value > MAX_EXACT_DOUBLE_INTEGER || v.value < -MAX_EXACT_DOUBLE_INTEGER)
                    ) {
                        throw WhereRuleEvaluationException(
                            "cannot compare INTEGER beyond 2^53 exactly with REAL elements (ADR-0146)",
                        )
                    }
                }
            }
        }

        fun key(value: WhereRuleValue): Any =
            when (value) {
                is WhereRuleValue.StringValue -> value.value
                is WhereRuleValue.BooleanValue -> value.value
                is WhereRuleValue.IntegerValue -> if (doubles) value.value.toDouble() else value.value
                is WhereRuleValue.RealValue -> if (value.value == 0.0) 0.0 else value.value
                else -> error("unexpected aggregate element $value")
            }
    }

    private fun symbol(op: ArithmeticOperator): String =
        when (op) {
            ArithmeticOperator.ADD -> "+"
            ArithmeticOperator.SUBTRACT -> "-"
            ArithmeticOperator.MULTIPLY -> "*"
            ArithmeticOperator.REAL_DIVIDE -> "/"
            ArithmeticOperator.INTEGER_DIVIDE -> "DIV"
            ArithmeticOperator.MODULO -> "MOD"
            ArithmeticOperator.POWER -> "**"
        }
}
