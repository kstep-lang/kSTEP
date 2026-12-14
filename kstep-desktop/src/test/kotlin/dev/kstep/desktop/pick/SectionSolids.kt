package dev.kstep.desktop.pick

/** Triangle soups of closed (and deliberately broken) solids with outward winding. */
object SectionSolids {
    /** Twelve triangles of an axis parallel box. */
    fun box(
        x0: Double,
        y0: Double,
        z0: Double,
        x1: Double,
        y1: Double,
        z1: Double,
    ): DoubleArray {
        val p =
            listOf(
                doubleArrayOf(x0, y0, z0),
                doubleArrayOf(x1, y0, z0),
                doubleArrayOf(x1, y1, z0),
                doubleArrayOf(x0, y1, z0),
                doubleArrayOf(x0, y0, z1),
                doubleArrayOf(x1, y0, z1),
                doubleArrayOf(x1, y1, z1),
                doubleArrayOf(x0, y1, z1),
            )
        val quads =
            listOf(
                intArrayOf(0, 3, 2, 1),
                intArrayOf(4, 5, 6, 7),
                intArrayOf(0, 1, 5, 4),
                intArrayOf(2, 3, 7, 6),
                intArrayOf(1, 2, 6, 5),
                intArrayOf(3, 0, 4, 7),
            )
        return quads
            .flatMap { q -> listOf(q[0], q[1], q[2], q[0], q[2], q[3]).flatMap { p[it].toList() } }
            .toDoubleArray()
    }

    fun cube(size: Double = 10.0) = box(0.0, 0.0, 0.0, size, size, size)

    private fun square(half: Double) =
        listOf(-half to -half, half to -half, half to half, -half to half).map { (a, b) -> (a + 5.0) to (b + 5.0) }

    /** A square tube along x (0..10): outer side 8, inner side 4, both around the middle (5, 5) in y and z. */
    fun tube(): DoubleArray {
        val out = ArrayList<Double>()

        fun quad(vararg points: Triple<Double, Double, Double>) {
            for (i in intArrayOf(0, 1, 2, 0, 2, 3)) {
                out += points[i].first
                out += points[i].second
                out += points[i].third
            }
        }
        val outer = square(4.0)
        val inner = square(2.0)
        for (i in 0 until 4) {
            val j = (i + 1) % 4
            val (ay, az) = outer[i]
            val (by, bz) = outer[j]
            val (cy, cz) = inner[i]
            val (dy, dz) = inner[j]
            quad(Triple(0.0, ay, az), Triple(0.0, by, bz), Triple(10.0, by, bz), Triple(10.0, ay, az))
            quad(Triple(0.0, cy, cz), Triple(10.0, cy, cz), Triple(10.0, dy, dz), Triple(0.0, dy, dz))
            // the ring faces at both ends
            quad(Triple(10.0, ay, az), Triple(10.0, by, bz), Triple(10.0, dy, dz), Triple(10.0, cy, cz))
            quad(Triple(0.0, ay, az), Triple(0.0, cy, cz), Triple(0.0, dy, dz), Triple(0.0, by, bz))
        }
        return out.toDoubleArray()
    }

    /** A prism along x whose cross section is a regular polygon with [corners] corners, without end faces. */
    fun openPrism(corners: Int): DoubleArray {
        val out = DoubleArray(corners * 18)
        var n = 0

        fun at(
            x: Double,
            i: Int,
        ) {
            val angle = 2.0 * Math.PI * (i % corners) / corners
            out[n++] = x
            out[n++] = 100.0 * Math.cos(angle)
            out[n++] = 100.0 * Math.sin(angle)
        }
        for (i in 0 until corners) {
            at(0.0, i)
            at(0.0, i + 1)
            at(10.0, i + 1)
            at(0.0, i)
            at(10.0, i + 1)
            at(10.0, i)
        }
        return out
    }
}
