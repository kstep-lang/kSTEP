package dev.kstep.geometry.feature

/**
 * Rewrites every feature index this feature refers to (`baseIndex`, `leftIndex`/`rightIndex`,
 * [TrackedEdges.sourceIndex], [GeneratedEdges.featureIndex], [GeneratedFaces.featureIndex]) through [f]. Exhaustive over the sealed
 * hierarchy: a new feature type forces a decision here. An [ExternalRootFeature] is a root and has no indices.
 * Also used to COLLECT the referenced indices (pass an identity lambda that records its argument).
 */
internal fun Feature.remapIndices(f: (Int) -> Int): Feature =
    when (this) {
        is BoxFeature,
        is ExtrudeFeature,
        is CylinderFeature,
        is ConeFeature,
        is SphereFeature,
        is TorusFeature,
        is HelixFeature,
        is BsplineSurfaceFeature,
        is RevolveFeature,
        is SweepRegionFeature,
        is LoftFeature,
        is ExtrudeRegionFeature,
        is RevolveRegionFeature,
        is ExtrudeRegionsFeature,
        is RevolveRegionsFeature,
        is ExternalRootFeature,
        -> this
        is FilletFeature -> copy(baseIndex = f(baseIndex))
        is ChamferFeature -> copy(baseIndex = f(baseIndex))
        is TranslateFeature -> copy(baseIndex = f(baseIndex))
        is MirrorFeature -> copy(baseIndex = f(baseIndex))
        is ScaleFeature -> copy(baseIndex = f(baseIndex))
        // FaceIndices / SelectFaces carry FACE indices or selectors of the base shape: nothing to remap. GeneratedFaces
        // (ADR-0134) names an EARLIER FEATURE and must be rewritten like GeneratedEdges.
        is ShellFeature -> copy(baseIndex = f(baseIndex), openFaces = openFaces.remapIndices(f))
        is HoleFeature -> copy(baseIndex = f(baseIndex))
        is PocketFeature -> copy(baseIndex = f(baseIndex), face = face.remapIndices(f))
        is DraftFeature -> copy(baseIndex = f(baseIndex), faces = faces.remapIndices(f))
        is ThickenFeature -> copy(baseIndex = f(baseIndex), faces = faces.remapIndices(f))
        is RecessFeature -> copy(baseIndex = f(baseIndex), faces = faces.remapIndices(f))
        is BooleanFeature -> copy(leftIndex = f(leftIndex), rightIndex = f(rightIndex))
        is SelectedFilletFeature -> copy(baseIndex = f(baseIndex), edges = edges.remapIndices(f))
        is SelectedChamferFeature -> copy(baseIndex = f(baseIndex), edges = edges.remapIndices(f))
    }

internal fun EdgeReference.remapIndices(f: (Int) -> Int): EdgeReference =
    when (this) {
        is SelectEdges -> this
        is TrackedEdges -> copy(sourceIndex = f(sourceIndex))
        is GeneratedEdges -> copy(featureIndex = f(featureIndex))
    }

internal fun FaceReference.remapIndices(f: (Int) -> Int): FaceReference =
    when (this) {
        is SelectFaces, is FaceIndices -> this
        is GeneratedFaces -> copy(featureIndex = f(featureIndex))
    }

/** Every feature index this feature refers to, in order of appearance. */
internal fun Feature.referencedIndices(): List<Int> {
    val out = ArrayList<Int>()
    remapIndices {
        out.add(it)
        it
    }
    return out
}
