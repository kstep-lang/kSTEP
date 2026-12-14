package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.time.Duration.Companion.seconds

/** A digest over the exact bits of a cut picture: coordinates, normals, colours, flags, owners and uncapped parts. */
private fun digest(result: SectionResult): String {
    val sha = MessageDigest.getInstance("SHA-256")
    val buffer = ByteBuffer.allocate(Long.SIZE_BYTES)

    fun add(v: Long) {
        buffer.clear()
        buffer.putLong(v)
        sha.update(buffer.array())
    }
    val mesh = result.mesh.mesh
    add(mesh.triangleCount.toLong())
    mesh.coordinates.forEach { add(it.toRawBits()) }
    mesh.vertexNormals?.forEach { add(it.toRawBits()) }
    for (t in 0 until mesh.triangleCount) {
        val c = result.mesh.colorAt(t)
        add(c.hashCode().toLong())
    }
    sha.update(result.capFlags)
    result.pickParts?.triangleToPartArray()?.forEach { add(it.toLong()) }
    result.uncappedReason.forEach { (part, reason) ->
        add(part.toLong())
        add(reason.ordinal.toLong())
    }
    return sha.digest().take(8).joinToString("") { "%02x".format(it) }
}

private fun characterizationScenes(): Map<String, Pair<ColoredMesh, PartTable>> =
    linkedMapOf(
        "cube" to TestScenes.scene(SectionSolids.cube()),
        "skewed" to TestScenes.scene(SectionSolids.box(0.1, -0.3, -7.7, 10.7, 3.1, 1.0 / 3.0)),
        "tube" to TestScenes.scene(SectionSolids.tube()),
        "open" to TestScenes.scene(SectionSolids.openPrism(24)),
        "nonManifold" to
            TestScenes.scene(SectionSolids.cube() + SectionSolids.box(10.0, 10.0, 0.0, 20.0, 20.0, 10.0)),
        "two" to TestScenes.scene(SectionSolids.cube(), SectionSolids.box(12.0, 0.0, 0.0, 14.0, 4.0, 3.0)),
    )

private fun characterizationStates(): Map<String, SectionState> {
    val states = linkedMapOf<String, SectionState>()
    listOf(SectionMode.X, SectionMode.Y, SectionMode.Z).forEach { mode ->
        SectionKeep.entries.forEach { keep ->
            listOf(0.0, 33.3, 50.0, 100.0).forEach { percent ->
                states["$mode $keep $percent"] = SectionState(mode, percent, keep)
            }
        }
    }
    states["box"] = SectionState(SectionMode.Box)
    states["box custom"] =
        SectionState(
            SectionMode.Box,
            boxMinPercent = doubleArrayOf(0.0, 12.5, 33.3),
            boxMaxPercent = doubleArrayOf(70.0, 100.0, 81.0),
        )
    return states
}

private fun characterize(): String =
    characterizationScenes().entries.joinToString("\n") { (name, scene) ->
        val all = MessageDigest.getInstance("SHA-256")
        val frame = SectionFrame.of(scene.first.mesh, scene.second)!!
        characterizationStates().forEach { (label, state) ->
            all.update("$label=${digest(sectionScene(scene.first, scene.second, frame, state))};".toByteArray())
        }
        "$name ${all.digest().take(12).joinToString("") { "%02x".format(it) }}"
    }

/** Pins the plane and box cuts bit for bit, so that a change of the cutter cannot move them unnoticed (ADR-0155). */
class SectionMeshCharacterizationTest :
    StringSpec({
        "plane and box cuts are bit for bit what they were".config(timeout = 120.seconds) {
            characterize() shouldBe EXPECTED
        }
    })

private val EXPECTED =
    """
    cube a773dd36b8272fdf44e193f1
    skewed 3c7d5027054625c9ae656b38
    tube 905a90b906ee8b7be2e9ad75
    open 89968b159fbec6f4bfe7adaf
    nonManifold 964618a9cef72d1ec915d43b
    two e94d3bd0c5c3a4a8409eafa9
    """.trimIndent()
