package dev.kstep.geometry.drawing

/**
 * Decodes the loop payload of `OcctBridge.nativeSectionCut`:
 * `[faceCount, per face: loopCount, per loop: pointCount, x0, y0, ...]`. OCCT-free; validated like
 * [decodeHiddenLineViews].
 *
 * @throws IllegalStateException if [raw] is malformed.
 */
internal fun decodeSectionLoops(raw: DoubleArray): List<SectionFace> {
    var pos = 0

    fun nextCount(
        what: String,
        max: Long,
    ): Int {
        check(pos < raw.size) { "section payload truncated before $what" }
        val v = raw[pos++]
        check(v.isFinite() && v >= 0.0 && v == Math.floor(v) && v <= max.toDouble()) {
            "malformed $what in section payload: $v"
        }
        return v.toInt()
    }

    val faceCount = nextCount("face count", DrawingLimits.MAX_SECTION_FACES.toLong())
    var totalPoints = 0L
    val faces = ArrayList<SectionFace>(faceCount)
    for (f in 0 until faceCount) {
        val loopCount = nextCount("loop count", DrawingLimits.MAX_SECTION_LOOP_POINTS.toLong())
        check(loopCount >= 1) { "section face without a loop in section payload" }
        val loops = ArrayList<DoubleArray>(loopCount)
        for (l in 0 until loopCount) {
            val pointCount = nextCount("point count", DrawingLimits.MAX_SECTION_LOOP_POINTS.toLong())
            check(pointCount >= 3) { "loop with fewer than three points in section payload" }
            totalPoints += pointCount
            check(totalPoints <= DrawingLimits.MAX_SECTION_LOOP_POINTS) { "section payload exceeds the point cap" }
            val needed = pointCount * 2
            check(raw.size - pos >= needed) { "section payload truncated inside a loop" }
            val xy = raw.copyOfRange(pos, pos + needed)
            pos += needed
            check(xy.all { it.isFinite() }) { "non-finite coordinate in section payload" }
            loops += xy
        }
        faces += SectionFace(loops)
    }
    check(pos == raw.size) { "section payload has ${raw.size - pos} trailing values" }
    return faces
}
