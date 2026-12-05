package dev.kstep.geometry

import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.GeneratedEdges
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.SelectFaces
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.TrackedEdges
import dev.kstep.geometry.select.Direction3
import dev.kstep.geometry.select.EdgeSelector
import dev.kstep.geometry.select.Edges
import dev.kstep.geometry.select.Faces
import dev.kstep.geometry.select.and
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** Welle G4 (ADR-0110): the matrix of the offset-copy sources of a shell, checked in Kotlin before any native call. */
class ShellOffsetNamingPlanningTest :
    StringSpec({
        val z = Direction3.Z
        val top = SelectFaces(Faces.atMax(z), expected = 1)
        val box = BoxFeature(40.0, 30.0, 20.0)
        val offset = listOf<GenerationSource>(ShellOffsetEdges(Edges.parallelTo(z)))
        val inner = listOf<GenerationSource>(ShellInnerEdges(Edges.parallelTo(z)))
        val outward = ShellFeature(0, top, 2.0, ShellDirection.OUTWARD)

        fun valid(features: List<Feature>) = FeatureRebuilder.validateStructure(FeatureSequence(features))

        fun reject(
            features: List<Feature>,
            vararg fragments: String,
        ) {
            val message = shouldThrow<IllegalArgumentException> { valid(features) }.message!!
            fragments.forEach { message shouldContain it }
        }

        fun round(
            sources: List<GenerationSource>,
            role: GeneratedRole,
            generator: Int = 1,
            base: Int = generator,
        ) = SelectedFilletFeature(base, GeneratedEdges(generator, sources, role), 1.0)

        "ShellOffsetEdges / ShellOffsetFaces with OFFSET are planned for both directions" {
            valid(listOf(box, outward, round(offset, GeneratedRole.OFFSET)))
            valid(listOf(box, ShellFeature(0, top, 2.0), round(offset, GeneratedRole.OFFSET)))
            valid(listOf(box, outward, round(listOf(ShellOffsetFaces(Faces.atMin(z))), GeneratedRole.OFFSET)))
        }

        "inner sources on an OUTWARD shell are refused and point to ShellOffsetEdges" {
            reject(listOf(box, outward, round(inner, GeneratedRole.CAVITY)), "OUTWARD", "ShellOffsetEdges")
        }

        "the two families cannot be mixed, and the role must match the family" {
            reject(
                listOf(box, ShellFeature(0, top, 2.0), round(inner + offset, GeneratedRole.CAVITY)),
                "cannot be mixed",
            )
            reject(listOf(box, outward, round(offset, GeneratedRole.CAVITY)), "OFFSET")
            reject(listOf(box, ShellFeature(0, top, 2.0), round(inner, GeneratedRole.OFFSET)), "CAVITY")
        }

        "offset sources on any other generator are rejected" {
            reject(listOf(box, FilletFeature(0, listOf(0), 1.0), round(offset, GeneratedRole.BOUNDARY)), "cannot be")
            reject(
                listOf(
                    BoxFeature(40.0, 40.0, 10.0),
                    HoleFeature(0, 8.0, 12.0, 20.0, 20.0, 11.0),
                    round(offset, GeneratedRole.SECTION),
                ),
                "cannot be named by",
            )
            reject(listOf(box, round(offset, GeneratedRole.OFFSET, generator = 0)), "cannot be a generator")
        }

        "tracking through an OUTWARD shell stays refused" {
            reject(
                listOf(box, outward, SelectedFilletFeature(1, TrackedEdges(0, Edges.parallelTo(z)), 1.0)),
                "cannot be tracked through",
            )
        }

        "a name cannot be followed through a later OUTWARD shell" {
            reject(
                listOf(
                    box,
                    outward,
                    ShellFeature(1, top, 0.5, ShellDirection.OUTWARD),
                    round(offset, GeneratedRole.OFFSET, generator = 1, base = 2),
                ),
                "cannot be tracked through",
            )
        }

        "a hostile deep selector in an offset source is rejected without recursing" {
            var deep: EdgeSelector = Edges.all()
            repeat(100_000) { deep = deep and Edges.all() }
            reject(listOf(box, outward, round(listOf(ShellOffsetEdges(deep)), GeneratedRole.OFFSET)), "nesting")
        }

        "shellNamed(OUTWARD) refuses inner sources and bad arguments before any native call" {
            val never = OcctShape(0L)
            shouldThrow<IllegalArgumentException> {
                OcctKernel.shellNamed(never, listOf(0), 1.0, ShellDirection.OUTWARD, inner)
            }.message!! shouldContain "ShellOffsetEdges"
            shouldThrow<IllegalArgumentException> {
                OcctKernel.shellNamed(never, listOf(0), 1.0, ShellDirection.OUTWARD, offset + offset)
            }.message!! shouldContain "duplicate"
        }

        "the new sources have bounded readable descriptions" {
            ShellOffsetEdges(Edges.parallelTo(z)).describe() shouldContain "ShellOffsetEdges("
            ShellOffsetFaces(Faces.atMin(z)).describe() shouldContain "ShellOffsetFaces("
            var deep: EdgeSelector = Edges.all()
            repeat(40) { deep = deep and Edges.all() }
            (ShellOffsetEdges(deep).describe().length <= 64) shouldBe true
        }
    })
