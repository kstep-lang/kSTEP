package dev.kstep.shape

import dev.kstep.generated.ap242v1.ProductDefinition

/** An earlier revision, without definition or geometry (ADR-0236). Experimental until 1.0. */
data class EarlierRevision(
    val id: String,
    val description: String? = null,
)

/** The stated sequence of the formation of [productDefinition]; [earlier] is ordered newest first. */
class RevisionSequence(
    val productDefinition: ProductDefinition,
    val earlier: List<EarlierRevision>,
)
