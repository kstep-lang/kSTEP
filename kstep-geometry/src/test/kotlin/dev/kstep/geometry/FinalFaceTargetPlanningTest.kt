package dev.kstep.geometry

import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.FaceIndices
import dev.kstep.geometry.feature.FaceReference
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedFaces
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.TranslateFeature
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.and
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/**
 * Face names as PMI targets against the END shape of a sequence (ADR-0164 wave 6b): the structural refusals happen in
 * Kotlin BEFORE any native call, so every case here runs without OCCT.
 */
class FinalFaceTargetPlanningTest :
    StringSpec({
        val rect =
            listOf(ProfilePoint(0.0, 0.0), ProfilePoint(40.0, 0.0), ProfilePoint(40.0, 30.0), ProfilePoint(0.0, 30.0))
        val extrude = ExtrudeFeature(rect, 10.0)

        fun side(
            generator: Int = 0,
            edge: Int = 0,
        ) = GeneratedFaces(generator, listOf(ProfileEdge(edge)), GeneratedRole.SIDE)

        fun valid(
            features: List<Feature>,
            vararg refs: FaceReference,
        ) = FeatureRebuilder.validateStructure(FeatureSequence(features), refs.toList())

        fun reject(
            features: List<Feature>,
            fragment: String,
            vararg refs: FaceReference,
        ) {
            shouldThrow<IllegalArgumentException> { valid(features, *refs) }.message!! shouldContain fragment
            // the rebuild refuses it too, before any native call (otherwise this would be an OcctUnavailableException)
            shouldThrow<IllegalArgumentException> {
                FeatureRebuilder.rebuild(FeatureSequence(features), refs.toList())
            }
        }

        "names of a sweep generator are planned as a final consumer" {
            valid(listOf(extrude), side())
            valid(listOf(extrude, TranslateFeature(0, 1.0, 0.0, 0.0)), side(), side(edge = 1))
            valid(listOf(extrude, FilletFeature(0, listOf(0), 1.0)), side())
            valid(listOf(extrude), SelectFaces(Faces.atMin(Direction3.Z)), FaceIndices(listOf(2)))
        }

        "a rebuild without final references plans exactly as before" {
            valid(listOf(extrude, TranslateFeature(0, 1.0, 0.0, 0.0)))
            FeatureRebuilder.validateStructure(FeatureSequence(listOf(extrude)))
        }

        "a derived generator is refused with the name of the PMI target, not a nonexistent feature" {
            val failure =
                shouldThrow<IllegalArgumentException> {
                    valid(
                        listOf(BoxFeature(20.0, 20.0, 10.0), FilletFeature(0, listOf(0), 1.0)),
                        GeneratedFaces(1, listOf(ProfileEdge(0)), GeneratedRole.SIDE),
                    )
                }
            failure.message!! shouldContain "PMI target #1"
            failure.message!! shouldContain "cannot be a face generator"
            (failure.message!!.contains("feature[2]")) shouldBe false
        }

        "a boolean generator is refused" {
            reject(
                listOf(
                    BoxFeature(20.0, 20.0, 10.0),
                    BoxFeature(20.0, 20.0, 10.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 1),
                ),
                "cannot be a face generator",
                GeneratedFaces(2, listOf(ProfileEdge(0)), GeneratedRole.SIDE),
            )
        }

        "a vertex source is refused because a vertex generates an edge" {
            reject(
                listOf(extrude),
                "vertex source",
                GeneratedFaces(0, listOf(ProfileVertex(0)), GeneratedRole.SIDE),
            )
        }

        "a generator that is not an ancestor of the last feature is refused" {
            reject(
                listOf(extrude, extrude, TranslateFeature(1, 1.0, 0.0, 0.0)),
                "is not an ancestor",
                side(generator = 0),
            )
        }

        "an ambiguous operation path is refused" {
            reject(
                listOf(
                    extrude,
                    TranslateFeature(0, 5.0, 0.0, 0.0),
                    BooleanFeature(BooleanOperation.UNION, 0, 1),
                ),
                "ambiguous",
                side(),
            )
        }

        "an OUTWARD shell on the path is refused" {
            reject(
                listOf(extrude, ShellFeature(0, side(edge = 2), 1.0, ShellDirection.OUTWARD)),
                "OUTWARD",
                side(),
            )
        }

        "duplicate sources are refused" {
            reject(
                listOf(extrude),
                "duplicate sources",
                GeneratedFaces(0, listOf(ProfileEdge(0), ProfileEdge(0)), GeneratedRole.SIDE),
            )
        }

        "a role that names no face is refused" {
            reject(
                listOf(extrude),
                "does not name a face",
                GeneratedFaces(0, listOf(ProfileEdge(0)), GeneratedRole.OFFSET),
            )
        }

        "more than eight final references are refused" {
            val refs = List(9) { side() }.toTypedArray()
            reject(listOf(extrude), "at most 8", *refs)
        }

        "a hostile deep selector tree is rejected before planning" {
            var selector = Faces.atMin(Direction3.Z)
            repeat(100_000) { selector = selector and Faces.atMax(Direction3.Z) }
            shouldThrow<IllegalArgumentException> { valid(listOf(extrude), SelectFaces(selector)) }
        }
    })
