package dev.kstep.geometry.feature

import dev.kstep.geometry.BlendedEdges
import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.BooleanSection
import dev.kstep.geometry.ExternalGenerationSource
import dev.kstep.geometry.GenerationSource
import dev.kstep.geometry.HoleWall
import dev.kstep.geometry.LoftEdge
import dev.kstep.geometry.LoftVertex
import dev.kstep.geometry.MultiRegionEdge
import dev.kstep.geometry.MultiRegionVertex
import dev.kstep.geometry.NeutralPlane
import dev.kstep.geometry.OperandEdges
import dev.kstep.geometry.OperandFaces
import dev.kstep.geometry.PocketCorner
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.PocketWall
import dev.kstep.geometry.PointAt
import dev.kstep.geometry.ProfileEdge
import dev.kstep.geometry.ProfileVertex
import dev.kstep.geometry.RegionEdge
import dev.kstep.geometry.RegionVertex
import dev.kstep.geometry.SegmentAt
import dev.kstep.geometry.ShellInnerEdges
import dev.kstep.geometry.ShellInnerFaces
import dev.kstep.geometry.ShellOffsetEdges
import dev.kstep.geometry.ShellOffsetFaces
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.GeometrySelector
import dev.kstep.geometry.select.Point3
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.reflect.KClass
import kotlin.reflect.full.isSubclassOf
import kotlin.reflect.full.memberProperties
import kotlin.reflect.full.primaryConstructor

/**
 * Architecture guard for ADR-0189 D5: every feature that takes an [EdgeReference] / [FaceReference] must be a
 * [DerivedFeature] that reports it, and every generation source that carries a selector must list it in
 * [GenerationSource.selectors]. The two validation loops are generic over those properties, so a new case that forgets
 * to report its selector would silently skip the tree bound. This test fails instead, with the class name.
 */
class SelectorGuardArchitectureTest :
    StringSpec({
        /** Concrete (non-interface, non-sealed) subclasses of the sealed [root], found recursively. */
        fun concrete(root: KClass<*>): List<KClass<*>> =
            root.sealedSubclasses.flatMap { sub ->
                when {
                    sub.isSealed -> concrete(sub)
                    sub.java.isInterface -> emptyList() // an open extension point, e.g. ExternalRootFeature
                    else -> listOf(sub)
                }
            }

        /** Values of the primary-constructor parameters of [instance]. */
        fun paramValues(instance: Any): List<Any?> {
            val klass = instance::class
            val ctor = klass.primaryConstructor ?: return emptyList()
            return ctor.parameters.map { p -> klass.memberProperties.first { it.name == p.name }.call(instance) }
        }

        /** `null` if [reportedEdge] / [reportedFace] are exactly the references [instance] holds, else a description. */
        fun referenceViolation(
            instance: Any,
            reportedEdge: EdgeReference?,
            reportedFace: FaceReference?,
        ): String? {
            val name = instance::class.simpleName
            val values = paramValues(instance)
            val edge = values.filterIsInstance<EdgeReference>()
            val face = values.filterIsInstance<FaceReference>()
            return when {
                edge.size > 1 || face.size > 1 -> "$name: more than one reference of a kind, extend the guard"
                edge.singleOrNull() !== reportedEdge -> "$name: edgeReference does not report its EdgeReference"
                face.singleOrNull() !== reportedFace -> "$name: faceReference does not report its FaceReference"
                else -> null
            }
        }

        fun selectorViolation(
            instance: Any,
            reported: List<GeometrySelector>,
        ): String? {
            val held = paramValues(instance).filterIsInstance<GeometrySelector>()
            val same = held.size == reported.size && held.zip(reported).all { (a, b) -> a === b }
            return if (same) null else "${instance::class.simpleName}: selectors misses a held selector"
        }

        val edgeSel: EdgeSelector = Edges.all()
        val faceSel: FaceSelector = Faces.all()
        val neutral = NeutralPlane(Point3(0.0, 0.0, 0.0), Direction3.Z)
        val rect = PocketProfile.Rectangle(2.0, 2.0)

        // One fixture per DerivedFeature class; a missing one fails with "add a fixture".
        val derivedFixtures: List<DerivedFeature> =
            listOf(
                FilletFeature(0, listOf(0), 1.0),
                ChamferFeature(0, listOf(0), 1.0),
                TranslateFeature(0, 1.0, 0.0, 0.0),
                MirrorFeature(0),
                ScaleFeature(0, 2.0),
                BooleanFeature(BooleanOperation.CUT, 0, 1),
                HoleFeature(0, 1.0, 1.0, 0.0, 0.0, 0.0),
                SelectedFilletFeature(0, SelectEdges(edgeSel), 1.0),
                SelectedChamferFeature(0, TrackedEdges(0, edgeSel), 1.0),
                ShellFeature(0, SelectFaces(faceSel), 1.0),
                PocketFeature(0, GeneratedFaces(0, listOf(BlendedEdges)), rect, PocketDepth.Through),
                DraftFeature(0, FaceIndices(listOf(0)), 5.0, neutral),
                ThickenFeature(0, SelectFaces(faceSel), 1.0),
                RecessFeature(0, SelectFaces(faceSel), 1.0),
            )

        val sourceFixtures: List<GenerationSource> =
            listOf(
                ProfileVertex(0),
                ProfileEdge(0),
                RegionVertex(0, 0),
                RegionEdge(0, 0),
                MultiRegionVertex(0, 0, 0),
                MultiRegionEdge(0, 0, 0),
                LoftVertex(0, 0),
                LoftEdge(0, 0),
                PointAt(0.0, 0.0),
                SegmentAt(0.0, 0.0, 1.0, 0.0),
                OperandEdges(0, edgeSel),
                OperandFaces(0, faceSel),
                BlendedEdges,
                BooleanSection,
                HoleWall,
                ShellInnerEdges(edgeSel),
                ShellInnerFaces(faceSel),
                ShellOffsetEdges(edgeSel),
                ShellOffsetFaces(faceSel),
                PocketCorner(0),
                PocketWall(0),
            )

        "every concrete Feature with an edge or face reference parameter is a DerivedFeature" {
            val offenders =
                concrete(Feature::class).filter { klass ->
                    val params = klass.primaryConstructor?.parameters.orEmpty()
                    val holdsReference =
                        params.any { p ->
                            val c = p.type.classifier as? KClass<*>
                            c != null && (c.isSubclassOf(EdgeReference::class) || c.isSubclassOf(FaceReference::class))
                        }
                    holdsReference && !klass.isSubclassOf(DerivedFeature::class)
                }
            offenders.map { it.simpleName }.shouldBeEmpty()
        }

        "every DerivedFeature has a fixture and reports exactly the references it holds" {
            val classes = concrete(DerivedFeature::class)
            val missing = classes.filter { c -> derivedFixtures.none { it::class == c } }
            missing.map { "${it.simpleName}: add a fixture" }.shouldBeEmpty()
            val violations = derivedFixtures.mapNotNull { referenceViolation(it, it.edgeReference, it.faceReference) }
            violations.shouldBeEmpty()
        }

        "features without a reference report null for both" {
            val without =
                derivedFixtures.filter {
                    paramValues(it).none { v ->
                        v is EdgeReference || v is FaceReference
                    }
                }
            (without.size >= 7) shouldBe true
            without.forEach {
                it.edgeReference shouldBe null
                it.faceReference shouldBe null
            }
        }

        "every GenerationSource has a fixture and lists exactly the selectors it holds" {
            val classes = concrete(GenerationSource::class)
            val missing = classes.filter { c -> sourceFixtures.none { it::class == c } }
            missing.map { "${it.simpleName}: add a fixture" }.shouldBeEmpty()
            sourceFixtures.mapNotNull { selectorViolation(it, it.selectors) }.shouldBeEmpty()
            sourceFixtures
                .filter {
                    paramValues(it).none { v ->
                        v is GeometrySelector
                    }
                }.forEach { it.selectors.shouldBeEmpty() }
        }

        "the selector-carrying sources are exactly the six operand and shell sources" {
            sourceFixtures
                .filter { it.selectors.isNotEmpty() }
                .map { it::class.simpleName }
                .toSet() shouldBe
                setOf(
                    "OperandEdges",
                    "OperandFaces",
                    "ShellInnerEdges",
                    "ShellInnerFaces",
                    "ShellOffsetEdges",
                    "ShellOffsetFaces",
                )
        }

        "self-test: the check reports a class that holds a selector and hides it" {
            class Hiding(
                val selector: EdgeSelector,
            ) : ExternalGenerationSource {
                override val description: String get() = "hiding"
                override val selectors: List<GeometrySelector> get() = emptyList()
            }

            class Honest(
                val selector: EdgeSelector,
            ) : ExternalGenerationSource {
                override val description: String get() = "honest"
                override val selectors: List<GeometrySelector> get() = listOf(selector)
            }
            selectorViolation(Hiding(edgeSel), Hiding(edgeSel).selectors).shouldNotBeNull()
            val honest = Honest(edgeSel)
            selectorViolation(honest, honest.selectors) shouldBe null

            class HoldsReference(
                val edges: EdgeReference,
            )

            val held = HoldsReference(SelectEdges(edgeSel))
            referenceViolation(held, null, null).shouldNotBeNull()
            referenceViolation(held, held.edges, null) shouldBe null
        }
    })
