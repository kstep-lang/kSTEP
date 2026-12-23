package dev.kstep.geometry.drawing

/** One cut face of a section: its boundary loops (outer loop and holes) as x/y pairs in view mm, closed implicitly. */
class SectionFace(
    val loops: List<DoubleArray>,
) {
    init {
        require(loops.isNotEmpty()) { "a section face needs at least one loop" }
        for (l in loops) {
            require(l.size >= 6 && l.size % 2 == 0) { "a loop needs at least three points" }
            require(l.all { it.isFinite() }) { "loop coordinates must be finite" }
        }
    }
}
