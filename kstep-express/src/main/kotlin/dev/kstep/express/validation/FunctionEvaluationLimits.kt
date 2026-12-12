package dev.kstep.express.validation

/**
 * Evaluation budgets for user-declared schema `FUNCTION`s (ADR-0127). The defaults are generous for real
 * schemas; the upper bounds are hard caps that a caller can never raise, so hostile schema text cannot be
 * given an unbounded budget. Exceeding a budget is a [WhereRuleEvaluationException], never a verdict.
 *
 * @property maxCallDepth maximum nesting of function calls (recursion included), 1..[MAX_CALL_DEPTH_CAP]
 * @property maxSteps maximum number of statements executed per rule evaluation, 1..[MAX_STEPS_CAP]
 * @property maxAggregateSize maximum number of elements of an aggregate value crossing a function boundary
 *   (argument, assignment, return), 1..[MAX_AGGREGATE_SIZE_CAP] (ADR-0131)
 * @property maxStringLength maximum length in UTF-16 units of a string produced by `+` (concatenation),
 *   1..[MAX_STRING_LENGTH_CAP] (ADR-0145). It is counted in UTF-16 units because it bounds memory; EXPRESS
 *   positions are code points, and a code-point count is never greater than the UTF-16 length, so the cap is
 *   conservative.
 * @property maxBinaryLength maximum length in bits of a BINARY literal (`%0101`), 1..[MAX_BINARY_LENGTH_CAP]
 *   (ADR-0147). Checked when the literal is built, so a hostile literal is never carried further.
 */
data class FunctionEvaluationLimits(
    val maxCallDepth: Int = DEFAULT_MAX_CALL_DEPTH,
    val maxSteps: Int = DEFAULT_MAX_STEPS,
    val maxAggregateSize: Int = DEFAULT_MAX_AGGREGATE_SIZE,
    val maxStringLength: Int = DEFAULT_MAX_STRING_LENGTH,
    val maxBinaryLength: Int = DEFAULT_MAX_BINARY_LENGTH,
) {
    init {
        require(maxCallDepth in 1..MAX_CALL_DEPTH_CAP) { "maxCallDepth must be in 1..$MAX_CALL_DEPTH_CAP" }
        require(maxSteps in 1..MAX_STEPS_CAP) { "maxSteps must be in 1..$MAX_STEPS_CAP" }
        require(maxAggregateSize in 1..MAX_AGGREGATE_SIZE_CAP) {
            "maxAggregateSize must be in 1..$MAX_AGGREGATE_SIZE_CAP"
        }
        require(maxStringLength in 1..MAX_STRING_LENGTH_CAP) {
            "maxStringLength must be in 1..$MAX_STRING_LENGTH_CAP"
        }
        require(maxBinaryLength in 1..MAX_BINARY_LENGTH_CAP) {
            "maxBinaryLength must be in 1..$MAX_BINARY_LENGTH_CAP"
        }
    }

    companion object {
        const val DEFAULT_MAX_CALL_DEPTH = 32
        const val DEFAULT_MAX_STEPS = 100_000
        const val MAX_CALL_DEPTH_CAP = 64
        const val MAX_STEPS_CAP = 1_000_000
        const val DEFAULT_MAX_AGGREGATE_SIZE = 100_000
        const val MAX_AGGREGATE_SIZE_CAP = 1_000_000
        const val DEFAULT_MAX_STRING_LENGTH = 100_000
        const val MAX_STRING_LENGTH_CAP = 1_000_000
        const val DEFAULT_MAX_BINARY_LENGTH = 100_000
        const val MAX_BINARY_LENGTH_CAP = 1_000_000
    }
}
