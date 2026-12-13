package dev.kstep.desktop.pick

import dev.kstep.desktop.model.PartInfo
import dev.kstep.desktop.model.PartPlacement
import dev.kstep.desktop.model.PartTable
import dev.kstep.geometry.ColoredMesh

/** Scenes built without the parser, so that boxes with NaN, infinite or huge values can be made. */
object ExplodeScenes {
    fun scene(
        vararg partCoordinates: DoubleArray,
        names: List<String> = partCoordinates.indices.map { "P$it" },
    ): Pair<ColoredMesh, PartTable> {
        var first = 0
        val infos =
            partCoordinates.mapIndexed { i, c ->
                val count = c.size / 9

                fun axisValues(axis: Int) = (axis until c.size step 3).map { c[it] }
                val min = DoubleArray(3) { axisValues(it).min() }
                val max = DoubleArray(3) { axisValues(it).max() }
                val centroid = DoubleArray(3) { axisValues(it).average() }
                PartInfo(
                    names[i],
                    first,
                    count,
                    PartPlacement(doubleArrayOf(1.0, 2.0, 3.0), DoubleArray(9)),
                    TestScenes.hexOf(i),
                    min,
                    max,
                    centroid,
                    sourceLine = i + 1,
                    alpha = 0.5,
                ).also { first += count }
            }
        val owner = partCoordinates.flatMapIndexed { i, c -> List(c.size / 9) { i } }.toIntArray()
        return TestScenes.mesh(*partCoordinates) to PartTable(infos, owner)
    }
}
