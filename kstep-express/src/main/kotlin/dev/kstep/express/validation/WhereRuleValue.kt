package dev.kstep.express.validation

/**
 * The runtime value bag [WhereRuleEvaluator] operates on. WHERE rules constrain *instances*,
 * not the schema, so evaluation needs actual attribute values, not [dev.kstep.express.semantic.ExpressType]s.
 */
sealed interface WhereRuleValue {
    data class StringValue(
        val value: String,
    ) : WhereRuleValue

    data class IntegerValue(
        val value: Long,
    ) : WhereRuleValue

    data class RealValue(
        val value: Double,
    ) : WhereRuleValue

    data class BooleanValue(
        val value: Boolean,
    ) : WhereRuleValue

    /**
     * The value of an EXPRESS `OPTIONAL` attribute that was never set — distinct from an empty
     * [StringValue], which is a legitimate, present value. Meaningful only as an
     * [WhereRuleExpression.Exists] operand: [WhereRuleEvaluator] throws
     * [WhereRuleEvaluationException] if `Unset` reaches any other position (a bare
     * [WhereRuleExpression.SelfAttribute] reference, a comparison, an AND/OR/NOT operand) —
     * kSTEP does not model EXPRESS's three-valued (`UNKNOWN`) logic, so an `Unset` value simply
     * cannot participate in anything but presence-checking.
     */
    data object Unset : WhereRuleValue

    /**
     * Marks an entity-typed (reference) attribute that currently has a value. Its only use is
     * `EXISTS(attribute)` on an OPTIONAL reference attribute (ADR-0023): the reference target itself is
     * carried by the instance description's references, never by the value bag, so any other use
     * (comparison, boolean operand) is a [WhereRuleEvaluationException].
     */
    data object EntityReference : WhereRuleValue

    /**
     * An EXPRESS BAG/SET of entity usages (the `USEDIN` result, or an `INVERSE` attribute value).
     * Identity semantics, hence not a data class. Never comparable: only `SIZEOF` consumes it.
     */
    class InstanceAggregate internal constructor(
        val kind: AggregateKind,
        val elements: List<InstanceReference>,
    ) : WhereRuleValue {
        val size: Int get() = elements.size

        override fun toString(): String = "InstanceAggregate($kind, size=$size)"
    }

    /**
     * An EXPRESS LIST/BAG/SET of primitive values (ADR-0126), e.g. the elements of a `LIST OF INTEGER`
     * attribute or the result of a `QUERY` over one. Identity semantics, hence not a data class. Never
     * comparable: only `SIZEOF` and `QUERY` consume it. Elements are restricted to string, integer,
     * real, boolean or [Unset] (a `?` element); nested aggregates are not modelled. Create with [of].
     */
    class ValueAggregate private constructor(
        val kind: AggregateKind,
        val elements: List<WhereRuleValue>,
        /**
         * `true` for the value of an aggregate literal `[...]` (ADR-0141): a LIST that has not yet adopted the
         * kind of a typed boundary (parameter, LOCAL, assignment, return). Not part of equality (identity class).
         */
        internal val literal: Boolean = false,
    ) : WhereRuleValue {
        val size: Int get() = elements.size

        override fun toString(): String = "ValueAggregate($kind, size=$size)"

        companion object {
            /** @throws IllegalArgumentException if an element is not a string, integer, real, boolean or [Unset]. */
            fun of(
                kind: AggregateKind,
                elements: List<WhereRuleValue>,
            ): ValueAggregate = create(kind, elements, false)

            /** A literal-flagged LIST (ADR-0141). Same element rule as [of]. */
            internal fun literalOf(elements: List<WhereRuleValue>): ValueAggregate =
                create(AggregateKind.LIST, elements, true)

            private fun create(
                kind: AggregateKind,
                elements: List<WhereRuleValue>,
                literal: Boolean,
            ): ValueAggregate {
                val copy = elements.toList()
                copy.forEachIndexed { index, element ->
                    require(
                        element is StringValue ||
                            element is IntegerValue ||
                            element is RealValue ||
                            element is BooleanValue ||
                            element is Unset,
                    ) { "aggregate element $index must be a primitive value or Unset but is $element" }
                }
                return ValueAggregate(kind, copy, literal)
            }
        }
    }
}

enum class AggregateKind { BAG, SET, LIST }
