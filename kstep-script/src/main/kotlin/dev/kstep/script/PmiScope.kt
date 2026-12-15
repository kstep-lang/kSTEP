package dev.kstep.script

import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.OcctShape
import dev.kstep.geometry.feature.FaceReference
import dev.kstep.geometry.feature.FeatureRebuildException
import dev.kstep.geometry.feature.FeatureRebuilder
import dev.kstep.geometry.feature.FeatureSequence
import dev.kstep.geometry.feature.ShapeCorrespondence
import dev.kstep.geometry.feature.faceIndexOrThrow
import dev.kstep.geometry.select.FaceInfo
import dev.kstep.geometry.select.FaceKind
import dev.kstep.geometry.select.FaceNamingException
import dev.kstep.geometry.select.FaceSelector
import dev.kstep.geometry.select.SelectionTolerance
import dev.kstep.geometry.select.TopologySelectionException
import dev.kstep.shape.pmi.PlaneProbe
import dev.kstep.shape.pmi.PmiDatum
import dev.kstep.shape.pmi.PmiErrorKind
import dev.kstep.shape.pmi.PmiException
import dev.kstep.shape.pmi.PmiLinearDistance
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The receiver of `pmi(part) { ... }` (ADR-0164, wave 6a). Every face is resolved right away against the shape of the part
 * with a selector that must match exactly one face (`KSTEP-S-011` otherwise); a face that is not planar, or two faces that are
 * not parallel, are refused with `KSTEP-S-019` instead of being written wrongly.
 */
class PmiScope internal constructor(
    private val shape: OcctShape,
) {
    internal val datums = mutableListOf<PmiDatum>()
    internal val distances = mutableListOf<PmiLinearDistance>()
    private var namedResolutions = 0

    /** A datum [label] (1 to 3 capital letters, without I, O and Q) on the planar face [face] selects. */
    fun datum(
        label: String,
        face: FaceSelector,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance)
        datums += PmiDatum(label, index, probe(index, info))
    }

    /**
     * A datum [label] on the planar face [face] names in the END shape of the feature sequence [of] (ADR-0164 wave 6b),
     * for example `GeneratedFaces(0, listOf(ProfileEdge(1)), GeneratedRole.SIDE)`. The sequence must produce the shape
     * registered for this part. [FaceIndices] are accepted but are not persistent: a parameter change shifts them.
     */
    fun datum(
        label: String,
        face: FaceReference,
        of: FeatureSequence,
    ) {
        val (index, info) = resolveNamed(of, listOf(face)).single()
        datums += PmiDatum(label, index, probe(index, info))
    }

    /**
     * The distance between two parallel planar faces with the tolerance +[plus] / -[minus] (millimetres, not both zero). The
     * nominal value is computed from the geometry; a given [nominal] is only compared and must match to 1e-6 mm.
     */
    fun distance(
        from: FaceSelector,
        to: FaceSelector,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (fromIndex, fromInfo) = resolve(from, tolerance)
        val (toIndex, toInfo) = resolve(to, tolerance)
        addDistance(fromIndex, fromInfo, toIndex, toInfo, plus, minus, nominal)
    }

    /**
     * [distance] between two faces named in the END shape of the feature sequence [of] (ADR-0164 wave 6b). Both names
     * are resolved by ONE rebuild of the sequence.
     */
    fun distance(
        from: FaceReference,
        to: FaceReference,
        of: FeatureSequence,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
    ) {
        val (f, t) = resolveNamed(of, listOf(from, to))
        addDistance(f.first, f.second, t.first, t.second, plus, minus, nominal)
    }

    private fun addDistance(
        fromIndex: Int,
        fromInfo: FaceInfo,
        toIndex: Int,
        toInfo: FaceInfo,
        plus: Double,
        minus: Double,
        nominal: Double?,
    ) {
        if (fromIndex == toIndex) {
            throw PmiException(PmiErrorKind.INVALID, "distance: both selectors resolve to the same face ($fromIndex)")
        }
        val n1 = fromInfo.normal!!
        val n2 = toInfo.normal!!
        val c1 = fromInfo.centroid
        val c2 = toInfo.centroid
        val crossLength =
            sqrt(
                square(n1.y * n2.z - n1.z * n2.y) + square(n1.z * n2.x - n1.x * n2.z) +
                    square(n1.x * n2.y - n1.y * n2.x),
            )
        if (crossLength > PARALLEL_TOLERANCE) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "distance: faces $fromIndex and $toIndex are not parallel; a distance between non-parallel planes is not covered in wave 6a (ADR-0164)",
            )
        }
        val computed = abs((c2.x - c1.x) * n1.x + (c2.y - c1.y) * n1.y + (c2.z - c1.z) * n1.z)
        if (nominal != null && (!nominal.isFinite() || abs(nominal - computed) > NOMINAL_TOLERANCE)) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "distance: the given nominal value $nominal mm does not match the geometry ($computed mm)",
            )
        }
        distances +=
            PmiLinearDistance(
                fromFace = fromIndex,
                toFace = toIndex,
                nominalMm = computed,
                plusMm = plus,
                minusMm = minus,
                from = probe(fromIndex, fromInfo),
                to = probe(toIndex, toInfo),
            )
    }

    private fun resolve(
        selector: FaceSelector,
        tolerance: SelectionTolerance,
    ): Pair<Int, FaceInfo> = planar(OcctKernel.selectFaces(shape, selector, 1, tolerance).single())

    /** Resolves [refs] against the end shape of [sequence], checks it is this part's shape, and maps the indices. */
    private fun resolveNamed(
        sequence: FeatureSequence,
        refs: List<FaceReference>,
    ): List<Pair<Int, FaceInfo>> {
        namedResolutions += 1
        if (namedResolutions > MAX_NAMED_RESOLUTIONS) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "pmi: more than $MAX_NAMED_RESOLUTIONS targets named through a feature sequence in one part",
            )
        }
        val indices =
            try {
                FeatureRebuilder.rebuild(sequence, refs).use { result ->
                    ShapeCorrespondence.firstFaceMismatch(shape, result.final)?.let { mismatch ->
                        throw PmiException(
                            PmiErrorKind.TARGET,
                            "pmi: the feature sequence does not produce the shape registered for this part " +
                                "($mismatch); the persistent names refer to the sequence's own result",
                        )
                    }
                    result.finalFaces.map { it.faceIndexOrThrow() }
                }
            } catch (e: FaceNamingException) {
                throw e
            } catch (e: TopologySelectionException) {
                throw e
            } catch (e: FeatureRebuildException) {
                // A naming failure inside the rebuild is a name problem (KSTEP-S-011); anything else is a bad sequence.
                when (val cause = e.cause) {
                    is FaceNamingException -> throw cause
                    is TopologySelectionException -> throw cause
                    is IllegalArgumentException -> throw PmiException(PmiErrorKind.INVALID, "pmi: ${e.message}")
                    else -> throw e
                }
            } catch (e: IllegalArgumentException) {
                throw PmiException(PmiErrorKind.INVALID, "pmi: ${e.message}")
            }
        return indices.map { index ->
            if (index !in shape.faces.indices) {
                throw PmiException(
                    PmiErrorKind.TARGET,
                    "pmi: face index $index is out of range (${shape.faces.size} faces)",
                )
            }
            planar(index)
        }
    }

    private fun planar(index: Int): Pair<Int, FaceInfo> {
        val info = shape.faces[index]
        if (info.kind != FaceKind.PLANE || info.normal == null) {
            throw PmiException(
                PmiErrorKind.UNSUPPORTED_FACE,
                "face $index is not planar (${info.kind}); only planar faces are covered in wave 6a (ADR-0164)",
            )
        }
        return index to info
    }

    private fun probe(
        index: Int,
        info: FaceInfo,
    ): PlaneProbe {
        val n = info.normal ?: throw PmiException(PmiErrorKind.UNSUPPORTED_FACE, "face $index is not planar")
        return PlaneProbe(
            doubleArrayOf(info.centroid.x, info.centroid.y, info.centroid.z),
            doubleArrayOf(n.x, n.y, n.z),
        )
    }

    private fun square(v: Double) = v * v

    private companion object {
        const val PARALLEL_TOLERANCE = 1e-9
        const val NOMINAL_TOLERANCE = 1e-6

        /** Each sequence-based call rebuilds the whole sequence (ADR-0164 wave 6b, Q2). */
        const val MAX_NAMED_RESOLUTIONS = 64
    }
}
