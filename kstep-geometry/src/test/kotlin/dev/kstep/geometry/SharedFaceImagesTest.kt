package dev.kstep.geometry

import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.SharedFaceImages
import dev.kstep.geometry.feature.SharedImage
import dev.kstep.geometry.feature.ShellFeature
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** ADR-0159: the pure merge detection on face fates, no OCCT. */
class SharedFaceImagesTest :
    StringSpec({
        fun modified(vararg images: Int) = EdgeFate.Modified(images.toList())

        "two Modified faces of different operands on one image are reported" {
            val slots = listOf(listOf(modified(0), modified(4)), listOf(modified(4)))
            SharedFaceImages.firstShared(slots, 0, setOf(1)) shouldBe SharedImage(4, 1, 1, 0)
        }

        "an unfollowed face of the same operand counts too" {
            val slots = listOf(listOf(modified(4), modified(4)))
            SharedFaceImages.firstShared(slots, 0, setOf(1)) shouldBe SharedImage(4, 1, 0, 0)
        }

        "followed faces of the tracked operand may share an image" {
            val slots = listOf(listOf(modified(4), modified(4)), listOf(modified(1)))
            SharedFaceImages.firstShared(slots, 0, setOf(0, 1)) shouldBe null
        }

        "a Kept face claims its image like a Modified one, on either side" {
            SharedFaceImages.firstShared(listOf(listOf(modified(3)), listOf(EdgeFate.Kept(3))), 0, setOf(0)) shouldBe
                SharedImage(3, 0, 1, 0)
            SharedFaceImages.firstShared(listOf(listOf(EdgeFate.Kept(3)), listOf(modified(3))), 0, setOf(0)) shouldBe
                SharedImage(3, 0, 1, 0)
        }

        "the followed face index is that of the tracked operand only" {
            // face 0 of operand 1 is followed; face 0 of operand 0 is a different, unfollowed face
            val slots = listOf(listOf(modified(2)), listOf(modified(2)))
            SharedFaceImages.firstShared(slots, 1, setOf(0)) shouldBe SharedImage(2, 0, 0, 0)
        }

        "a split face is reported when any one of its images is shared" {
            val slots = listOf(listOf(modified(1, 2)), listOf(modified(5), modified(2)))
            SharedFaceImages.firstShared(slots, 0, setOf(0)) shouldBe SharedImage(2, 0, 1, 1)
        }

        "Deleted and Lost faces claim nothing" {
            val slots = listOf(listOf(modified(0)), listOf(EdgeFate.Deleted, EdgeFate.Lost))
            SharedFaceImages.firstShared(slots, 0, setOf(0)) shouldBe null
        }

        "empty operands and an empty followed set find nothing" {
            SharedFaceImages.firstShared(emptyList(), 0, setOf(0)) shouldBe null
            SharedFaceImages.firstShared(listOf(emptyList(), emptyList()), 0, emptySet()) shouldBe null
            SharedFaceImages.firstShared(listOf(listOf(modified(0))), 0, emptySet()) shouldBe null
        }

        "the predicate filters a harmless share and still finds a later real merge (ADR-0160)" {
            val slots = listOf(listOf(modified(1), modified(2)), listOf(modified(1), modified(2)))
            val asked = mutableListOf<Int>()
            SharedFaceImages.firstShared(slots, 0, setOf(0, 1)) { image, _, _ ->
                asked.add(image)
                image == 2
            } shouldBe SharedImage(2, 1, 1, 1)
            asked shouldBe listOf(1, 2)
            SharedFaceImages.firstShared(slots, 0, setOf(0, 1)) { _, _, _ -> false } shouldBe null
        }

        "the predicate sees every followed claimant of the image, once per image" {
            val slots = listOf(listOf(modified(4), modified(4)), listOf(modified(4)))
            val asked = mutableListOf<List<Int>>()
            SharedFaceImages.firstShared(slots, 0, setOf(0, 1)) { _, claimants, _ ->
                asked.add(claimants)
                false
            } shouldBe null
            asked shouldBe listOf(listOf(0, 1))
        }

        "the predicate is not asked about images without a foreign claimant" {
            val slots = listOf(listOf(modified(4), modified(4)), listOf(EdgeFate.Deleted, EdgeFate.Lost))
            SharedFaceImages.firstShared(slots, 0, setOf(0, 1)) { _, _, _ -> error("not shared") } shouldBe null
        }

        // No alias handling is needed: a boolean whose two operands are the same feature has two paths to the source
        // and is refused while planning, before any native call.
        "a boolean with the same operand twice cannot carry a face name" {
            val square =
                listOf(ProfilePoint(0.0, 0.0), ProfilePoint(1.0, 0.0), ProfilePoint(1.0, 1.0), ProfilePoint(0.0, 1.0))
            val sequence =
                FeatureSequence(
                    listOf(
                        ExtrudeFeature(square, 1.0),
                        BooleanFeature(BooleanOperation.UNION, 0, 0),
                        ShellFeature(1, GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.END), 0.1),
                    ),
                )
            shouldThrow<IllegalArgumentException> { FeatureRebuilder.validateStructure(sequence) }
                .message!! shouldContain "ambiguous"
        }
    })
