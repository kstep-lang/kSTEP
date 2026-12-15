package dev.kstep.viewer.camera

import dev.kstep.render.mesh.Camera

/**
 * Named camera poses (ADR-0157). Z is up. The camera stands at the azimuth seen from the origin, so FRONT looks from
 * -Y towards +Y. TOP and BOTTOM are 89 degrees, not 90: [Camera] never reaches the poles.
 */
enum class ViewPreset(
    val azimuthDeg: Double,
    val elevationDeg: Double,
) {
    ISO(Camera.ISOMETRIC.azimuthDeg, Camera.ISOMETRIC.elevationDeg),
    FRONT(270.0, 0.0),
    BACK(90.0, 0.0),
    RIGHT(0.0, 0.0),
    LEFT(180.0, 0.0),
    TOP(270.0, 89.0),
    BOTTOM(270.0, -89.0),
}
