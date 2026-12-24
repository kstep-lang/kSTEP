package dev.kstep.desktop.feature

import dev.kstep.desktop.feature.FeatureText.number
import dev.kstep.desktop.feature.FeatureText.numbers
import dev.kstep.geometry.BooleanOperation
import dev.kstep.geometry.PocketDepth
import dev.kstep.geometry.PocketProfile
import dev.kstep.geometry.RevolveAxis
import dev.kstep.geometry.RevolveAxisSpec
import dev.kstep.geometry.ShellDirection
import dev.kstep.geometry.feature.BooleanFeature
import dev.kstep.geometry.feature.BoxFeature
import dev.kstep.geometry.feature.BsplineSurfaceFeature
import dev.kstep.geometry.feature.ChamferFeature
import dev.kstep.geometry.feature.ConeFeature
import dev.kstep.geometry.feature.CylinderFeature
import dev.kstep.geometry.feature.DerivedFeature
import dev.kstep.geometry.feature.DraftFeature
import dev.kstep.geometry.feature.ExternalRootFeature
import dev.kstep.geometry.feature.ExtrudeFeature
import dev.kstep.geometry.feature.ExtrudeRegionFeature
import dev.kstep.geometry.feature.ExtrudeRegionsFeature
import dev.kstep.geometry.feature.Feature
import dev.kstep.geometry.feature.FilletFeature
import dev.kstep.geometry.feature.HelixFeature
import dev.kstep.geometry.feature.HoleFeature
import dev.kstep.geometry.feature.LoftFeature
import dev.kstep.geometry.feature.MirrorFeature
import dev.kstep.geometry.feature.PocketFeature
import dev.kstep.geometry.feature.RecessFeature
import dev.kstep.geometry.feature.RevolveFeature
import dev.kstep.geometry.feature.RevolveRegionFeature
import dev.kstep.geometry.feature.RevolveRegionsFeature
import dev.kstep.geometry.feature.ScaleFeature
import dev.kstep.geometry.feature.SelectedChamferFeature
import dev.kstep.geometry.feature.SelectedFilletFeature
import dev.kstep.geometry.feature.ShellFeature
import dev.kstep.geometry.feature.SphereFeature
import dev.kstep.geometry.feature.SweepRegionFeature
import dev.kstep.geometry.feature.ThickenFeature
import dev.kstep.geometry.feature.TorusFeature
import dev.kstep.geometry.feature.TranslateFeature

/** The kind and parameter text of a feature (ADR-0118). Both `when` chains are exhaustive on purpose. */
internal object FeatureParameterText {
    /** The ADR-0117 discriminator of [feature]; an external feature shows its own label. */
    fun kind(feature: Feature): String =
        when (feature) {
            is BoxFeature -> "box"
            is ExtrudeFeature -> "extrude"
            is FilletFeature -> "fillet"
            is SweepRegionFeature -> "sweep-region"
            is LoftFeature -> "loft"
            is ConeFeature -> "cone"
            is SphereFeature -> "sphere"
            is TorusFeature -> "torus"
            is HelixFeature -> "Helix"
            is BsplineSurfaceFeature -> "B-spline surface"
            is CylinderFeature -> "cylinder"
            is RevolveFeature -> "revolve"
            is TranslateFeature -> "translate"
            is MirrorFeature -> "mirror"
            is ScaleFeature -> "scale"
            is BooleanFeature -> "boolean"
            is HoleFeature -> "hole"
            is ChamferFeature -> "chamfer"
            is ExtrudeRegionFeature -> "extrude-region"
            is RevolveRegionFeature -> "revolve-region"
            is ExtrudeRegionsFeature -> "extrude-regions"
            is RevolveRegionsFeature -> "revolve-regions"
            is SelectedFilletFeature -> "selected-fillet"
            is SelectedChamferFeature -> "selected-chamfer"
            is ShellFeature -> "shell"
            is PocketFeature -> "pocket"
            is DraftFeature -> "draft"
            is ThickenFeature -> "thicken"
            is RecessFeature -> "recess"
            is ExternalRootFeature -> FeatureText.clean(feature.label, 32)
        }

    /** The 0-based indices of the earlier features [feature] consumes. */
    fun references(feature: Feature): List<Int> = (feature as? DerivedFeature)?.baseIndices ?: emptyList()

    /** The parameter text WITHOUT the reference suffix; shortened to 60 characters unless [full]. */
    fun text(
        feature: Feature,
        full: Boolean,
    ): String {
        val raw = raw(feature)
        return if (full) {
            FeatureText.clean(
                raw,
                Int.MAX_VALUE,
            )
        } else {
            FeatureText.end(FeatureText.clean(raw), FeatureText.MAX_PARAMETER_CHARS)
        }
    }

    private fun axis(spec: RevolveAxisSpec): String =
        when (spec) {
            RevolveAxis.X -> "X"
            RevolveAxis.Y -> "Y"
            else -> "axis"
        }

    private fun plural(
        n: Int,
        word: String,
    ) = "$n $word" + if (n == 1) "" else "s"

    private fun raw(feature: Feature): String =
        when (feature) {
            is BoxFeature -> "${number(feature.dx)} × ${number(feature.dy)} × ${number(feature.dz)}"
            is ExtrudeFeature -> "h ${number(feature.height)} · ${plural(feature.profile.size, "pt")}"
            is FilletFeature -> "r ${number(feature.radius)} · ${plural(feature.edgeIndices.size, "edge")}"
            is SweepRegionFeature -> "region · ${plural(feature.region.holes.size, "hole")}"
            is LoftFeature ->
                plural(feature.sections.size, "section") + if (feature.ruled) " · ruled" else ""
            is ConeFeature -> "r ${number(feature.radius1)}→${number(feature.radius2)} · h ${number(feature.height)}"
            is SphereFeature -> "r ${number(feature.radius)}"
            is TorusFeature -> "R ${number(feature.majorRadius)} · r ${number(feature.minorRadius)}"
            is HelixFeature ->
                "r ${number(feature.radius)} · pitch ${number(feature.pitch)} · h ${number(feature.height)}" +
                    if (feature.leftHanded) " · left" else ""
            is BsplineSurfaceFeature -> {
                val size = "${feature.controlPoints.size}×${feature.controlPoints.firstOrNull()?.size ?: 0}"
                "$size · degree ${feature.degreeU}×${feature.degreeV}" +
                    if (feature.weights != null) " · rational" else ""
            }
            is CylinderFeature -> "r ${number(feature.radius)} · h ${number(feature.height)}"
            is RevolveFeature -> "${number(feature.angleDegrees)}° · ${axis(feature.axis)}"
            is TranslateFeature -> "Δ ${numbers(feature.dx, feature.dy, feature.dz)}"
            is MirrorFeature -> "normal ${numbers(feature.normalX, feature.normalY, feature.normalZ)}"
            is ScaleFeature -> "× ${number(feature.factor)}"
            is BooleanFeature ->
                when (feature.operation) {
                    BooleanOperation.UNION -> "union"
                    BooleanOperation.CUT -> "cut"
                    BooleanOperation.COMMON -> "common"
                }
            is HoleFeature -> "⌀ ${number(feature.diameter)} · depth ${number(feature.depth)}"
            is ChamferFeature -> "d ${number(feature.distance)} · ${plural(feature.edgeIndices.size, "edge")}"
            is ExtrudeRegionFeature -> "h ${number(feature.height)} · region"
            is RevolveRegionFeature -> "${number(feature.angleDegrees)}° · ${axis(feature.axis)} · region"
            is ExtrudeRegionsFeature -> "h ${number(feature.height)} · ${plural(feature.regions.size, "region")}"
            is RevolveRegionsFeature ->
                "${number(feature.angleDegrees)}° · ${axis(feature.axis)} · ${plural(feature.regions.size, "region")}"
            is SelectedFilletFeature -> "r ${number(feature.radius)} · selected edges"
            is SelectedChamferFeature -> "d ${number(feature.distance)} · selected edges"
            is ShellFeature ->
                "t ${number(feature.thickness)} · " +
                    if (feature.direction == ShellDirection.INWARD) "inward" else "outward"
            is PocketFeature -> {
                val profile =
                    when (val p = feature.profile) {
                        is PocketProfile.Rectangle -> "rect ${number(p.width)} × ${number(p.length)}"
                        is PocketProfile.Circle -> "⌀ ${number(p.diameter)}"
                        is PocketProfile.Polygon -> plural(p.points.size, "pt")
                    }
                val depth =
                    when (val d = feature.depth) {
                        is PocketDepth.Blind -> "depth ${number(d.depth)}"
                        PocketDepth.Through -> "through"
                    }
                "$depth · $profile"
            }
            is DraftFeature -> "${number(feature.angleDegrees)}°"
            is ThickenFeature -> "d ${number(feature.distance)}"
            is RecessFeature -> "depth ${number(feature.depth)}"
            is ExternalRootFeature -> "external"
        }
}
