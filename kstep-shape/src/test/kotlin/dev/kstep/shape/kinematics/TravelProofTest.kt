package dev.kstep.shape.kinematics

import dev.kstep.geometry.BodyRelation
import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.UndeterminedReason
import dev.kstep.shape.RigidPlacement
import dev.kstep.shape.Vec3
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.doubles.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

private val AXIS = Axis(slideRange = 0.0..250.0)

private fun travel() = Travel.of(listOf(AXIS.mechanism), null)

private fun box(
    z: Double = 0.0,
    height: Double = 10.0,
) = BoundingBox(0.0, 0.0, z, 10.0, 10.0, z + height)

/** A fake geometry of two bodies whose distance over the slide is [distance]; negative = penetration. */
private fun relation(distance: Double): BodyRelation =
    when {
        distance > 1e-4 -> BodyRelation.Separate(distance)
        distance >= 0.0 -> BodyRelation.Contact
        else -> BodyRelation.Overlap(1.0)
    }

private class Run(
    val check: TravelCheck,
    val asked: List<Double>,
) {
    val pair: TravelPair
        get() = check.pairs.single()
}

private fun prove(
    declared: Boolean = false,
    second: BoundingBox = box(),
    time: (Int) -> Boolean = { true },
    relate: (Double) -> BodyRelation,
): Run {
    val asked = ArrayList<Double>()
    var calls = 0
    val bodies = listOf(TravelBody(box(), AXIS.ground, false), TravelBody(second, AXIS.carriage, false))
    val check =
        TravelProof.check(
            bodies,
            travel(),
            RigidPlacement.IDENTITY,
            { _, _ -> declared },
            { time(calls++) },
            { _, _, _ -> 0.0 },
        ) { _, _, t ->
            asked += t
            relate(t)
        }
    return Run(check, asked)
}

private fun apply(
    placement: RigidPlacement,
    p: Vec3,
) = placement.translation + placement.rotation.apply(p)

private fun inverse(
    placement: RigidPlacement,
    p: Vec3,
): Vec3 {
    val v = p - placement.translation
    val r = placement.rotation
    return Vec3(v dot r.refDirection, v dot r.yDirection, v dot r.axis)
}

/** The proof of a whole travel (ADR-0219) without OCCT. */
class TravelProofTest :
    StringSpec({
        "the lower bound never exceeds the function on a fine raster" {
            val f = { x: Double -> 2.0 + sin(3.0 * x) / 3.0 + abs(x - 0.4) / 2.0 }
            val lipschitz = 1.5
            val random = Random(7)
            repeat(500) {
                val a = random.nextDouble(0.0, 2.0)
                val width = random.nextDouble(0.001, 1.0)
                val bound = TravelProof.lowerBound(f(a), f(a + width), lipschitz, width)
                for (i in 0..200) bound shouldBeLessThanOrEqual f(a + width * i / 200) + 1e-12
            }
        }

        "the true displacement of any point never exceeds the Lipschitz bound" {
            val random = Random(42)

            fun vector(size: Double) =
                Vec3(random.nextDouble(-size, size), random.nextDouble(-size, size), random.nextDouble(-size, size))
            repeat(100) {
                val direction = vector(1.0).let { it * (1.0 / it.norm()) }
                val pitch = random.nextDouble(0.5, 20.0) * if (random.nextBoolean()) 1.0 else -1.0
                val axis =
                    Axis(
                        prismaticReversed = random.nextBoolean(),
                        prismaticAxis = direction,
                        revoluteReversed = random.nextBoolean(),
                        revoluteAxis = direction,
                        screwReversed = random.nextBoolean(),
                        screwAxis = direction,
                        pitch = pitch,
                        at = vector(50.0),
                        slideRange = 0.0..100.0,
                    )
                val travel = Travel.of(listOf(axis.mechanism), null)
                val links = listOf(axis.ground, axis.spindle, axis.carriage)
                for (a in links) {
                    for (b in links) {
                        val motion = travel.relative(a, b)
                        val p = vector(80.0)
                        val radius = ((p - motion.axisPoint) cross motion.axisDirection).norm()
                        val lipschitz = motion.mmPerUnit + motion.radPerUnit * radius
                        val t1 = random.nextDouble(0.0, 100.0)
                        val t2 = min(100.0, t1 + random.nextDouble(0.0, 2.0))
                        val at = { t: Double ->
                            val solved = travel.at(t)
                            inverse(solved.motionOf(a), apply(solved.motionOf(b), p))
                        }
                        (at(t2) - at(t1)).norm() shouldBeLessThanOrEqual lipschitz * (t2 - t1) + 1e-7
                    }
                }
            }
        }

        "a pair that stays apart is proven by positions, with the bound below the true distance" {
            val result = prove { relation(1.0) }
            val separate = result.pair.relation.shouldBeInstanceOf<TravelRelation.Separate>()
            separate.method shouldBe ProofMethod.SAMPLED
            separate.lowerBoundMm shouldBeGreaterThan 0.0
            separate.lowerBoundMm shouldBeLessThanOrEqual 1.0
            result.pair.samples shouldBe 129
        }

        "a narrow collision that every coarse position misses is found" {
            // 1 mm/mm Lipschitz function: a dip around 101, between the coarse positions 93.75 and 109.375.
            val result = prove { t -> relation(min(5.0, abs(t - 101.0) - 0.5)) }
            val overlap = result.pair.relation.shouldBeInstanceOf<TravelRelation.Overlap>()
            (overlap.foundAt in 100.49..100.52) shouldBe true
            (overlap.clearBefore!! in 100.4..100.51) shouldBe true
            result.pair.finding shouldBe true
        }

        "the earliest finding of several is reported" {
            val result = prove { t -> relation(min(min(abs(t - 40.0), abs(t - 180.0)) - 1.0, 3.0)) }
            val overlap = result.pair.relation.shouldBeInstanceOf<TravelRelation.Overlap>()
            (overlap.foundAt in 38.9..39.1) shouldBe true
        }

        "a gap before the finding leaves the earlier travel open" {
            val result =
                prove { t ->
                    if (t in 40.0..60.0) {
                        BodyRelation.Undetermined(UndeterminedReason.DISTANCE_FAILED)
                    } else {
                        relation(min(5.0, abs(t - 101.0) - 0.5))
                    }
                }
            val overlap = result.pair.relation.shouldBeInstanceOf<TravelRelation.Overlap>()
            overlap.clearBefore shouldBe null
        }

        "permanent contact without a slab proof is a finding undeclared and unproven declared" {
            val undeclared = prove { BodyRelation.Contact }
            undeclared.pair.relation
                .shouldBeInstanceOf<TravelRelation.Contact>()
                .foundAt shouldBe 0.0
            undeclared.pair.finding shouldBe true

            val declared = prove(declared = true) { BodyRelation.Contact }
            declared.pair.relation
                .shouldBeInstanceOf<TravelRelation.Unproven>()
                .reason shouldBe "touching"
            declared.pair.finding shouldBe false
            declared.pair.samples shouldBe 17
        }

        "a slab proves a declared gliding contact; undeclared it is a finding" {
            val declared = prove(declared = true, second = box(z = 10.0)) { error("never asked") }
            val contact = declared.pair.relation.shouldBeInstanceOf<TravelRelation.Contact>()
            contact.method shouldBe ProofMethod.SLAB
            declared.pair.finding shouldBe false
            declared.pair.samples shouldBe 0

            val undeclared = prove(second = box(z = 10.0)) { BodyRelation.Contact }
            undeclared.pair.finding shouldBe true
            undeclared.pair.relation.shouldBeInstanceOf<TravelRelation.Contact>()
        }

        "a slab with a gap proves the whole travel without any position" {
            val result = prove(second = box(z = 11.0)) { error("never asked") }
            val separate = result.pair.relation.shouldBeInstanceOf<TravelRelation.Separate>()
            separate.method shouldBe ProofMethod.SLAB
            separate.lowerBoundMm shouldBe 1.0
        }

        "pairs proven farther than 10 mm apart are only counted" {
            val result = prove(second = box(z = 30.0)) { error("never asked") }
            result.check.pairs shouldBe emptyList()
            result.check.boxSeparatedPairs shouldBe 1
        }

        "a declared contact never excuses a penetration" {
            val result = prove(declared = true) { t -> relation(max(-1.0, 200.0 - t)) }
            result.pair.relation.shouldBeInstanceOf<TravelRelation.Overlap>()
            result.pair.finding shouldBe true
        }

        "nothing moving: one exact answer for the whole travel" {
            val bodies = listOf(TravelBody(box(), AXIS.ground, false), TravelBody(box(), null, false))
            val check =
                TravelProof.check(
                    bodies,
                    travel(),
                    RigidPlacement.IDENTITY,
                    { _, _ -> false },
                    { true },
                    { _, _, _ -> 0.0 },
                ) { _, _, _ -> BodyRelation.Separate(0.00015) }
            val separate =
                check.pairs
                    .single()
                    .relation
                    .shouldBeInstanceOf<TravelRelation.Separate>()
            separate.method shouldBe ProofMethod.CONSTANT
            check.pairs.single().samples shouldBe 1
        }

        "a pair without relative motion is asked before a tight pair uses up the time" {
            val bodies =
                listOf(
                    TravelBody(box(), AXIS.carriage, false),
                    TravelBody(box(), AXIS.ground, false),
                    TravelBody(box(), AXIS.ground, false),
                )
            var calls = 0
            val check =
                TravelProof.check(
                    bodies,
                    travel(),
                    RigidPlacement.IDENTITY,
                    { _, _ -> false },
                    { calls++ < 3000 },
                    { _, _, _ -> 0.0 },
                ) { i, _, _ -> if (i == 0) BodyRelation.Separate(0.0021) else BodyRelation.Contact }
            val still = check.pairs.single { it.first == 1 && it.second == 2 }
            still.relation.shouldBeInstanceOf<TravelRelation.Contact>()
            still.finding shouldBe true
        }

        "a touching position far from a distant one is a contradiction, also with a declared contact" {
            val result =
                prove(declared = true) { t ->
                    if (t == 15.625 * 5) BodyRelation.Contact else BodyRelation.Separate(20.0)
                }
            result.pair.relation
                .shouldBeInstanceOf<TravelRelation.Unproven>()
                .reason shouldBe "contradiction"
        }

        "unknown, contradiction and used-up budgets are never a proof" {
            val unknown = prove { BodyRelation.Undetermined(UndeterminedReason.DISTANCE_FAILED) }
            unknown.pair.relation
                .shouldBeInstanceOf<TravelRelation.Unproven>()
                .reason shouldBe "distance_failed"
            unknown.pair.samples shouldBe 17

            val contradiction = prove { t -> relation(1.0 + 100.0 * t) }
            contradiction.pair.relation
                .shouldBeInstanceOf<TravelRelation.Unproven>()
                .reason shouldBe "contradiction"

            // A distance just above the needed one cannot be proven within the positions of one pair.
            val tight = prove { relation(0.0021) }
            tight.pair.relation
                .shouldBeInstanceOf<TravelRelation.Unproven>()
                .reason shouldBe "sample_budget"
            tight.pair.samples shouldBe TravelProof.MAX_SAMPLES_PER_PAIR

            val none = prove(time = { false }) { relation(1.0) }
            none.pair.relation
                .shouldBeInstanceOf<TravelRelation.NotChecked>()
                .reason shouldBe "time_budget"
            none.pair.samples shouldBe 0

            val some = prove(time = { it < 30 }) { relation(1.0) }
            val unproven = some.pair.relation.shouldBeInstanceOf<TravelRelation.Unproven>()
            unproven.reason shouldBe "time_budget"
            some.pair.samples shouldBe 30

            val coarseOnly = prove(time = { it < 5 }) { relation(1.0) }
            val open = coarseOnly.pair.relation.shouldBeInstanceOf<TravelRelation.Unproven>()
            (open.from to open.to) shouldBe (0.0 to 250.0)
        }

        "a single narrow tight spot is named as too close" {
            val result = prove { t -> relation(min(5.0, abs(t - 101.0) / 2 + 0.0003)) }
            val unproven = result.pair.relation.shouldBeInstanceOf<TravelRelation.Unproven>()
            unproven.reason shouldBe "too_close"
            (101.0 in unproven.from..unproven.to) shouldBe true
        }
    })
