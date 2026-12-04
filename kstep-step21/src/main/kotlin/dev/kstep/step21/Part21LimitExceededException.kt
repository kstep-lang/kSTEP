package dev.kstep.step21

/**
 * Thrown when a DoS/resource guard trips: input source length, instance count, value-nesting
 * depth, reference-chain/topological-sort depth, or the writer's reachability-walk depth. This
 * module is not a general-purpose STEP file importer for arbitrary real-world files; the size caps
 * are those of [Part21ReadLimits] (ADR-0104), all other caps are fixed.
 */
class Part21LimitExceededException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)
