package dev.kstep.geometry.feature

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.GeneratedRole
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OperandEdges
import dev.kstep.geometry.OperandFaces
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellInnerFaces
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.Point3
import dev.kstep.geometry.select.and
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain

/**
 * The selector-tree bound (ADR-0189 D5) for every place a selector can sit: a [DerivedFeature] reference, a generation
 * source inside [GeneratedEdges] / [GeneratedFaces], a `within` selector and a final-shape face. A hostile 40-level tree
 * (stored JSON) must be refused iteratively, before anything hashes or compares it. No OCCT is needed: the check runs
 * in [FeatureRebuilder.validateStructure] and at the start of [FeatureRebuilder.rebuild], before the first native call.
 */
class SelectorGuardTest :
    StringSpec({
        fun deepEdge(depth: Int): EdgeSelector {
            var s: EdgeSelector = Edges.all()
            repeat(depth) { s = s and Edges.all() }
            return s
        }

        fun deepFace(depth: Int): FaceSelector {
            var s: FaceSelector = Faces.all()
            repeat(depth) { s = s and Faces.all() }
            return s
        }

        val box = BoxFeature(10.0, 10.0, 10.0)
        val rect = PocketProfile.Rectangle(2.0, 2.0)
        val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
        val tooDeep = 40
        val shallow = 3

        // Every selector-carrying consumer, parameterised over the face and edge reference it holds.
        fun faceConsumers(ref: FaceReference): Map<String, Feature> =
            mapOf(
                "ShellFeature" to ShellFeature(0, ref, 1.0),
                "PocketFeature" to PocketFeature(0, ref, rect, PocketDepth.Through),
                "DraftFeature" to DraftFeature(0, ref, 5.0, neutral),
                "ThickenFeature" to ThickenFeature(0, ref, 1.0),
                "RecessFeature" to RecessFeature(0, ref, 1.0),
            )

        fun edgeConsumers(ref: EdgeReference): Map<String, Feature> =
            mapOf(
                "SelectedFilletFeature" to SelectedFilletFeature(0, ref, 1.0),
                "SelectedChamferFeature" to SelectedChamferFeature(0, ref, 1.0),
            )

        fun refused(feature: Feature): String =
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.validateStructure(FeatureSequence(listOf(box, feature)))
            }.message!!

        fun message(feature: Feature): String? =
            try {
                FeatureRebuilder.validateStructure(FeatureSequence(listOf(box, feature)))
                null
            } catch (e: IllegalArgumentException) {
                e.message
            }

        "a deep SelectEdges / SelectFaces tree is refused for every consumer" {
            for ((name, f) in edgeConsumers(SelectEdges(deepEdge(tooDeep)))) {
                withClue(name) { refused(f) shouldContain "selector nesting" }
            }
            for ((name, f) in faceConsumers(SelectFaces(deepFace(tooDeep)))) {
                withClue(name) { refused(f) shouldContain "selector nesting" }
            }
        }

        "a deep TrackedEdges tree is refused" {
            for ((name, f) in edgeConsumers(TrackedEdges(0, deepEdge(tooDeep)))) {
                withClue(name) { refused(f) shouldContain "selector nesting" }
            }
        }

        "a deep within selector of GeneratedEdges and GeneratedFaces is refused" {
            val edges = GeneratedEdges(0, listOf(BlendedEdges), within = deepEdge(tooDeep))
            for ((name, f) in edgeConsumers(edges)) withClue(name) { refused(f) shouldContain "selector nesting" }
            val faces = GeneratedFaces(0, listOf(BlendedEdges), within = deepFace(tooDeep))
            for ((name, f) in faceConsumers(faces)) withClue(name) { refused(f) shouldContain "selector nesting" }
        }

        "a deep selector inside every selector-carrying source is refused, in edge and in face references" {
            val sources =
                mapOf(
                    "OperandEdges" to OperandEdges(0, deepEdge(tooDeep)),
                    "OperandFaces" to OperandFaces(0, deepFace(tooDeep)),
                    "ShellInnerEdges" to ShellInnerEdges(deepEdge(tooDeep)),
                    "ShellInnerFaces" to ShellInnerFaces(deepFace(tooDeep)),
                    "ShellOffsetEdges" to ShellOffsetEdges(deepEdge(tooDeep)),
                    "ShellOffsetFaces" to ShellOffsetFaces(deepFace(tooDeep)),
                )
            for ((sourceName, source) in sources) {
                // Two sources, so a "duplicate source" check that would hash the tree cannot be what refuses it.
                val list = listOf(source, BlendedEdges)
                for ((name, f) in edgeConsumers(GeneratedEdges(0, list))) {
                    withClue("$sourceName in $name") { refused(f) shouldContain "selector nesting" }
                }
                for ((name, f) in faceConsumers(GeneratedFaces(0, list))) {
                    withClue("$sourceName in $name") { refused(f) shouldContain "selector nesting" }
                }
            }
        }

        "a deep selector of a final-shape face reference is refused" {
            val ref = GeneratedFaces(0, listOf(OperandFaces(0, deepFace(tooDeep)), BlendedEdges))
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.validateStructure(FeatureSequence(listOf(box)), listOf(ref))
            }.message!! shouldContain "selector nesting"
            val select = SelectFaces(deepFace(tooDeep))
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.validateStructure(FeatureSequence(listOf(box)), listOf(select))
            }.message!! shouldContain "selector nesting"
        }

        "rebuild refuses a deep tree before any native call" {
            val feature = SelectedFilletFeature(0, SelectEdges(deepEdge(tooDeep)), 1.0)
            val message =
                shouldThrow<IllegalArgumentException> {
                    FeatureRebuilder.rebuild(FeatureSequence(listOf(box, feature)))
                }.message!!
            message shouldContain "selector nesting"
            message shouldNotContain "OCCT"
        }

        "the same cases with a shallow tree are not refused for their selector" {
            for ((name, f) in edgeConsumers(SelectEdges(deepEdge(shallow)))) withClue(name) { message(f) shouldBe null }
            for ((name, f) in faceConsumers(SelectFaces(deepFace(shallow)))) withClue(name) { message(f) shouldBe null }
            val generated =
                edgeConsumers(GeneratedEdges(0, listOf(OperandEdges(0, deepEdge(shallow)), BlendedEdges))) +
                    faceConsumers(
                        GeneratedFaces(
                            0,
                            listOf(OperandFaces(0, deepFace(shallow)), BlendedEdges),
                            within = deepFace(shallow),
                        ),
                    )
            for ((name, f) in generated) {
                // These may fail later for another reason (a box is no generator); never for the selector.
                withClue(name) { (message(f) ?: "").let { it shouldNotContain "selector" } }
            }
        }

        "selectorRoots lists the within selector and every source selector, without hashing" {
            val within = deepEdge(shallow)
            val roots =
                GeneratedEdges(
                    0,
                    listOf(OperandEdges(0, deepEdge(2)), BlendedEdges),
                    role = GeneratedRole.BOUNDARY,
                    within = within,
                ).selectorRoots()
            roots shouldHaveSize 2
            roots[0] shouldBe within
            GeneratedFaces(0, listOf(BlendedEdges)).selectorRoots() shouldHaveSize 0
            FaceIndices(listOf(0)).selectorRoots() shouldHaveSize 0
            BooleanFeature(BooleanOperation.CUT, 0, 0).edgeReference shouldBe null
        }
    })

private inline fun <T> withClue(
    clue: String,
    block: () -> T,
): T = io.kotest.assertions.withClue(clue, block)
