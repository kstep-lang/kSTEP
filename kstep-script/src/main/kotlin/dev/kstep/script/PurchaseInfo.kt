package dev.kstep.script

/** What the user states about a bought part (ADR-0213). Free text, never completed or checked. Experimental until 1.0. */
data class PurchaseInfo(
    val designation: String,
    val supplier: String? = null,
    val orderNumber: String? = null,
) {
    /** All three are free text, the order number too: it is no identity like the part number (ADR-0205). */
    internal fun cleaned(display: DisplayText): PurchaseInfo =
        PurchaseInfo(
            display.clean(designation),
            supplier?.let { display.clean(it) },
            orderNumber?.let { display.clean(it) },
        )
}
