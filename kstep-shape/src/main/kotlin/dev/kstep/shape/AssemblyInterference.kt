package dev.kstep.shape

import dev.kstep.generated.ap242v1.NextAssemblyUsageOccurrence
import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.BodyRelation
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctGeometryException
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.sqrt

// The pure part of the interference and clearance check (ADR-0216): which pairs are related exactly, what counts as
// a finding and which components cannot be checked. No OCCT call, so it runs in every CI job.

/** A component the check cannot see. [reason] is a stable id such as `no_shape`. */
class UncheckedPart(
    val label: String,
    val partNumber: String?,
    val reason: String,
)

/** The judged relation of two instances. */
sealed interface PairRelation {
    data class Separate(
        val distanceMm: Double,
    ) : PairRelation

    data object Contact : PairRelation

    /** [volumeMm3] is `null` when the intersection is certain but its volume is not. */
    data class Overlap(
        val volumeMm3: Double?,
    ) : PairRelation

    data class NotChecked(
        val reason: String,
    ) : PairRelation
}

/** One exactly related pair; [first] and [second] are indices into the boxes, [finding] marks a violation. */
data class CheckedPair(
    val first: Int,
    val second: Int,
    val relation: PairRelation,
    val finding: Boolean,
    /** The pair has a declared contact (ADR-0219). */
    val contactDeclared: Boolean = false,
)

/**
 * The result of [AssemblyInterference.check]. The [boxSeparatedPairs] were not related exactly: their outer boxes are
 * more than [boxSeparatedMinimumMm] apart.
 */
class PairCheck(
    val pairs: List<CheckedPair>,
    val boxSeparatedPairs: Int,
    val boxSeparatedMinimumMm: Double,
)

/** A limit of the check is exceeded; nothing was computed for the remaining pairs. */
class InterferenceLimitException(
    message: String,
) : RuntimeException(message)

/** Pair selection and judgement of the interference check (ADR-0216, experimental). */
object AssemblyInterference {
    const val MAX_INSTANCES = 256
    const val MAX_EXACT_PAIRS = 2_000

    /** Pairs whose outer boxes are farther apart than this (or the demanded clearance, if larger) are only counted. */
    const val NEAR_DISTANCE_MM = 10.0

    private const val NO_SHAPE = "no_shape"
    private const val UNSUPPORTED_USAGE = "unsupported_usage"
    private const val GEOMETRY_ERROR = "geometry_error"
    private const val TIME_BUDGET = "time_budget"

    /**
     * The components of the assembly usages in [roots] that the geometric expansion leaves out without a word: a leaf
     * component without a shape and a usage that does not connect two product definitions. One entry per usage.
     */
    fun uncheckedUsages(
        roots: List<Any>,
        shaped: Collection<ProductDefinition>,
    ): List<UncheckedPart> {
        val usages = IdentityHashMap<NextAssemblyUsageOccurrence, Boolean>()
        val ordered = ArrayList<NextAssemblyUsageOccurrence>()
        for (r in roots) {
            if (r is NextAssemblyUsageOccurrence && usages.put(r, true) == null) ordered += r
        }
        val withShape = IdentityHashMap<ProductDefinition, Boolean>()
        for (pd in shaped) withShape[pd] = true
        val withChildren = IdentityHashMap<Any, Boolean>()
        for (u in ordered) withChildren[u.relatingProductDefinition] = true
        return ordered.mapNotNull { usage ->
            val parent: Any = usage.relatingProductDefinition
            val child: Any = usage.relatedProductDefinition
            val partNumber = (child as? ProductDefinition)?.formation?.ofProduct?.id
            when {
                parent !is ProductDefinition || child !is ProductDefinition ->
                    UncheckedPart(usage.id, partNumber, UNSUPPORTED_USAGE)
                !withShape.containsKey(child) && !withChildren.containsKey(child) ->
                    UncheckedPart(usage.id, partNumber, NO_SHAPE)
                else -> null
            }
        }
    }

    /**
     * The [placements] the check hands to the expansion. A placement is left out only if its child carries no body
     * (neither itself nor a descendant) but a sketch (itself or a descendant, ADR-0144); the export accepts such a
     * placement and the check has nothing to place. Every other placement is kept, so that a sub-assembly with bodies
     * is never checked at a wrong position and a placement on an empty component stays an error.
     */
    fun bodyPlacements(
        roots: List<Any>,
        shaped: Collection<ProductDefinition>,
        sketched: Collection<ProductDefinition>,
        placements: List<UsagePlacement>,
    ): List<UsagePlacement> {
        val usages = roots.filterIsInstance<NextAssemblyUsageOccurrence>()
        val withBody = withAncestors(usages, shaped)
        val withSketch = withAncestors(usages, sketched)
        return placements.filter { p ->
            val child: Any = p.usage.relatedProductDefinition
            withBody.containsKey(child) || !withSketch.containsKey(child)
        }
    }

    /**
     * Refuses a cycle in any usage between two product definitions, also one without a single body: the expansion only
     * sees the cycles of bodies, and a cycle of empty components would not be named as unchecked.
     *
     * @throws ShapeExportException for a cycle.
     */
    fun rejectUsageCycles(roots: List<Any>) {
        AssemblyGeometryGraph.rejectCycles(
            roots.filterIsInstance<NextAssemblyUsageOccurrence>().filter {
                it.relatingProductDefinition is ProductDefinition && it.relatedProductDefinition is ProductDefinition
            },
        )
    }

    // [start] and every definition above one of them (worklist, no recursion).
    internal fun withAncestors(
        usages: List<NextAssemblyUsageOccurrence>,
        start: Collection<ProductDefinition>,
    ): IdentityHashMap<Any, Boolean> {
        val parents = IdentityHashMap<Any, MutableList<Any>>()
        for (u in usages) {
            parents.getOrPut(u.relatedProductDefinition) { mutableListOf() } += u.relatingProductDefinition
        }
        val found = IdentityHashMap<Any, Boolean>()
        val work = ArrayDeque<Any>()
        for (pd in start) if (found.put(pd, true) == null) work.addLast(pd)
        while (work.isNotEmpty()) {
            for (parent in parents[work.removeFirst()].orEmpty()) {
                if (found.put(parent, true) == null) work.addLast(parent)
            }
        }
        return found
    }

    /** A lower bound of the distance of what two boxes contain; 0 when the boxes overlap or touch. */
    fun boxGap(
        a: BoundingBox,
        b: BoundingBox,
    ): Double {
        val x = max(0.0, max(a.minX - b.maxX, b.minX - a.maxX))
        val y = max(0.0, max(a.minY - b.maxY, b.minY - a.maxY))
        val z = max(0.0, max(a.minZ - b.maxZ, b.minZ - a.maxZ))
        return sqrt(x * x + y * y + z * z)
    }

    /**
     * Relates every pair of [boxes] that is near. [relate] gets the indices of one pair; when [timeLeft] turns false
     * the remaining pairs are `not_checked`. A finding is a penetration or, with [clearanceMm] above 0, a contact or a
     * distance below it. For a pair with a declared contact ([contactDeclared], ADR-0219) only a penetration is one.
     *
     * @throws InterferenceLimitException before anything is related, for too many instances or near pairs.
     */
    fun check(
        boxes: List<BoundingBox>,
        clearanceMm: Double,
        timeLeft: () -> Boolean,
        contactDeclared: (Int, Int) -> Boolean = { _, _ -> false },
        relate: (Int, Int) -> BodyRelation,
    ): PairCheck {
        require(clearanceMm.isFinite() && clearanceMm >= 0.0) { "clearanceMm must be finite and >= 0" }
        if (boxes.size > MAX_INSTANCES) {
            throw InterferenceLimitException("more than $MAX_INSTANCES instances (${boxes.size})")
        }
        val near = max(NEAR_DISTANCE_MM, clearanceMm)
        val exact = ArrayList<Pair<Int, Int>>()
        var far = 0
        for (i in boxes.indices) {
            for (j in i + 1 until boxes.size) {
                if (boxGap(boxes[i], boxes[j]) > near) {
                    far++
                } else {
                    exact += i to j
                }
            }
        }
        if (exact.size > MAX_EXACT_PAIRS) {
            throw InterferenceLimitException("more than $MAX_EXACT_PAIRS pairs to check exactly (${exact.size})")
        }
        val pairs =
            exact.map { (i, j) ->
                val relation =
                    if (!timeLeft()) {
                        PairRelation.NotChecked(TIME_BUDGET)
                    } else {
                        judged(i, j, relate)
                    }
                val declared = contactDeclared(i, j)
                CheckedPair(i, j, relation, isFinding(relation, clearanceMm, declared), declared)
            }
        return PairCheck(pairs, far, near)
    }

    private fun judged(
        first: Int,
        second: Int,
        relate: (Int, Int) -> BodyRelation,
    ): PairRelation =
        try {
            when (val r = relate(first, second)) {
                is BodyRelation.Separate -> PairRelation.Separate(r.distanceMm)
                BodyRelation.Contact -> PairRelation.Contact
                is BodyRelation.Overlap -> PairRelation.Overlap(r.volumeMm3)
                is BodyRelation.Undetermined -> PairRelation.NotChecked(r.reason.id)
            }
        } catch (_: OcctGeometryException) {
            PairRelation.NotChecked(GEOMETRY_ERROR)
        }

    private fun isFinding(
        relation: PairRelation,
        clearanceMm: Double,
        declared: Boolean,
    ): Boolean =
        when (relation) {
            is PairRelation.Overlap -> true
            PairRelation.Contact -> !declared && clearanceMm > 0.0
            is PairRelation.Separate -> !declared && relation.distanceMm < clearanceMm
            is PairRelation.NotChecked -> false
        }
}
