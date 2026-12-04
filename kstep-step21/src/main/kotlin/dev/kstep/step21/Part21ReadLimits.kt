package dev.kstep.step21

/**
 * Size limits of one [Part21Reader] pass (DoS guards, ADR-0104). The other guards (value nesting,
 * reference-chain depth, complex-instance parts, identifier length) are fixed and not configurable.
 *
 * [maxSourceLength] counts characters of the source string; callers that decode a file as ISO-8859-1
 * get exactly one character per byte, so for them it is also a byte limit.
 */
data class Part21ReadLimits(
    val maxSourceLength: Int,
    val maxInstances: Int,
) {
    init {
        require(maxSourceLength > 0 && maxInstances > 0) { "Part-21 read limits must be positive" }
    }

    companion object {
        /**
         * Untrusted input: foreign files (`kstep import` enrichment and `--validate`). Chosen so that the worst
         * measured hostile shape of this size still reads in a 1 GB heap (ADR-0104).
         */
        val DEFAULT: Part21ReadLimits = Part21ReadLimits(12_500_000, 250_000)

        /**
         * kSTEP's own freshly written OCCT shape text (`Ap242ShapeExporter` only). Must never exceed [DEFAULT], so
         * that a single exported shape stays readable again (ADR-0104).
         */
        val OWN_OCCT_OUTPUT: Part21ReadLimits = DEFAULT
    }
}
