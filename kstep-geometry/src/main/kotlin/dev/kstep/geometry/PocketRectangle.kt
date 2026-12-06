package dev.kstep.geometry

import kotlin.math.cos
import kotlin.math.sin

/**
 * The four corners of [profile] as `u0, v0, ... u3, v3` in the order of ADR-0109 D2 / ADR-0111. Without rotation the
 * arithmetic is exactly the unrotated formula (byte-identical results); multiples of 90 degrees use exact cos / sin.
 */
internal fun pocketRectangleCorners(profile: PocketProfile.Rectangle): DoubleArray {
    val deg = profile.rotationDegrees
    if (deg == 0.0) {
        val x0 = profile.u - profile.width / 2.0
        val x1 = profile.u + profile.width / 2.0
        val y0 = profile.v - profile.length / 2.0
        val y1 = profile.v + profile.length / 2.0
        return doubleArrayOf(x0, y0, x1, y0, x1, y1, x0, y1)
    }
    val (c, s) =
        if (deg % 90.0 == 0.0) {
            when (((deg / 90.0).toInt() % 4 + 4) % 4) {
                0 -> 1.0 to 0.0
                1 -> 0.0 to 1.0
                2 -> -1.0 to 0.0
                else -> 0.0 to -1.0
            }
        } else {
            val r = Math.toRadians(deg)
            cos(r) to sin(r)
        }
    val hw = profile.width / 2.0
    val hl = profile.length / 2.0
    val local = arrayOf(-hw to -hl, hw to -hl, hw to hl, -hw to hl)
    val out = DoubleArray(8)
    local.forEachIndexed { i, (x, y) ->
        out[2 * i] = profile.u + c * x - s * y
        out[2 * i + 1] = profile.v + s * x + c * y
    }
    return out
}
