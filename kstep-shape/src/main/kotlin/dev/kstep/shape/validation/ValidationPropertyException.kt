package dev.kstep.shape.validation

/** A request for geometric validation properties (ADR-0223) that kSTEP refuses; [code] is one of [KStepExchangeCodes]. */
class ValidationPropertyException(
    val code: String,
    message: String,
) : RuntimeException(message)

/** Stable codes of the exchange features. Experimental until 1.0. */
object KStepExchangeCodes {
    /** The geometric validation properties cannot be written for this model. */
    const val NOT_EXPORTABLE = "KSTEP-E-001"

    /** The script read withheld values; no validation properties are written with them. */
    const val EXPORT_WITHHELD = "KSTEP-E-002"
}
