package dev.kstep.geometry

/**
 * What a modelling operation did to one edge of one of its operands, expressed against the edges of
 * the operation's result (indices are the result's `OcctShape.edges` positions). Since ADR-0134 the same type also
 * describes the fate of a FACE (indices are the result's `OcctShape.faces` positions).
 *
 * Derived from OCCT's own `Modified()` / `IsDeleted()` bookkeeping (`BRepBuilderAPI_MakeShape`),
 * read inside the same native critical section as the operation itself.
 */
sealed interface EdgeFate {
    /** The edge survived unchanged and is now the result's edge [index]. */
    data class Kept(
        val index: Int,
    ) : EdgeFate

    /** The edge was modified (shortened, split, merged, moved); [images] are all its successors. */
    data class Modified(
        val images: List<Int>,
    ) : EdgeFate

    /** OCCT reports the edge as removed. */
    data object Deleted : EdgeFate

    /** The edge is neither deleted nor found in the result, and has no recorded successor. */
    data object Lost : EdgeFate

    /** The result edge indices this edge maps to; empty for [Deleted] and [Lost]. */
    val resultEdges: List<Int>
        get() =
            when (this) {
                is Kept -> listOf(index)
                is Modified -> images
                Deleted, Lost -> emptyList()
            }
}

/**
 * Per-operand edge fates of one operation. `operands[k][i]` is the fate of edge `i` of operand `k`
 * (operand order = the operation's argument order; a unary operation has one operand).
 */
data class EdgeHistory(
    val operands: List<List<EdgeFate>>,
    /**
     * ADR-0134: `faceOperands[k][i]` is the fate of FACE `i` of operand `k` ([EdgeFate] is reused for faces), or null
     * when the operation recorded no face history (draft, thicken, recess, a history that did not fit, synthesised
     * histories). Face tracking through such an operation fails closed.
     */
    val faceOperands: List<List<EdgeFate>>? = null,
)

/**
 * A freshly built shape together with the [EdgeHistory] of the operation that produced it.
 * [AutoCloseable] like [OcctShape]; closing releases [shape].
 */
class TrackedShape internal constructor(
    val shape: OcctShape,
    val history: EdgeHistory,
) : AutoCloseable {
    override fun close() = shape.close()
}

private const val FATE_KEPT = 0
private const val FATE_MODIFIED = 1
private const val FATE_DELETED = 2
private const val FATE_LOST = 3

/**
 * Decodes the native history payload `[operandCount, (edgeCount, {status, imageCount, images...}*)*]`, optionally
 * followed by the same layout for faces (ADR-0134). Pure and OCCT-free; every length, count and index is validated
 * before it is used.
 *
 * @param expectedOperandEdgeCounts when non-null, the operand count and each operand's edge count
 *   must match exactly.
 * @param resultEdgeCount every image index must lie in `[0, resultEdgeCount)`.
 * @param expectedOperandFaceCounts when non-null, the face section (if present) must match these counts exactly.
 * @param resultFaceCount every face image index must lie in `[0, resultFaceCount)`.
 * @throws IllegalStateException on any inconsistency.
 */
internal fun decodeEdgeHistory(
    raw: IntArray,
    expectedOperandEdgeCounts: List<Int>?,
    resultEdgeCount: Int,
    expectedOperandFaceCounts: List<Int>? = null,
    resultFaceCount: Int = 0,
): EdgeHistory {
    check(raw.isNotEmpty()) { "native edge history must carry an operand count" }
    check(raw.size <= OcctKernel.MAX_HISTORY_INTS) {
        "native edge history of ${raw.size} ints exceeds ${OcctKernel.MAX_HISTORY_INTS}"
    }
    var pos = 0

    fun next(what: String): Int {
        check(pos < raw.size) { "malformed edge history: truncated while reading $what" }
        return raw[pos++]
    }

    fun readSection(
        kind: String,
        expectedCounts: List<Int>?,
        maxCount: Int,
        resultCount: Int,
    ): List<List<EdgeFate>> {
        val operandCount = next("$kind operand count")
        check(operandCount in 1..2) { "malformed edge history: $kind operand count $operandCount outside [1, 2]" }
        if (expectedCounts != null) {
            check(expectedCounts.size == operandCount) {
                "$kind history has $operandCount operands, expected ${expectedCounts.size}"
            }
        }
        val operands = ArrayList<List<EdgeFate>>(operandCount)
        repeat(operandCount) { k ->
            val count = next("$kind count")
            check(count in 0..maxCount) { "malformed edge history: $kind count $count out of range" }
            if (expectedCounts != null) {
                check(count == expectedCounts[k]) {
                    "$kind history operand $k has $count entries, expected ${expectedCounts[k]}"
                }
            }
            val fates = ArrayList<EdgeFate>(count)
            repeat(count) {
                val status = next("status")
                val imageCount = next("image count")
                check(imageCount in 0..resultCount) { "malformed edge history: image count $imageCount out of range" }
                val images = ArrayList<Int>(imageCount)
                repeat(imageCount) {
                    val image = next("image")
                    check(image in 0 until resultCount) {
                        "malformed edge history: image index $image outside [0, $resultCount)"
                    }
                    images.add(image)
                }
                fates.add(
                    when (status) {
                        FATE_KEPT -> {
                            check(
                                images.size == 1,
                            ) { "malformed edge history: a kept $kind must have exactly one image" }
                            EdgeFate.Kept(images[0])
                        }
                        FATE_MODIFIED -> {
                            check(
                                images.isNotEmpty(),
                            ) { "malformed edge history: a modified $kind needs at least one image" }
                            EdgeFate.Modified(images)
                        }
                        FATE_DELETED -> {
                            check(images.isEmpty()) { "malformed edge history: a deleted $kind cannot have images" }
                            EdgeFate.Deleted
                        }
                        FATE_LOST -> {
                            check(images.isEmpty()) { "malformed edge history: a lost $kind cannot have images" }
                            EdgeFate.Lost
                        }
                        else -> error("malformed edge history: unknown status $status")
                    },
                )
            }
            operands.add(fates)
        }
        return operands
    }
    val operands = readSection("edge", expectedOperandEdgeCounts, OcctKernel.MAX_QUERY_EDGES, resultEdgeCount)
    val faceOperands =
        if (pos < raw.size) {
            readSection("face", expectedOperandFaceCounts, OcctKernel.MAX_QUERY_FACES, resultFaceCount).also {
                check(it.size == operands.size) {
                    "face history has ${it.size} operands, the edge history ${operands.size}"
                }
            }
        } else {
            null
        }
    check(pos == raw.size) { "malformed edge history: ${raw.size - pos} trailing ints" }
    return EdgeHistory(operands, faceOperands)
}
