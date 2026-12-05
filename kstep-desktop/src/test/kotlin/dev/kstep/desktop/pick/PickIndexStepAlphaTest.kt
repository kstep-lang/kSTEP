package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartTable
import dev.kstep.desktop.pick.TestScenes.triangle
import dev.kstep.geometry.ColoredMesh
import dev.kstep.geometry.MeshColor
import dev.kstep.geometry.MeshComposition
import dev.kstep.geometry.PlacedMesh
import dev.kstep.geometry.TriangleMesh
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** Picking through STEP translucent parts (ADR-0106). */
class PickIndexStepAlphaTest :
    StringSpec({
        val v = PartMode.VISIBLE
        val t = PartMode.TRANSPARENT
        val h = PartMode.HIDDEN

        fun alongZ() = Ray(doubleArrayOf(2.0, 2.0, -100.0), doubleArrayOf(0.0, 0.0, 1.0))

        /** One part per entry, nearest first; each entry holds the alphas of the part's faces, one triangle each. */
        fun index(vararg faceAlphas: List<Double>): PickIndex {
            val placed = ArrayList<PlacedMesh>()
            val counts = faceAlphas.map { it.size }
            faceAlphas.forEachIndexed { part, alphas ->
                alphas.forEachIndexed { face, a ->
                    val c = triangle(0.0, 0.0, 5.0 * part + 0.1 * face)
                    placed += PlacedMesh(TriangleMesh(c), color = MeshColor(0.1, 0.1, 0.1, a))
                }
            }
            val mesh: ColoredMesh = MeshComposition.mergeColored(placed)
            val base = RawTables.table(faceAlphas.size)
            var first = 0
            val parts =
                base.parts.mapIndexed { i, p ->
                    dev.kstep.desktop.model
                        .PartInfo(
                            p.name,
                            first,
                            counts[i],
                            p.placement,
                            p.colorHex,
                            doubleArrayOf(0.0, 0.0, 5.0 * i),
                            doubleArrayOf(10.0, 10.0, 5.0 * i + 0.1 * counts[i]),
                            p.centroid,
                        ).also { first += counts[i] }
                }
            val map = parts.flatMapIndexed { i, p -> List(p.triangleCount) { i } }.toIntArray()
            return PickIndex(mesh, PartTable(parts, map))
        }

        val glass = listOf(0.5)
        val solid = listOf(1.0)

        "an opaque part behind a see-through one wins, with and without mode" {
            index(glass, solid).pick(alongZ()) shouldBe 1
            index(glass, solid).pick(alongZ(), byteArrayOf(v, v)) shouldBe 1
        }

        "a see-through part alone is found, even with alpha 0" {
            index(listOf(0.0)).pick(alongZ()) shouldBe 0
            index(listOf(0.0), solid).pick(alongZ(), byteArrayOf(v, h)) shouldBe 0
        }

        "a part with one opaque face counts as opaque" {
            index(listOf(0.5, 1.0), solid).pick(alongZ()) shouldBe 0
        }

        "manual and STEP transparency rank alike, hidden is never hit" {
            index(solid, glass).pick(alongZ(), byteArrayOf(t, v)) shouldBe 0
            index(glass, solid).pick(alongZ(), byteArrayOf(v, t)) shouldBe 0
            index(glass, solid).pick(alongZ(), byteArrayOf(h, v)) shouldBe 1
            index(glass).pick(alongZ(), byteArrayOf(h)).shouldBeNull()
        }
    })
