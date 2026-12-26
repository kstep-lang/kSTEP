package dev.kstep.rules.pack

/**
 * Marks the one way out of a [WithheldValue] (ADR-0210). It is a hurdle for Kotlin code that is compiled against this
 * module, so that a use is visible in a review; it is not a security boundary against scripts.
 */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR, message = "Hands out a number of a values file (ADR-0210).")
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class RevealsWithheldValue

/**
 * A number of a values file with its unit (ADR-0210). Never a data class and not serializable. Equality is identity:
 * there is deliberately no `equals` or `hashCode`, because a hash of the number would give the value away.
 */
class WithheldValue internal constructor(
    internal val number: Double,
    val unit: RuleUnit,
) {
    @RevealsWithheldValue
    fun reveal(): Double = number

    internal fun sameNumber(other: WithheldValue): Boolean = number == other.number

    override fun toString(): String = "(withheld)"
}
