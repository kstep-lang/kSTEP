package dev.kstep.desktop.about

import dev.kstep.constraints.PlaneGcsAvailability
import dev.kstep.constraints.PlaneGcsSolver
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel

/** Set by the launcher of the app with bundled geometry (ADR-0154). */
internal const val BUNDLE_DIR_PROPERTY: String = "kstep.native.bundle.dir"

private val OVERRIDE_PROPERTIES = listOf("kstep.occt.bridge.library", "kstep.planegcs.bridge.library")

/** The value of the "Native geometry" row of the About dialog: where OCCT and PlaneGCS come from, or why not. */
internal fun nativeGeometryStatus(
    property: (String) -> String?,
    occt: OcctAvailability,
    planeGcs: PlaneGcsAvailability,
): String {
    val override = OVERRIDE_PROPERTIES.firstNotNullOfOrNull { property(it)?.takeIf(String::isNotBlank) }
    if (occt is OcctAvailability.Available && planeGcs is PlaneGcsAvailability.Available) {
        return if (override != null) "override ($override)" else "bundled (OCCT ${occt.occtVersion}, PlaneGCS)"
    }
    if (override == null && property(BUNDLE_DIR_PROPERTY).isNullOrBlank()) return "not included (JVM-only build)"
    val cause =
        (occt as? OcctAvailability.Unavailable)?.reason
            ?: (planeGcs as? PlaneGcsAvailability.Unavailable)?.reason
    return "unavailable ($cause)"
}

/** The status of this process. Loads the bridges on the first call: never call it on the UI thread. */
internal fun currentNativeGeometryStatus(): String =
    nativeGeometryStatus(System::getProperty, OcctKernel.availability(), PlaneGcsSolver.availability())
