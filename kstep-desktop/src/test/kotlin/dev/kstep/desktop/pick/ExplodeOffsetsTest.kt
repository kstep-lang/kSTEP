package dev.kstep.desktop.pick

import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.pick.TestScenes.triangle
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.time.Duration.Companion.seconds

class ExplodeOffsetsTest :
    StringSpec({
        fun xs(
            mesh: dev.kstep.geometry.ColoredMesh,
            part: PartInfo,
        ) = mesh.mesh.coordinates[part.firstTriangle * 9]

        fun values(p: PartInfo) = (p.bboxMin + p.bboxMax + p.centroid).toList()

        "the factor follows the slider steps and is clamped".config(timeout = 60.seconds) {
            explodeFactor(0) shouldBe 0.0
            explodeFactor(8) shouldBe 0.4
            explodeFactor(20) shouldBe 1.0
            explodeFactor(-3) shouldBe 0.0
            explodeFactor(99) shouldBe 1.0
        }

        "two parts move away from the assembly centre by the factor".config(timeout = 60.seconds) {
            // boxes x 0..10 and 40..50: assembly centre 25, part centres 5 and 45
            val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
            val vectors = explodeVectors(table)
            vectors.delta.map { it.toList() } shouldBe listOf(listOf(-20.0, 0.0, 0.0), listOf(20.0, 0.0, 0.0))

            val some = explodedScene(mesh, table, vectors, 0.4)
            some.pickParts.parts.map { it.bboxMin[0] } shouldBe listOf(-8.0, 48.0)
            some.pickParts.parts.map { it.bboxMax[0] } shouldBe listOf(2.0, 58.0)
            xs(some.mesh, some.pickParts.parts[0]) shouldBe -8.0
            xs(some.mesh, some.pickParts.parts[1]) shouldBe 48.0

            val full = explodedScene(mesh, table, vectors, 1.0)
            full.pickParts.parts.map { it.bboxMin[0] } shouldBe listOf(-20.0, 60.0)
            full.pickParts.parts.map { it.centroid[0] } shouldBe
                listOf(table.parts[0].centroid[0] - 20.0, table.parts[1].centroid[0] + 20.0)
            full.mesh.mesh.coordinates
                .toList() shouldBe
                (triangle(-20.0, 0.0, 0.0) + triangle(60.0, 0.0, 0.0)).toList()
        }

        "three parts: the one at the centre stays".config(timeout = 60.seconds) {
            val (mesh, table) =
                ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0), triangle(80.0, 0.0, 0.0))
            val vectors = explodeVectors(table)
            vectors.delta.map { it[0] } shouldBe listOf(-40.0, 0.0, 40.0)
            val shown = explodedScene(mesh, table, vectors, 0.4)
            shown.pickParts.parts.map { it.bboxMin[0] } shouldBe listOf(-16.0, 40.0, 96.0)
            shown.pickParts.parts[1] shouldBeSameInstanceAs table.parts[1]
            explodedScene(mesh, table, vectors, 1.0).pickParts.parts.map { it.bboxMin[0] } shouldBe
                listOf(-40.0, 40.0, 120.0)
        }

        "factor 0 returns the given mesh and table themselves".config(timeout = 60.seconds) {
            val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
            listOf(0.0, -1.0, Double.NaN).forEach { factor ->
                val shown = explodedScene(mesh, table, explodeVectors(table), factor)
                shown.mesh shouldBeSameInstanceAs mesh
                shown.pickParts shouldBeSameInstanceAs table
            }
        }

        "the original is never changed and colours, normals, ranges and names are kept".config(timeout = 60.seconds) {
            val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 3.0, 2.0))
            val coordinates = mesh.mesh.coordinates.copyOf()
            val boxes = table.parts.map(::values)
            val shown = explodedScene(mesh, table, explodeVectors(table), 1.0)
            mesh.mesh.coordinates.toList() shouldBe coordinates.toList()
            table.parts.map(::values) shouldBe boxes
            shown.mesh.mesh.triangleCount shouldBe mesh.mesh.triangleCount
            shown.mesh.mesh.vertexNormals shouldBe mesh.mesh.vertexNormals
            (0 until 2).forEach { shown.mesh.colorAt(it) shouldBe mesh.colorAt(it) }
            shown.pickParts.triangleToPartArray().toList() shouldBe table.triangleToPartArray().toList()
            shown.pickParts.parts.zip(table.parts).forEach { (moved, original) ->
                moved.name shouldBe original.name
                moved.firstTriangle shouldBe original.firstTriangle
                moved.triangleCount shouldBe original.triangleCount
                moved.placement shouldBeSameInstanceAs original.placement
                moved.colorHex shouldBe original.colorHex
                moved.sourceLine shouldBe original.sourceLine
                moved.alpha shouldBe original.alpha
            }
        }

        "the slider is disabled with its reason".config(timeout = 60.seconds) {
            explodeDisabledReason(null, null) shouldBe MenuReasons.NO_PART_LIST
            val (_, one) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0))
            explodeDisabledReason(one, explodeVectors(one)) shouldBe MenuReasons.SINGLE_PART
            val (mesh, same) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(0.0, 0.0, 0.0))
            explodeDisabledReason(same, explodeVectors(same)) shouldBe MenuReasons.NO_SPREAD
            explodedScene(mesh, same, explodeVectors(same), 1.0).mesh shouldBeSameInstanceAs mesh
            val (_, two) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
            explodeDisabledReason(two, explodeVectors(two)).shouldBeNull()
        }

        "centres closer than the tolerance count as the same".config(timeout = 60.seconds) {
            val (_, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(1e-12, 0.0, 0.0))
            explodeVectors(table).spreads shouldBe false
        }

        listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY).forEach { bad ->
            "a part with a corner of $bad stays, the others move as without it".config(timeout = 60.seconds) {
                val broken = triangle(20.0, 0.0, 0.0).also { it[3] = bad }
                val (mesh, table) =
                    ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), broken, triangle(40.0, 0.0, 0.0))
                val vectors = explodeVectors(table)
                vectors.delta.map { it.toList() } shouldBe
                    listOf(listOf(-20.0, 0.0, 0.0), listOf(0.0, 0.0, 0.0), listOf(20.0, 0.0, 0.0))
                val shown = explodedScene(mesh, table, vectors, 1.0)
                shown.pickParts.parts[1] shouldBeSameInstanceAs table.parts[1]
                // compared with the merged original: merging already spreads a non-finite value over its corner
                shown.mesh.mesh.coordinates
                    .copyOfRange(9, 18)
                    .contentEquals(mesh.mesh.coordinates.copyOfRange(9, 18)) shouldBe true
                shown.mesh.mesh.coordinates
                    .filterIndexed { i, _ -> i !in 9 until 18 }
                    .all { it.isFinite() } shouldBe
                    true
                shown.pickParts.parts
                    .map { it.bboxMin[0] }
                    .filterIndexed { i, _ -> i != 1 } shouldBe
                    listOf(-20.0, 60.0)
            }
        }

        "a non-finite corner behind a finite box keeps that whole part".config(timeout = 60.seconds) {
            val (mesh, table) = ExplodeScenes.scene(triangle(0.0, 0.0, 0.0), triangle(40.0, 0.0, 0.0))
            mesh.mesh.coordinates[9 + 4] = Double.NaN
            val shown = explodedScene(mesh, table, explodeVectors(table), 1.0)
            shown.pickParts.parts[1] shouldBeSameInstanceAs table.parts[1]
            shown.mesh.mesh.coordinates[9] shouldBe 40.0
            shown.mesh.mesh.coordinates[0] shouldBe -20.0
        }

        "only non-finite parts give no spread".config(timeout = 60.seconds) {
            val (_, table) =
                ExplodeScenes.scene(
                    triangle(0.0, 0.0, 0.0).also { it[0] = Double.NaN },
                    triangle(40.0, 0.0, 0.0).also { it[0] = Double.NaN },
                )
            explodeVectors(table).spreads shouldBe false
        }

        "coordinates around 1e30 give finite, correct values".config(timeout = 60.seconds) {
            val (mesh, table) = ExplodeScenes.scene(triangle(-1e30, 0.0, 0.0), triangle(1e30, 0.0, 0.0))
            val shown = explodedScene(mesh, table, explodeVectors(table), 1.0)
            shown.pickParts.parts.map { it.bboxMin[0] } shouldBe listOf(-2e30, 2e30)
            shown.mesh.mesh.coordinates
                .all { it.isFinite() } shouldBe true
        }

        "a very large diagonal does not make every part coincide".config(timeout = 60.seconds) {
            val (_, table) = ExplodeScenes.scene(triangle(-1e200, 0.0, 0.0), triangle(1e200, 0.0, 0.0))
            explodeVectors(table).delta.map { it[0] } shouldBe listOf(-1e200, 1e200)
        }

        "offsets that would overflow keep the parts where they are".config(timeout = 60.seconds) {
            val (mesh, table) = ExplodeScenes.scene(triangle(-1e308, 0.0, 0.0), triangle(1e308, 0.0, 0.0))
            val shown = explodedScene(mesh, table, explodeVectors(table), 1.0)
            shown.mesh shouldBeSameInstanceAs mesh
            shown.pickParts shouldBeSameInstanceAs table
            shown.mesh.mesh.coordinates
                .all { it.isFinite() } shouldBe true
        }
    })
