package dev.kstep.express.validation

/**
 * EXPRESS arithmetic, LIST indexing, (ADR-0145) STRING `+`, `s[i]`, `s[a:b]` and `LENGTH`, and (ADR-0161)
 * BINARY `b[i]` and `b[a:b]` over [WhereRuleValue]s (ADR-0131), ISO 10303-11 section 12.2.1 in the
 * kSTEP variant without `?`: every undefined outcome (division by zero, overflow, out-of-range index, ...)
 * is a [WhereRuleEvaluationException], never a verdict and never an unchecked JVM exception.
 */
internal object ExpressArithmetic {
    private const val MAX_POWER_ITERATIONS = 64

    // One step per started 256 characters copied or scanned (ADR-0145): bounds the total string work per rule.
    private const val CHARS_PER_STEP = 256L

    fun binary(
        op: ArithmeticOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
    ): WhereRuleValue {
        requireNumeric(op, left)
        requireNumeric(op, right)
        return when (op) {
            ArithmeticOperator.ADD,
            ArithmeticOperator.SUBTRACT,
            ArithmeticOperator.MULTIPLY,
            -> addSubMul(op, left, right)
            ArithmeticOperator.REAL_DIVIDE -> {
                val divisor = asDouble(right)
                if (divisor == 0.0) throw WhereRuleEvaluationException("division by zero in '/'")
                real(asDouble(left) / divisor, "/")
            }
            ArithmeticOperator.INTEGER_DIVIDE,
            ArithmeticOperator.MODULO,
            -> divMod(op, left, right)
            ArithmeticOperator.POWER -> power(left, right)
        }
    }

    /**
     * `a + b` where at least one operand is a STRING (ADR-0145): two STRINGs concatenate, any other pairing is an
     * error. The result length is checked and the steps are charged BEFORE the new string is allocated.
     */
    fun addStrings(
        left: WhereRuleValue,
        right: WhereRuleValue,
        limits: FunctionEvaluationLimits,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        if (left !is WhereRuleValue.StringValue || right !is WhereRuleValue.StringValue) {
            throw WhereRuleEvaluationException(
                "'+' requires two STRING operands or two numeric operands but got ${typeName(
                    left,
                )} and ${typeName(right)}",
            )
        }
        val total = left.value.length.toLong() + right.value.length.toLong()
        if (total > limits.maxStringLength.toLong()) {
            throw WhereRuleEvaluationException(
                "string concatenation result of $total characters exceeds maxStringLength ${limits.maxStringLength}",
            )
        }
        charge(1L + total / CHARS_PER_STEP)
        return WhereRuleValue.StringValue(left.value + right.value)
    }

    /**
     * `s[from:to]` over code points of a STRING (ADR-0145) or over the bits of a BINARY (ADR-0161), both ends
     * inclusive; out-of-range and reversed ranges are errors.
     */
    fun substring(
        aggregate: WhereRuleValue,
        from: WhereRuleValue,
        to: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        if (aggregate is WhereRuleValue.BinaryValue) return binaryRange(aggregate, from, to, charge)
        val text =
            (aggregate as? WhereRuleValue.StringValue)?.value
                ?: throw WhereRuleEvaluationException(
                    if (aggregate is WhereRuleValue.ValueAggregate || aggregate is WhereRuleValue.InstanceAggregate) {
                        "a range [a:b] is only defined for STRING and BINARY (sublists are not supported)"
                    } else {
                        "a range [a:b] requires a STRING or BINARY but got ${describe(aggregate)}"
                    },
                )
        val a = indexOperand(from)
        val b = indexOperand(to)
        charge(1L + text.length / CHARS_PER_STEP)
        val length = text.codePointCount(0, text.length)
        if (a > b) throw WhereRuleEvaluationException("substring range $a:$b is reversed")
        if (a < 1L || b > length.toLong()) {
            throw WhereRuleEvaluationException("substring range $a:$b out of bounds 1..$length")
        }
        val start = text.offsetByCodePoints(0, (a - 1L).toInt())
        val end = text.offsetByCodePoints(start, (b - a + 1L).toInt())
        return WhereRuleValue.StringValue(text.substring(start, end))
    }

    // b[from:to] (ADR-0161). Bounds are compared as Long before any toInt; the steps are charged before the copy.
    private fun binaryRange(
        binary: WhereRuleValue.BinaryValue,
        from: WhereRuleValue,
        to: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        val a = indexOperand(from)
        val b = indexOperand(to)
        val length = binary.bitLength
        if (a > b) throw WhereRuleEvaluationException("BINARY range $a:$b is reversed")
        if (a < 1L || b > length.toLong()) {
            throw WhereRuleEvaluationException("BINARY range $a:$b out of bounds 1..$length")
        }
        charge(1L + (b - a + 1L) / CHARS_PER_STEP)
        return WhereRuleValue.BinaryValue.of(binary.bits.substring((a - 1L).toInt(), b.toInt()))
    }

    // b[i] (ADR-0161): a BINARY of one bit, counted from 1 from the left.
    private fun indexBinary(
        binary: WhereRuleValue.BinaryValue,
        index: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        val position = indexOperand(index)
        charge(1L)
        val length = binary.bitLength
        if (position < 1L || position > length.toLong()) {
            throw WhereRuleEvaluationException("index $position out of bounds 1..$length")
        }
        val at = (position - 1L).toInt()
        return WhereRuleValue.BinaryValue.of(binary.bits.substring(at, at + 1))
    }

    /** `LENGTH(s)` in code points (ADR-0145). */
    fun length(
        operand: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        val text =
            (operand as? WhereRuleValue.StringValue)?.value
                ?: throw WhereRuleEvaluationException("LENGTH() requires a STRING but got ${describe(operand)}")
        charge(1L + text.length / CHARS_PER_STEP)
        return WhereRuleValue.IntegerValue(text.codePointCount(0, text.length).toLong())
    }

    private fun indexOperand(index: WhereRuleValue): Long =
        (index as? WhereRuleValue.IntegerValue)?.value
            ?: throw WhereRuleEvaluationException("an index must be an INTEGER but got ${describe(index)}")

    private fun typeName(value: WhereRuleValue): String =
        when (value) {
            is WhereRuleValue.StringValue -> "STRING"
            is WhereRuleValue.IntegerValue -> "INTEGER"
            is WhereRuleValue.RealValue -> "REAL"
            is WhereRuleValue.BooleanValue -> "BOOLEAN"
            is WhereRuleValue.ValueAggregate,
            is WhereRuleValue.InstanceAggregate,
            -> "an aggregate"
            else -> describe(value)
        }

    fun unary(
        negate: Boolean,
        operand: WhereRuleValue,
    ): WhereRuleValue =
        when (operand) {
            is WhereRuleValue.IntegerValue ->
                if (negate) {
                    try {
                        WhereRuleValue.IntegerValue(Math.negateExact(operand.value))
                    } catch (_: ArithmeticException) {
                        throw WhereRuleEvaluationException("INTEGER overflow in unary '-'")
                    }
                } else {
                    operand
                }
            is WhereRuleValue.RealValue -> if (negate) real(-operand.value, "unary '-'") else operand
            else -> throw WhereRuleEvaluationException(
                "unary '${if (negate) "-" else "+"}' requires an INTEGER or REAL operand but got ${describe(operand)}",
            )
        }

    fun index(
        aggregate: WhereRuleValue,
        index: WhereRuleValue,
        charge: (Long) -> Unit = {},
    ): WhereRuleValue {
        if (aggregate is WhereRuleValue.StringValue) {
            val text = aggregate.value
            val position = indexOperand(index)
            charge(1L + text.length / CHARS_PER_STEP)
            val length = text.codePointCount(0, text.length)
            if (position < 1L || position > length.toLong()) {
                throw WhereRuleEvaluationException("index $position out of bounds 1..$length")
            }
            val start = text.offsetByCodePoints(0, (position - 1L).toInt())
            return WhereRuleValue.StringValue(text.substring(start, text.offsetByCodePoints(start, 1)))
        }
        if (aggregate is WhereRuleValue.BinaryValue) return indexBinary(aggregate, index, charge)
        if (aggregate is WhereRuleValue.ArrayValue) return indexArray(aggregate, index, charge)
        val list =
            when (aggregate) {
                is WhereRuleValue.ValueAggregate -> {
                    if (aggregate.kind != AggregateKind.LIST) {
                        throw WhereRuleEvaluationException(
                            "indexing a ${aggregate.kind} is not supported: its element order is not defined " +
                                "(only LIST and ARRAY can be indexed)",
                        )
                    }
                    aggregate
                }
                is WhereRuleValue.InstanceAggregate ->
                    throw WhereRuleEvaluationException(
                        "indexing an aggregate of instances is not supported: instance elements cannot be used " +
                            "as values (ADR-0131)",
                    )
                else -> throw WhereRuleEvaluationException(
                    "indexing requires a LIST but got ${describe(aggregate)}",
                )
            }
        val position =
            (index as? WhereRuleValue.IntegerValue)?.value
                ?: throw WhereRuleEvaluationException("an index must be an INTEGER but got ${describe(index)}")
        val size = list.size
        if (position < 1L || position > size.toLong()) {
            throw WhereRuleEvaluationException("index $position out of bounds 1..$size")
        }
        val element = list.elements[(position - 1L).toInt()]
        if (element is WhereRuleValue.Unset) {
            throw WhereRuleEvaluationException("element $position of the LIST is `?` and cannot be used")
        }
        return element
    }

    // ARRAY [l:u]: the index runs over l..u (ADR-0147). Compared as Long before any subtraction, so no overflow.
    private fun indexArray(
        array: WhereRuleValue.ArrayValue,
        index: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue {
        val position =
            (index as? WhereRuleValue.IntegerValue)?.value
                ?: throw WhereRuleEvaluationException("an index must be an INTEGER but got ${describe(index)}")
        charge(1L)
        if (position < array.lowerIndex || position > array.upperIndex) {
            throw WhereRuleEvaluationException(
                "index $position out of bounds ${array.lowerIndex}..${array.upperIndex}",
            )
        }
        val element = array.elements[(position - array.lowerIndex).toInt()]
        if (element is WhereRuleValue.Unset) {
            throw WhereRuleEvaluationException("element $position of the ARRAY is `?` and cannot be used")
        }
        return element
    }

    /**
     * `a[i] := v` on an ARRAY (ADR-0162): a new ARRAY with element [index] replaced; [array] is never changed.
     * Same bounds check and message as reading `a[i]`; the copy is charged 1 + size/256 steps BEFORE it is made.
     */
    fun replaceArrayElement(
        array: WhereRuleValue.ArrayValue,
        index: WhereRuleValue,
        element: WhereRuleValue,
        charge: (Long) -> Unit,
    ): WhereRuleValue.ArrayValue {
        val position =
            (index as? WhereRuleValue.IntegerValue)?.value
                ?: throw WhereRuleEvaluationException("an index must be an INTEGER but got ${describe(index)}")
        if (position < array.lowerIndex || position > array.upperIndex) {
            throw WhereRuleEvaluationException(
                "index $position out of bounds ${array.lowerIndex}..${array.upperIndex}",
            )
        }
        charge(1L + array.size / CHARS_PER_STEP)
        val copy = array.elements.toMutableList()
        copy[(position - array.lowerIndex).toInt()] = element
        return try {
            WhereRuleValue.ArrayValue.of(array.lowerIndex, copy)
        } catch (e: IllegalArgumentException) {
            throw WhereRuleEvaluationException("invalid ARRAY element: ${clipForMessage(e.message ?: "")}")
        }
    }

    private fun addSubMul(
        op: ArithmeticOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
    ): WhereRuleValue {
        val symbol = symbol(op)
        if (left is WhereRuleValue.IntegerValue && right is WhereRuleValue.IntegerValue) {
            return try {
                WhereRuleValue.IntegerValue(
                    when (op) {
                        ArithmeticOperator.ADD -> Math.addExact(left.value, right.value)
                        ArithmeticOperator.SUBTRACT -> Math.subtractExact(left.value, right.value)
                        else -> Math.multiplyExact(left.value, right.value)
                    },
                )
            } catch (_: ArithmeticException) {
                throw WhereRuleEvaluationException("INTEGER overflow in '$symbol'")
            }
        }
        val a = asDouble(left)
        val b = asDouble(right)
        return real(
            when (op) {
                ArithmeticOperator.ADD -> a + b
                ArithmeticOperator.SUBTRACT -> a - b
                else -> a * b
            },
            symbol,
        )
    }

    // DIV truncates towards zero (Kotlin '/'); MOD has the sign of the divisor (floorMod) -- ADR-0131, open question F2.
    private fun divMod(
        op: ArithmeticOperator,
        left: WhereRuleValue,
        right: WhereRuleValue,
    ): WhereRuleValue {
        val symbol = symbol(op)
        val a = (left as? WhereRuleValue.IntegerValue)?.value
        val b = (right as? WhereRuleValue.IntegerValue)?.value
        if (a == null || b == null) {
            throw WhereRuleEvaluationException(
                "'$symbol' requires INTEGER operands but got ${describe(left)} and ${describe(right)}",
            )
        }
        if (b == 0L) throw WhereRuleEvaluationException("division by zero in '$symbol'")
        if (op == ArithmeticOperator.INTEGER_DIVIDE) {
            if (a == Long.MIN_VALUE && b == -1L) throw WhereRuleEvaluationException("INTEGER overflow in 'DIV'")
            return WhereRuleValue.IntegerValue(a / b)
        }
        return WhereRuleValue.IntegerValue(Math.floorMod(a, b))
    }

    private fun power(
        left: WhereRuleValue,
        right: WhereRuleValue,
    ): WhereRuleValue {
        if (left is WhereRuleValue.IntegerValue && right is WhereRuleValue.IntegerValue && right.value >= 0L) {
            if (left.value == 0L && right.value == 0L) throw WhereRuleEvaluationException("0 ** 0 is undefined")
            return WhereRuleValue.IntegerValue(integerPower(left.value, right.value))
        }
        val base = asDouble(left)
        val exponent = asDouble(right)
        if (base == 0.0 && exponent <= 0.0) {
            throw WhereRuleEvaluationException("0 ** ${if (exponent == 0.0) "0" else "negative exponent"} is undefined")
        }
        return real(Math.pow(base, exponent), "**")
    }

    // Square-and-multiply, at most 64 iterations (the exponent is a non-negative Long), exact arithmetic.
    private fun integerPower(
        base: Long,
        exponent: Long,
    ): Long {
        try {
            var result = 1L
            var b = base
            var e = exponent
            var iterations = 0
            while (e > 0L) {
                if (++iterations > MAX_POWER_ITERATIONS) throw ArithmeticException()
                if (e and 1L == 1L) result = Math.multiplyExact(result, b)
                e = e shr 1
                if (e > 0L) b = Math.multiplyExact(b, b)
            }
            return result
        } catch (_: ArithmeticException) {
            throw WhereRuleEvaluationException("INTEGER overflow in '**'")
        }
    }

    // A REAL result must be finite; -0.0 is normalised to 0.0.
    private fun real(
        value: Double,
        operation: String,
    ): WhereRuleValue {
        if (!value.isFinite()) {
            throw WhereRuleEvaluationException("REAL result of $operation is not finite (overflow or undefined)")
        }
        return WhereRuleValue.RealValue(if (value == 0.0) 0.0 else value)
    }

    private fun requireNumeric(
        op: ArithmeticOperator,
        value: WhereRuleValue,
    ) {
        if (value is WhereRuleValue.IntegerValue || value is WhereRuleValue.RealValue) return
        // Aggregates never get here: the evaluator routes them to ExpressAggregates (ADR-0146).
        throw WhereRuleEvaluationException(
            "'${symbol(op)}' requires INTEGER or REAL operands but got ${describe(value)}",
        )
    }

    private fun asDouble(value: WhereRuleValue): Double =
        when (value) {
            is WhereRuleValue.IntegerValue -> value.value.toDouble()
            is WhereRuleValue.RealValue -> value.value
            else -> error("asDouble called with a non-numeric value")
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

    private fun describe(value: WhereRuleValue): String = clipForMessage(value.toString())
}
