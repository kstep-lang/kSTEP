package dev.kstep.shape.kinematics

import dev.kstep.geometry.BodyRelation
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctGeometryException
import dev.kstep.geometry.OcctKernel
import dev.kstep.shape.AssemblyInterference
import dev.kstep.shape.InterferenceLimitException
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// The proof of a whole travel (ADR-0219). Pure: the geometry is asked through two functions.

private const val TIME_BUDGET = "time_budget"
private const val SAMPLE_BUDGET = "sample_budget"
private const val CONTRADICTION = "contradiction"
private const val TOUCHING = "touching"
private const val TOO_CLOSE = "too_close"
private const val GEOMETRY_ERROR = "geometry_error"

private const val MAX_GAPS = 16
private const val ROUNDING_PER_MM = 2e-9
private const val CONTRADICTION_TOLERANCE_MM = 1e-6

/** One placed body; [box] is its outer box in the reference position, in world coordinates. */
class TravelBody(
    val box: BoundingBox,
    /** The link of the moving mechanism, `null` outside of it. */
    val link: Link?,
    /** Proven invariant under rotation about the turning axis of the travel. */
    val symmetric: Boolean,
)

/** How a proof of a whole travel was made. */
enum class ProofMethod(
    val id: String,
) {
    CONSTANT("constant"),
    SLAB("slab"),
    SAMPLED("sampled"),
}

/** The relation of two bodies over the whole travel. */
sealed interface TravelRelation {
    /** Proven: the distance never falls below [lowerBoundMm]. */
    data class Separate(
        val lowerBoundMm: Double,
        val smallestSampledMm: Double?,
        val method: ProofMethod,
    ) : TravelRelation

    /** They touch; with [method] `SLAB` it is proven that they never penetrate. */
    data class Contact(
        val method: ProofMethod?,
        val foundAt: Double?,
        val clearBefore: Double?,
    ) : TravelRelation

    /** They penetrate somewhere; [foundAt] is the earliest finding, [clearBefore] is proven clear up to there. */
    data class Overlap(
        val foundAt: Double,
        val clearBefore: Double?,
    ) : TravelRelation

    /** Neither a finding nor a proof. */
    data class Unproven(
        val reason: String,
        val from: Double,
        val to: Double,
        val gaps: Int,
        val smallestSampledMm: Double?,
    ) : TravelRelation

    /** Nothing was looked at. */
    data class NotChecked(
        val reason: String,
    ) : TravelRelation
}

/** One judged pair; [first] and [second] are indices into the bodies. */
class TravelPair(
    val first: Int,
    val second: Int,
    val relation: TravelRelation,
    val contactDeclared: Boolean,
    val finding: Boolean,
    val samples: Int,
)

/** [boxSeparatedPairs] are proven farther apart than [boxSeparatedMinimumMm] over the whole travel. */
class TravelCheck(
    val pairs: List<TravelPair>,
    val boxSeparatedPairs: Int,
    val boxSeparatedMinimumMm: Double,
)

/** Judges every pair of bodies over a whole travel (ADR-0219, experimental until 1.0). */
object TravelProof {
    const val COARSE_SAMPLES: Int = 17
    const val MAX_SAMPLES_PER_PAIR: Int = 4096
    const val RESOLUTION_MM: Double = 0.01
    const val MARGIN_MM: Double = 1e-4

    /**
     * A lower bound of a function with Lipschitz constant [lipschitz] over an interval of [width] whose ends have at
     * least the values [ga] and [gb].
     */
    fun lowerBound(
        ga: Double,
        gb: Double,
        lipschitz: Double,
        width: Double,
    ): Double {
        val reach = lipschitz * width
        return if (abs(ga - gb) <= reach) (ga + gb - reach) / 2.0 else max(ga, gb) - reach
    }

    /**
     * [world] places the assembly of the mechanism. [boxGap] is a lower bound of the distance of two bodies at a value
     * of the parameter, [relate] is their exact relation there; after [timeLeft] turns false nothing new is asked.
     *
     * @throws InterferenceLimitException before anything is related, for too many bodies or near pairs.
     */
    fun check(
        bodies: List<TravelBody>,
        travel: Travel,
        world: RigidPlacement,
        contactDeclared: (Int, Int) -> Boolean,
        timeLeft: () -> Boolean,
        boxGap: (Int, Int, Double) -> Double,
        relate: (Int, Int, Double) -> BodyRelation,
    ): TravelCheck {
        if (bodies.size > AssemblyInterference.MAX_INSTANCES) {
            throw InterferenceLimitException(
                "more than ${AssemblyInterference.MAX_INSTANCES} instances (${bodies.size})",
            )
        }
        val pairs = ArrayList<PairProof>()
        var far = 0
        for (i in bodies.indices) {
            for (j in i + 1 until bodies.size) {
                val motion = travel.relative(bodies[i].link, bodies[j].link)
                val bounds = Bounds(bodies[i], bodies[j], motion, world, travel)
                val gap = bounds.slabGap()
                if (gap > AssemblyInterference.NEAR_DISTANCE_MM) {
                    far++
                    continue
                }
                pairs += PairProof(i, j, contactDeclared(i, j), bounds, gap, travel, timeLeft, boxGap, relate)
                if (pairs.size > AssemblyInterference.MAX_EXACT_PAIRS) {
                    throw InterferenceLimitException(
                        "more than ${AssemblyInterference.MAX_EXACT_PAIRS} pairs to check exactly",
                    )
                }
            }
        }
        // One answer settles a pair without relative motion: ask those first, before a tight pair uses up the time.
        pairs.forEach { it.single() }
        pairs.forEach { it.coarse() }
        return TravelCheck(pairs.map { it.judge() }, far, AssemblyInterference.NEAR_DISTANCE_MM)
    }

    /** What the boxes and the relative motion of one pair prove without geometry. */
    private class Bounds(
        private val a: TravelBody,
        private val b: TravelBody,
        private val motion: RelativeMotion,
        world: RigidPlacement,
        travel: Travel,
    ) {
        private val axisPoint: Vec3 = world.translation + world.rotation.apply(motion.axisPoint)
        private val axis: Vec3 = world.rotation.apply(motion.axisDirection)
        private val turns = motion.radPerUnit != 0.0 && !a.symmetric && !b.symmetric

        // The distance of the farthest point from the turning axis; the smaller body may be taken as the moving one.
        private val radius: Double = if (turns) min(radius(a.box), radius(b.box)) else 0.0

        val lipschitz: Double = motion.mmPerUnit + (if (turns) motion.radPerUnit * radius else 0.0)

        val need: Double

        private val largest = max(abs(travel.from), abs(travel.to))

        init {
            val reach = max(reach(a.box), reach(b.box))
            need = OcctKernel.CONTACT_TOLERANCE_MM + MARGIN_MM +
                ROUNDING_PER_MM * (lipschitz * (travel.to - travel.from) + reach)
        }

        /** The largest gap along a world axis that stays over the whole travel; negative for an overlap of boxes. */
        fun slabGap(): Double {
            var best = Double.NEGATIVE_INFINITY
            for (n in listOf(Vec3.X, Vec3.Y, Vec3.Z)) {
                val gap =
                    max(
                        (n dot b.box.lower()) - (n dot a.box.upper()),
                        (n dot a.box.lower()) - (n dot b.box.upper()),
                    )
                var drift = abs(n dot axis) * motion.mmPerUnit * largest
                if (turns) drift += min(motion.radPerUnit * largest, 2.0) * radius * (n cross axis).norm()
                best = max(best, gap - drift)
            }
            return best
        }

        private fun BoundingBox.lower(): Vec3 = Vec3(minX, minY, minZ)

        private fun BoundingBox.upper(): Vec3 = Vec3(maxX, maxY, maxZ)

        private fun corners(box: BoundingBox): List<Vec3> =
            listOf(box.minX, box.maxX).flatMap { x ->
                listOf(box.minY, box.maxY).flatMap { y -> listOf(box.minZ, box.maxZ).map { z -> Vec3(x, y, z) } }
            }

        private fun radius(box: BoundingBox): Double = corners(box).maxOf { ((it - axisPoint) cross axis).norm() }

        private fun reach(box: BoundingBox): Double = corners(box).maxOf { it.norm() }
    }

    private class Sample(
        val t: Double,
        /** A lower bound of the distance at [t]; 0 if nothing is known or the bodies meet. */
        val value: Double,
        /** The exact distance, only of a separate pair. */
        val distance: Double?,
        val touching: Boolean,
        val overlapping: Boolean,
        val finding: Boolean,
        /** Why nothing is known, else `null`. */
        val unknown: String?,
    )

    private class Interval(
        val a: Sample,
        val b: Sample,
    )

    private class PairProof(
        val first: Int,
        val second: Int,
        val declared: Boolean,
        val bounds: Bounds,
        val slab: Double,
        val travel: Travel,
        val timeLeft: () -> Boolean,
        val boxGap: (Int, Int, Double) -> Double,
        val relate: (Int, Int, Double) -> BodyRelation,
    ) {
        private var samples = 0
        private var stopped: String? = null
        private var earliest: Sample? = null
        private var overlapSeen = false
        private var smallest: Double? = null
        private val coarse = ArrayList<Sample>()
        private var settled: TravelPair? = null

        private val constant get() = bounds.lipschitz == 0.0
        private val slabSeparates get() = slab >= bounds.need
        private val slabTouching get() = slab >= -OcctKernel.CONTACT_TOLERANCE_MM && declared
        private val sampled get() = !constant && !slabSeparates && !slabTouching

        fun single() {
            if (constant) settled = constantPair()
        }

        fun coarse() {
            if (!sampled) return
            for (k in 0 until COARSE_SAMPLES) {
                val t =
                    if (k == COARSE_SAMPLES - 1) {
                        travel.to
                    } else {
                        travel.from + (travel.to - travel.from) * k / (COARSE_SAMPLES - 1)
                    }
                coarse += evaluate(t) ?: return
            }
        }

        fun judge(): TravelPair =
            settled ?: when {
                slabSeparates -> pair(TravelRelation.Separate(slab, null, ProofMethod.SLAB), false)
                slabTouching -> pair(TravelRelation.Contact(ProofMethod.SLAB, null, null), false)
                else -> refine()
            }

        private fun pair(
            relation: TravelRelation,
            finding: Boolean,
        ) = TravelPair(first, second, relation, declared, finding, samples)

        // Nothing moves between the two: one exact answer holds for the whole travel.
        private fun constantPair(): TravelPair {
            if (!timeLeft()) return pair(TravelRelation.NotChecked(TIME_BUDGET), false)
            samples++
            return when (val relation = asked(travel.from)) {
                is BodyRelation.Separate ->
                    pair(
                        TravelRelation.Separate(relation.distanceMm, relation.distanceMm, ProofMethod.CONSTANT),
                        false,
                    )
                BodyRelation.Contact ->
                    pair(
                        TravelRelation.Contact(
                            ProofMethod.CONSTANT,
                            travel.from.takeIf { !declared },
                            travel.from.takeIf { !declared },
                        ),
                        !declared,
                    )
                is BodyRelation.Overlap -> pair(TravelRelation.Overlap(travel.from, travel.from), true)
                is BodyRelation.Undetermined -> pair(TravelRelation.NotChecked(relation.reason.id), false)
                null -> pair(TravelRelation.NotChecked(GEOMETRY_ERROR), false)
            }
        }

        private fun asked(t: Double): BodyRelation? =
            try {
                relate(first, second, t)
            } catch (_: OcctGeometryException) {
                null
            }

        // `null` when a budget is used up; [stopped] then says which one.
        private fun evaluate(t: Double): Sample? {
            if (stopped != null) return null
            if (samples >= MAX_SAMPLES_PER_PAIR) {
                stopped = SAMPLE_BUDGET
                return null
            }
            if (!timeLeft()) {
                stopped = TIME_BUDGET
                return null
            }
            samples++
            val far = boxGap(first, second, t)
            val sample =
                if (far > AssemblyInterference.NEAR_DISTANCE_MM) {
                    Sample(t, far, null, false, false, false, null)
                } else {
                    when (val relation = asked(t)) {
                        is BodyRelation.Separate ->
                            Sample(t, relation.distanceMm, relation.distanceMm, false, false, false, null)
                        BodyRelation.Contact -> Sample(t, 0.0, null, true, false, !declared, null)
                        is BodyRelation.Overlap -> Sample(t, 0.0, null, false, true, true, null)
                        is BodyRelation.Undetermined ->
                            Sample(t, 0.0, null, false, false, false, relation.reason.id)
                        null -> Sample(t, 0.0, null, false, false, false, GEOMETRY_ERROR)
                    }
                }
            sample.distance?.let { smallest = min(it, smallest ?: it) }
            if (sample.overlapping) overlapSeen = true
            if (sample.finding && sample.t < (earliest?.t ?: Double.POSITIVE_INFINITY)) earliest = sample
            return sample
        }

        // From the lower end upwards with an explicit stack, the left part first.
        private fun refine(): TravelPair {
            if (samples == 0) return pair(TravelRelation.NotChecked(stopped ?: TIME_BUDGET), false)
            val lipschitz = bounds.lipschitz
            val stack = ArrayDeque<Interval>()
            for (k in coarse.size - 2 downTo 0) stack.addLast(Interval(coarse[k], coarse[k + 1]))
            var proven = Double.POSITIVE_INFINITY
            var gaps = 0
            var gapFrom = Double.NaN
            var gapTo = Double.NaN
            var gapReason: String? = null

            fun gap(
                interval: Interval,
                reason: String,
            ) {
                if (gapReason == null) {
                    gapReason = reason
                    gapFrom = interval.a.t
                }
                if (gapTo != interval.a.t) gaps++
                gapTo = interval.b.t
            }

            if (coarse.first().finding) return found(travel.from, travel.from)
            while (stack.isNotEmpty() && gaps <= MAX_GAPS && stopped != CONTRADICTION) {
                val interval = stack.removeLast()
                val a = interval.a
                val b = interval.b
                val width = b.t - a.t
                if (contradicts(a, b, lipschitz * width) || contradicts(b, a, lipschitz * width)) {
                    stopped = CONTRADICTION
                    stack.addLast(interval)
                    continue
                }
                val bound = lowerBound(a.value, b.value, lipschitz, width)
                if (!a.finding && !b.finding && bound >= bounds.need) {
                    proven = min(proven, bound)
                    continue
                }
                // Halving cannot prove anything between two declared contacts or two unknown answers.
                val hopeless =
                    if (declared && a.touching && b.touching) TOUCHING else a.unknown?.takeIf { b.unknown != null }
                if (hopeless != null) {
                    gap(interval, hopeless)
                    continue
                }
                val middle = a.t + width / 2.0
                if (lipschitz * width <= RESOLUTION_MM || !(middle > a.t && middle < b.t)) {
                    if (b.finding) return found(b.t, a.t.takeIf { gaps == 0 })
                    gap(interval, a.unknown ?: b.unknown ?: if (a.touching || b.touching) TOUCHING else TOO_CLOSE)
                    continue
                }
                val m = evaluate(middle)
                if (m == null) {
                    stack.addLast(interval)
                    break
                }
                stack.addLast(Interval(m, b))
                stack.addLast(Interval(a, m))
            }
            // A finding anywhere counts, also when the search for the earliest one did not end.
            earliest?.let { return found(it.t, null) }
            // Without the coarse positions nothing is proven.
            val complete = coarse.size == COARSE_SAMPLES
            if (complete && stack.isEmpty() && gaps == 0) {
                return pair(TravelRelation.Separate(proven, smallest, ProofMethod.SAMPLED), false)
            }
            var from = gapFrom
            var to = gapTo
            if (stack.isNotEmpty()) {
                from = if (from.isNaN()) stack.last().a.t else min(from, stack.last().a.t)
                to = if (to.isNaN()) stack.first().b.t else max(to, stack.first().b.t)
                gaps++
            }
            if (!complete) {
                from = travel.from
                to = travel.to
                gaps = 1
            }
            val reason = stopped ?: gapReason ?: TOO_CLOSE
            return pair(TravelRelation.Unproven(reason, from, to, min(gaps, MAX_GAPS), smallest), false)
        }

        // [near] was measured at most this far apart, [far] at least farther than the motion in between can explain.
        private fun contradicts(
            near: Sample,
            far: Sample,
            reach: Double,
        ): Boolean {
            val atMost = near.distance ?: OcctKernel.CONTACT_TOLERANCE_MM.takeIf { near.touching } ?: return false
            return far.value - atMost > reach + CONTRADICTION_TOLERANCE_MM
        }

        private fun found(
            at: Double,
            clearBefore: Double?,
        ): TravelPair =
            if (overlapSeen) {
                pair(TravelRelation.Overlap(at, clearBefore), true)
            } else {
                pair(TravelRelation.Contact(ProofMethod.SAMPLED, at, clearBefore), true)
            }
    }
}
